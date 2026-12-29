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
        /** dontaudit: not allowed, and not logged either - for what a program tries and does fine without */
        public boolean dontaudit;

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
            return (dontaudit ? "dontaudit " : "allow ") + source + " " + (target.equals(source) ? "self" : target) + ":" + targetClass + " { " + String.join(" ", permissions) + " };";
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

    /** a type the module declares, and what kind it is: the macro (or attribute) that says so goes with it */
    public static class TypeDeclaration
    {
        /** plain: just the type; file, tmp (a file in /tmp), log, domain, exec (a program's), port */
        public static final List<String> KINDS = List.of("plain", "file", "tmp", "log", "domain", "exec", "port");
        public String name = "";
        public String kind = "plain";

        public TypeDeclaration(String name, String kind)
        {
            this.name = name;
            this.kind = kind;
        }
    }

    /** a statement of the .te as the editor shows it: its line (from 0), what kind, its text, and the rule when it's one */
    public static class Statement
    {
        /** allow, type, typeattribute, attribute, permissive, role, call, other */
        public final String kind;
        public final int line;
        public final String text;
        public final Allow allow;
        /** the interface called, for a call */
        public final String called;

        public Statement(String kind, int line, String text, Allow allow, String called)
        {
            this.kind = kind;
            this.line = line;
            this.text = text;
            this.allow = allow;
            this.called = called;
        }
    }

    /** what's to be added to a module */
    public static class Change
    {
        /** types declared, each with its kind's macro */
        public final List<TypeDeclaration> types = new ArrayList<TypeDeclaration>();
        /** domains made permissive */
        public final Set<String> permissive = new TreeSet<String>();
        /** the version goes up one (false: the editor's working copy, bumped once when it's saved) */
        public boolean bump = true;
        public final List<Allow> rules = new ArrayList<Allow>();
        public final List<FileContext> labels = new ArrayList<FileContext>();
        public final List<StartDomain> domains = new ArrayList<StartDomain>();
        /** the reference policy's interfaces called: domain_read_all_domains_state(wazuh_control_t) */
        public final List<String> calls = new ArrayList<String>();
        /** the library's lines taken out: the .te's and .fc's, counted from 0 */
        public final Set<Integer> removeTe = new TreeSet<Integer>();
        public final Set<Integer> removeFc = new TreeSet<Integer>();
        /** permissions taken out of an allow rule: its .te line, and those */
        public final Map<Integer, Set<String>> dropPermissions = new java.util.TreeMap<Integer, Set<String>>();

        public boolean isEmpty()
        {
            return rules.isEmpty() && labels.isEmpty() && domains.isEmpty() && calls.isEmpty() && types.isEmpty() && permissive.isEmpty() && removes() == false;
        }

        public boolean removes()
        {
            return removeTe.isEmpty() == false || removeFc.isEmpty() == false || dropPermissions.values().stream().anyMatch(dropped -> dropped.isEmpty() == false);
        }
    }

    /** a line of a source as shown: ' ' kept, '-' taken out, '+' added; its line in the library's (-1: added) */
    public static class Line
    {
        public final char mark;
        public final String text;
        public final int at;

        public Line(char mark, String text, int at)
        {
            this.mark = mark;
            this.text = text;
            this.at = at;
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
        /** an allow rule with permissions taken out: as it's written now, and its line in the library's */
        public final Map<String, Integer> rewritten = new LinkedHashMap<String, Integer>();
        /** what the rules taken out (and the permissions) allowed */
        public final List<Allow> removedAllows = new ArrayList<Allow>();
        /** what its require blocks no longer need, taken out with them */
        public final List<String> tidied = new ArrayList<String>();
        /** lines were taken out on purpose */
        public boolean removes;
        /** rules that took more permissions in their own line: as they're written now */
        public final List<String> grown = new ArrayList<String>();
    }

    private static final Pattern ALLOW = Pattern.compile("(?m)^\\s*allow\\s+([A-Za-z0-9_]+)\\s+([A-Za-z0-9_]+)\\s*:\\s*([A-Za-z0-9_]+)\\s+(\\{[^}]*\\}|[A-Za-z0-9_]+)\\s*;");
    private static final Pattern TYPE = Pattern.compile("(?m)^\\s*type\\s+([A-Za-z0-9_]+)\\s*[,;]");
    private static final Pattern REQUIRE = Pattern.compile("(?s)\\brequire\\s*\\{.*?\\}|\\bgen_require\\(\\s*`.*?'\\s*\\)");
    private static final Pattern PERMISSIVE = Pattern.compile("(?m)^\\s*permissive\\s+([A-Za-z0-9_]+)\\s*;");
    private static final Pattern OBJECT_TYPE = Pattern.compile(":object_r:([A-Za-z0-9_]+)");
    private static final Pattern VERSION = Pattern.compile("(policy_module\\(\\s*[A-Za-z0-9_]+\\s*,\\s*|module\\s+[A-Za-z0-9_]+\\s+)([0-9][0-9.]*)");
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");
    /** an interface call: its arguments types, names, or a set of them ({ file dir }) */
    private static final Pattern CALL = Pattern.compile("([A-Za-z][A-Za-z0-9_]*)\\(\\s*((?:[A-Za-z0-9_]+|\\{[A-Za-z0-9_\\s]+\\})(\\s*,\\s*(?:[A-Za-z0-9_]+|\\{[A-Za-z0-9_\\s]+\\}))*)?\\s*\\)");
    private static final Set<String> KINDS = Set.of("", "--", "-d", "-l", "-s", "-p", "-b", "-c");
    /** a statement on one line: a rule, a declaration, an interface call */
    private static final Pattern STATEMENT = Pattern.compile("^\\s*((allow|dontaudit|auditallow|allowxperm|type|typeattribute|typealias|attribute|permissive|role|type_transition|type_change|type_member)\\b[^;]*;|([a-z][a-z0-9_]*)\\([^()`']*\\))\\s*(#.*)?$");
    /** what holds the rest: never taken out on its own */
    private static final Set<String> STRUCTURE = Set.of("policy_module", "gen_require", "optional_policy", "ifdef", "ifndef", "tunable_policy", "require", "gen_tunable", "gen_bool");
    private static final Pattern REQUIRED_LINE = Pattern.compile("^\\s*(type|attribute)\\s+([A-Za-z0-9_]+)\\s*;\\s*$");
    private static final Pattern DECLARATION = Pattern.compile("^\\s*(type|attribute)\\s+([A-Za-z0-9_]+)\\b");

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

    /** the .te's lines (from 0) inside its require blocks */
    private Set<Integer> requireLines()
    {
        Set<Integer> lines = new TreeSet<Integer>();
        Matcher block = REQUIRE.matcher(te);
        while (block.find())
        {
            int first = lineOf(te, block.start());
            int last = lineOf(te, block.end() - 1);
            for (int line = first; line <= last; line++)
            {
                lines.add(line);
            }
        }
        return lines;
    }

    private int lineOf(String text, int offset)
    {
        int line = 0;
        for (int at = 0; at < offset && at < text.length(); at++)
        {
            if (text.charAt(at) == '\n')
            {
                line++;
            }
        }
        return line;
    }

    /** the .te's lines that can be taken out: a statement on a line of its own, outside its require blocks - not policy_module, the blocks that hold the rest */
    public Set<Integer> removableTe()
    {
        Set<Integer> removable = new TreeSet<Integer>();
        Set<Integer> required = requireLines();
        String[] lines = te.split("\n", -1);
        for (int line = 0; line < lines.length; line++)
        {
            Matcher statement = STATEMENT.matcher(lines[line]);
            if (required.contains(line) == false && statement.matches() && (statement.group(3) == null || STRUCTURE.contains(statement.group(3)) == false))
            {
                removable.add(line);
            }
        }
        return removable;
    }

    /** the .fc's lines that can be taken out: its labels */
    public Set<Integer> removableFc()
    {
        Set<Integer> removable = new TreeSet<Integer>();
        String[] lines = fc.split("\n", -1);
        for (int line = 0; line < lines.length; line++)
        {
            if (lines[line].isBlank() == false && lines[line].trim().startsWith("#") == false)
            {
                removable.add(line);
            }
        }
        return removable;
    }

    /** the module with the change made: what's taken out first, then what's added; refused when a line can't go (a type still used), the change can't be written in this module's style, or names nonsense */
    public Changed apply(Change change)
    {
        if (change.removes() == false)
        {
            return added(change);
        }
        String[] teLines = te.split("\n", -1);
        Set<Integer> removable = removableTe();
        Set<Integer> required = requireLines();
        List<Allow> removedAllows = new ArrayList<Allow>();
        Map<String, Integer> rewritten = new LinkedHashMap<String, Integer>();
        Set<String> named = new TreeSet<String>();
        Set<String> undeclared = new TreeSet<String>();
        String[] kept = teLines.clone();
        Set<Integer> gone = new TreeSet<Integer>();
        for (int line : change.removeTe)
        {
            if (removable.contains(line) == false)
            {
                throw new IllegalArgumentException("Line " + (line + 1) + " of " + name + ".te can't be taken out on its own: " + (line < teLines.length ? teLines[line].trim() : "(it's past the end)"));
            }
            gone.add(line);
            Matcher allow = ALLOW.matcher(teLines[line]);
            if (allow.find())
            {
                removedAllows.add(new Allow(allow.group(1), allow.group(2).equals("self") ? allow.group(1) : allow.group(2), allow.group(3), List.of(allow.group(4).replaceAll("[{}]", " ").trim().split("\\s+"))));
            }
            Matcher declaration = DECLARATION.matcher(teLines[line]);
            if (declaration.find())
            {
                undeclared.add(declaration.group(2));
            }
            Matcher words = NAME.matcher(teLines[line]);
            while (words.find())
            {
                named.add(words.group());
            }
        }
        for (Map.Entry<Integer, Set<String>> drop : change.dropPermissions.entrySet())
        {
            int line = drop.getKey();
            if (gone.contains(line) || drop.getValue().isEmpty())
            {
                continue;
            }
            Matcher allow = line < teLines.length ? ALLOW.matcher(teLines[line]) : null;
            if (allow == null || allow.find() == false || removable.contains(line) == false)
            {
                throw new IllegalArgumentException("Line " + (line + 1) + " of " + name + ".te isn't an allow rule to take permissions out of");
            }
            Set<String> permissions = new TreeSet<String>(List.of(allow.group(4).replaceAll("[{}]", " ").trim().split("\\s+")));
            Set<String> dropping = new TreeSet<String>(drop.getValue());
            dropping.retainAll(permissions);
            permissions.removeAll(dropping);
            String target = allow.group(2).equals("self") ? allow.group(1) : allow.group(2);
            removedAllows.add(new Allow(allow.group(1), target, allow.group(3), dropping));
            if (permissions.isEmpty())
            {
                gone.add(line);
                Matcher words = NAME.matcher(teLines[line]);
                while (words.find())
                {
                    named.add(words.group());
                }
                continue;
            }
            String indent = teLines[line].replaceAll("^(\\s*).*$", "$1");
            kept[line] = indent + "allow " + allow.group(1) + " " + allow.group(2) + ":" + allow.group(3) + " { " + String.join(" ", permissions) + " };";
            rewritten.put(kept[line], line);
        }
        Changed tidying = new Changed();
        //what's still written outside the require blocks
        StringBuilder rest = new StringBuilder();
        for (int line = 0; line < kept.length; line++)
        {
            if (gone.contains(line) == false && required.contains(line) == false)
            {
                rest.append(kept[line]).append('\n');
            }
        }
        List<String> fcLines = new ArrayList<String>(List.of(fc.split("\n", -1)));
        Set<Integer> fcRemovable = removableFc();
        for (int line : change.removeFc)
        {
            if (fcRemovable.contains(line) == false)
            {
                throw new IllegalArgumentException("Line " + (line + 1) + " of " + name + ".fc isn't a label");
            }
        }
        StringBuilder fcKept = new StringBuilder();
        for (int line = 0; line < fcLines.size(); line++)
        {
            if (change.removeFc.contains(line) == false)
            {
                fcKept.append(fcLines.get(line)).append(line < fcLines.size() - 1 ? "\n" : "");
            }
        }
        //a type (or attribute) declared can go only when nothing uses it
        for (String type : undeclared)
        {
            Pattern word = Pattern.compile("\\b" + Pattern.quote(type) + "\\b");
            List<String> using = new ArrayList<String>();
            for (String line : rest.toString().split("\n"))
            {
                if (word.matcher(line).find() && DECLARATION.matcher(line).find() == false)
                {
                    using.add(line.trim());
                }
            }
            for (String line : fcKept.toString().split("\n"))
            {
                if (word.matcher(line).find())
                {
                    using.add(line.trim() + " (" + name + ".fc)");
                }
            }
            if (using.isEmpty() == false)
            {
                throw new IllegalArgumentException(type + " can't be taken out: it's still used - " + String.join("  /  ", using.subList(0, Math.min(5, using.size()))) + (using.size() > 5 ? " (and " + (using.size() - 5) + " more)" : ""));
            }
        }
        //what the require blocks named only for lines taken out goes with them; a block left empty goes too
        Matcher block = REQUIRE.matcher(te);
        while (block.find())
        {
            int first = lineOf(te, block.start());
            int last = lineOf(te, block.end() - 1);
            boolean anything = false;
            boolean tidiedHere = false;
            for (int line = first; line <= last; line++)
            {
                Matcher one = REQUIRED_LINE.matcher(kept[line]);
                if (one.matches() && named.contains(one.group(2)) && Pattern.compile("\\b" + Pattern.quote(one.group(2)) + "\\b").matcher(rest).find() == false)
                {
                    gone.add(line);
                    tidying.tidied.add(kept[line].trim());
                    tidiedHere = true;
                }
                else if (line > first && line < last && kept[line].isBlank() == false)
                {
                    anything = true;
                }
            }
            if (anything == false && first < last && tidiedHere)
            {
                for (int line = first; line <= last; line++)
                {
                    gone.add(line);
                }
            }
        }
        StringBuilder teKept = new StringBuilder();
        for (int line = 0; line < kept.length; line++)
        {
            if (gone.contains(line) == false)
            {
                teKept.append(kept[line]).append(line < kept.length - 1 ? "\n" : "");
            }
        }
        Changed changed = new PolicyModule(name, teKept.toString(), fcKept.toString()).added(change);
        if (changed.addedTe.isEmpty() && changed.removedTe.isEmpty() && changed.grown.isEmpty() && change.bump)
        {
            changed.te = bumped(changed.te);
        }
        changed.removes = true;
        changed.rewritten.putAll(rewritten);
        changed.removedAllows.addAll(removedAllows);
        changed.tidied.addAll(tidying.tidied);
        return changed;
    }

    /** the module with the change added */
    private Changed added(Change change)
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
        //types declared, each with what says its kind
        for (TypeDeclaration type : change.types)
        {
            name(type.name, "a type");
            if (TypeDeclaration.KINDS.contains(type.kind) == false)
            {
                throw new IllegalArgumentException("Not a kind of type: " + type.kind + " (" + String.join(", ", TypeDeclaration.KINDS) + ")");
            }
            if (declared.add(type.name) == false)
            {
                changed.notes.add(type.name + " - it's declared already");
                continue;
            }
            if (requiredTypes.contains(type.name))
            {
                throw new IllegalArgumentException(type.name + " is required from the policy here, not declared: it's another module's");
            }
            declarations.add("type " + type.name + ";");
            if (referenceStyle)
            {
                switch (type.kind)
                {
                    case "file" -> declarations.add("files_type(" + type.name + ")");
                    case "tmp" -> declarations.add("files_tmp_file(" + type.name + ")");
                    case "log" -> declarations.add("logging_log_file(" + type.name + ")");
                    case "domain" -> {
                        declarations.add("domain_type(" + type.name + ")");
                        declarations.add("role system_r types " + type.name + ";");
                    }
                    case "exec" -> declarations.add("corecmd_executable_file(" + type.name + ")");
                    case "port" -> declarations.add("corenet_port(" + type.name + ")");
                    default -> {
                        //just the type
                    }
                }
            }
            else
            {
                List<String> kindAttributes = switch (type.kind)
                {
                    case "file" -> List.of("file_type");
                    case "tmp" -> List.of("file_type", "tmpfile");
                    case "log" -> List.of("file_type", "logfile");
                    case "domain" -> List.of("domain");
                    case "exec" -> List.of("file_type", "exec_type");
                    case "port" -> List.of("port_type");
                    default -> List.of();
                };
                if (kindAttributes.isEmpty() == false)
                {
                    declarations.add("typeattribute " + type.name + " " + String.join(", ", kindAttributes) + ";");
                    attributes.addAll(kindAttributes);
                }
                if (type.kind.equals("domain"))
                {
                    declarations.add("role system_r types " + type.name + ";");
                }
            }
        }
        for (String domain : change.permissive)
        {
            name(domain, "a domain");
            if (permissive.contains(domain))
            {
                changed.notes.add(domain + " - it's permissive already");
                continue;
            }
            declarations.add("permissive " + domain + ";");
            if (declared.contains(domain) == false)
            {
                used.add(domain);
            }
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
            Allow into = merged.computeIfAbsent((rule.dontaudit ? "dontaudit " : "") + rule.source + " " + rule.target + ":" + rule.targetClass, key -> new Allow(rule.source, rule.target, rule.targetClass, List.of()));
            into.permissions.addAll(rule.permissions);
            into.onAttribute |= rule.onAttribute;
            into.dontaudit = rule.dontaudit;
        }
        for (Allow rule : merged.values())
        {
            if (rule.dontaudit)
            {
                //not logged: what's allowed (by its rules, or one added now) needs no dontaudit
                for (Allow allowing : merged.values())
                {
                    if (allowing.dontaudit == false && allowing.source.equals(rule.source) && allowing.target.equals(rule.target) && allowing.targetClass.equals(rule.targetClass))
                    {
                        rule.permissions.removeAll(allowing.permissions);
                    }
                }
                keeping.stream().filter(allow -> allow.source.equals(rule.source) && allow.target.equals(rule.target) && allow.targetClass.equals(rule.targetClass)).forEach(allow -> rule.permissions.removeAll(allow.permissions));
                if (rule.permissions.isEmpty())
                {
                    continue;
                }
                if (te.contains(rule.text()))
                {
                    changed.notes.add(rule.text() + " - it's there already");
                    continue;
                }
                rules.add(rule.text());
                used.add(rule.source);
                if (rule.onAttribute)
                {
                    attributes.add(rule.target);
                }
                else
                {
                    used.add(rule.target);
                }
                classes.computeIfAbsent(rule.targetClass, key -> new TreeSet<String>()).addAll(rule.permissions);
                continue;
            }
            Set<String> already = new TreeSet<String>();
            keeping.stream().filter(allow -> allow.source.equals(rule.source) && allow.target.equals(rule.target) && allow.targetClass.equals(rule.targetClass)).forEach(allow -> already.addAll(allow.permissions));
            Set<String> adding = new TreeSet<String>(rule.permissions);
            adding.removeAll(already);
            if (adding.isEmpty())
            {
                changed.notes.add(rule.text() + " - its rules allow it already");
                continue;
            }
            //its own rule for the same source, target and class takes them, on its own line
            String grown = grow(te, rule, adding, changed.grown);
            if (grown != null)
            {
                te = grown;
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
        if (requires.isEmpty() == false && changed.addedTe.size() == requires.size())
        {
            //only rules grown in their lines: what they now use goes in the module's own require block
            te = required(te, requires);
            changed.addedTe.clear();
        }
        String body = (change.bump ? bumped(te) : te).replaceAll("\\s+$", "");
        changed.te = changed.addedTe.isEmpty() && changed.removedTe.isEmpty() ? (changed.grown.isEmpty() ? te : (change.bump ? bumped(te) : te)) : body + (te.contains("# Added from capo") ? "\n" : section) + String.join("\n", changed.addedTe) + "\n";
        changed.fc = changed.addedFc.isEmpty() ? fc : (fc.isBlank() ? "# added from capo\n" : fc.replaceAll("\\s+$", "") + (fc.contains("# added from capo") ? "\n" : "\n\n# added from capo\n")) + String.join("\n", changed.addedFc) + "\n";
        return changed;
    }

    /**
     * te with the module's own single-line rule for this source, target and class (outside its require blocks) given
     * these permissions too, written in its place; null when it has none
     */
    private String grow(String te, Allow rule, Set<String> adding, List<String> grownLines)
    {
        Set<Integer> required = new PolicyModule(name, te, fc).requireLines();
        String[] lines = te.split("\n", -1);
        for (int line = 0; line < lines.length; line++)
        {
            Matcher allow = ALLOW.matcher(lines[line]);
            if (required.contains(line) || allow.find() == false)
            {
                continue;
            }
            String target = allow.group(2).equals("self") ? allow.group(1) : allow.group(2);
            if (allow.group(1).equals(rule.source) && target.equals(rule.target) && allow.group(3).equals(rule.targetClass))
            {
                Set<String> permissions = new TreeSet<String>(List.of(allow.group(4).replaceAll("[{}]", " ").trim().split("\\s+")));
                permissions.addAll(adding);
                String indent = lines[line].replaceAll("^(\\s*).*$", "$1");
                lines[line] = indent + "allow " + allow.group(1) + " " + allow.group(2) + ":" + allow.group(3) + " { " + String.join(" ", permissions) + " };";
                grownLines.add(lines[line].trim());
                return String.join("\n", lines);
            }
        }
        return null;
    }

    /**
     * te with what a require (built for added lines) names put in its first require block - those it names already
     * left out; a new block after its module line when it has none
     */
    private String required(String te, List<String> requires)
    {
        List<String> wanted = new ArrayList<String>();
        for (String line : requires.subList(1, requires.size() - 1))
        {
            Matcher one = REQUIRED_LINE.matcher(line);
            if (one.matches() == false || Pattern.compile("\\b(type|attribute)\\s+" + Pattern.quote(one.group(2)) + "\\s*;").matcher(te).find() == false)
            {
                //a class line is kept whole: the block's own may say fewer permissions
                wanted.add(line);
            }
        }
        if (wanted.isEmpty())
        {
            return te;
        }
        Matcher block = REQUIRE.matcher(te);
        if (block.find())
        {
            String text = block.group();
            int close = text.startsWith("require") ? text.lastIndexOf('}') : text.lastIndexOf("')");
            String grown = text.substring(0, close).replaceAll("\\s+$", "") + "\n" + String.join("\n", wanted) + "\n" + text.substring(close);
            return te.substring(0, block.start()) + grown + te.substring(block.end());
        }
        Matcher version = VERSION.matcher(te);
        int after = version.find() ? te.indexOf('\n', version.end()) : -1;
        String block2 = "\n\n" + String.join("\n", requires);
        return after < 0 ? te + block2 + "\n" : te.substring(0, after) + block2 + te.substring(after);
    }

    /** every statement of its .te that can be taken out on its own, with its kind - what the editor lists */
    public List<Statement> statements()
    {
        List<Statement> statements = new ArrayList<Statement>();
        String[] lines = te.split("\n", -1);
        for (int line : removableTe())
        {
            String text = lines[line].replaceAll("#.*$", "").trim();
            Matcher allow = ALLOW.matcher(text);
            if (allow.find())
            {
                String target = allow.group(2).equals("self") ? allow.group(1) : allow.group(2);
                statements.add(new Statement("allow", line, text, new Allow(allow.group(1), target, allow.group(3), List.of(allow.group(4).replaceAll("[{}]", " ").trim().split("\\s+"))), null));
                continue;
            }
            String first = text.split("[\\s(]", 2)[0];
            Matcher call = CALL.matcher(text);
            if (call.matches())
            {
                statements.add(new Statement("call", line, text, null, call.group(1)));
            }
            else if (List.of("type", "typeattribute", "attribute", "permissive", "role").contains(first))
            {
                statements.add(new Statement(first, line, text, null, null));
            }
            else
            {
                statements.add(new Statement("other", line, text, null, null));
            }
        }
        return statements;
    }

    /**
     * What doesn't fit the policy it's for: a type or attribute neither declared here nor in the policy, a class the
     * policy hasn't, a permission its class hasn't, an interface (when they're known) the reference policy hasn't - a
     * line each, with the .te line (from 1) it's on
     */
    public List<String> check(PolicyVocabulary vocabulary, Set<String> interfaces)
    {
        List<String> problems = new ArrayList<String>();
        Set<String> own = new LinkedHashSet<String>(declaredTypes);
        Matcher attribute = Pattern.compile("(?m)^\\s*attribute\\s+([A-Za-z0-9_]+)\\s*;").matcher(te.replaceAll("(?s)\\brequire\\s*\\{.*?\\}|\\bgen_require\\(\\s*`.*?'\\s*\\)", ""));
        while (attribute.find())
        {
            own.add(attribute.group(1));
        }
        for (Statement statement : statements())
        {
            String at = "line " + (statement.line + 1) + ": ";
            if (statement.allow != null)
            {
                for (String type : List.of(statement.allow.source, statement.allow.target))
                {
                    if (own.contains(type) == false && vocabulary.knows(type) == false)
                    {
                        problems.add(at + type + " - no such type or attribute in the policy, and it isn't declared here");
                    }
                }
                if (vocabulary.classes.containsKey(statement.allow.targetClass) == false)
                {
                    problems.add(at + "no class " + statement.allow.targetClass + " in the policy");
                }
                else
                {
                    List<String> unknown = vocabulary.unknownPermissions(statement.allow.targetClass, statement.allow.permissions);
                    if (unknown.isEmpty() == false)
                    {
                        problems.add(at + statement.allow.targetClass + " has no " + String.join(", ", unknown));
                    }
                }
            }
            else if ("call".equals(statement.kind) && interfaces != null && interfaces.isEmpty() == false && interfaces.contains(statement.called) == false && STRUCTURE.contains(statement.called) == false)
            {
                problems.add(at + statement.called + " - the reference policy here has no such interface");
            }
        }
        for (String type : requiredTypes)
        {
            if (vocabulary.knows(type) == false)
            {
                problems.add(type + " is required, and the policy hasn't it");
            }
        }
        for (FileContext context : contexts)
        {
            if (context.type.isEmpty() == false && own.contains(context.type) == false && vocabulary.knows(context.type) == false)
            {
                problems.add(name + ".fc: " + context.pattern + " is labeled " + context.type + ", which isn't declared here or in the policy");
            }
        }
        return problems;
    }

    private static final Pattern CHECKMODULE_ERROR = Pattern.compile("(?m)^(?:([A-Za-z0-9_]+)\\.te:(\\d+):\\s*)?ERROR '([^']*)' at token '([^']*)' on line (\\d+):\\s*\\n(.*)$");
    private static final Pattern TE_LINE = Pattern.compile("(?m)^([A-Za-z0-9_]+)\\.te:(\\d+):\\s*(.*)$");

    /**
     * What a build's output says is wrong, each on the .te line it's about: checkmodule names the line of the source
     * it read (the reference policy's style: after its macros are expanded), and shows it - found in the .te by its
     * text, or left as it said; m4 and make name the .te's own line
     */
    public List<String> buildErrors(String output)
    {
        List<String> errors = new ArrayList<String>();
        if (output == null)
        {
            return errors;
        }
        String[] teLines = te.split("\n", -1);
        Matcher error = CHECKMODULE_ERROR.matcher(output);
        while (error.find())
        {
            String shown = error.group(6).trim();
            int at = -1;
            //the devel Makefile says the .te's own line
            if (error.group(1) != null && error.group(1).equals(name))
            {
                int said = Integer.parseInt(error.group(2)) - 1;
                at = said >= 0 && said < teLines.length ? said : -1;
            }
            for (int line = 0; line < teLines.length && at < 0 && shown.isEmpty() == false; line++)
            {
                if (teLines[line].trim().equals(shown) || teLines[line].replaceAll("\\s+", " ").trim().equals(shown.replaceAll("\\s+", " ")))
                {
                    at = line;
                }
            }
            if (at < 0 && referenceStyle == false)
            {
                int said = Integer.parseInt(error.group(5)) - 1;
                at = said >= 0 && said < teLines.length ? said : -1;
            }
            errors.add((at < 0 ? "" : "line " + (at + 1) + ": ") + error.group(3) + (shown.isEmpty() ? "" : " - in " + (at < 0 ? shown : teLines[at].trim())));
        }
        Matcher line = TE_LINE.matcher(output);
        while (line.find())
        {
            if (line.group(1).equals(name) && line.group(3).startsWith("ERROR '") == false)
            {
                int at = Integer.parseInt(line.group(2)) - 1;
                errors.add("line " + (at + 1) + ": " + line.group(3).trim() + (at >= 0 && at < teLines.length ? " - in " + teLines[at].trim() : ""));
            }
        }
        return errors;
    }

    /** its version (1.0.3), or "" */
    public String version()
    {
        Matcher version = VERSION.matcher(te);
        return version.find() ? version.group(2) : "";
    }

    /** its .te with the version one higher */
    public String bumpedTe()
    {
        return bumped(te);
    }

    /** a line diff of before and after: each line marked " ", "-" or "+", unchanged runs cut to context lines either side ("\u2026" where cut) */
    public List<String> diff(String before, String after, int context)
    {
        List<String> all = new ArrayList<String>();
        lines(before, after).forEach(line -> all.add(line.mark + line.text));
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

    /** every line of before and after: kept, taken out or added, with its line in before */
    public List<Line> lines(String before, String after)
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
        List<Line> all = new ArrayList<Line>();
        int i = 0;
        int j = 0;
        while (i < a.length || j < b.length)
        {
            if (i < a.length && j < b.length && a[i].equals(b[j]))
            {
                all.add(new Line(' ', a[i], i));
                i++;
                j++;
            }
            else if (i < a.length && (j == b.length || common[i + 1][j] >= common[i][j + 1]))
            {
                all.add(new Line('-', a[i], i));
                i++;
            }
            else
            {
                all.add(new Line('+', b[j++], -1));
            }
        }
        return all;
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
