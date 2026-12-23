package com.delcyon.capo.webapp.widgets;

import java.util.List;
import java.util.Map;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WText;

/**
 * One client's files as last checked, for a table of them (the Files tab, Compare): which the server manages (imported
 * or by a copy rule), each beside its package (the last look at its files with their packages), and their
 * configuration, integrity and compliance states.
 */
public class FileStates
{
    private final String clientID;
    /** path -> the rule that manages it */
    private final Map<String, com.delcyon.capo.configuration.ConfigurationService.Rule> managed = new java.util.HashMap<String, com.delcyon.capo.configuration.ConfigurationService.Rule>();
    /** the last look at its files with their packages, or null */
    com.delcyon.capo.integrity.PackageFiles.Result lastLook;
    private final java.util.Map<String, com.delcyon.capo.integrity.PackageFiles.Found> found = new java.util.HashMap<String, com.delcyon.capo.integrity.PackageFiles.Found>();
    private List<java.util.regex.Pattern> under = List.of();
    private boolean looked;
    Map<String, String> configuration = Map.of();
    final Map<String, List<Element>> changes = new java.util.HashMap<String, List<Element>>();
    boolean tracked;
    /** path -> the checks that look at it: test title, and pass, fail or error */
    final Map<String, List<String[]>> checks = new java.util.HashMap<String, List<String[]>>();
    boolean checked;

