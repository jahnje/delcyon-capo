package com.delcyon.capo.controller.elements;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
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
 * <li>audit2allow (name: the module's, optional) and audit2why: the audit lines given as content, and what they make of
 * them - the rules that would allow them, or why each was denied. Only text: nothing's installed.</li>
 * </ul>
 * All of these only read.
 */
@ControlElementProvider(name="selinux")
public class SelinuxElement extends AbstractClientSideControl implements ClientSideControl, RunsCommands
{
    public enum Attributes
    {
        action, since, name, enabled, mode, bootMode, policyType, relabel, tools, exit, refused, error
    }

    /** what only reads */
    public static final List<String> READS = List.of("status", "booleans", "denials", "modules", "audit2allow", "audit2why");
    /** how far back denials can be looked for: ausearch's -ts keywords */
    public static final List<String> SINCE = List.of("boot", "recent", "today", "yesterday", "this-week", "this-month");
    /** the SELinux tools looked for, and reported as installed */
    private static final List<String> TOOLS = List.of("getenforce", "sestatus", "semanage", "setsebool", "getsebool", "semodule", "ausearch", "audit2allow", "audit2why", "checkmodule", "semodule_package", "restorecon");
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
                case "audit2why" -> {
                    Ran ran = run(List.of(tool("audit2why")), SECONDS, given);
                    selinuxElement.setAttribute(Attributes.exit.toString(), ran.exit + "");
                    content.setTextContent(encode(ran.output));
                }
                default -> throw new IllegalArgumentException("No such action on SELinux: " + action);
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
            for (String line : ran.output.split("\n"))
            {
                Matcher matcher = SEMANAGE_BOOLEAN.matcher(line.trim());
                if (matcher.matches())
                {
                    lines.append(String.join("\t", matcher.group(1), matcher.group(2), matcher.group(3), matcher.group(4).replace('\t', ' '))).append("\n");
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
        Ran ran = run(List.of(tool("ausearch"), "-m", "AVC,USER_AVC,SELINUX_ERR,USER_SELINUX_ERR", "-ts", from), SECONDS * 2);
        //ausearch exits 1 with "<no matches>" when there are none
        if (ran.exit != 0 && ran.output.contains("<no matches>") == false)
        {
            throw new IllegalStateException("ausearch: " + ran.output.trim());
        }
        return ran.output.contains("<no matches>") ? "" : ran.output;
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
                    lines.append(String.join("\t", fields[0], fields[1], fields[2], fields.length > 3 && fields[3].equals("disabled") ? "disabled" : "enabled")).append("\n");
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
