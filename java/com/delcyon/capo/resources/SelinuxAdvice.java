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

import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Narrower ways to allow what a domain was denied than an allow rule for each: a macro that says it exactly, a program
 * run in a domain of its own, not logging what a program tries and does fine without, a type of its own in place of a
 * shared one. From the library's advice (selinux/_advice.xml: what's known of programs and denials in general) and from
 * the machine (a program whose label has a reference policy interface running it in its own domain). Only text: what's
 * chosen goes into a module through the editor.
 */
public class SelinuxAdvice
{
    /** a way to write it: what it adds (and takes out of the module), how broad it is next to what was asked, and what more it gives */
    public static class Choice
    {
        public String label = "";
        /** tighter (less than the denials asked for), as-asked, or wider */
        public String breadth = "as-asked";
        /** what it gives beyond the denials, or what's different */
        public String grants = "";
        /** what it adds, as the module will say it */
        public final List<String> lines = new ArrayList<String>();
        /** the module's lines it takes out (they're what it replaces) */
        public final List<String> replaced = new ArrayList<String>();
        public final PolicyModule.Change change = new PolicyModule.Change();
    }

    /** a narrower way for some of the denials */
    public static class Suggestion
    {
        public String id = "";
        public String title = "";
        public String why = "";
        /** advice (the library's), or program (its own domain, worked out from the machine) */
        public String from = "advice";
        public String domain = "";
        public final List<Choice> choices = new ArrayList<Choice>();
        /** the denials it stands for */
        public final List<SelinuxService.Denial> covers = new ArrayList<SelinuxService.Denial>();

        public Set<String> commands()
        {
            Set<String> commands = new TreeSet<String>();
            covers.forEach(denial -> commands.add(denial.command.isEmpty() ? "(no command)" : denial.command));
            return commands;
        }

        public int times()
        {
            return covers.stream().mapToInt(denial -> Math.max(1, denial.count)).sum();
        }
    }

    /** what was found: the suggestions, and the denials none covers */
    public static class Advice
    {
        public final List<Suggestion> suggestions = new ArrayList<Suggestion>();
        public final List<SelinuxService.Denial> uncovered = new ArrayList<SelinuxService.Denial>();
    }

    /** a program found on the machine for a command: its path, its label's type, the interface running it in its own domain, and that domain */
    public static class Program
    {
        public final String command;
        public final String path;
        public final String type;
        public final String transition;
        public final String domain;

        public Program(String line)
        {
            String[] fields = line.split("\t", -1);
            command = fields[0];
            path = fields.length > 1 ? fields[1] : "";
            type = fields.length > 2 ? fields[2] : "";
            transition = fields.length > 3 ? fields[3] : "";
            domain = fields.length > 4 ? fields[4] : "";
        }
    }

    private static final Pattern RULE = Pattern.compile("^\\s*(allow|dontaudit)\\s+([A-Za-z0-9_]+)\\s+([A-Za-z0-9_]+)\\s*:\\s*([A-Za-z0-9_]+)\\s+(\\{[^}]*\\}|[A-Za-z0-9_]+)\\s*;?\\s*$");
    private static final Pattern TYPE = Pattern.compile("^\\s*(?:type\\s+)?([A-Za-z0-9_]+)\\s*(?:,\\s*([a-z]+))?\\s*;?\\s*$");
    /** the variables a denial gives a line: written once a denial */
    private static final List<String> PER_DENIAL = List.of("$target", "$class", "$permissions", "$command", "$path");

    private final Element root;

    public SelinuxAdvice(Element root)
    {
        this.root = root;
    }

    /** what's known of the domains programs run in: a note on one that's broad (rpm_t) */
    public Map<String, String> domainNotes()
    {
        Map<String, String> notes = new LinkedHashMap<String, String>();
        for (Element domain : children(root, "domain"))
        {
            notes.put(domain.getAttribute("name"), domain.getAttribute("note"));
        }
        return notes;
    }