    public FileStates(String clientID)
    {
        this.clientID = clientID;
        CapoServer server = (CapoServer) CapoApplication.getApplication();
        //what the server manages here: imported for this client, or put there by a copy rule
        try
        {
            for (com.delcyon.capo.configuration.ConfigurationService.Rule rule : server.getConfigurationService().rulesFor(clientID))
            {
                managed.putIfAbsent(rule.path, rule);
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't read the rules for " + clientID, exception);
        }
        //the last look at its files with their packages
        try
        {
            com.delcyon.capo.integrity.PackageFiles packageFiles = server.getIntegrityService().getPackageFiles();
            lastLook = packageFiles.latest(clientID);
            if (lastLook != null && lastLook.problem.isEmpty())
            {
                looked = true;
                under = packageFiles.underPatterns(lastLook.under);
                lastLook.found.forEach(one -> found.put(one.path, one));
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't read " + clientID + "'s last look at its packages' files", exception);
        }
        try
        {
            configuration = server.getClientStatusService().getFileStates(clientID);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't read " + clientID + "'s configuration states", exception);
        }
        try
        {
            tracked = server.getIntegrityService().isTracked(clientID);
            for (Element change : server.getIntegrityService().getPendingChanges(clientID))
            {
                changes.computeIfAbsent(change.getAttribute("path"), path -> new java.util.ArrayList<Element>()).add(change);
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't read " + clientID + "'s integrity changes", exception);
        }
        try
        {
            com.delcyon.capo.conformance.ConformanceService.Results results = server.getConformanceService().getResults(clientID);
            if (results != null)
            {
                checked = true;
                for (com.delcyon.capo.conformance.ConformanceService.PolicyResult policy : results.policies)
                {
                    for (com.delcyon.capo.conformance.ConformanceService.TestResult test : policy.tests)
                    {
                        gather(test, test.checks);
                    }
                }
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't read " + clientID + "'s policy tests", exception);
        }
    }

    private void gather(com.delcyon.capo.conformance.ConformanceService.TestResult test, List<com.delcyon.capo.conformance.ConformanceService.CheckResult> found)
    {
        for (com.delcyon.capo.conformance.ConformanceService.CheckResult check : found)
        {
            if ("file".equals(check.kind) && check.target.isEmpty() == false)
            {
                List<String[]> here = checks.computeIfAbsent(check.target, path -> new java.util.ArrayList<String[]>());
                if (here.stream().noneMatch(one -> one[0].equals(test.title) && one[1].equals(check.result)))
                {
                    here.add(new String[] { test.title.isEmpty() ? test.name : test.title, check.result, check.what + (check.message.isEmpty() ? "" : ": " + check.message) });
                }
            }
            gather(test, check.parts);
        }
    }

    public WText configuration(com.delcyon.capo.configuration.ConfigurationService.Rule rule)
    {
        if (rule == null)
        {
            return styled("not managed", "#6c757d", "No copy rule or import puts this file here: configuration doesn't manage it");
        }
        String state = configuration.get(rule.name);
        if (state == null)
        {
            return styled("not checked", "#6c757d", "Managed, but not checked yet: the Configuration tab checks it");
        }
        String[] parts = state.split("\\|", 2);
        String flag = parts.length > 1 ? parts[1] : "";
        com.delcyon.capo.configuration.ConfigurationService.Status.State known;
        try
        {
            known = com.delcyon.capo.configuration.ConfigurationService.Status.State.valueOf(parts[0]);
        }
        catch (IllegalArgumentException other)
        {
            known = com.delcyon.capo.configuration.ConfigurationService.Status.State.unknown;
        }
        if (flag.equals("held"))
        {
            return styled("held here", "#8a6d3b", known.label + " - held: left alone here, as a local override");
        }
        if (known == com.delcyon.capo.configuration.ConfigurationService.Status.State.same)
        {
            return styled("\u2713 in place", "#3c763d", "Just as the library has it (filled in for this client), as last checked");
        }
        String side = "";
        try
        {
            side = flag.isEmpty() ? "" : com.delcyon.capo.configuration.ConfigurationService.Side.valueOf(flag).words;
        }
        catch (IllegalArgumentException other)
        {
            side = flag;
        }
        return styled("\u2260 " + known.label.toLowerCase() + (side.isEmpty() ? "" : ", " + side), known == com.delcyon.capo.configuration.ConfigurationService.Status.State.unknown ? "#6c757d" : "#a94442", "As last checked; the Configuration tab shows the difference and pushes or pulls it");
    }

    public WText integrity(String path)
    {
        List<Element> here = changes.get(path);
        if (here == null)
        {
            return tracked ? styled("\u2713 no changes", "#3c763d", "No change waiting to be approved since its integrity baseline (as of the last scan)") : styled("not tracked", "#6c757d", "Its client's integrity isn't tracked: the Integrity tab starts it");
        }
        List<String> kinds = new java.util.ArrayList<String>();
        for (Element change : here)
        {
            kinds.add(change.getAttribute("kind") + (change.getAttribute("attributes").isEmpty() ? "" : " (" + change.getAttribute("attributes") + ")"));
        }
        return styled("\u26a0 " + String.join(", ", kinds), "#a94442", "Changed since its integrity baseline, waiting to be approved: the Integrity tab (Open in Integrity, from the file) shows it");
    }

    public WText compliance(String path)
    {
        List<String[]> here = checks.get(path);
        if (here == null)
        {
            return styled("no tests", "#6c757d", "No compliance test of its client's policies looks at this file");
        }
        long failed = here.stream().filter(one -> one[1].equals("fail")).count();
        long errors = here.stream().filter(one -> one[1].equals("error")).count();
        String tip = String.join("\n", here.stream().map(one -> one[1] + ": " + one[0] + " - " + one[2]).toList());
        if (failed > 0)
        {
            return styled("\u2717 fails " + here.stream().filter(one -> one[1].equals("fail")).map(one -> one[0]).distinct().collect(java.util.stream.Collectors.joining(", ")), "#a94442", tip);
        }
        if (errors > 0)
        {
            return styled("? couldn't check", "#8a6d3b", tip);
        }
        return styled("\u2713 passes " + (here.size() == 1 ? here.get(0)[0] : here.size() + " checks"), "#3c763d", tip);
    }

    private WText styled(String text, String color, String tip)
    {
        WText shown = new WText(text, TextFormat.Plain);
        shown.setAttributeValue("style", "color: " + color + ";");
        if (tip.isEmpty() == false)
        {
            shown.setToolTip(tip);
        }
        return shown;
    }

    /** whether the last look at its files with their packages covered the directory */
    public boolean looksAt(String directory)
    {
        return looked && (under.isEmpty() || under.stream().anyMatch(pattern -> pattern.matcher(directory.replaceAll("/+$", "") + "/x").matches()));
    }

    /** the rule that manages the path here, or null */
    /** what the last look at its files with their packages found of path: null when it's as installed, or wasn't looked at */
    public com.delcyon.capo.integrity.PackageFiles.Found packageFound(String path)
    {
        return found.get(path);
    }

    /** whether the last look at its packages' files covered path */
    public boolean packageLooked(String path)
    {
        return looked && under.stream().anyMatch(pattern -> pattern.matcher(path).matches());
    }

    /** the compliance checks that look at path: {test, result, what was seen}; null when none do */
    public List<String[]> checksOf(String path)
    {
        return checks.get(path);
    }

    /** whether its client's integrity is tracked */
    public boolean isTracked()
    {
        return tracked;
    }

    public com.delcyon.capo.configuration.ConfigurationService.Rule managed(String path)
    {
        return managed.get(path);
    }

    /** "as installed", "changed from aide-0.14-7.el6", "from no package", "can't tell"; "" where it wasn't looked at */
    public WText packageCell(String path)
    {
        com.delcyon.capo.integrity.PackageFiles.Found one = found.get(path);
        WText text;
        if (one != null)
        {
            String first = one.packages.isEmpty() ? "" : one.packages.split(",")[0];
            switch (one.kind)
            {
                case differs:
                    text = new WText("\u2260 changed from " + first.replaceAll("-[^-]+-[^-]+\\.[^.]+$", "") + (one.config ? " (config)" : ""), TextFormat.Plain);
                    text.setAttributeValue("style", "color: " + (one.config ? "#8a6d3b" : "#a94442") + "; font-weight: 600;");
                    text.setToolTip(one.packages + ": " + one.why + (one.config ? " - its package calls it a config file, expected to be edited" : "") + "\nCompare > Files with its packages shows the difference");
                    break;
                case unpackaged:
                    text = new WText("from no package", TextFormat.Plain);
                    text.setAttributeValue("style", "color: #6c757d;");
                    text.setToolTip("No installed package has this file: it was made here");
                    break;
                default:
                    text = new WText("can't tell", TextFormat.Plain);
                    text.setAttributeValue("style", "color: #6c757d;");
                    text.setToolTip(one.why + (first.isEmpty() ? "" : " (" + one.packages + ")"));
                    break;
            }
            return text;
        }
        if (looked && under.stream().anyMatch(pattern -> pattern.matcher(path).matches()))
        {
            text = new WText("\u2713 as installed", TextFormat.Plain);
            text.setAttributeValue("style", "color: #3c763d;");
            text.setToolTip("Just as its package installed it (as of the last look)");
            return text;
        }
        return new WText("", TextFormat.Plain);
    }
}
