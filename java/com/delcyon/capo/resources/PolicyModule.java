package com.delcyon.capo.resources;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A policy module's sources, read for what they say - the types it declares, the domains it makes permissive, its
 * allow rules, the paths its .fc labels - and changed by adding to them: allow rules (from denials), labels for paths
 * (an .fc line, and a file type of its own when it's new), and the domain a program or service starts in (its entry
 * type, the program labeled with it, and for a program another domain runs, the transition). What's added goes in a
 * section of its own at the end, with the types it uses required; everything already written stays as it is. The
 * structured editor works on the same model.
 */
public class PolicyModule
{
    /** allow source target:class { permissions }; */
    public static class Allow
    {
        public String source = "";
        public String target = "";
        public String targetClass = "";
        public final Set<String> permissions = new TreeSet<String>();
        /** the target is an attribute (domain, port_type): every type with it */
        public boolean onAttribute;

        public Allow()
        {
        }

        public Allow(String source, String target, String targetClass, java.util.Collection<String> permissions)
        {
            this.source = source;
            this.target = target;
            this.targetClass = targetClass;
            this.permissions.addAll(permissions);
        }

        /** allow wazuh_control_t var_t:file { getattr open read }; - its own domain as self */
        public String text()
        {
            return "allow " + source + " " + (target.equals(source) ? "self" : target) + ":" + targetClass + " { " + String.join(" ", permissions) + " };";
        }
    }

    /** an .fc line: a path's pattern, what kind of file (-- files, -d directories, "" all), and the type it's labeled */
    public static class FileContext
    {
        public String pattern = "";
        public String kind = "";
        public String type = "";
        /** the type is new: the module declares it, as a file type */
        public boolean newType;
        /** the catch-all type (var_t) the path had: rules on it - ticked, and the module's own - move to the new type */
        public String replaces = "";

        public FileContext()
        {
        }

        public FileContext(String pattern, String kind, String type, boolean newType)
        {
            this.pattern = pattern;
            this.kind = kind;
            this.type = type;
            this.newType = newType;
        }
    }

    /** the domain a program starts in: by systemd (startedBy "") as a service's, or by running it from another domain */
    public static class StartDomain
    {
        public String program = "";
        public String domain = "";
        /** the type the program is labeled with: the domain's way in */
        public String execType = "";
        /** the domain that runs it; "" systemd (init_daemon_domain) */
        public String startedBy = "";
        /** the module declares the domain and its entry type */
        public boolean newDomain;
        /** a new domain starts permissive: what it's denied is only logged, to be dug out and allowed */
        public boolean permissive = true;
        /** the program's label now: no .fc line when it's already the entry type */
        public String labeledNow = "";
    }

    /** what's to be added to a module */
    public static class Change
    {
        public final List<Allow> rules = new ArrayList<Allow>();
        public final List<FileContext> labels = new ArrayList<FileContext>();
        public final List<StartDomain> domains = new ArrayList<StartDomain>();
        /** the reference policy's interfaces called: domain_read_all_domains_state(wazuh_control_t) */
        public final List<String> calls = new ArrayList<String>();

        public boolean isEmpty()
        {
            return rules.isEmpty() && labels.isEmpty() && domains.isEmpty() && calls.isEmpty();
        }
    }

    /** a module as it would be: its sources, and the lines added to each */
    public static class Changed
    {
        public String te = "";
        public String fc = "";
        public final List<String> addedTe = new ArrayList<String>();
        public final List<String> addedFc = new ArrayList<String>();
        /** the module's own lines taken out: rules on a catch-all type moved to a path's own */
        public final List<String> removedTe = new ArrayList<String>();
        /** rules moved off a catch-all type: var_t -> wazuh_var_t, how many */
        public final List<String> moved = new ArrayList<String>();
        /** what was left out, and why: a permission it already allows, say */
        public final List<String> notes = new ArrayList<String>();
    }