    /**
     * the narrower ways for these denials: the advice that names commands first, then a program's own domain, then the
     * rest of the advice - each denial in the first that covers it. module: the module they'd go in (for what a choice
     * replaces), or null.
     */
    public Advice advise(List<SelinuxService.Denial> denials, Map<String, Program> programs, PolicyModule module)
    {
        Advice advice = new Advice();
        List<SelinuxService.Denial> left = new ArrayList<SelinuxService.Denial>(denials);
        List<Element> entries = children(root, "suggestion");
        List<Element> byCommand = entries.stream().filter(entry -> children(entry, "match").stream().allMatch(match -> match.hasAttribute("command"))).toList();
        List<Element> general = entries.stream().filter(entry -> byCommand.contains(entry) == false).toList();
        suggest(byCommand, left, module, advice);
        //a program with a domain of its own: what it was denied is its domain's to allow
        Map<String, String> notes = domainNotes();
        Map<String, List<SelinuxService.Denial>> byProgram = new LinkedHashMap<String, List<SelinuxService.Denial>>();
        for (SelinuxService.Denial denial : left)
        {
            Program program = programs.get(denial.command);
            if (program != null && program.transition.isEmpty() == false && program.domain.equals(denial.source) == false)
            {
                byProgram.computeIfAbsent(denial.source + " " + denial.command, key -> new ArrayList<SelinuxService.Denial>()).add(denial);
            }
        }
        for (List<SelinuxService.Denial> its : byProgram.values())
        {
            SelinuxService.Denial first = its.get(0);
            Program program = programs.get(first.command);
            Suggestion suggestion = new Suggestion();
            suggestion.id = "program:" + first.command;
            suggestion.from = "program";
            suggestion.domain = first.source;
            suggestion.title = "Run " + first.command + " (" + program.path + ") in its own domain, " + program.domain;
            suggestion.why = program.path + " is labeled " + program.type + ", and the reference policy's " + program.transition + " runs it in " + program.domain + " - the domain written for it, which allows what it does. " + first.source + " only gains running it.";
            Choice choice = new Choice();
            choice.label = program.transition + "(" + first.source + ")";
            String note = notes.getOrDefault(program.domain, "");
            choice.breadth = note.isEmpty() ? "tighter" : "wider";
            choice.grants = note.isEmpty() ? first.source + " is given none of what " + first.command + " was denied: " + program.domain + " has it" : program.domain + ": " + note;
            String call = program.transition + "(" + first.source + ")";
            choice.change.calls.add(call);
            choice.lines.add(call);
            suggestion.choices.add(choice);
            suggestion.covers.addAll(its);
            left.removeAll(its);
            advice.suggestions.add(suggestion);
        }
        suggest(general, left, module, advice);
        advice.uncovered.addAll(left);
        return advice;
    }

    /** each entry's suggestion for the denials left it covers, a domain at a time; those it covers taken out of left */
    private void suggest(List<Element> entries, List<SelinuxService.Denial> left, PolicyModule module, Advice advice)
    {
        for (Element entry : entries)
        {
            Map<String, List<SelinuxService.Denial>> byDomain = new LinkedHashMap<String, List<SelinuxService.Denial>>();
            for (SelinuxService.Denial denial : left)
            {
                if (children(entry, "match").stream().anyMatch(match -> matches(match, denial)))
                {
                    byDomain.computeIfAbsent(denial.source, key -> new ArrayList<SelinuxService.Denial>()).add(denial);
                }
            }
            for (Map.Entry<String, List<SelinuxService.Denial>> one : byDomain.entrySet())
            {
                Suggestion suggestion = new Suggestion();
                suggestion.id = entry.getAttribute("id");
                suggestion.domain = one.getKey();
                suggestion.title = entry.getAttribute("title");
                suggestion.why = text(entry, "why");
                for (Element written : children(entry, "choice"))
                {
                    suggestion.choices.add(choice(written, one.getKey(), one.getValue(), module));
                }
                suggestion.covers.addAll(one.getValue());
                left.removeAll(one.getValue());
                advice.suggestions.add(suggestion);
            }
        }
    }

    /** a match: each attribute it has (command, target - $self its own domain -, class, path: whole regular expressions; permissions: those it may ask) holds for the denial */
    public boolean matches(Element match, SelinuxService.Denial denial)
    {
        if (match.hasAttribute("command") && denial.command.matches(match.getAttribute("command")) == false)
        {
            return false;
        }
        if (match.hasAttribute("target"))
        {
            String target = match.getAttribute("target");
            if (target.equals("$self") ? denial.target.equals(denial.source) == false : denial.target.matches(target) == false)
            {
                return false;
            }
        }
        if (match.hasAttribute("class") && denial.targetClass.matches(match.getAttribute("class")) == false)
        {
            return false;
        }
        if (match.hasAttribute("path") && denial.path.matches(match.getAttribute("path")) == false)
        {
            return false;
        }
        if (match.hasAttribute("permissions"))
        {
            Set<String> may = new TreeSet<String>(List.of(match.getAttribute("permissions").trim().split("\\s+")));
            if (may.containsAll(List.of(denial.permissions.trim().split("\\s+"))) == false)
            {
                return false;
            }
        }
        return true;
    }

