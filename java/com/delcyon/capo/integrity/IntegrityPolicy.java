package com.delcyon.capo.integrity;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * What a file integrity scan watches on a machine, and how - modeled on Tripwire Enterprise's rules, AIDE and Wazuh's
 * syscheck. A <b>base policy</b> is complete:
 * <pre>
 * &lt;policy name="linux-base" description="..."&gt;
 *   &lt;criteria name="ReadOnly" attributes="type mode owner group size mtime inode links target sha256"/&gt;
 *   &lt;criteria name="Growing" attributes="type mode owner group size inode" growing="true"/&gt;  (size may only grow)
 *   &lt;secret path="/etc/shadow"/&gt;                         listed, never read or hashed (globs allowed)
 *   &lt;exclude glob="*.swp"/&gt;                             not watched anywhere
 *   &lt;ruleGroup name="system" severity="8000"&gt;
 *     &lt;rule start="/etc" criteria="ReadOnly" recurse="-1" severity="..." archive="text" autoApprove="false"&gt;
 *       &lt;stop path="/etc/mtab"/&gt;                          not watched, nor anything under it
 *       &lt;exclude glob="*.rpmnew"/&gt;  &lt;include glob="*.conf"/&gt;   (include: only matching files)
 *       &lt;override path="/etc/resolv.conf" criteria="Dynamic" severity="1000" autoApprove="true" archive="none"/&gt;
 *     &lt;/rule&gt;
 *   &lt;/ruleGroup&gt;
 * &lt;/policy&gt;
 * </pre>
 * A <b>modification</b> (for a tag or one client) changes a base: <code>&lt;modification base="..."&gt;</code> holding
 * criteria, rule (adds, or replaces the rule with the same start), removeRule, stop/removeStop and override/removeOverride
 * (put on the rule that covers the path), exclude/removeExclude (rule="start" for one rule, else everywhere),
 * include/removeInclude, and secret/removeSecret. Each piece remembers where it came from.
 * <p>
 * For a path, the most specific rule wins - the one with the longest start covering it - then its stop points, excludes
 * and includes, then the most specific override.
 */
