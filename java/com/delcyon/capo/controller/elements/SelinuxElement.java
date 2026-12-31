package com.delcyon.capo.controller.elements;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;

/**
 * The machine's SELinux: <pre>&lt;client:selinux action="..."/&gt;</pre>, answered with attributes and a content child
 * (base64).
 * <ul>
 * <li>status: enabled (true/false), mode (enforcing, permissive, disabled - now), bootMode and policyType (from
 * /etc/selinux/config), relabel (true when /.autorelabel is waiting) and tools (those installed, comma separated); its
 * content is what sestatus says.</li>
 * <li>booleans: a line a boolean - name, now (on/off), default (on/off, "" without semanage) and description, tab
 * separated.</li>
 * <li>denials (since: boot, recent, today, yesterday, this-week, this-month): what ausearch finds of AVC and SELinux
 * errors, as the audit log has them (what audit2allow reads).</li>
 * <li>modules: a line a module - priority, name, kind (pp, cil) and state (enabled/disabled), tab separated.</li>
 * <li>vocabulary: the loaded policy's words for writing a module (setools) - TYPE, ATTR (how many types), CLASS (every
 * permission), BOOL, ROLE lines.</li>
 * <li>programs: the commands given (a name a line, as a denial's comm has them) found where programs are - each one's
 * path, its label's type, and the reference policy's interface that runs it in a domain of its own (and that domain),
 * tab separated; "" where there's none.</li>
 * <li>audit2allow (name: the module's, optional) and audit2why: the audit lines given as content, and what they make of
 * them - the rules that would allow them, or why each was denied. Only text: nothing's installed.</li>
 * </ul>
 * All of these only read. These change it - only with the policy's selinux permission (on when the policy leaves it
 * out) - answering exit and what was done as content:
 * <ul>
 * <li>enforce (mode: enforcing or permissive): now, with setenforce - until the next boot.</li>
 * <li>boot (mode: enforcing, permissive or disabled): SELINUX= in /etc/selinux/config, from the next boot. Turning it on
 * from disabled asks for a relabel at that boot (/.autorelabel).</li>
 * <li>boolean (name, value on/off, persist: true for at boot too, setsebool -P).</li>
 * <li>module-build (name, its .te as content; interfaceSource and fileContexts, base64, its .if and .fc if it has them):
 * a .te that says module &lt;name&gt; &lt;version&gt;; is built with checkmodule and semodule_package; one in the
 * reference policy's style (policy_module(name, version), its macros, a .if and .fc) with the devel Makefile
 * (selinux-policy-devel) - to see that it builds, nothing's installed. module-install builds it and installs it
 * (semodule -i, priority 400), then restorecon on the paths its .fc labels.</li>
 * <li>module-remove, module-enable, module-disable (name): semodule -r, -e, -d.</li>
 * <li>restorecon (name: an absolute path): puts its label back as the policy says (restorecon -v).</li>
 * </ul>
 * Reads for tracing: processes (every process from /proc: pid, parent, SELinux context, cgroup, command, arguments - and
 * the permissive domains, semanage permissive -l) and unit (name: systemctl show's start command, main pid and cgroup;
 * each program it starts: its label, the one the policy says - restorecon -n -v - and, when sesearch is installed, the
 * rules that take a process from init_t into a domain by running it).
 * <ul>
 * </ul>
 */
@ControlElementProvider(name="selinux")
public class SelinuxElement extends AbstractClientSideControl implements ClientSideControl, RunsCommands, FileContexts
{
    public enum Attributes
    {
        action, since, name, value, persist, enabled, mode, bootMode, policyType, relabel, tools, exit, refused, error,
        /** a module's .if and .fc, base64, beside its .te (the content) */
        interfaceSource, fileContexts
    }

    /** what only reads */
    public static final List<String> READS = List.of("status", "booleans", "denials", "modules", "audit2allow", "audit2why", "processes", "unit", "macros", "interfaces", "vocabulary", "module-compare", "programs");
    /** what changes it: needs the selinux permission */
    public static final List<String> CHANGES = List.of("enforce", "boot", "boolean", "module-build", "module-install", "module-remove", "module-enable", "module-disable", "restorecon");
    /** how long building and installing a module may take */
    private static final long MODULE_SECONDS = 300;
    /** how far back denials can be looked for: ausearch's -ts keywords */
    public static final List<String> SINCE = List.of("boot", "recent", "today", "yesterday", "this-week", "this-month");
    /** the SELinux tools looked for, and reported as installed */
    private static final List<String> TOOLS = List.of("getenforce", "setenforce", "sestatus", "semanage", "setsebool", "getsebool", "semodule", "ausearch", "audit2allow", "audit2why", "checkmodule", "semodule_package", "restorecon", "make");
    private static final long SECONDS = 60;
    /** semanage boolean -l -n: name (now , default) description */
    private static final Pattern SEMANAGE_BOOLEAN = Pattern.compile("^(\\S+)\\s+\\(\\s*(\\w+)\\s*,\\s*(\\w+)\\s*\\)\\s*(.*)$");
    /** getsebool -a: name --> on */
    private static final Pattern GETSEBOOL = Pattern.compile("^(\\S+)\\s+-->\\s+(\\w+)");

    private static final String[] supportedNamespaces = {CapoApplication.CLIENT_NAMESPACE_URI};

    @Override
    public Attributes[] getAttributes()
    {
        return Attributes.values();
    }