    /** a choice written in the advice, for a domain's denials: its lines with the variables filled in */
    private Choice choice(Element written, String domain, List<SelinuxService.Denial> denials, PolicyModule module)
    {
        Choice choice = new Choice();
        choice.label = written.getAttribute("label");
        choice.breadth = written.hasAttribute("breadth") ? written.getAttribute("breadth") : "as-asked";
        choice.grants = fill(written.getAttribute("grants"), domain, null);
        Set<String> lines = new LinkedHashSet<String>();
        for (Element line : children(written, null))
        {
            if (line.getTagName().equals("replaces"))
            {
                continue;
            }
            String text = line.getTextContent().trim();
            if (PER_DENIAL.stream().anyMatch(text::contains))
            {
                denials.forEach(denial -> lines.add(line.getTagName() + "\t" + fill(text, domain, denial)));
            }
            else
            {
                lines.add(line.getTagName() + "\t" + fill(text, domain, null));
            }
        }
        //rules with the same source, target and class as one
        Map<String, PolicyModule.Allow> rules = new LinkedHashMap<String, PolicyModule.Allow>();
        for (String line : lines)
        {
            String kind = line.substring(0, line.indexOf('\t'));
            String text = line.substring(line.indexOf('\t') + 1);
            switch (kind)
            {
                case "call" -> {
                    choice.change.calls.add(text);
                    choice.lines.add(text);
                }
                case "type" -> {
                    Matcher type = TYPE.matcher(text);
                    if (type.matches() == false)
                    {
                        throw new IllegalArgumentException("Not a type (type name, kind): " + text);
                    }
                    String typeKind = type.group(2) == null ? "plain" : type.group(2);
                    choice.change.types.add(new PolicyModule.TypeDeclaration(type.group(1), typeKind));
                    choice.lines.add("type " + type.group(1) + ";" + (typeKind.equals("plain") ? "" : " (" + typeKind + ")"));
                }
                case "rule" -> {
                    Matcher rule = RULE.matcher(text);
                    if (rule.matches() == false)
                    {
                        throw new IllegalArgumentException("Not a rule (allow|dontaudit source target:class { permissions }): " + text);
                    }
                    String target = rule.group(3).equals("self") ? rule.group(2) : rule.group(3);
                    PolicyModule.Allow allow = rules.computeIfAbsent(rule.group(1) + " " + rule.group(2) + " " + target + ":" + rule.group(4), key -> new PolicyModule.Allow(rule.group(2), target, rule.group(4), List.of()));
                    allow.dontaudit = rule.group(1).equals("dontaudit");
                    allow.permissions.addAll(List.of(rule.group(5).replaceAll("[{}]", " ").trim().split("\\s+")));
                }
                default -> throw new IllegalArgumentException("A choice says call, rule, type or replaces, not " + kind);
            }
        }
        for (PolicyModule.Allow rule : rules.values())
        {
            choice.change.rules.add(rule);
            choice.lines.add(rule.text());
        }
        //the module's lines it takes the place of
        if (module != null)
        {
            for (Element replaces : children(written, "replaces"))
            {
                Pattern pattern = Pattern.compile(fill(replaces.getTextContent().trim(), domain, null));
                for (PolicyModule.Statement statement : module.statements())
                {
                    if (statement.kind.equals("allow") || statement.kind.equals("call"))
                    {
                        if (pattern.matcher(statement.text).find())
                        {
                            choice.change.removeTe.add(statement.line);
                            choice.replaced.add(statement.text.trim());
                        }
                    }
                }
            }
        }
        return choice;
    }

    /** the variables: $domain, $prefix (the domain without _t), and a denial's $target, $class, $permissions, $command, $path */
    private String fill(String text, String domain, SelinuxService.Denial denial)
    {
        String filled = text.replace("$domain", domain).replace("$prefix", domain.replaceAll("_t$", ""));
        if (denial != null)
        {
            String permissions = denial.permissions.trim();
            filled = filled.replace("$target", denial.target.equals(denial.source) ? "self" : denial.target).replace("$class", denial.targetClass).replace("$permissions", permissions.contains(" ") ? "{ " + permissions + " }" : permissions).replace("$command", denial.command).replace("$path", denial.path);
        }
        return filled;
    }

    private String text(Element parent, String name)
    {
        List<Element> found = children(parent, name);
        return found.isEmpty() ? "" : found.get(0).getTextContent().trim().replaceAll("\\s+", " ");
    }

    /** the element children with this name (null: all) */
    private List<Element> children(Element parent, String name)
    {
        List<Element> found = new ArrayList<Element>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof Element element && (name == null || element.getTagName().equals(name)))
            {
                found.add(element);
            }
        }
        return found;
    }
}
