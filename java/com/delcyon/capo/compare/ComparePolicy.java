package com.delcyon.capo.compare;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.compare.CompareService.Difference;
import com.delcyon.capo.util.PathGlobs;

/**
 * What's been decided about a comparison - moving what's set up on one machine to another - kept so it can be
 * compared again without deciding it all again: the two clients, the paths and where they're read from, and the
 * decisions about what was found. Each decision marks a path - and everything under it - or a glob (/mnt/web/**&#47;._*,
 * **&#47;.DS_Store):
 * <ul>
 * <li><b>leave out</b>: not part of the move (junk, the machine's own). With <i>only</i> (attributes: mode owner
 * group...) it leaves out a path that differs in just those, and still shows one whose content differs.</li>
 * <li><b>import</b>: to be taken into capo's library, to be managed from there.</li>
 * <li><b>copy</b>: to be copied across as it is.</li>
 * </ul>
 * The most specific decision for a path wins: the path itself, then the longest directory above it, then a glob (by
 * how much of it is plain); tied, the latest. A directory only on one side is shown as one row - what's under it
 * counted - unless rolling up is off, for the policy or for that directory. Only a list: nothing on either machine
 * changes. Kept in the repository (compare/policies), read and changed by anyone who can see both clients.
 */
public class ComparePolicy implements PathGlobs
{
    /** what's decided about a path */
    public enum Mark
    {
        leaveOut("leave out"), importIt("import"), copy("copy");

        public final String label;

        Mark(String label)
        {
            this.label = label;
        }

        /** the word the XML and the API use: leaveOut, import, copy */
        public String word()
        {
            return this == importIt ? "import" : name();
        }
    }

    /** one decision: a path (and what's under it) or a glob, marked, and why; only is for leave out */
    public record Decision(Mark mark, String path, Set<String> only, String note, String by, long when)
    {
        public boolean isGlob()
        {
            return path.matches(".*[*?].*");
        }

        /** how closely it aims at a row's path: the path itself, then the longest directory, then a glob's plain start */
        int specificity(String rowPath)
        {
            if (isGlob())
            {
                return path.replaceAll("[*?].*$", "").length();
            }
            return rowPath.equals(path) ? 1000000 + path.length() : 1000 + path.length();
        }
    }

    /**
     * a row of the comparison as the policy shows it: the difference, its absolute path, the decision that marks it
     * (null for none yet), and - a directory only on one side, rolled up - how many paths are under it and of what
     * origin (installed, changed, unpackaged, unknown; "" unchecked)
     */
    public record Row(Difference difference, String path, Decision decision, boolean rolledUp, int under, Map<String, Integer> underByOrigin) {}

    /** a comparison through a policy: the rows shown, those it leaves out, and how many each decision marked */
    public static class View
    {
        public final List<Row> rows = new ArrayList<Row>();
        public final List<Row> leftOut = new ArrayList<Row>();
        /** each decision (by its position in the policy) -> how many of the comparison's paths it marked */
        public final Map<Integer, Integer> marked = new TreeMap<Integer, Integer>();
        /** how many weren't to be shown (just as their package installed them, made by a tool...) */
        public int hidden;
    }

    private String name;
    public String left = "";
    public String right = "";
    /** comma separated, the same on both sides */
    public String paths = "/";
    /** a CompareService.Source's name */
    public String source = CompareService.Source.live.name();
    /** a directory only on one side is one row, unless it's said otherwise for it */
    public boolean rollUp = true;
    public final List<Decision> decisions = new ArrayList<Decision>();
    /** directories said to be rolled up (true) or not (false), whatever the policy's rollUp */
    public final Map<String, Boolean> directories = new TreeMap<String, Boolean>();

    public ComparePolicy(String name)
    {
        setName(name);
    }

    /** reads one: &lt;comparePolicy name left right paths source rollUp&gt; with decision and directory elements */
    public ComparePolicy(Element element)
    {
        setName(element.getAttribute("name"));
        left = element.getAttribute("left");
        right = element.getAttribute("right");
        paths = element.getAttribute("paths").isEmpty() ? "/" : element.getAttribute("paths");
        source = element.getAttribute("source").isEmpty() ? CompareService.Source.live.name() : element.getAttribute("source");
        rollUp = "false".equals(element.getAttribute("rollUp")) == false;
        NodeList decisionElements = element.getElementsByTagName("decision");
        for (int index = 0; index < decisionElements.getLength(); index++)
        {
            Element decision = (Element) decisionElements.item(index);
            Set<String> only = new LinkedHashSet<String>();
            for (String attribute : decision.getAttribute("only").split("[ ,]+"))
            {
                if (attribute.isBlank() == false)
                {
                    only.add(attribute);
                }
            }
            long when = decision.getAttribute("when").matches("[0-9]+") ? Long.parseLong(decision.getAttribute("when")) : 0;
            decisions.add(new Decision(mark(decision.getAttribute("mark")), checkedPath(decision.getAttribute("path")), only, decision.getAttribute("note"), decision.getAttribute("by"), when));
        }
        NodeList directoryElements = element.getElementsByTagName("directory");
        for (int index = 0; index < directoryElements.getLength(); index++)
        {
            Element directory = (Element) directoryElements.item(index);
            directories.put(checkedPath(directory.getAttribute("path")), "false".equals(directory.getAttribute("rollUp")) == false);
        }
    }