public class IntegrityPolicy
{
    /** what a scan can record about a file */
    public static final Set<String> ATTRIBUTES = Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList("type", "mode", "owner", "group", "size", "mtime", "ctime", "inode", "links", "target", "sha256")));
    /** the most of a file's content archived for diffs unless the rule says otherwise */
    public static final long DEFAULT_ARCHIVE_LIMIT = 64 * 1024;
    public static final int DEFAULT_SEVERITY = 5000;
    public static final int MAXIMUM_SEVERITY = 10000;

    /** a named set of attributes compared between versions of a file */
    public static class Criteria
    {
        public final String name;
        public final Set<String> attributes;
        /** a growing file may get bigger (its size and times change freely) but not smaller, nor replaced */
        public final boolean growing;
        public final String source;

        public Criteria(String name, Set<String> attributes, boolean growing, String source)
        {
            this.name = name;
            this.attributes = Collections.unmodifiableSet(attributes);
            this.growing = growing;
            this.source = source;
        }
    }

    /** a path a rule treats differently: its own criteria, severity, auto-approval or archiving; null fields inherit */
    public static class PathOverride
    {
        public final String path;
        public final String criteria;
        public final Integer severity;
        public final Boolean autoApprove;
        public final String archive;
        public final String source;

        public PathOverride(String path, String criteria, Integer severity, Boolean autoApprove, String archive, String source)
        {
            this.path = path;
            this.criteria = criteria;
            this.severity = severity;
            this.autoApprove = autoApprove;
            this.archive = archive;
            this.source = source;
        }
    }

    /** a path or name pattern; a glob with a '/' matches the whole path, otherwise just the name */
    public static class Pattern
    {
        public final String glob;
        public final String source;
        private final PathMatcher matcher;
        private final boolean wholePath;

        public Pattern(String glob, String source)
        {
            this.glob = glob;
            this.source = source;
            this.matcher = FileSystems.getDefault().getPathMatcher("glob:" + glob);
            this.wholePath = glob.contains("/");
        }

        public boolean matches(String path)
        {
            if (wholePath)
            {
                return matcher.matches(Path.of(path)) || matcher.matches(Path.of(path + "/"));
            }
            Path name = Path.of(path).getFileName();
            return name != null && matcher.matches(name);
        }
    }

    /** a start point: a directory (or file) watched with a criteria set, and what's left out of it */
    public class Rule
    {
        public String group;
        public final String start;
        public String criteria;
        /** -1 for all the way down, 0 for the start alone, n for n levels below it */
        public int recurse = -1;
        public int severity;
        /** "none", "text" (text files' content kept for diffs, up to archiveLimit) */
        public String archive = "none";
        public long archiveLimit = DEFAULT_ARCHIVE_LIMIT;
        public boolean autoApprove = false;
        public final List<String> stops = new ArrayList<String>();
        public final List<Pattern> excludes = new ArrayList<Pattern>();
        public final List<Pattern> includes = new ArrayList<Pattern>();
        public final List<PathOverride> overrides = new ArrayList<PathOverride>();
        public String source;
        /** where each stop point came from */
        public final Map<String, String> stopSources = new LinkedHashMap<String, String>();

        public Rule(String start)
        {
            this.start = start;
        }

        /** whether path is the start or under it */
        public boolean covers(String path)
        {
            return isAtOrUnder(path, start);
        }
    }

    /** what the policy says about one path */
    public static class Decision
    {
        /** whether the path is recorded at all */
        public boolean watched;
        /** why it is or isn't: the rule, stop point, exclude... */
        public String reason;
        public Rule rule;
        public Criteria criteria;
        public int severity;
        public boolean autoApprove;
        public boolean archive;
        public long archiveLimit;
        /** listed, but never read or hashed */
        public boolean secret;
        /** for a directory: whether a scan goes into it (false once it's stopped or past the rule's depth) */
        public boolean descend;

        @Override
        public String toString()
        {
            if (watched == false)
            {
                return "not watched: " + reason;
            }
            return "watched by " + reason + " with " + criteria.name + ", severity " + severity + (autoApprove ? ", auto-approved" : "") + (archive ? ", content archived" : "") + (secret ? ", secret (never read)" : "");
        }
    }

    private String name;
    private String description = "";
    private final Map<String, Criteria> criteria = new LinkedHashMap<String, Criteria>();
    private final Map<String, Integer> groupSeverities = new LinkedHashMap<String, Integer>();
    private final List<Rule> rules = new ArrayList<Rule>();
    private final List<Pattern> secrets = new ArrayList<Pattern>();
    private final List<Pattern> excludes = new ArrayList<Pattern>();
    /**
     * &lt;packages autoApprove="true|false"/&gt; (true when left out): a waiting change whose file is just as its
     * package's signed header has it - contents, mode, owner, group - is approved without asking. Kept on the server: a
     * client's scan doesn't need it.
     */
    public boolean approveSignedPackageFiles = true;
    public String approveSignedPackageFilesSource = "";

    /** minutes between scheduled scans of the clients it's the base for; null: it doesn't say */
    private Integer every;

    /**
     * mount points said to be watched (true) or not (false) whatever their kind: by default a network filesystem's
     * (NFS, CIFS...) mount isn't walked into from a rule above it, and a local one is. Absent: the default.
     */
    private final Map<String, Boolean> filesystems = new LinkedHashMap<String, Boolean>();
    private final Map<String, String> filesystemSources = new LinkedHashMap<String, String>();

    /** what happened while modifications were applied: what changed and any conflicts */
    private final List<String> notes = new ArrayList<String>();

    /** reads a base policy; problems (an unknown criteria set, a relative path...) are IllegalArgumentExceptions */
    public IntegrityPolicy(Element policyElement)
    {
        if ("policy".equals(policyElement.getLocalName() == null ? policyElement.getNodeName() : policyElement.getLocalName()) == false)
        {
            throw new IllegalArgumentException("A base policy is a <policy> element, not <" + policyElement.getNodeName() + ">");
        }
        name = policyElement.getAttribute("name");
        if (name.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("A policy's name is letters, digits, '.', '-' and '_': '" + name + "'");
        }
        description = policyElement.getAttribute("description");
        every = policyElement.getAttribute("every").isBlank() ? null : Integer.valueOf(policyElement.getAttribute("every").trim());
        String source = "policy " + name;
        //as the server sends it to a client: an attribute, which a client from before it ignores (an element it'd refuse)
        for (String one : policyElement.getAttribute("filesystems").split(";"))
        {
            int at = one.lastIndexOf('=');
            if (at > 0)
            {
                putFilesystem(one.substring(0, at), Boolean.valueOf(one.substring(at + 1)), source);
            }
        }
        for (Element element : children(policyElement))
        {
            switch (element.getNodeName())
            {
                case "criteria":
                    putCriteria(element, source);
                    break;
                case "secret":
                    secrets.add(new Pattern(secretPath(element), source));
                    break;
                case "exclude":
                    excludes.add(new Pattern(required(element, "glob"), source));
                    break;
                case "ruleGroup":
                    String group = required(element, "name");
                    int groupSeverity = severity(element.getAttribute("severity"), DEFAULT_SEVERITY);
                    groupSeverities.put(group, groupSeverity);
                    for (Element ruleElement : children(element))
                    {
                        if ("rule".equals(ruleElement.getNodeName()) == false)
                        {
                            throw new IllegalArgumentException("A ruleGroup holds rules, not <" + ruleElement.getNodeName() + ">");
                        }
                        addOrReplaceRule(readRule(ruleElement, group, groupSeverity, source));
                    }
                    break;
                case "rule":
                    addOrReplaceRule(readRule(element, "", DEFAULT_SEVERITY, source));
                    break;
                case "packages":
                    readPackages(element, source);
                    break;
                case "filesystem":
                    putFilesystem(element.getAttribute("path"), Boolean.valueOf(element.getAttribute("watch")), source);
                    break;
                default:
                    throw new IllegalArgumentException("A policy doesn't have <" + element.getNodeName() + ">");
            }
        }
        check();
    }

    // ===================================== modifications =====================================

    /**
     * Applies a tag's or client's modification on top of this policy; source says whose ("tag judici-web") and is kept on
     * everything it changes. What it did, and anything it couldn't, goes in the notes.
     */
    public void apply(Element modification, String source)
    {
        if ("modification".equals(modification.getNodeName()) == false)
        {
            throw new IllegalArgumentException("A modification is a <modification> element, not <" + modification.getNodeName() + ">");
        }
        //stop points (and their removal, in their own order) after the rules, so one given before the rule that covers it isn't lost
        List<Element> ordered = new ArrayList<Element>();
        List<Element> stops = new ArrayList<Element>();
        for (Element element : children(modification))
        {
            ("stop".equals(element.getNodeName()) || "removeStop".equals(element.getNodeName()) ? stops : ordered).add(element);
        }
        ordered.addAll(stops);
        for (Element element : ordered)
        {
            switch (element.getNodeName())
            {
                case "criteria":
                    putCriteria(element, source);
                    notes.add(source + ": criteria " + element.getAttribute("name"));
                    break;
                case "rule":
                {
                    String group = element.getAttribute("group");
                    Rule existing = findRule(element.getAttribute("start"));
                    if (group.isEmpty() && existing != null)
                    {
                        group = existing.group;
                    }
                    int groupSeverity = groupSeverities.getOrDefault(group, DEFAULT_SEVERITY);
                    Rule rule = readRule(element, group, groupSeverity, source);
                    notes.add(source + ": " + (addOrReplaceRule(rule) ? "replaced" : "added") + " rule " + rule.start);
                    break;
                }
                case "removeRule":
                {
                    Rule existing = findRule(path(element, "start"));
                    if (existing == null)
                    {
                        notes.add(source + ": no rule " + element.getAttribute("start") + " to remove");
                    }
                    else
                    {
                        rules.remove(existing);
                        notes.add(source + ": removed rule " + existing.start);
                    }
                    break;
                }
                case "stop":
                {
                    String stop = path(element, "path");
                    Rule rule = coveringRule(element.getAttribute("rule"), stop);
                    if (rule == null)
                    {
                        notes.add(source + ": no rule covers stop point " + stop);
                    }
                    else if (rule.stops.contains(stop) == false)
                    {
                        rule.stops.add(stop);
                        rule.stopSources.put(stop, source);
                        notes.add(source + ": stop point " + stop + " in rule " + rule.start);
                    }
                    break;
                }
                case "removeStop":
                {
                    String stop = path(element, "path");
                    boolean removed = false;
                    for (Rule rule : rules)
                    {
                        removed |= rule.stops.remove(stop);
                        rule.stopSources.remove(stop);
                    }
                    notes.add(source + ": " + (removed ? "removed stop point " : "no stop point to remove: ") + stop);
                    break;
                }
                case "override":
                {
                    PathOverride override = readOverride(element, source);
                    Rule rule = coveringRule(element.getAttribute("rule"), override.path);
                    if (rule == null)
                    {
                        notes.add(source + ": no rule covers override " + override.path);
                    }
                    else
                    {
                        rule.overrides.removeIf(existing -> existing.path.equals(override.path));
                        rule.overrides.add(override);
                        notes.add(source + ": override " + override.path + " in rule " + rule.start);
                    }
                    break;
                }
                case "removeOverride":
                {
                    String path = path(element, "path");
                    boolean removed = false;
                    for (Rule rule : rules)
                    {
                        removed |= rule.overrides.removeIf(existing -> existing.path.equals(path));
                    }
                    notes.add(source + ": " + (removed ? "removed override " : "no override to remove: ") + path);
                    break;
                }
                case "exclude":
                case "include":
                {
                    Pattern pattern = new Pattern(required(element, "glob"), source);
                    String ruleStart = element.getAttribute("rule");
                    boolean include = element.getNodeName().equals("include");
                    if (ruleStart.isEmpty())
                    {
                        if (include)
                        {
                            throw new IllegalArgumentException("An include belongs to one rule: give rule=\"<its start>\"");
                        }
                        excludes.add(pattern);
                    }
                    else
                    {
                        Rule rule = findRule(ruleStart);
                        if (rule == null)
                        {
                            notes.add(source + ": no rule " + ruleStart + " for " + element.getNodeName() + " " + pattern.glob);
                            break;
                        }
                        (include ? rule.includes : rule.excludes).add(pattern);
                    }
                    notes.add(source + ": " + element.getNodeName() + " " + pattern.glob + (ruleStart.isEmpty() ? " everywhere" : " in rule " + ruleStart));
                    break;
                }
                case "removeExclude":
                case "removeInclude":
                {
                    String glob = required(element, "glob");
                    boolean removed = excludes.removeIf(pattern -> pattern.glob.equals(glob));
                    for (Rule rule : rules)
                    {
                        removed |= (element.getNodeName().equals("removeInclude") ? rule.includes : rule.excludes).removeIf(pattern -> pattern.glob.equals(glob));
                    }
                    notes.add(source + ": " + (removed ? "removed " : "nothing to remove: ") + glob);
                    break;
                }
                case "secret":
                    secrets.add(new Pattern(secretPath(element), source));
                    notes.add(source + ": secret " + element.getAttribute("path"));
                    break;
                case "removeSecret":
                {
                    String path = secretPath(element);
                    notes.add(source + ": " + (secrets.removeIf(pattern -> pattern.glob.equals(path)) ? "removed secret " : "no secret to remove: ") + path);
                    break;
                }
                case "packages":
                    readPackages(element, source);
                    notes.add(source + ": package files " + (approveSignedPackageFiles ? "" : "not ") + "auto-approved");
                    break;
                case "filesystem":
                    putFilesystem(element.getAttribute("path"), Boolean.valueOf(element.getAttribute("watch")), source);
                    notes.add(source + ": filesystem " + element.getAttribute("path") + ("true".equals(element.getAttribute("watch")) ? " watched" : " not watched"));
                    break;
                case "removeFilesystem":
                {
                    String path = element.getAttribute("path");
                    filesystemSources.remove(path);
                    notes.add(source + ": " + (filesystems.remove(path) != null ? "filesystem " + path + " back to its default" : "nothing said of filesystem " + path));
                    break;
                }
                default:
                    throw new IllegalArgumentException("A modification doesn't have <" + element.getNodeName() + ">");
            }
        }
        check();
    }

    // ===================================== decisions =====================================

    /** what the policy does with a path; directory says whether it's a directory (for recursion depth and includes) */
    public Decision decide(String path, boolean directory)
    {
        Decision decision = new Decision();
        Rule rule = mostSpecificRule(path);
        if (rule == null)
        {
            decision.reason = "no rule covers it";
            decision.descend = false;
            for (Rule other : rules)
            {
                //a directory above a start point is passed through on the way there
                if (isAtOrUnder(other.start, path))
                {
                    decision.descend = true;
                    decision.reason = "no rule covers it (a start point is below it)";
                }
            }
            return decision;
        }
        decision.rule = rule;
        decision.descend = directory;
        for (String stop : rule.stops)
        {
            if (isAtOrUnder(path, stop))
            {
                decision.reason = "stop point " + stop + " (" + rule.stopSources.getOrDefault(stop, rule.source) + ")";
                decision.descend = false;
                return decision;
            }
        }
        int depth = depth(path) - depth(rule.start);
        if (rule.recurse >= 0 && depth > rule.recurse)
        {
            decision.reason = "deeper than rule " + rule.start + "'s recurse=" + rule.recurse;
            decision.descend = false;
            return decision;
        }
        if (rule.recurse >= 0 && depth == rule.recurse)
        {
            decision.descend = false;
        }
        for (Pattern exclude : concat(excludes, rule.excludes))
        {
            if (exclude.matches(path))
            {
                decision.reason = "excluded by " + exclude.glob + " (" + exclude.source + ")";
                decision.descend = false;
                return decision;
            }
        }
        if (directory == false && rule.includes.isEmpty() == false && rule.includes.stream().noneMatch(include -> include.matches(path)))
        {
            decision.reason = "not in rule " + rule.start + "'s includes";
            return decision;
        }
        decision.watched = true;
        decision.reason = "rule " + rule.start + " (" + rule.source + ")";
        String criteriaName = rule.criteria;
        decision.severity = rule.severity;
        decision.autoApprove = rule.autoApprove;
        String archive = rule.archive;
        PathOverride override = mostSpecificOverride(rule, path);
        if (override != null)
        {
            decision.reason += ", override " + override.path + " (" + override.source + ")";
            criteriaName = override.criteria == null ? criteriaName : override.criteria;
            decision.severity = override.severity == null ? decision.severity : override.severity;
            decision.autoApprove = override.autoApprove == null ? decision.autoApprove : override.autoApprove;
            archive = override.archive == null ? archive : override.archive;
        }
        decision.criteria = criteria.get(criteriaName);
        //only worth keeping when the content is compared
        decision.archive = "text".equals(archive) && directory == false && decision.criteria != null && decision.criteria.attributes.contains("sha256");
        decision.archiveLimit = rule.archiveLimit;
        for (Pattern secret : secrets)
        {
            if (secret.matches(path))
            {
                decision.secret = true;
                decision.archive = false;
            }
        }
        return decision;
    }

    private Rule mostSpecificRule(String path)
    {
        Rule best = null;
        for (Rule rule : rules)
        {
            if (rule.covers(path) && (best == null || rule.start.length() > best.start.length()))
            {
                best = rule;
            }
        }
        return best;
    }

    private PathOverride mostSpecificOverride(Rule rule, String path)
    {
        PathOverride best = null;
        for (PathOverride override : rule.overrides)
        {
            if (isAtOrUnder(path, override.path) && (best == null || override.path.length() > best.path.length()))
            {
                best = override;
            }
        }
        return best;
    }

    // ===================================== output =====================================

    /** the policy as XML; withSources adds where each piece came from (the effective policy's view) */
    private void readPackages(Element element, String source)
    {
        String value = element.getAttribute("autoApprove");
        if (value.isEmpty() == false && value.equals("true") == false && value.equals("false") == false)
        {
            throw new IllegalArgumentException("<packages autoApprove> is true or false, not '" + value + "'");
        }
        approveSignedPackageFiles = value.isEmpty() || Boolean.parseBoolean(value);
        approveSignedPackageFilesSource = source;
    }

    public Element toElement(Document document, boolean withSources)
    {
        Element policyElement = document.createElement("policy");
        policyElement.setAttribute("name", name);
        if (description.isEmpty() == false)
        {
            policyElement.setAttribute("description", description);
        }
        for (Criteria criteriaSet : criteria.values())
        {
            Element element = child(policyElement, "criteria");
            element.setAttribute("name", criteriaSet.name);
            element.setAttribute("attributes", String.join(" ", criteriaSet.attributes));
            if (criteriaSet.growing)
            {
                element.setAttribute("growing", "true");
            }
            source(element, criteriaSet.source, withSources);
        }
        for (Pattern secret : secrets)
        {
            source(attribute(child(policyElement, "secret"), "path", secret.glob), secret.source, withSources);
        }
        if (withSources)
        {
            for (Map.Entry<String, Boolean> filesystem : filesystems.entrySet())
            {
                Element element = attribute(child(policyElement, "filesystem"), "path", filesystem.getKey());
                element.setAttribute("watch", filesystem.getValue() + "");
                source(element, filesystemSources.get(filesystem.getKey()), true);
            }
        }
        else if (filesystems.isEmpty() == false)
        {
            //for a client: an attribute, which one from before it ignores
            policyElement.setAttribute("filesystems", String.join(";", filesystems.entrySet().stream().map(filesystem -> filesystem.getKey() + "=" + filesystem.getValue()).toList()));
        }
        for (Pattern exclude : excludes)
        {
            source(attribute(child(policyElement, "exclude"), "glob", exclude.glob), exclude.source, withSources);
        }
        Map<String, Element> groups = new LinkedHashMap<String, Element>();
        for (Rule rule : sortedRules())
        {
            Element parent = policyElement;
            if (rule.group.isEmpty() == false)
            {
                parent = groups.get(rule.group);
                if (parent == null)
                {
                    parent = child(policyElement, "ruleGroup");
                    parent.setAttribute("name", rule.group);
                    parent.setAttribute("severity", groupSeverities.getOrDefault(rule.group, DEFAULT_SEVERITY) + "");
                    groups.put(rule.group, parent);
                }
            }
            Element ruleElement = child(parent, "rule");
            ruleElement.setAttribute("start", rule.start);
            ruleElement.setAttribute("criteria", rule.criteria);
            ruleElement.setAttribute("recurse", rule.recurse + "");
            ruleElement.setAttribute("severity", rule.severity + "");
            if ("none".equals(rule.archive) == false)
            {
                ruleElement.setAttribute("archive", rule.archive);
                ruleElement.setAttribute("archiveLimit", rule.archiveLimit + "");
            }
            if (rule.autoApprove)
            {
                ruleElement.setAttribute("autoApprove", "true");
            }
            source(ruleElement, rule.source, withSources);
            for (String stop : rule.stops)
            {
                source(attribute(child(ruleElement, "stop"), "path", stop), rule.stopSources.getOrDefault(stop, rule.source), withSources);
            }
            for (Pattern exclude : rule.excludes)
            {
                source(attribute(child(ruleElement, "exclude"), "glob", exclude.glob), exclude.source, withSources);
            }
            for (Pattern include : rule.includes)
            {
                source(attribute(child(ruleElement, "include"), "glob", include.glob), include.source, withSources);
            }
            for (PathOverride override : rule.overrides)
            {
                Element element = attribute(child(ruleElement, "override"), "path", override.path);
                if (override.criteria != null)
                {
                    element.setAttribute("criteria", override.criteria);
                }
                if (override.severity != null)
                {
                    element.setAttribute("severity", override.severity + "");
                }
                if (override.autoApprove != null)
                {
                    element.setAttribute("autoApprove", override.autoApprove + "");
                }
                if (override.archive != null)
                {
                    element.setAttribute("archive", override.archive);
                }
                source(element, override.source, withSources);
            }
        }
        return policyElement;
    }

    /** whether the policy says a mount point is watched (true) or not (false); null when it leaves it to its kind */
    public Boolean watchesFilesystem(String mountPoint)
    {
        return filesystems.get(mountPoint);
    }

    /** the mount points the policy says something of, and whose say it is */
    public Map<String, String> getFilesystemSources()
    {
        return Collections.unmodifiableMap(filesystemSources);
    }

    private void putFilesystem(String path, boolean watch, String source)
    {
        if (path.startsWith("/") == false || path.contains(";"))
        {
            throw new IllegalArgumentException("A filesystem is its mount point, an absolute path without ';': '" + path + "'");
        }
        String normal = path.length() > 1 ? path.replaceAll("/+$", "") : path;
        filesystems.put(normal, watch);
        filesystemSources.put(normal, source);
    }

    public String getName()
    {
        return name;
    }

    public String getDescription()
    {
        return description;
    }

    /** minutes between scheduled scans, as the base policy says; null: it doesn't */
    public Integer getEvery()
    {
        return every;
    }

    /** the rules, by start */
    public List<Rule> getRules()
    {
        return sortedRules();
    }

    public Map<String, Criteria> getCriteria()
    {
        return Collections.unmodifiableMap(criteria);
    }

    public List<String> getNotes()
    {
        return Collections.unmodifiableList(notes);
    }

    /** adds a note about how this policy came together (a conflict, a base chosen...) */
    public void addNote(String note)
    {
        notes.add(note);
    }

    // ===================================== reading =====================================

    private void putCriteria(Element element, String source)
    {
        String criteriaName = required(element, "name");
        Set<String> attributes = new LinkedHashSet<String>();
        for (String attribute : element.getAttribute("attributes").trim().split("\\s+"))
        {
            if (attribute.isEmpty())
            {
                continue;
            }
            if (ATTRIBUTES.contains(attribute) == false)
            {
                throw new IllegalArgumentException("criteria " + criteriaName + ": no attribute '" + attribute + "' (there are " + String.join(" ", ATTRIBUTES) + ")");
            }
            attributes.add(attribute);
        }
        if (attributes.isEmpty())
        {
            throw new IllegalArgumentException("criteria " + criteriaName + " has no attributes");
        }
        criteria.put(criteriaName, new Criteria(criteriaName, attributes, "true".equals(element.getAttribute("growing")), source));
    }

    private Rule readRule(Element element, String group, int groupSeverity, String source)
    {
        Rule rule = new Rule(path(element, "start"));
        rule.group = group;
        rule.source = source;
        rule.criteria = required(element, "criteria");
        rule.recurse = element.getAttribute("recurse").isEmpty() ? -1 : Integer.parseInt(element.getAttribute("recurse"));
        rule.severity = severity(element.getAttribute("severity"), groupSeverity);
        rule.archive = archive(element.getAttribute("archive"), "none");
        rule.archiveLimit = element.getAttribute("archiveLimit").isEmpty() ? DEFAULT_ARCHIVE_LIMIT : Long.parseLong(element.getAttribute("archiveLimit"));
        rule.autoApprove = "true".equals(element.getAttribute("autoApprove"));
        for (Element child : children(element))
        {
            switch (child.getNodeName())
            {
                case "stop":
                    String stop = path(child, "path");
                    if (isAtOrUnder(stop, rule.start) == false)
                    {
                        throw new IllegalArgumentException("rule " + rule.start + ": stop point " + stop + " isn't under it");
                    }
                    rule.stops.add(stop);
                    rule.stopSources.put(stop, source);
                    break;
                case "exclude":
                    rule.excludes.add(new Pattern(required(child, "glob"), source));
                    break;
                case "include":
                    rule.includes.add(new Pattern(required(child, "glob"), source));
                    break;
                case "override":
                    rule.overrides.add(readOverride(child, source));
                    break;
                default:
                    throw new IllegalArgumentException("A rule doesn't have <" + child.getNodeName() + ">");
            }
        }
        return rule;
    }

    private PathOverride readOverride(Element element, String source)
    {
        return new PathOverride(path(element, "path"), element.getAttribute("criteria").isEmpty() ? null : element.getAttribute("criteria"), element.getAttribute("severity").isEmpty() ? null : severity(element.getAttribute("severity"), 0),
                element.getAttribute("autoApprove").isEmpty() ? null : Boolean.valueOf(element.getAttribute("autoApprove")), element.getAttribute("archive").isEmpty() ? null : archive(element.getAttribute("archive"), null), source);
    }

    /** true when it replaced a rule with the same start */
    private boolean addOrReplaceRule(Rule rule)
    {
        Rule existing = findRule(rule.start);
        if (existing != null)
        {
            rules.set(rules.indexOf(existing), rule);
            return true;
        }
        rules.add(rule);
        return false;
    }

    private Rule findRule(String start)
    {
        for (Rule rule : rules)
        {
            if (rule.start.equals(start))
            {
                return rule;
            }
        }
        return null;
    }

    /** the rule a stop point or override goes on: the one named, else the most specific one covering the path */
    private Rule coveringRule(String ruleStart, String path)
    {
        return ruleStart.isEmpty() ? mostSpecificRule(path) : findRule(ruleStart);
    }

    /** every criteria set a rule or override names must exist */
    private void check()
    {
        for (Rule rule : rules)
        {
            if (criteria.containsKey(rule.criteria) == false)
            {
                throw new IllegalArgumentException("rule " + rule.start + " (" + rule.source + ") uses criteria '" + rule.criteria + "', which isn't defined");
            }
            for (PathOverride override : rule.overrides)
            {
                if (override.criteria != null && criteria.containsKey(override.criteria) == false)
                {
                    throw new IllegalArgumentException("override " + override.path + " (" + override.source + ") uses criteria '" + override.criteria + "', which isn't defined");
                }
            }
        }
    }

    private List<Rule> sortedRules()
    {
        List<Rule> sorted = new ArrayList<Rule>(rules);
        sorted.sort((first, second) -> first.start.compareTo(second.start));
        return sorted;
    }

    private String required(Element element, String attribute)
    {
        String value = element.getAttribute(attribute).trim();
        if (value.isEmpty())
        {
            throw new IllegalArgumentException("<" + element.getNodeName() + "> needs " + attribute + "=\"...\"");
        }
        return value;
    }

    /** an absolute path, without a trailing '/' (except "/" itself) */
    private String path(Element element, String attribute)
    {
        String path = required(element, attribute);
        if (path.startsWith("/") == false)
        {
            throw new IllegalArgumentException("<" + element.getNodeName() + " " + attribute + "=\"" + path + "\">: paths are absolute");
        }
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    /** a secret: an absolute path or glob, or a glob anywhere ("**&#47;*.key") */
    private String secretPath(Element element)
    {
        String path = required(element, "path");
        if (path.startsWith("/") == false && path.startsWith("**") == false)
        {
            throw new IllegalArgumentException("<" + element.getNodeName() + " path=\"" + path + "\">: an absolute path, or a glob starting with **");
        }
        return path;
    }

    private int severity(String value, int fallback)
    {
        if (value.isEmpty())
        {
            return fallback;
        }
        int severity = Integer.parseInt(value.trim());
        if (severity < 0 || severity > MAXIMUM_SEVERITY)
        {
            throw new IllegalArgumentException("A severity is 0 to " + MAXIMUM_SEVERITY + ": " + value);
        }
        return severity;
    }

    private String archive(String value, String fallback)
    {
        if (value.isEmpty())
        {
            return fallback;
        }
        if (value.equals("none") || value.equals("text"))
        {
            return value;
        }
        throw new IllegalArgumentException("archive is \"none\" or \"text\": " + value);
    }

    // ===================================== paths and XML =====================================

    private boolean isAtOrUnder(String path, String ancestor)
    {
        return path.equals(ancestor) || ancestor.equals("/") || path.startsWith(ancestor + "/");
    }

    private int depth(String path)
    {
        return path.equals("/") ? 0 : path.split("/").length - 1;
    }

    private List<Pattern> concat(List<Pattern> first, List<Pattern> second)
    {
        List<Pattern> all = new ArrayList<Pattern>(first);
        all.addAll(second);
        return all;
    }

    private List<Element> children(Element parent)
    {
        List<Element> elements = new ArrayList<Element>();
        NodeList nodes = parent.getChildNodes();
        for (int index = 0; index < nodes.getLength(); index++)
        {
            if (nodes.item(index).getNodeType() == Node.ELEMENT_NODE)
            {
                elements.add((Element) nodes.item(index));
            }
        }
        return elements;
    }

    private Element child(Element parent, String name)
    {
        Element element = parent.getOwnerDocument().createElement(name);
        parent.appendChild(element);
        return element;
    }

    private Element attribute(Element element, String name, String value)
    {
        element.setAttribute(name, value);
        return element;
    }

    private void source(Element element, String source, boolean withSources)
    {
        if (withSources && source != null)
        {
            element.setAttribute("source", source);
        }
    }
}