    @Override
    public Attributes[] getRequiredAttributes()
    {
        return new Attributes[]{Attributes.action};
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Element processClientSideElement() throws Exception
    {
        Element selinuxElement = getControlElementDeclaration();
        String given = given(selinuxElement);
        Element content = selinuxElement.getOwnerDocument().createElement("content");
        try
        {
            String action = getAttributeValue(Attributes.action);
            switch (action == null ? "" : action)
            {
                case "status" -> content.setTextContent(encode(status(selinuxElement)));
                case "booleans" -> content.setTextContent(encode(booleans()));
                case "denials" -> content.setTextContent(encode(denials(getAttributeValue(Attributes.since))));
                case "modules" -> content.setTextContent(encode(modules()));
                case "processes" -> content.setTextContent(encode(processes()));
                case "unit" -> content.setTextContent(encode(unit(getAttributeValue(Attributes.name))));
                case "audit2allow" -> {
                    String name = getAttributeValue(Attributes.name);
                    List<String> command = new ArrayList<String>(List.of(tool("audit2allow")));
                    if (name != null && name.isEmpty() == false)
                    {
                        command.addAll(List.of("-m", moduleName(name)));
                    }
                    Ran ran = run(command, SECONDS, given);
                    selinuxElement.setAttribute(Attributes.exit.toString(), ran.exit + "");
                    content.setTextContent(encode(ran.output));
                }
                case "macros" -> {
                    Ran ran = macros(given);
                    selinuxElement.setAttribute(Attributes.exit.toString(), ran.exit + "");
                    content.setTextContent(encode(ran.output));
                }
                case "vocabulary" -> {
                    Ran ran = run(List.of(python(), "-Es", "-c", VOCABULARY), SECONDS * 3);
                    selinuxElement.setAttribute(Attributes.exit.toString(), ran.exit + "");
                    content.setTextContent(encode(ran.output));
                }
                case "module-compare" -> {
                    Ran ran = compareModule(getAttributeValue(Attributes.name), given, decoded(Attributes.interfaceSource), decoded(Attributes.fileContexts));
                    selinuxElement.setAttribute(Attributes.exit.toString(), ran.exit + "");
                    content.setTextContent(encode(ran.output));
                }
                case "programs" -> content.setTextContent(encode(programs(given)));
                case "interfaces" -> content.setTextContent(encode("definition".equals(getAttributeValue(Attributes.mode)) ? definition(getAttributeValue(Attributes.name)) : interfaces()));
                case "audit2why" -> {
                    Ran ran = run(List.of(tool("audit2why")), SECONDS, given);
                    selinuxElement.setAttribute(Attributes.exit.toString(), ran.exit + "");
                    content.setTextContent(encode(ran.output));
                }
                default -> {
                    if (CHANGES.contains(action) == false)
                    {
                        throw new IllegalArgumentException("No such action on SELinux: " + action);
                    }
                    com.delcyon.capo.client.ClientPolicy policy = ((com.delcyon.capo.client.CapoClient) CapoApplication.getApplication()).getPolicy();
                    if (policy.isAllowed(com.delcyon.capo.client.ClientPolicy.Permission.selinux) == false)
                    {
                        selinuxElement.setAttribute(Attributes.refused.toString(), "this client's policy doesn't allow changing SELinux - <selinux enabled=\"false\"/> in " + policy.getPolicyFile());
                    }
                    else
                    {
                        Ran ran = change(action, given);
                        selinuxElement.setAttribute(Attributes.exit.toString(), ran.exit + "");
                        content.setTextContent(encode(ran.output));
                        CapoApplication.logger.log(java.util.logging.Level.INFO, "SELinux: " + action + " " + describe() + " (the server asked), exit " + ran.exit);
                    }
                }
            }
        }
        catch (Exception exception)
        {
            selinuxElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        //the input given isn't sent back; always one content child: the server treats an answer with none as no answer at all
        for (Element old : children(selinuxElement))
        {
            selinuxElement.removeChild(old);
        }
        selinuxElement.appendChild(content);
        return (Element) selinuxElement.cloneNode(true);
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:selinux is used through OnDemandService, not in scripts");
    }

    // ===================================== reading =====================================

    private String status(Element answer) throws Exception
    {
        List<String> installed = new ArrayList<String>();
        for (String name : TOOLS)
        {
            if (find(name) != null)
            {
                installed.add(name);
            }
        }
        answer.setAttribute(Attributes.tools.toString(), String.join(",", installed));
        //enabled: selinuxfs is mounted (EL7 and later /sys/fs/selinux, EL6 /selinux)
        File enforce = new File("/sys/fs/selinux/enforce").exists() ? new File("/sys/fs/selinux/enforce") : new File("/selinux/enforce");
        boolean enabled = enforce.exists();
        answer.setAttribute(Attributes.enabled.toString(), enabled + "");
        String mode = "disabled";
        if (enabled)
        {
            mode = Files.readString(enforce.toPath()).trim().startsWith("1") ? "enforcing" : "permissive";
        }
        answer.setAttribute(Attributes.mode.toString(), mode);
        File config = new File("/etc/selinux/config");
        String bootMode = "", policyType = "";
        if (config.canRead())
        {
            for (String line : Files.readAllLines(config.toPath(), StandardCharsets.UTF_8))
            {
                String trimmed = line.trim();
                if (trimmed.startsWith("SELINUX="))
                {
                    bootMode = trimmed.substring("SELINUX=".length()).trim();
                }
                else if (trimmed.startsWith("SELINUXTYPE="))
                {
                    policyType = trimmed.substring("SELINUXTYPE=".length()).trim();
                }
            }
        }
        answer.setAttribute(Attributes.bootMode.toString(), bootMode);
        answer.setAttribute(Attributes.policyType.toString(), policyType);
        answer.setAttribute(Attributes.relabel.toString(), new File("/.autorelabel").exists() + "");
        return find("sestatus") == null ? "" : run(List.of(find("sestatus")), SECONDS).output;
    }

    private String booleans() throws Exception
    {
        StringBuilder lines = new StringBuilder();
        if (find("semanage") != null)
        {
            Ran ran = run(List.of(find("semanage"), "boolean", "-l", "-n"), SECONDS * 2);
            if (ran.exit != 0)
            {
                throw new IllegalStateException("semanage boolean -l: " + ran.output.trim());
            }
            //those set here (setsebool -P), not the policy's own: a fifth field, local
            java.util.Set<String> local = new java.util.HashSet<String>();
            Ran customized = run(List.of(find("semanage"), "boolean", "-l", "-C", "-n"), SECONDS * 2);
            for (String line : customized.exit == 0 ? customized.output.split("\n") : new String[0])
            {
                Matcher matcher = SEMANAGE_BOOLEAN.matcher(line.trim());
                if (matcher.matches())
                {
                    local.add(matcher.group(1));
                }
            }
            for (String line : ran.output.split("\n"))
            {
                Matcher matcher = SEMANAGE_BOOLEAN.matcher(line.trim());
                if (matcher.matches())
                {
                    lines.append(String.join("\t", matcher.group(1), matcher.group(2), matcher.group(3), matcher.group(4).replace('\t', ' '), local.contains(matcher.group(1)) ? "local" : "")).append("\n");
                }
            }
            return lines.toString();
        }
        //without semanage (policycoreutils-python-utils): what they are now, no defaults or descriptions
        Ran ran = run(List.of(tool("getsebool"), "-a"), SECONDS);
        for (String line : ran.output.split("\n"))
        {
            Matcher matcher = GETSEBOOL.matcher(line.trim());
            if (matcher.find())
            {
                lines.append(String.join("\t", matcher.group(1), matcher.group(2), "", "")).append("\n");
            }
        }
        return lines.toString();
    }

    private String denials(String since) throws Exception
    {
        String from = since == null || since.isEmpty() ? "today" : since;
        if (SINCE.contains(from) == false)
        {
            throw new IllegalArgumentException("Denials can be looked for since " + String.join(", ", SINCE) + ", not " + from);
        }
        //only the denials' own lines (not each event's SYSCALL, PATH, PROCTITLE...), the newest when there are too many
        //auditd with name_format set starts each line node=<host> - the denial's type= comes after it
        Ran ran = lines(List.of(tool("ausearch"), "-m", "AVC,USER_AVC,SELINUX_ERR,USER_SELINUX_ERR", "-ts", from), SECONDS * 2, line -> {
            String record = withoutNode(line);
            return record.startsWith("type=AVC") || record.startsWith("type=USER_AVC") || record.startsWith("type=SELINUX_ERR") || record.startsWith("type=USER_SELINUX_ERR") || line.contains("<no matches>") || line.startsWith("Error") || line.contains("rror opening");
        }, 2 * 1024 * 1024);
        //ausearch exits 1 with "<no matches>" when there are none
        if (ran.exit != 0 && ran.output.contains("<no matches>") == false)
        {
            throw new IllegalStateException("ausearch: " + ran.output.trim());
        }
        if (ran.output.contains("<no matches>"))
        {
            return "";
        }
        StringBuilder records = new StringBuilder();
        for (String line : ran.output.split("\n"))
        {
            records.append(withoutNode(line)).append('\n');
        }
        return records.toString();
    }

    /** an audit line without the node=<host> auditd puts first when its name_format is set */
    private String withoutNode(String line)
    {
        return line.startsWith("node=") && line.indexOf(' ') > 0 ? line.substring(line.indexOf(' ') + 1) : line;
    }

    private String modules() throws Exception
    {
        StringBuilder lines = new StringBuilder();
        Ran full = run(List.of(tool("semodule"), "-lfull"), SECONDS * 2);
        if (full.exit == 0)
        {
            //100 abrt pp, or 400 mine pp disabled
            for (String line : full.output.split("\n"))
            {
                String[] fields = line.trim().split("\\s+");
                if (fields.length >= 3 && fields[0].matches("\\d+"))
                {
                    lines.append(String.join("\t", fields[0], fields[1], fields[2], fields.length > 3 && fields[3].equals("disabled") ? "disabled" : "enabled", installedMs(fields[0], fields[1]) + "")).append("\n");
                }
            }
            return lines.toString();
        }
        //EL6: semodule -l, name and version, no priorities
        Ran listed = run(List.of(tool("semodule"), "-l"), SECONDS * 2);
        if (listed.exit != 0)
        {
            throw new IllegalStateException("semodule -l: " + listed.output.trim());
        }
        for (String line : listed.output.split("\n"))
        {
            String[] fields = line.trim().split("\\s+");
            if (fields.length >= 1 && fields[0].isEmpty() == false)
            {
                lines.append(String.join("\t", "", fields[0], "pp", line.contains("Disabled") ? "disabled" : "enabled")).append("\n");
            }
        }
        return lines.toString();
    }

    /**
     * the reference policy's interfaces (macros) that would allow each denial: audit2allow -R's own matching (sepolgen),
     * run once for them all, so each denial's matches are known - AV lines (source, target, class, permissions), each
     * followed by its IF lines (a call, how far it is from what was asked: 0 just that, more grants more); ERROR when
     * it can't be done
     */
    private static final String MACROS = String.join("\n",
            "from __future__ import print_function",
            "import sys",
            "try:",
            "    import sepolgen.audit as audit, sepolgen.interfaces as interfaces, sepolgen.objectmodel as objectmodel, sepolgen.policygen as policygen, sepolgen.defaults as defaults, sepolgen.matching as matching",
            "except Exception as e:",
            "    print('ERROR\\tsepolgen (audit2allow\\'s library) can\\'t be loaded: %s' % e)",
            "    sys.exit(0)",
            "try:",
            "    ifs = interfaces.InterfaceSet()",
            "    f = open(defaults.interface_info())",
            "    ifs.from_file(f)",
            "    f.close()",
            "    pm = objectmodel.PermMappings()",
            "    f = open(defaults.perm_map())",
            "    pm.from_file(f)",
            "    f.close()",
            "except Exception as e:",
            "    print('ERROR\\tno index of the interfaces (%s): sepolgen-ifgen makes it, from selinux-policy-devel\\'s' % e)",
            "    sys.exit(0)",
            "gen = policygen.InterfaceGenerator(ifs, pm)",
            "#  the broad ones: an interface of one argument allowing $1 on an attribute the target has (domain, port_type) - sepolgen matches only the type itself",
            "index = {}",
            "policy = None",
            "try:",
            "    import setools",
            "    policy = setools.SELinuxPolicy()",
            "    for name, iv in ifs.interfaces.items():",
            "        try:",
            "            if len(iv.params) > 1 or 'dontaudit' in name:",
            "                continue",
            "            for v in iv.access:",
            "                if v.src_type == '$1' and not v.tgt_type.startswith('$'):",
            "                    index.setdefault(v.obj_class, []).append((name, v.tgt_type, set(v.perms)))",
            "        except Exception:",
            "            pass",
            "except Exception as e:",
            "    print('NOTE\\tthe broad macros can\\'t be looked for (setools: %s)' % e)",
            "if policy is not None and not index:",
            "    print('NOTE\\tno interface of one argument allows on an attribute: the broad macros can\\'t be looked for')",
            "attrs = {}",
            "def attributes(t):",
            "    if t not in attrs:",
            "        try:",
            "            attrs[t] = set(str(a) for a in policy.lookup_type(t).attributes())",
            "        except Exception:",
            "            attrs[t] = set()",
            "    return attrs[t]",
            "parser = audit.AuditParser()",
            "parser.parse_string(sys.stdin.read())",
            "targets = set()",
            "for av in parser.to_access():",
            "    print('AV\\t%s\\t%s\\t%s\\t%s' % (av.src_type, av.tgt_type, av.obj_class, ' '.join(sorted(av.perms))))",
            "    try:",
            "        ans = matching.MatchList()",
            "        gen.matcher.search_ifs(ifs, av, ans)",
            "        found = list(ans.children) if hasattr(ans, 'children') else list(ans)",
            "        found.sort(key=lambda m: m.dist)",
            "        said = []",
            "        for m in found:",
            "            try:",
            "                call = policygen.call_interface(m.interface, av).to_string()",
            "            except Exception:",
            "                call = '%s(%s)' % (m.interface.name, av.src_type)",
            "            if call not in said:",
            "                said.append(call)",
            "                print('IF\\t%s\\t%s' % (call, m.dist))",
            "            if len(said) >= 4:",
            "                break",
            "    except Exception as e:",
            "        print('ERROR\\t%s' % e)",
            "    targets.add(av.tgt_type)",
            "    if index and av.tgt_type != av.src_type:",
            "        #  sepolgen merges a target's permissions: a macro granting some of them (signull, of signull getsession getpgid) is said with those it grants",
            "        wanted = set(av.perms)",
            "        have = attributes(av.tgt_type)",
            "        broad = {}",
            "        for name, tgt, perms in index.get(av.obj_class, []):",
            "            covered = wanted & perms",
            "            if tgt in have and covered:",
            "                extra = len(perms - wanted)",
            "                if name not in broad or len(covered) > len(broad[name][1]) or (len(covered) == len(broad[name][1]) and extra < broad[name][0]):",
            "                    broad[name] = (extra, covered)",
            "        for name in sorted(broad, key=lambda n: (-len(broad[n][1]), broad[n][0]))[:30]:",
            "            print('ALL\\t%s(%s)\\t%s\\t%s' % (name, av.src_type, broad[name][0], ' '.join(sorted(broad[name][1]))))",
            "#  each target's attributes, and how many types each has: a rule can be written on one they share",
            "if policy is not None:",
            "    sizes = {}",
            "    for t in sorted(targets):",
            "        have = attributes(t)",
            "        print('TYPE\\t%s\\t%s' % (t, ' '.join(sorted(have))))",
            "        for a in have:",
            "            if a not in sizes:",
            "                try:",
            "                    sizes[a] = len(list(policy.lookup_typeattr(a).expand()))",
            "                except Exception:",
            "                    sizes[a] = -1",
            "    for a in sorted(sizes):",
            "        print('ATTR\\t%s\\t%s' % (a, sizes[a]))");

    private Ran macros(String given) throws Exception
    {
        return run(List.of(python(), "-Es", "-c", MACROS), SECONDS * 3, given == null ? "" : given);
    }

    /** the python audit2allow runs with (its first line), where setools and sepolgen are; else python3 */
    private String python() throws Exception
    {
        String audit2allow = find("audit2allow");
        String first = audit2allow == null ? "" : readOr(new File(audit2allow), "").split("\n", 2)[0];
        java.util.regex.Matcher interpreter = Pattern.compile("^#!\\s*(\\S*python\\S*)").matcher(first);
        return interpreter.find() ? interpreter.group(1) : find("python3") != null ? find("python3") : "python";
    }

    /**
     * The loaded policy's words, for writing a module: TYPE name; ATTR name, how many types; CLASS name, every
     * permission (its common's too); BOOL name, state; ROLE name - a line each, tab separated (setools)
     */
    private static final String VOCABULARY = String.join("\n",
            "import sys",
            "try:",
            "    import setools",
            "except Exception as e:",
            "    print('ERROR\\tsetools isn\\'t here (python3-setools): %s' % e)",
            "    sys.exit(1)",
            "policy = setools.SELinuxPolicy()",
            "for t in policy.types():",
            "    print('TYPE\\t%s' % t)",
            "for a in policy.typeattributes():",
            "    try:",
            "        n = len(list(a.expand()))",
            "    except Exception:",
            "        n = -1",
            "    print('ATTR\\t%s\\t%s' % (a, n))",
            "for c in policy.classes():",
            "    perms = set(str(p) for p in c.perms)",
            "    try:",
            "        perms |= set(str(p) for p in c.common.perms)",
            "    except Exception:",
            "        pass",
            "    print('CLASS\\t%s\\t%s' % (c, ','.join(sorted(perms))))",
            "for b in policy.bools():",
            "    print('BOOL\\t%s\\t%s' % (b, 'on' if b.state else 'off'))",
            "for r in policy.roles():",
            "    print('ROLE\\t%s' % r)");

    /** where the reference policy's interfaces are (selinux-policy-devel) */
    private static final File INTERFACES = new File("/usr/share/selinux/devel/include");
    private static final Pattern INTERFACE = Pattern.compile("^\\s*(interface|template)\\(`([A-Za-z0-9_]+)'");

    /** every interface: name, its summary, its parameters (comma-separated), interface or template - one a line, tab-separated */
    private String interfaces() throws Exception
    {
        if (INTERFACES.isDirectory() == false)
        {
            throw new IllegalStateException("The reference policy's interfaces aren't here: " + INTERFACES + " (selinux-policy-devel)");
        }
        StringBuilder lines = new StringBuilder();
        List<File> files = new ArrayList<File>();
        java.nio.file.Files.walk(INTERFACES.toPath()).filter(path -> path.toString().endsWith(".if")).sorted().forEach(path -> files.add(path.toFile()));
        for (File file : files)
        {
            StringBuilder doc = new StringBuilder();
            for (String line : java.nio.file.Files.readAllLines(file.toPath(), java.nio.charset.StandardCharsets.UTF_8))
            {
                java.util.regex.Matcher named = INTERFACE.matcher(line);
                if (line.startsWith("##"))
                {
                    doc.append(line.substring(2)).append('\n');
                }
                else if (named.find())
                {
                    String text = doc.toString();
                    java.util.regex.Matcher summary = Pattern.compile("(?s)<summary>(.*?)</summary>").matcher(text.replaceAll("(?s)<param.*", ""));
                    List<String> params = new ArrayList<String>();
                    java.util.regex.Matcher param = Pattern.compile("<param name=\"([^\"]+)\"").matcher(text);
                    while (param.find())
                    {
                        params.add(param.group(1));
                    }
                    lines.append(named.group(2)).append('\t').append(summary.find() ? summary.group(1).replaceAll("<[^>]+>", "").replaceAll("\\s+", " ").trim() : "").append('\t').append(String.join(",", params)).append('\t').append(named.group(1)).append('\n');
                    doc.setLength(0);
                }
                else if (line.startsWith("#") == false)
                {
                    doc.setLength(0);
                }
            }
        }
        return lines.toString();
    }

    /** where a command's program is looked for */
    private static final List<String> PROGRAM_DIRECTORIES = List.of("/usr/bin", "/usr/sbin", "/usr/libexec", "/bin", "/sbin");
    private static final Pattern TRANSITION = Pattern.compile("\\b(?:domtrans_pattern|domain_auto_trans|domain_auto_transition_pattern)\\(\\s*\\$1\\s*,\\s*([A-Za-z0-9_]+)\\s*,\\s*([A-Za-z0-9_]+)\\s*\\)");

    /** each command given: path, label type, the interface running it in its own domain, that domain - tab separated */
    private String programs(String given) throws Exception
    {
        Map<String, String> paths = new java.util.LinkedHashMap<String, String>();
        for (String name : given == null ? new String[0] : given.split("\n"))
        {
            name = name.trim();
            if (name.matches("[A-Za-z0-9._+-]+") == false || paths.containsKey(name))
            {
                continue;
            }
            String found = "";
            for (String directory : PROGRAM_DIRECTORIES)
            {
                File program = new File(directory, name);
                if (program.isFile() && program.canExecute())
                {
                    found = program.getPath();
                    break;
                }
            }
            paths.put(name, found);
        }
        //each found program's label
        Map<String, String> types = new java.util.LinkedHashMap<String, String>();
        List<String> found = paths.values().stream().filter(path -> path.isEmpty() == false).distinct().toList();
        if (found.isEmpty() == false)
        {
            List<String> command = new ArrayList<String>(List.of("/usr/bin/stat", "-L", "-c", "%n\t%C"));
            command.addAll(found);
            for (String line : run(command, SECONDS).output.split("\n"))
            {
                String[] parts = line.split("\t");
                if (parts.length == 2 && parts[1].split(":").length >= 3)
                {
                    types.put(parts[0], parts[1].split(":")[2]);
                }
            }
        }
        //the interfaces that run a type in a domain: the shortest named *domtrans* for each
        Map<String, String[]> transitions = new java.util.LinkedHashMap<String, String[]>();
        if (types.isEmpty() == false && INTERFACES.isDirectory())
        {
            Set<String> wanted = new java.util.TreeSet<String>(types.values());
            List<File> files = new ArrayList<File>();
            java.nio.file.Files.walk(INTERFACES.toPath()).filter(path -> path.toString().endsWith(".if")).sorted().forEach(path -> files.add(path.toFile()));
            for (File file : files)
            {
                String current = null;
                for (String line : java.nio.file.Files.readAllLines(file.toPath(), java.nio.charset.StandardCharsets.UTF_8))
                {
                    java.util.regex.Matcher named = INTERFACE.matcher(line);
                    if (named.find())
                    {
                        current = named.group(1).equals("interface") && named.group(2).contains("domtrans") ? named.group(2) : null;
                        continue;
                    }
                    java.util.regex.Matcher transition = current == null ? null : TRANSITION.matcher(line);
                    if (transition != null && transition.find() && wanted.contains(transition.group(1)))
                    {
                        String[] was = transitions.get(transition.group(1));
                        if (was == null || current.length() < was[0].length())
                        {
                            transitions.put(transition.group(1), new String[] { current, transition.group(2) });
                        }
                    }
                }
            }
        }
        StringBuilder lines = new StringBuilder();
        paths.forEach((name, path) -> {
            String type = types.getOrDefault(path, "");
            String[] transition = transitions.getOrDefault(type, new String[] { "", "" });
            lines.append(name).append('\t').append(path).append('\t').append(type).append('\t').append(transition[0]).append('\t').append(transition[1]).append('\n');
        });
        return lines.toString();
    }

    /** one interface as it's written: its comment and its body */
    private String definition(String name) throws Exception
    {
        if (name == null || name.matches("[A-Za-z0-9_]+") == false)
        {
            throw new IllegalArgumentException("Not an interface's name: " + name);
        }
        List<File> files = new ArrayList<File>();
        java.nio.file.Files.walk(INTERFACES.toPath()).filter(path -> path.toString().endsWith(".if")).sorted().forEach(path -> files.add(path.toFile()));
        for (File file : files)
        {
            List<String> lines = java.nio.file.Files.readAllLines(file.toPath(), java.nio.charset.StandardCharsets.UTF_8);
            for (int at = 0; at < lines.size(); at++)
            {
                java.util.regex.Matcher named = INTERFACE.matcher(lines.get(at));
                if (named.find() && named.group(2).equals(name))
                {
                    int start = at;
                    while (start > 0 && lines.get(start - 1).startsWith("#"))
                    {
                        start--;
                    }
                    int end = at;
                    while (end < lines.size() - 1 && lines.get(end).equals("')") == false)
                    {
                        end++;
                    }
                    return "# " + file.getPath() + "\n" + String.join("\n", lines.subList(start, end + 1)) + "\n";
                }
            }
        }
        throw new IllegalArgumentException("No interface " + name + " in " + INTERFACES);
    }

    /** when a module was installed (ms): the newest file in its directory in the policy store, 0 when it can't be seen */
    private long installedMs(String priority, String name)
    {
        long newest = 0;
        for (String store : List.of("/var/lib/selinux", "/etc/selinux"))
        {
            File[] policies = new File(store).listFiles(File::isDirectory);
            for (File policy : policies == null ? new File[0] : policies)
            {
                File module = new File(policy, "active/modules/" + priority + "/" + name);
                File[] files = module.listFiles();
                for (File file : files == null ? new File[0] : files)
                {
                    newest = Math.max(newest, file.lastModified());
                }
            }
        }
        return newest;
    }

    // ===================================== tracing =====================================

    /** P, pid, parent, context, cgroup, command, arguments - one process a line, tab-separated; then permissive, type lines */
    private String processes() throws Exception
    {
        StringBuilder lines = new StringBuilder();
        File[] all = new File("/proc").listFiles((directory, name) -> name.matches("\\d+"));
        for (File process : all == null ? new File[0] : all)
        {
            try
            {
                String stat = Files.readString(new File(process, "stat").toPath());
                //pid (comm) state ppid ...: the command can hold spaces and brackets
                String[] after = stat.substring(stat.lastIndexOf(')') + 2).split(" ");
                String context = readOr(new File(process, "attr/current"), "").replace("\0", "").trim();
                String cgroup = "";
                for (String line : readOr(new File(process, "cgroup"), "").split("\n"))
                {
                    if (line.startsWith("0::") || cgroup.isEmpty() && line.contains(":name=systemd:"))
                    {
                        cgroup = line.substring(line.lastIndexOf(':') + 1);
                    }
                }
                String command = readOr(new File(process, "comm"), "").trim();
                String arguments = readOr(new File(process, "cmdline"), "").replace('\0', ' ').trim();
                lines.append(String.join("\t", "P", process.getName(), after.length > 1 ? after[1] : "", clean(context), clean(cgroup), clean(command), clean(arguments.length() > 400 ? arguments.substring(0, 400) : arguments))).append('\n');
            }
            catch (java.io.IOException | RuntimeException exception)
            {
                //gone while it was read
            }
        }
        String semanage = find("semanage");
        if (semanage == null)
        {
            lines.append("permissive?\tsemanage isn't installed (policycoreutils-python-utils)\n");
        }
        else
        {
            Ran ran = run(List.of(semanage, "permissive", "-l", "-n"), SECONDS);
            if (ran.exit != 0)
            {
                lines.append("permissive?\t").append(clean(ran.output.trim())).append('\n');
            }
            for (String line : ran.exit == 0 ? ran.output.split("\n") : new String[0])
            {
                if (line.trim().matches("[A-Za-z0-9_]+"))
                {
                    lines.append("permissive\t").append(line.trim()).append('\n');
                }
            }
        }
        return lines.toString();
    }

    /** [show], then systemctl show's lines; for each program it starts [program path], label=, should=, rule= lines */
    private String unit(String name) throws Exception
    {
        if (name == null || name.matches("[A-Za-z0-9@._:\\\\-]+") == false)
        {
            throw new IllegalArgumentException("Not a unit's name: " + name);
        }
        String systemctl = find("systemctl");
        if (systemctl == null || new File("/run/systemd/system").isDirectory() == false)
        {
            throw new IllegalStateException("systemd isn't running here");
        }
        Ran shown = run(List.of(systemctl, "show", name, "--no-pager", "-p", "Id", "-p", "LoadState", "-p", "ActiveState", "-p", "MainPID", "-p", "ControlGroup", "-p", "SELinuxContext", "-p", "FragmentPath", "-p", "ExecStart", "-p", "User", "-p", "ActiveEnterTimestampMonotonic"), SECONDS);
        StringBuilder lines = new StringBuilder("[show]\n").append(shown.output.trim()).append('\n');
        //when it last started, as a time: boot (btime in /proc/stat) plus the monotonic microseconds systemd keeps
        java.util.regex.Matcher monotonic = Pattern.compile("ActiveEnterTimestampMonotonic=(\\d+)").matcher(shown.output);
        java.util.regex.Matcher boot = Pattern.compile("(?m)^btime\\s+(\\d+)").matcher(readOr(new File("/proc/stat"), ""));
        if (monotonic.find() && boot.find() && Long.parseLong(monotonic.group(1)) > 0)
        {
            lines.append("StartedMs=").append(Long.parseLong(boot.group(1)) * 1000 + Long.parseLong(monotonic.group(1)) / 1000).append('\n');
        }
        String sesearch = find("sesearch");
        java.util.Set<String> programs = new java.util.LinkedHashSet<String>();
        java.util.regex.Matcher path = Pattern.compile("path=(/\\S+)").matcher(shown.output);
        while (path.find())
        {
            programs.add(path.group(1));
        }
        for (String program : programs)
        {
            lines.append("[program ").append(program).append("]\n");
            Ran label = run(List.of("/usr/bin/stat", "-L", "-c", "%C", program), SECONDS);
            lines.append("label=").append(label.exit == 0 ? label.output.trim() : "").append('\n');
            Ran should = run(List.of(tool("restorecon"), "-n", "-v", program), SECONDS);
            lines.append("should=").append(clean(should.output.trim())).append('\n');
            String type = label.output.trim().split(":").length >= 3 ? label.output.trim().split(":")[2] : "";
            if (sesearch == null)
            {
                lines.append("rule?=sesearch isn't installed (setools-console)\n");
            }
            else if (type.matches("[A-Za-z0-9_]+"))
            {
                Ran rules = run(List.of(sesearch, "-T", "-s", "init_t", "-t", type, "-c", "process"), SECONDS);
                for (String line : rules.output.split("\n"))
                {
                    if (line.contains("type_transition"))
                    {
                        lines.append("rule=").append(line.trim()).append('\n');
                    }
                }
            }
        }
        return lines.toString();
    }

    private String readOr(File file, String otherwise)
    {
        try
        {
            return Files.readString(file.toPath(), StandardCharsets.ISO_8859_1);
        }
        catch (Exception exception)
        {
            return otherwise;
        }
    }

    /** one field of a tab-separated line */
    private String clean(String text)
    {
        return text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    /** an absolute path, without .. */
    private String absolute(String path)
    {
        if (path == null || path.startsWith("/") == false || java.util.Arrays.asList(path.split("/")).contains(".."))
        {
            throw new IllegalArgumentException("Not an absolute path: " + path);
        }
        return path;
    }

    // ===================================== changing =====================================

    private Ran change(String action, String given) throws Exception
    {
        return switch (action)
        {
            case "enforce" -> {
                String mode = getAttributeValue(Attributes.mode);
                if (List.of("enforcing", "permissive").contains(mode) == false)
                {
                    throw new IllegalArgumentException("It can be set enforcing or permissive now, not " + mode);
                }
                if (new File("/sys/fs/selinux/enforce").exists() == false && new File("/selinux/enforce").exists() == false)
                {
                    throw new IllegalStateException("SELinux is disabled: it can only be turned on at boot");
                }
                Ran ran = run(List.of(tool("setenforce"), mode.equals("enforcing") ? "1" : "0"), SECONDS);
                if (ran.exit == 0)
                {
                    ran.output = ran.output + "Now " + mode + " (until the next boot: at boot it's as /etc/selinux/config says).\n";
                }
                yield ran;
            }
            case "boot" -> boot(getAttributeValue(Attributes.mode));
            case "restorecon" -> {
                File file = new File(absolute(getAttributeValue(Attributes.name)));
                if (file.exists() == false)
                {
                    throw new IllegalArgumentException(file + " isn't there");
                }
                Ran ran = run(List.of(tool("restorecon"), "-v", file.getPath()), SECONDS);
                if (ran.exit == 0 && ran.output.isBlank())
                {
                    ran.output = file + " was already labeled as the policy says.\n";
                }
                yield ran;
            }
            case "boolean" -> {
                String name = getAttributeValue(Attributes.name);
                String value = getAttributeValue(Attributes.value);
                if (name == null || name.matches("[A-Za-z0-9_]+") == false)
                {
                    throw new IllegalArgumentException("Not a boolean's name: " + name);
                }
                if (List.of("on", "off").contains(value) == false)
                {
                    throw new IllegalArgumentException("A boolean is on or off, not " + value);
                }
                List<String> command = new ArrayList<String>(List.of(tool("setsebool")));
                boolean persist = "true".equals(getAttributeValue(Attributes.persist));
                if (persist)
                {
                    command.add("-P");
                }
                command.addAll(List.of(name, value));
                //-P rebuilds the policy: it can take a minute
                Ran ran = run(command, persist ? MODULE_SECONDS : SECONDS);
                if (ran.exit == 0)
                {
                    ran.output = ran.output + name + " is " + value + (persist ? ", now and at boot" : " until the next boot") + ".\n";
                }
                yield ran;
            }
            case "module-build", "module-install" -> buildModule(getAttributeValue(Attributes.name), given, decoded(Attributes.interfaceSource), decoded(Attributes.fileContexts), action.equals("module-install"));
            default -> {
                String name = moduleName(getAttributeValue(Attributes.name));
                String flag = switch (action)
                {
                    case "module-remove" -> "-r";
                    case "module-enable" -> "-e";
                    default -> "-d";
                };
                yield run(List.of(tool("semodule"), flag, name), MODULE_SECONDS);
            }
        };
    }

    /** SELINUX= in /etc/selinux/config, its other lines kept; on from disabled, a relabel at the next boot */
    private Ran boot(String mode) throws Exception
    {
        if (List.of("enforcing", "permissive", "disabled").contains(mode) == false)
        {
            throw new IllegalArgumentException("At boot it's enforcing, permissive or disabled, not " + mode);
        }
        File config = new File("/etc/selinux/config");
        List<String> lines = config.exists() ? new ArrayList<String>(Files.readAllLines(config.toPath(), StandardCharsets.UTF_8)) : new ArrayList<String>();
        boolean set = false;
        String was = "";
        for (int index = 0; index < lines.size(); index++)
        {
            if (lines.get(index).trim().startsWith("SELINUX="))
            {
                was = lines.get(index).trim().substring("SELINUX=".length());
                lines.set(index, "SELINUX=" + mode);
                set = true;
            }
        }
        if (set == false)
        {
            lines.add("SELINUX=" + mode);
        }
        //written whole, then moved over it: never half written
        File written = new File(config.getParentFile(), ".config.capo");
        Files.write(written.toPath(), (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
        if (config.exists())
        {
            run(List.of("/bin/chmod", "--reference=" + config.getPath(), written.getPath()), SECONDS);
        }
        Files.move(written.toPath(), config.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        if (find("restorecon") != null)
        {
            run(List.of(find("restorecon"), config.getPath()), SECONDS);
        }
        Ran ran = new Ran();
        StringBuilder said = new StringBuilder("SELINUX=" + mode + " in /etc/selinux/config (was " + (was.isEmpty() ? "not set" : was) + "): it's " + mode + " from the next boot.\n");
        boolean enabledNow = new File("/sys/fs/selinux/enforce").exists() || new File("/selinux/enforce").exists();
        if (enabledNow == false && mode.equals("disabled") == false)
        {
            //files made while it was off have no labels: relabel them as it comes back
            new File("/.autorelabel").createNewFile();
            said.append("It's disabled now, so /.autorelabel asks for every file to be relabelled at that boot (it takes a while).\n");
        }
        if (enabledNow && mode.equals("disabled"))
        {
            said.append("Disabling it takes a reboot; turning it back on later means relabelling every file. Permissive logs without blocking, and is usually what's wanted instead.\n");
        }
        ran.output = said.toString();
        return ran;
    }

    /** the devel Makefile that builds a module in the reference policy's style */
    private static final String DEVEL_MAKEFILE = "/usr/share/selinux/devel/Makefile";
    /** module name version;  or  policy_module(name, version) */
    private static final Pattern DECLARED = Pattern.compile("(?m)^\\s*(?:module\\s+([A-Za-z][A-Za-z0-9_]*)\\s+[^;\\s]+\\s*;|policy_module\\(\\s*([A-Za-z][A-Za-z0-9_]*)\\s*,\\s*[^)\\s]+\\s*\\))");

    /** an attribute that's base64, decoded; null when it's not given */
    private String decoded(Attributes attribute)
    {
        String value = getAttributeValue(attribute);
        return value == null || value.isEmpty() ? null : new String(java.util.Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }

    /**
     * builds a module in a directory of its own: checkmodule and semodule_package for a plain .te, the devel Makefile for
     * one in the reference policy's style; installed with semodule -i when asked, then its .fc's paths relabelled
     */
    private Ran buildModule(String name, String source, String interfaceSource, String fileContexts, boolean install) throws Exception
    {
        return buildModule(name, source, interfaceSource, fileContexts, install, null);
    }

    /** what's compared: SAME, DIFFERENT (then -installed / +given CIL lines), NOT-INSTALLED or BUILD-FAILED first */
    private static final String HLL_PP = "/usr/libexec/selinux/hll/pp";

    /**
     * the module built from this source (nothing installed), turned into CIL as semodule -i would, beside the CIL of
     * the one installed (semodule -E): the same, or the lines each has that the other hasn't
     */
    private Ran compareModule(String name, String source, String interfaceSource, String fileContexts) throws Exception
    {
        Ran[] compared = new Ran[1];
        Ran built = buildModule(name, source, interfaceSource, fileContexts, false, (directory, pp) -> {
            compared[0] = compareBuilt(name, directory, pp);
        });
        if (built.exit != 0 || compared[0] == null)
        {
            built.output = "BUILD-FAILED\n" + built.output;
            return built;
        }
        return compared[0];
    }

    private Ran compareBuilt(String name, java.nio.file.Path directory, java.nio.file.Path pp) throws Exception
    {
        Ran result = new Ran();
        if (new File(HLL_PP).canExecute() == false)
        {
            throw new IllegalStateException(HLL_PP + " isn't here: it turns a module into CIL to compare it (policycoreutils)");
        }
        java.nio.file.Path given = directory.resolve("given.cil");
        Ran converted = run(List.of(HLL_PP, pp.toString(), given.toString()), MODULE_SECONDS);
        if (converted.exit != 0)
        {
            result.exit = converted.exit;
            result.output = "BUILD-FAILED\n$ " + HLL_PP + "\n" + converted.output;
            return result;
        }
        java.nio.file.Path extracted = Files.createDirectory(directory.resolve("installed"));
        Ran extract = run(List.of("/bin/sh", "-c", "cd '" + extracted + "' && " + tool("semodule") + " --cil -E " + moduleName(name)), MODULE_SECONDS);
        java.nio.file.Path installed = extracted.resolve(name + ".cil");
        if (extract.exit != 0 || Files.exists(installed) == false)
        {
            result.output = "NOT-INSTALLED\n" + extract.output;
            return result;
        }
        List<String> mine = cilLines(given);
        List<String> theirs = cilLines(installed);
        List<String> onlyInstalled = new ArrayList<String>(theirs);
        mine.forEach(onlyInstalled::remove);
        List<String> onlyGiven = new ArrayList<String>(mine);
        theirs.forEach(onlyGiven::remove);
        StringBuilder output = new StringBuilder(onlyInstalled.isEmpty() && onlyGiven.isEmpty() ? "SAME\n" : "DIFFERENT\n");
        onlyInstalled.forEach(line -> output.append('-').append(line).append('\n'));
        onlyGiven.forEach(line -> output.append('+').append(line).append('\n'));
        result.output = output.toString();
        return result;
    }

    /** a CIL file's statements, blank lines and comments left out */
    private List<String> cilLines(java.nio.file.Path cil) throws Exception
    {
        List<String> lines = new ArrayList<String>();
        for (String line : Files.readAllLines(cil, StandardCharsets.UTF_8))
        {
            if (line.isBlank() == false && line.trim().startsWith(";") == false)
            {
                lines.add(line.trim());
            }
        }
        return lines;
    }

    /** what's done with a module just built, before its directory goes */
    private interface Built
    {
        void with(java.nio.file.Path directory, java.nio.file.Path pp) throws Exception;
    }

    private Ran buildModule(String name, String source, String interfaceSource, String fileContexts, boolean install, Built then) throws Exception
    {
        moduleName(name);
        if (source == null || source.isBlank())
        {
            throw new IllegalArgumentException("No module source (.te) given");
        }
        Matcher declared = DECLARED.matcher(source);
        if (declared.find() == false)
        {
            throw new IllegalArgumentException("Its source doesn't say which module it is: module " + name + " <version>;  or  policy_module(" + name + ", <version>)");
        }
        String says = declared.group(1) != null ? declared.group(1) : declared.group(2);
        if (says.equals(name) == false)
        {
            throw new IllegalArgumentException("Its source says module " + says + ", not " + name);
        }
        boolean referenceStyle = declared.group(2) != null || interfaceSource != null || fileContexts != null;
        if (referenceStyle && new File(DEVEL_MAKEFILE).exists() == false)
        {
            throw new IllegalStateException("It's in the reference policy's style (policy_module, a .if or .fc): building it needs " + DEVEL_MAKEFILE + " - install selinux-policy-devel (Packages)");
        }
        java.nio.file.Path directory = Files.createTempDirectory("capo-selinux-");
        try
        {
            java.nio.file.Path te = directory.resolve(name + ".te");
            java.nio.file.Path pp = directory.resolve(name + ".pp");
            Files.write(te, source.getBytes(StandardCharsets.UTF_8));
            StringBuilder output = new StringBuilder();
            Ran ran;
            if (referenceStyle)
            {
                //the Makefile wants all three
                Files.write(directory.resolve(name + ".if"), (interfaceSource == null ? "" : interfaceSource).getBytes(StandardCharsets.UTF_8));
                Files.write(directory.resolve(name + ".fc"), (fileContexts == null ? "" : fileContexts).getBytes(StandardCharsets.UTF_8));
                ran = run(List.of(tool("make"), "-C", directory.toString(), "-f", DEVEL_MAKEFILE, name + ".pp"), MODULE_SECONDS);
                output.append("$ make -f ").append(DEVEL_MAKEFILE).append(" ").append(name).append(".pp\n").append(ran.output);
            }
            else
            {
                java.nio.file.Path mod = directory.resolve(name + ".mod");
                ran = run(List.of(tool("checkmodule"), "-M", "-m", "-o", mod.toString(), te.toString()), MODULE_SECONDS);
                output.append("$ checkmodule -M -m -o ").append(name).append(".mod ").append(name).append(".te\n").append(ran.output);
                if (ran.exit == 0)
                {
                    ran = run(List.of(tool("semodule_package"), "-o", pp.toString(), "-m", mod.toString()), MODULE_SECONDS);
                    output.append("$ semodule_package -o ").append(name).append(".pp -m ").append(name).append(".mod\n").append(ran.output);
                }
            }
            if (ran.exit == 0 && then != null)
            {
                then.with(directory, pp);
            }
            if (ran.exit == 0 && install)
            {
                ran = run(List.of(tool("semodule"), "-i", pp.toString()), MODULE_SECONDS);
                output.append("$ semodule -i ").append(name).append(".pp\n").append(ran.output);
                if (ran.exit == 0 && fileContexts != null)
                {
                    //what its .fc labels, labelled so now (where it's there)
                    for (String path : labelledPaths(fileContexts))
                    {
                        if (new File(path).exists())
                        {
                            Ran relabelled = run(List.of(tool("restorecon"), "-R", "-v", path), MODULE_SECONDS);
                            output.append("$ restorecon -R -v ").append(path).append("\n").append(relabelled.output);
                        }
                    }
                }
            }
            if (ran.exit == 0)
            {
                output.append(install ? name + " is installed.\n" : name + " builds - nothing's installed.\n");
            }
            ran.output = output.toString();
            return ran;
        }
        finally
        {
            try (java.util.stream.Stream<java.nio.file.Path> files = Files.walk(directory))
            {
                for (java.nio.file.Path file : files.sorted(java.util.Comparator.reverseOrder()).toList())
                {
                    Files.deleteIfExists(file);
                }
            }
        }
    }


    /** what it was asked to change, for the log */
    private String describe()
    {
        List<String> parts = new ArrayList<String>();
        for (Attributes attribute : List.of(Attributes.name, Attributes.mode, Attributes.value, Attributes.persist))
        {
            String value = getAttributeValue(attribute);
            if (value != null && value.isEmpty() == false)
            {
                parts.add(attribute + "=" + value);
            }
        }
        return String.join(" ", parts);
    }

    // ===================================== helpers =====================================

    /** a module's name: letters, digits and underscores, as semodule wants */
    private String moduleName(String name)
    {
        if (name.matches("[A-Za-z][A-Za-z0-9_]*") == false)
        {
            throw new IllegalArgumentException("Not a module's name (letters, digits and _): " + name);
        }
        return name;
    }

    /** a tool's path, or why it can't be used */
    private String tool(String name)
    {
        String path = find(name);
        if (path == null)
        {
            throw new IllegalStateException(name + " isn't installed" + (List.of("semanage", "audit2allow", "audit2why").contains(name) ? " (policycoreutils-python-utils)" : List.of("checkmodule", "semodule_package").contains(name) ? " (checkpolicy)" : List.of("ausearch").contains(name) ? " (audit)" : ""));
        }
        return path;
    }

    private String find(String name)
    {
        for (String directory : List.of("/usr/sbin", "/usr/bin", "/sbin", "/bin"))
        {
            File file = new File(directory, name);
            if (file.canExecute())
            {
                return file.getPath();
            }
        }
        return null;
    }

    /** the input the server sent (its content child, base64); null when there's none */
    private String given(Element selinuxElement)
    {
        for (Element child : children(selinuxElement))
        {
            if ("content".equals(child.getLocalName() == null ? child.getNodeName() : child.getLocalName()))
            {
                return new String(Base64.getDecoder().decode(child.getTextContent().trim()), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private List<Element> children(Element element)
    {
        List<Element> children = new ArrayList<Element>();
        for (org.w3c.dom.Node node = element.getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof Element child)
            {
                children.add(child);
            }
        }
        return children;
    }

    private String encode(String text)
    {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