    public String getName()
    {
        return name;
    }

    private void setName(String name)
    {
        if (name == null || name.isBlank() || name.length() > 100 || name.matches("[A-Za-z0-9 ._()+-]+") == false)
        {
            throw new IllegalArgumentException("A compare policy's name is letters, digits, spaces and . _ ( ) + - (up to 100): " + name);
        }
        this.name = name.trim();
    }

    /** the name as a file name */
    public String fileName()
    {
        return name.replaceAll("[^A-Za-z0-9._-]", "_") + ".xml";
    }

    public Mark mark(String word)
    {
        for (Mark mark : Mark.values())
        {
            if (mark.word().equalsIgnoreCase(word) || mark.name().equalsIgnoreCase(word) || mark.label.equalsIgnoreCase(word))
            {
                return mark;
            }
        }
        throw new IllegalArgumentException("A decision is leaveOut, import or copy, not " + word);
    }

    /** an absolute path or a glob (starting with / or **), without a trailing / */
    public String checkedPath(String path)
    {
        String trimmed = path == null ? "" : path.trim();
        if (trimmed.startsWith("/") == false && trimmed.startsWith("**") == false)
        {
            throw new IllegalArgumentException("Give an absolute path or a glob starting with / or **: " + path);
        }
        return trimmed.length() > 1 && trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    /**
     * marks a path or glob (replacing what was decided for exactly it), or with mark null takes that back; only:
     * attributes, for leave out
     */
    public void decide(Mark mark, String path, Set<String> only, String note, String by)
    {
        String checked = checkedPath(path);
        decisions.removeIf(decision -> decision.path().equals(checked));
        if (mark != null)
        {
            Set<String> kept = mark == Mark.leaveOut && only != null ? new LinkedHashSet<String>(only) : Set.of();
            decisions.add(new Decision(mark, checked, kept, note == null ? "" : note.trim(), by == null ? "" : by, System.currentTimeMillis()));
        }
    }

    /** whether a directory only on one side is rolled up: what's said for it, else the policy's */
    public boolean rollsUp(String directory)
    {
        return directories.getOrDefault(directory, rollUp);
    }

    /** says whether a directory rolls up (true, false), or takes that back (null) */
    public void setRollUp(String directory, Boolean rolled)
    {
        String checked = checkedPath(directory);
        if (rolled == null)
        {
            directories.remove(checked);
        }
        else
        {
            directories.put(checked, rolled);
        }
    }

    /** globs as patterns, made once */
    private final Map<String, java.util.regex.Pattern> patterns = new java.util.HashMap<String, java.util.regex.Pattern>();

    /** whether a decision decides a path (a row's absolute path; attributes: what differs, for a path on both sides) */
    public boolean matches(Decision decision, String rowPath, Difference.Kind kind, List<String> attributes)
    {
        String path = decision.path();
        boolean pathMatches = decision.isGlob() ? patterns.computeIfAbsent(path, this::pathPattern).matcher(rowPath).matches() : rowPath.equals(path) || path.equals("/") || rowPath.startsWith(path + "/");
        if (pathMatches == false)
        {
            return false;
        }
        if (decision.only().isEmpty())
        {
            return true;
        }
        //leaving out what differs in only these: a path on both sides whose differences are all of them
        return kind == Difference.Kind.different && attributes.isEmpty() == false && decision.only().containsAll(attributes);
    }

    /** the decision for a path, or null: the most specific that matches it */
    public Decision decisionFor(String path, Difference.Kind kind, List<String> attributes)
    {
        Decision best = null;
        int bestIndex = -1;
        for (int index = 0; index < decisions.size(); index++)
        {
            Decision decision = decisions.get(index);
            if (matches(decision, path, kind, attributes) && (best == null || decision.specificity(path) >= best.specificity(path)))
            {
                best = decision;
                bestIndex = index;
            }
        }
        return bestIndex < 0 ? null : best;
    }

    /**
     * The directories a listing of sidePath needn't walk at all: left out whole (no only), with nothing under them
     * marked otherwise. A client is told them as stop points, so it doesn't read them.
     */
    public List<String> stopsUnder(String sidePath)
    {
        List<String> stops = new ArrayList<String>();
        for (Decision decision : decisions)
        {
            if (decision.mark() != Mark.leaveOut || decision.isGlob() || decision.only().isEmpty() == false || decision.path().equals(sidePath)
                    || (sidePath.equals("/") == false && decision.path().startsWith(sidePath + "/") == false))
            {
                continue;
            }
            String under = decision.path() + "/";
            boolean somethingUnderIt = decisions.stream().anyMatch(other -> other.mark() != Mark.leaveOut && other.path().replaceAll("[*?].*$", "").startsWith(under))
                    || decisions.stream().anyMatch(other -> other.mark() != Mark.leaveOut && other.path().startsWith("**"));
            if (somethingUnderIt == false)
            {
                stops.add(decision.path());
            }
        }
        return stops;
    }

    /**
     * A comparison as this policy shows it: each difference with its decision; those left out set aside; and a
     * directory only on one side that rolls up as one row, what's under it (that isn't left out) counted in it.
     * origins (or null) says where the left's came from.
     */
    public View apply(CompareService.Result result, CompareService.Origins origins)
    {
        return apply(result, origins, difference -> true);
    }

    /**
     * as apply, but what shown says not to show (stock files, what a tool made) is left out first - counted in hidden, not
     * under a rolled-up directory: opening one lists what it says is under it
     */
    public View apply(CompareService.Result result, CompareService.Origins origins, java.util.function.Predicate<Difference> shown)
    {
        View view = new View();
        List<Difference> sorted = new ArrayList<Difference>(result.differences);
        sorted.sort(Comparator.comparing(difference -> difference.relative));
        //the rolled-up directory being filled: its row's index, relative path and kind
        int rolledIndex = -1;
        String rolledRelative = null;
        Difference.Kind rolledKind = null;
        int under = 0;
        Map<String, Integer> underByOrigin = new LinkedHashMap<String, Integer>();
        for (Difference difference : sorted)
        {
            String path = result.left.absolute(difference.relative);
            Decision decision = decisionFor(path, difference.kind, difference.attributes);
            if (decision != null)
            {
                view.marked.merge(decisions.indexOf(decision), 1, Integer::sum);
            }
            if (decision != null && decision.mark() == Mark.leaveOut)
            {
                view.leftOut.add(new Row(difference, path, decision, false, 0, Map.of()));
                continue;
            }
            if (shown.test(difference) == false)
            {
                view.hidden++;
                continue;
            }
            if (rolledRelative != null && difference.kind == rolledKind && (rolledRelative.isEmpty() || difference.relative.startsWith(rolledRelative + "/")))
            {
                under++;
                CompareService.Origin origin = origins == null ? null : origins.of(result, difference);
                underByOrigin.merge(origin == null ? "" : origin.kind(), 1, Integer::sum);
                continue;
            }
            if (rolledIndex >= 0)
            {
                Row rolled = view.rows.get(rolledIndex);
                view.rows.set(rolledIndex, new Row(rolled.difference(), rolled.path(), rolled.decision(), under > 0, under, underByOrigin));
                rolledIndex = -1;
                rolledRelative = null;
            }
            view.rows.add(new Row(difference, path, decision, false, 0, Map.of()));
            com.delcyon.capo.integrity.ScanEntry entry = difference.left != null ? difference.left : difference.right;
            if (difference.kind != Difference.Kind.different && "directory".equals(entry.type) && rollsUp(path))
            {
                rolledIndex = view.rows.size() - 1;
                rolledRelative = difference.relative;
                rolledKind = difference.kind;
                under = 0;
                underByOrigin = new LinkedHashMap<String, Integer>();
            }
        }
        if (rolledIndex >= 0)
        {
            Row rolled = view.rows.get(rolledIndex);
            view.rows.set(rolledIndex, new Row(rolled.difference(), rolled.path(), rolled.decision(), under > 0, under, underByOrigin));
        }
        return view;
    }

    /** as XML */
    public Element toElement(Document document)
    {
        Element element = document.createElement("comparePolicy");
        element.setAttribute("name", name);
        element.setAttribute("left", left);
        element.setAttribute("right", right);
        element.setAttribute("paths", paths);
        element.setAttribute("source", source);
        element.setAttribute("rollUp", rollUp + "");
        for (Decision decision : decisions)
        {
            Element child = document.createElement("decision");
            child.setAttribute("mark", decision.mark().word());
            child.setAttribute("path", decision.path());
            if (decision.only().isEmpty() == false)
            {
                child.setAttribute("only", String.join(" ", decision.only()));
            }
            if (decision.note().isEmpty() == false)
            {
                child.setAttribute("note", decision.note());
            }
            child.setAttribute("by", decision.by());
            child.setAttribute("when", decision.when() + "");
            element.appendChild(child);
        }
        for (Map.Entry<String, Boolean> directory : directories.entrySet())
        {
            Element child = document.createElement("directory");
            child.setAttribute("path", directory.getKey());
            child.setAttribute("rollUp", directory.getValue() + "");
            element.appendChild(child);
        }
        return element;
    }
}