    private static final Pattern ALLOW = Pattern.compile("(?m)^\\s*allow\\s+([A-Za-z0-9_]+)\\s+([A-Za-z0-9_]+)\\s*:\\s*([A-Za-z0-9_]+)\\s+(\\{[^}]*\\}|[A-Za-z0-9_]+)\\s*;");
    private static final Pattern TYPE = Pattern.compile("(?m)^\\s*type\\s+([A-Za-z0-9_]+)\\s*[,;]");
    private static final Pattern REQUIRE = Pattern.compile("(?s)\\brequire\\s*\\{.*?\\}|\\bgen_require\\(\\s*`.*?'\\s*\\)");
    private static final Pattern PERMISSIVE = Pattern.compile("(?m)^\\s*permissive\\s+([A-Za-z0-9_]+)\\s*;");
    private static final Pattern OBJECT_TYPE = Pattern.compile(":object_r:([A-Za-z0-9_]+)");
    private static final Pattern VERSION = Pattern.compile("(policy_module\\(\\s*[A-Za-z0-9_]+\\s*,\\s*|module\\s+[A-Za-z0-9_]+\\s+)([0-9][0-9.]*)");
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");
    private static final Pattern CALL = Pattern.compile("([A-Za-z][A-Za-z0-9_]*)\\(\\s*([A-Za-z0-9_]+(\\s*,\\s*[A-Za-z0-9_]+)*)?\\s*\\)");
    private static final Set<String> KINDS = Set.of("", "--", "-d", "-l", "-s", "-p", "-b", "-c");

    public final String name;
    public final String te;
    public final String fc;
    /** policy_module(...): the reference policy's macros (built with the devel Makefile) */
    public final boolean referenceStyle;
    public final Set<String> declaredTypes = new LinkedHashSet<String>();
    /** the types its require blocks (require { }, gen_require(` ')) name */
    public final Set<String> requiredTypes = new LinkedHashSet<String>();
    public final Set<String> permissive = new LinkedHashSet<String>();
    public final List<Allow> allows = new ArrayList<Allow>();
    public final List<FileContext> contexts = new ArrayList<FileContext>();

    public PolicyModule(String name, String te, String fc)
    {
        this.name = name;
        this.te = te == null ? "" : te;
        this.fc = fc == null ? "" : fc;
        this.referenceStyle = this.te.contains("policy_module(");
        //what its require blocks name is required, not declared
        Matcher block = REQUIRE.matcher(this.te);
        StringBuffer outside = new StringBuffer();
        while (block.find())
        {
            Matcher required = TYPE.matcher(block.group());
            while (required.find())
            {
                requiredTypes.add(required.group(1));
            }
            block.appendReplacement(outside, "");
        }
        block.appendTail(outside);
        Matcher type = TYPE.matcher(outside);
        while (type.find())
        {
            declaredTypes.add(type.group(1));
        }
        Matcher permissiveMatcher = PERMISSIVE.matcher(this.te);
        while (permissiveMatcher.find())
        {
            permissive.add(permissiveMatcher.group(1));
        }
        Matcher allow = ALLOW.matcher(this.te);
        while (allow.find())
        {
            String target = allow.group(2).equals("self") ? allow.group(1) : allow.group(2);
            allows.add(new Allow(allow.group(1), target, allow.group(3), List.of(allow.group(4).replaceAll("[{}]", " ").trim().split("\\s+"))));
        }
        for (String line : this.fc.split("\n"))
        {
            String[] fields = line.trim().split("\\s+");
            if (line.trim().isEmpty() || line.trim().startsWith("#") || fields.length < 2)
            {
                continue;
            }
            Matcher object = OBJECT_TYPE.matcher(line);
            contexts.add(new FileContext(fields[0], fields.length > 2 && KINDS.contains(fields[1]) ? fields[1] : "", object.find() ? object.group(1) : "", false));
        }
    }

    /** the permissions its own allow rules give source on target:class (what macros give isn't known here) */
    public Set<String> allowed(String source, String target, String targetClass)
    {
        Set<String> allowed = new TreeSet<String>();
        for (Allow allow : allows)
        {
            if (allow.source.equals(source) && allow.target.equals(target) && allow.targetClass.equals(targetClass))
            {
                allowed.addAll(allow.permissions);
            }
        }
        return allowed;
    }

