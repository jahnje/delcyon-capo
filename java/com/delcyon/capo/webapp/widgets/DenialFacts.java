package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.delcyon.capo.resources.SelinuxAdvice;
import com.delcyon.capo.resources.SelinuxService;

/**
 * What's known of a machine's denials while a module is worked on, shared by its Trace and Denials: what audit2why said
 * of each, the macros that would allow it, the narrower ways found, and what's been added to the module for it (not saved
 * yet). Its status - allowed now, added, a narrower way, needs a decision - comes from these.
 */
public class DenialFacts
{
    /** what audit2why said, by the denial's key */
    public final Map<String, SelinuxService.Why> whys = new HashMap<String, SelinuxService.Why>();
    /** the macros that would allow each, closest first, by key */
    public final Map<String, List<SelinuxService.Macro>> macros = new HashMap<String, List<SelinuxService.Macro>>();
    /** the denials macros were looked for, by key: "" or why they couldn't be */
    public final Map<String, String> macrosSearched = new HashMap<String, String>();
    /** each interface's summary, by name */
    public final Map<String, SelinuxService.Interface> interfaces = new HashMap<String, SelinuxService.Interface>();
    /** the narrower ways found, by the domain they're for and their id */
    public final Map<String, SelinuxAdvice.Suggestion> suggestions = new LinkedHashMap<String, SelinuxAdvice.Suggestion>();
    /** the way chosen in each, by its key */
    public final Map<String, Integer> chosen = new HashMap<String, Integer>();
    /** what's been added to the module for a denial (not saved yet), by key: how - "a rule", "not logged", a macro, a narrower way */
    public final Map<String, String> added = new HashMap<String, String>();

    /** another machine, or another module */
    public void clear()
    {
        whys.clear();
        macros.clear();
        macrosSearched.clear();
        suggestions.clear();
        chosen.clear();
        added.clear();
    }

    /** the narrower ways found for denials, in place of those found before for the same domains */
    public void suggested(SelinuxAdvice.Advice advice)
    {
        java.util.Set<String> domains = new java.util.HashSet<String>();
        advice.suggestions.forEach(one -> domains.add(one.domain));
        advice.uncovered.forEach(one -> domains.add(one.source));
        suggestions.values().removeIf(one -> domains.contains(one.domain));
        advice.suggestions.forEach(one -> suggestions.put(key(one), one));
    }

    public String key(SelinuxAdvice.Suggestion suggestion)
    {
        return suggestion.domain + " " + suggestion.id;
    }

    /** the narrower way covering a denial, or null */
    public SelinuxAdvice.Suggestion suggestionFor(SelinuxService.Denial denial)
    {
        for (SelinuxAdvice.Suggestion suggestion : suggestions.values())
        {
            if (suggestion.covers.stream().anyMatch(one -> one.key().equals(denial.key())))
            {
                return suggestion;
            }
        }
        return null;
    }

    /** the way chosen for a narrower way: its first tighter one, till another's picked */
    public int chosenIndex(SelinuxAdvice.Suggestion suggestion)
    {
        Integer picked = chosen.get(key(suggestion));
        if (picked != null)
        {
            return Math.max(0, Math.min(picked, suggestion.choices.size() - 1));
        }
        for (int index = 0; index < suggestion.choices.size(); index++)
        {
            if (suggestion.choices.get(index).breadth.equals("tighter"))
            {
                return index;
            }
        }
        return 0;
    }

    public SelinuxAdvice.Choice choice(SelinuxAdvice.Suggestion suggestion)
    {
        return suggestion.choices.get(chosenIndex(suggestion));
    }

    /** allowed now (audit2why) */
    public boolean allowed(SelinuxService.Denial denial)
    {
        SelinuxService.Why why = whys.get(denial.key());
        return why != null && why.state.equals("allowed");
    }

    /** not logged now: a dontaudit rule in the policy (it was denied before that was installed) */
    public boolean quiet(SelinuxService.Denial denial)
    {
        SelinuxService.Why why = whys.get(denial.key());
        return why != null && why.said.toLowerCase().contains("dontaudit");
    }

    /** nothing to decide: allowed now, not logged now, or something's been added for it */
    public boolean decided(SelinuxService.Denial denial)
    {
        return allowed(denial) || quiet(denial) || added.containsKey(denial.key());
    }

    /** what audit2why said, in plain words */
    public String why(SelinuxService.Denial denial)
    {
        SelinuxService.Why why = whys.get(denial.key());
        if (why == null)
        {
            return "\u2026";
        }
        if (quiet(denial))
        {
            return "the policy doesn't log it now (a dontaudit rule) - it was denied before that was installed";
        }
        return switch (why.state)
        {
            case "boolean" -> "the boolean " + why.booleanName + " would allow it";
            case "missing" -> "no rule allows it";
            case "allowed" -> "a rule allows it now";
            default -> why.said;
        };
    }

    /** its status: what it says, its background and its colour */
    public String[] status(SelinuxService.Denial denial)
    {
        if (allowed(denial))
        {
            return new String[] { "allowed now", "#dff0d8", "#3c763d" };
        }
        if (added.containsKey(denial.key()))
        {
            return new String[] { "added: " + added.get(denial.key()), "#d9edf7", "#31708f" };
        }
        if (quiet(denial))
        {
            return new String[] { "not logged now", "#dff0d8", "#3c763d" };
        }
        SelinuxService.Why why = whys.get(denial.key());
        if (why != null && why.state.equals("boolean"))
        {
            return new String[] { "a boolean allows it", "#fcf8e3", "#8a6d3b" };
        }
        if (suggestionFor(denial) != null)
        {
            return new String[] { "needs a decision - a narrower way", "#fcf8e3", "#8a6d3b" };
        }
        return new String[] { "needs a decision", "#f2dede", "#a94442" };
    }

    /** several denials' status, said once: "3 need a decision, 2 added" */
    public String[] status(List<SelinuxService.Denial> denials)
    {
        Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
        for (SelinuxService.Denial denial : denials)
        {
            counts.merge(allowed(denial) ? "allowed now" : quiet(denial) ? "not logged now" : added.containsKey(denial.key()) ? "added" : "need a decision", 1, Integer::sum);
        }
        List<String> parts = new ArrayList<String>();
        counts.forEach((what, count) -> parts.add(count + " " + (what.equals("need a decision") && count == 1 ? "needs a decision" : what)));
        if (denials.size() == 1)
        {
            return status(denials.get(0));
        }
        boolean open = counts.containsKey("need a decision");
        boolean allAllowed = counts.keySet().stream().allMatch(what -> what.equals("allowed now") || what.equals("not logged now"));
        return new String[] { String.join(", ", parts), open ? "#f2dede" : allAllowed ? "#dff0d8" : "#d9edf7", open ? "#a94442" : allAllowed ? "#3c763d" : "#31708f" };
    }
}