    /** the module with the change added; refused when the change can't be written in this module's style, or names nonsense */
    public Changed apply(Change change)
    {
        Changed changed = new Changed();
        List<String> declarations = new ArrayList<String>();
        List<String> rules = new ArrayList<String>();
        Set<String> declared = new LinkedHashSet<String>(declaredTypes);
        Set<String> used = new LinkedHashSet<String>();
        Map<String, Set<String>> classes = new LinkedHashMap<String, Set<String>>();
        Set<String> attributes = new LinkedHashSet<String>();
        //file types of its own, and their labels
        for (FileContext label : change.labels)
        {
            name(label.type, "a type");
            if (label.pattern.startsWith("/") == false || label.pattern.matches(".*\\s.*"))
            {
                throw new IllegalArgumentException("A path to label is absolute, with no spaces: " + label.pattern);
            }
            if (KINDS.contains(label.kind) == false)
            {
                throw new IllegalArgumentException("Not a kind of file in an .fc: " + label.kind);
            }
            if (label.newType && declared.add(label.type))
            {
                if (referenceStyle)
                {
                    declarations.add("type " + label.type + ";");
                    declarations.add("files_type(" + label.type + ")");
                }
                else
                {
                    declarations.add("type " + label.type + ";");
                    declarations.add("typeattribute " + label.type + " file_type;");
                    attributes.add("file_type");
                }
            }
            else
            {
                used.add(label.type);
            }
            changed.addedFc.add(fcLine(label.pattern, label.kind, label.type));
        }
        //the domains programs start in
        for (StartDomain start : change.domains)
        {
            name(start.domain, "a domain");
            name(start.execType, "an entry type");
            if (start.program.startsWith("/") == false)
            {
                throw new IllegalArgumentException("The program is an absolute path: " + start.program);
            }
            if (referenceStyle == false)
            {
                throw new IllegalArgumentException("Starting a program in a domain is written with the reference policy's macros: " + name + " is a plain module (module " + name + " ...;) - put it in one in the reference policy's style (policy_module)");
            }
            if (start.newDomain && declared.contains(start.domain) == false)
            {
                declared.add(start.domain);
                declarations.add("type " + start.domain + ";");
                if (declared.add(start.execType))
                {
                    declarations.add("type " + start.execType + ";");
                }
                if (start.startedBy.isEmpty())
                {
                    declarations.add("init_daemon_domain(" + start.domain + ", " + start.execType + ")");
                }
                else
                {
                    declarations.add("domain_type(" + start.domain + ")");
                    declarations.add("domain_entry_file(" + start.domain + ", " + start.execType + ")");
                    declarations.add("role system_r types " + start.domain + ";");
                }
                if (start.permissive)
                {
                    declarations.add("permissive " + start.domain + ";");
                }
            }
            else
            {
                used.add(start.domain);
                used.add(start.execType);
            }
            if (start.startedBy.isEmpty() == false)
            {
                name(start.startedBy, "a domain");
                used.add(start.startedBy);
                rules.add("domtrans_pattern(" + start.startedBy + ", " + start.execType + ", " + start.domain + ")");
            }
            else if (start.newDomain == false)
            {
                //an existing domain, started by systemd: its entry type has to be one systemd goes in by
                rules.add("init_daemon_domain(" + start.domain + ", " + start.execType + ")");
            }
            if (start.execType.equals(start.labeledNow) == false)
            {
                changed.addedFc.add(fcLine(start.program, "--", start.execType));
            }
        }
        //the reference policy's interfaces: each call once; the types given it required
        for (String call : change.calls)
        {
            Matcher called = CALL.matcher(call.trim());
            if (called.matches() == false)
            {
                throw new IllegalArgumentException("Not an interface call (name(type, ...)): " + call);
            }
            if (referenceStyle == false)
            {
                throw new IllegalArgumentException("An interface (" + called.group(1) + ") is the reference policy's: " + name + " is a plain module (module " + name + " ...;) - put it in one in the reference policy's style (policy_module)");
            }
            String text = called.group(1) + "(" + (called.group(2) == null ? "" : String.join(", ", called.group(2).split("\\s*,\\s*"))) + ")";
            if (te.contains(text) || rules.contains(text))
            {
                changed.notes.add(text + " - it's called already");
                continue;
            }
            rules.add(text);
            if (called.group(2) != null)
            {
                for (String argument : called.group(2).split("\\s*,\\s*"))
                {
                    if (argument.endsWith("_t"))
                    {
                        used.add(argument);
                    }
                }
            }
        }
        //a path given its own type in place of a catch-all one (var_t): rules on the catch-all move to it - the module's own taken out
        Map<String, String> moving = new LinkedHashMap<String, String>();
        for (FileContext label : change.labels)
        {
            if (label.replaces != null && label.replaces.isEmpty() == false)
            {
                name(label.replaces, "a type");
                moving.put(label.replaces, label.type);
            }
        }
        String te = this.te;
        List<Allow> wanted = new ArrayList<Allow>();
        List<Allow> keeping = new ArrayList<Allow>(allows);
        Matcher own = ALLOW.matcher(this.te);
        while (own.find())
        {
            String target = own.group(2);
            if (moving.containsKey(target))
            {
                Allow was = new Allow(own.group(1), target, own.group(3), List.of(own.group(4).replaceAll("[{}]", " ").trim().split("\\s+")));
                changed.removedTe.add(own.group().trim());
                te = te.replace(own.group(), "");
                keeping.removeIf(allow -> allow.source.equals(was.source) && allow.target.equals(was.target) && allow.targetClass.equals(was.targetClass));
                wanted.add(new Allow(was.source, moving.get(target), was.targetClass, was.permissions));
            }
        }
        Map<String, Integer> movedCount = new LinkedHashMap<String, Integer>();
        changed.removedTe.forEach(line -> moving.forEach((from, to) -> {
            if (line.contains(" " + from + ":"))
            {
                movedCount.merge(from, 1, Integer::sum);
            }
        }));
        for (Allow rule : change.rules)
        {
            String to = moving.get(rule.target);
            wanted.add(to == null || rule.onAttribute ? rule : new Allow(rule.source, to, rule.targetClass, rule.permissions));
            if (to != null)
            {
                movedCount.merge(rule.target, 1, Integer::sum);
            }
        }
        movedCount.forEach((from, count) -> changed.moved.add(count + " rule" + (count == 1 ? "" : "s") + " on " + from + " moved to " + moving.get(from)));
        //allow rules: the same source, target and class as one; what its own rules allow already left out
        Map<String, Allow> merged = new LinkedHashMap<String, Allow>();
        for (Allow rule : wanted)
        {
            name(rule.source, "a type");
            name(rule.target, "a type");
            name(rule.targetClass, "a class");
            rule.permissions.forEach(permission -> name(permission, "a permission"));
            Allow into = merged.computeIfAbsent(rule.source + " " + rule.target + ":" + rule.targetClass, key -> new Allow(rule.source, rule.target, rule.targetClass, List.of()));
            into.permissions.addAll(rule.permissions);
            into.onAttribute |= rule.onAttribute;
        }
        for (Allow rule : merged.values())
        {
            Set<String> already = new TreeSet<String>();
            keeping.stream().filter(allow -> allow.source.equals(rule.source) && allow.target.equals(rule.target) && allow.targetClass.equals(rule.targetClass)).forEach(allow -> already.addAll(allow.permissions));
            Set<String> adding = new TreeSet<String>(rule.permissions);
            adding.removeAll(already);
            if (adding.isEmpty())
            {
                changed.notes.add(rule.text() + " - its rules allow it already");
                continue;
            }
            rules.add(new Allow(rule.source, rule.target, rule.targetClass, adding).text());
            used.add(rule.source);
            if (rule.onAttribute)
            {
                attributes.add(rule.target);
            }
            else
            {
                used.add(rule.target);
            }
            classes.computeIfAbsent(rule.targetClass, key -> new TreeSet<String>()).addAll(adding);
        }
        used.removeAll(declared);
        used.removeAll(requiredTypes);
        //what it uses, required - the reference policy's style needs no classes
        List<String> requires = new ArrayList<String>();
        if (used.isEmpty() == false || attributes.isEmpty() == false || referenceStyle == false && classes.isEmpty() == false)
        {
            if (referenceStyle)
            {
                requires.add("gen_require(`");
                used.forEach(type -> requires.add("\ttype " + type + ";"));
                attributes.forEach(attribute -> requires.add("\tattribute " + attribute + ";"));
                requires.add("')");
            }
            else
            {
                requires.add("require {");
                used.forEach(type -> requires.add("\ttype " + type + ";"));
                attributes.forEach(attribute -> requires.add("\tattribute " + attribute + ";"));
                classes.forEach((targetClass, permissions) -> requires.add("\tclass " + targetClass + " { " + String.join(" ", permissions) + " };"));
                requires.add("}");
            }
        }
        changed.addedTe.addAll(requires);
        changed.addedTe.addAll(declarations);
        changed.addedTe.addAll(rules);
        te = te.replaceAll("\n[ \t]*\n([ \t]*\n)+", "\n\n");
        //one section of what capo added: a later change goes on the end of it
        String section = "\n\n########################################\n#\n# Added from capo (denials, labels, domains)\n#\n";
        String body = bumped(te).replaceAll("\\s+$", "");
        changed.te = changed.addedTe.isEmpty() && changed.removedTe.isEmpty() ? te : body + (te.contains("# Added from capo") ? "\n" : section) + String.join("\n", changed.addedTe) + "\n";
        changed.fc = changed.addedFc.isEmpty() ? fc : (fc.isBlank() ? "# added from capo\n" : fc.replaceAll("\\s+$", "") + (fc.contains("# added from capo") ? "\n" : "\n\n# added from capo\n")) + String.join("\n", changed.addedFc) + "\n";
        return changed;
    }

    /** a line diff of before and after: each line marked " ", "-" or "+", unchanged runs cut to context lines either side ("\u2026" where cut) */
    public List<String> diff(String before, String after, int context)
    {
        String[] a = before.replaceAll("\\s+$", "").split("\n", -1);
        String[] b = after.replaceAll("\\s+$", "").split("\n", -1);
        int[][] common = new int[a.length + 1][b.length + 1];
        for (int i = a.length - 1; i >= 0; i--)
        {
            for (int j = b.length - 1; j >= 0; j--)
            {
                common[i][j] = a[i].equals(b[j]) ? common[i + 1][j + 1] + 1 : Math.max(common[i + 1][j], common[i][j + 1]);
            }
        }
        List<String> all = new ArrayList<String>();
        int i = 0;
        int j = 0;
        while (i < a.length || j < b.length)
        {
            if (i < a.length && j < b.length && a[i].equals(b[j]))
            {
                all.add(" " + a[i++]);
                j++;
            }
            else if (i < a.length && (j == b.length || common[i + 1][j] >= common[i][j + 1]))
            {
                all.add("-" + a[i++]);
            }
            else
            {
                all.add("+" + b[j++]);
            }
        }
        List<String> shown = new ArrayList<String>();
        boolean cut = false;
        for (int at = 0; at < all.size(); at++)
        {
            boolean near = false;
            for (int k = Math.max(0, at - context); k <= Math.min(all.size() - 1, at + context) && near == false; k++)
            {
                near = all.get(k).startsWith(" ") == false;
            }
            if (near)
            {
                shown.add(all.get(at));
                cut = false;
            }
            else if (cut == false)
            {
                shown.add("\u2026");
                cut = true;
            }
        }
        return shown;
    }

    /** its version's last number one higher: 1.0.0 -> 1.0.1, so what's installed says it's the new one */
    private String bumped(String source)
    {
        Matcher version = VERSION.matcher(source);
        if (version.find() == false)
        {
            return source;
        }
        String[] parts = version.group(2).split("\\.");
        try
        {
            parts[parts.length - 1] = (Long.parseLong(parts[parts.length - 1]) + 1) + "";
        }
        catch (NumberFormatException exception)
        {
            return source;
        }
        return source.substring(0, version.start(2)) + String.join(".", parts) + source.substring(version.end(2));
    }

    private String fcLine(String pattern, String kind, String type)
    {
        String context = referenceStyle ? "gen_context(system_u:object_r:" + type + ",s0)" : "system_u:object_r:" + type + ":s0";
        return pattern + "\t\t" + (kind.isEmpty() ? "" : kind + "\t") + context;
    }

    private void name(String text, String what)
    {
        if (text == null || NAME.matcher(text).matches() == false)
        {
            throw new IllegalArgumentException("Not " + what + "'s name (letters, digits and _): " + text);
        }
    }
}
