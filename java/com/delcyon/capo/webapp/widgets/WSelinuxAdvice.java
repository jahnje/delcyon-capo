package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.delcyon.capo.resources.SelinuxAdvice;
import com.delcyon.capo.resources.SelinuxService;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WButtonGroup;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WRadioButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * Narrower ways than an allow rule for each denial (Trace): each a row - what the denials are for, the ways to write
 * it, each marked tighter than what was asked, as asked, or wider (and what more it gives), the module's lines it takes
 * out, and the denials it stands for. Ticked, with a way chosen, it's what's added to the module in place of those
 * denials' rules.
 */
public class WSelinuxAdvice extends WContainerWidget implements HeadedTables, NavLinks
{
    private final Runnable changed;
    private final WText heading = new WText("", TextFormat.Plain);
    private final WText summary = new WText("", TextFormat.Plain);
    private final WContainerWidget links = new WContainerWidget();
    private final WContainerWidget box = new WContainerWidget();
    private final WTable table = headed();
    private final List<SelinuxAdvice.Suggestion> suggestions = new ArrayList<SelinuxAdvice.Suggestion>();
    /** the ticked, by key */
    private final Set<String> ticked = new LinkedHashSet<String>();
    /** the way chosen for each, by key: its choice's index */
    private final Map<String, Integer> chosen = new HashMap<String, Integer>();
    /** those whose denials are shown */
    private final Set<String> open = new LinkedHashSet<String>();
    private int kinds;
    private int uncovered;

    public WSelinuxAdvice(Runnable changed)
    {
        this.changed = changed;
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: 600; margin-top: 12px;");
        addWidget(heading);
        summary.setInline(false);
        summary.setAttributeValue("style", "font-size: 12px; color: #6c757d;");
        addWidget(summary);
        links.setAttributeValue("style", "font-size: 12px; margin: 2px 0 4px 0;");
        addWidget(links);
        box.setAttributeValue("style", "max-height: max(240px, calc(60vh - 200px)); overflow: auto; border: 1px solid #ddd;");
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        box.addWidget(table);
        addWidget(box);
        setHidden(true);
    }

    /** what was found for the traced denials (kinds: how many kinds of denial were looked at) */
    public void show(SelinuxAdvice.Advice advice, int kinds)
    {
        //what's ticked and chosen stays where it's found again
        Set<String> keys = new LinkedHashSet<String>();
        advice.suggestions.forEach(suggestion -> keys.add(key(suggestion)));
        ticked.retainAll(keys);
        chosen.keySet().retainAll(keys);
        open.retainAll(keys);
        suggestions.clear();
        suggestions.addAll(advice.suggestions);
        this.kinds = kinds;
        this.uncovered = advice.uncovered.size();
        draw();
    }

    /** nothing found, or asked: hidden */
    public void clear()
    {
        suggestions.clear();
        ticked.clear();
        chosen.clear();
        open.clear();
        setHidden(true);
    }

    /** couldn't be found: said, and nothing shown */
    public void failed(String why)
    {
        suggestions.clear();
        heading.setText("Narrower ways");
        summary.setText("Couldn't look for them: " + why);
        links.clear();
        table.clear();
        box.setHidden(true);
        setHidden(false);
    }

    /** the ways chosen for those ticked */
    public List<SelinuxAdvice.Choice> tickedChoices()
    {
        List<SelinuxAdvice.Choice> choices = new ArrayList<SelinuxAdvice.Choice>();
        for (SelinuxAdvice.Suggestion suggestion : suggestions)
        {
            if (ticked.contains(key(suggestion)) && suggestion.choices.isEmpty() == false)
            {
                choices.add(choice(suggestion));
            }
        }
        return choices;
    }

    /** what a ticked suggestion stands for a denial (its title), or null */
    public String coveredBy(SelinuxService.Denial denial)
    {
        for (SelinuxAdvice.Suggestion suggestion : suggestions)
        {
            if (ticked.contains(key(suggestion)) && suggestion.covers.stream().anyMatch(one -> one.key().equals(denial.key())))
            {
                return suggestion.title;
            }
        }
        return null;
    }

    /** nothing ticked (they've gone into the module) */
    public void untick()
    {
        ticked.clear();
        draw();
    }

    private String key(SelinuxAdvice.Suggestion suggestion)
    {
        return suggestion.domain + " " + suggestion.id;
    }

    private SelinuxAdvice.Choice choice(SelinuxAdvice.Suggestion suggestion)
    {
        int index = chosen.getOrDefault(key(suggestion), 0);
        return suggestion.choices.get(Math.min(index, suggestion.choices.size() - 1));
    }

    private void draw()
    {
        table.clear();
        links.clear();
        if (suggestions.isEmpty())
        {
            setHidden(true);
            return;
        }
        setHidden(false);
        box.setHidden(false);
        int covered = suggestions.stream().mapToInt(suggestion -> suggestion.covers.size()).sum();
        heading.setText("Narrower ways (" + suggestions.size() + ")");
        summary.setText(suggestions.size() + " way" + (suggestions.size() == 1 ? "" : "s") + " for " + covered + " of the " + kinds + " kinds of denial - a macro that says it, a program run in its own domain, not logging what's not needed, a type of its own" + (uncovered > 0 ? "; the other " + uncovered + " are in the tree below, as rules (or their macros)" : "") + ". Tick one (and pick how, where there's a choice) and it's added to the module in place of its denials' rules. tighter: less than the denials asked for; wider: more - says what.");
        links.addWidget(navLink("tick all but the wider", "Ticks each with a way that's tighter or as asked (that way chosen)", () -> {
            for (SelinuxAdvice.Suggestion suggestion : suggestions)
            {
                for (int index = 0; index < suggestion.choices.size(); index++)
                {
                    if (suggestion.choices.get(index).breadth.equals("wider") == false)
                    {
                        ticked.add(key(suggestion));
                        chosen.put(key(suggestion), index);
                        break;
                    }
                }
            }
            draw();
            changed.run();
        }));
        WText none = navLink("untick all", "Ticks none", () -> {
            ticked.clear();
            draw();
            changed.run();
        });
        none.setMargin(12, Side.Left);
        links.addWidget(none);
        header(table, "", "What it's for", "How (tighter / as asked / wider than the denials)");
        table.getColumnAt(1).setWidth(new eu.webtoolkit.jwt.WLength(40d, eu.webtoolkit.jwt.LengthUnit.Percentage));
        table.getColumnAt(2).setWidth(new eu.webtoolkit.jwt.WLength(58d, eu.webtoolkit.jwt.LengthUnit.Percentage));
        int row = 1;
        for (SelinuxAdvice.Suggestion suggestion : suggestions)
        {
            row(row++, suggestion);
        }
    }

    private void row(int row, SelinuxAdvice.Suggestion suggestion)
    {
        String key = key(suggestion);
        WCheckBox tick = new WCheckBox();
        tick.setChecked(ticked.contains(key));
        eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
            if (tick.isChecked())
            {
                ticked.add(key);
            }
            else
            {
                ticked.remove(key);
            }
            changed.run();
        };
        tick.checked().addListener(this, toggled);
        tick.unChecked().addListener(this, toggled);
        table.getElementAt(row, 0).addWidget(tick);
        //what it's for: the title, the commands, the denials it stands for, why
        WContainerWidget what = table.getElementAt(row, 1);
        WText title = new WText(suggestion.title, TextFormat.Plain);
        title.setAttributeValue("style", "font-weight: 600;");
        what.addWidget(title);
        WText by = new WText((suggestion.from.equals("program") ? "found on the machine" : "the library's advice") + " - " + suggestion.domain + ", " + String.join(", ", suggestion.commands()), TextFormat.Plain);
        by.setInline(false);
        by.setAttributeValue("style", "font-size: 12px; color: #6c757d;");
        what.addWidget(by);
        boolean shown = open.contains(key);
        WText toggle = navLink((shown ? "\u2013 " : "+ ") + suggestion.covers.size() + " kind" + (suggestion.covers.size() == 1 ? "" : "s") + " of denial, " + suggestion.times() + " time" + (suggestion.times() == 1 ? "" : "s"), "The denials it stands for", () -> {
            if (open.remove(key) == false)
            {
                open.add(key);
            }
            draw();
        });
        toggle.setAttributeValue("style", "font-size: 12px;");
        what.addWidget(toggle);
        if (shown)
        {
            for (SelinuxService.Denial denial : suggestion.covers)
            {
                WText one = new WText(denial.describe() + (denial.command.isEmpty() ? "" : " - " + denial.command) + (denial.path.isEmpty() ? "" : " " + denial.path) + " (" + denial.count + "\u00d7)", TextFormat.Plain);
                one.setInline(false);
                one.setAttributeValue("style", "font-family: monospace; font-size: 11px; margin-left: 12px; overflow-wrap: anywhere;");
                what.addWidget(one);
            }
        }
        WText why = new WText(suggestion.why, TextFormat.Plain);
        why.setInline(false);
        why.setAttributeValue("style", "font-size: 12px; color: #555; margin-top: 2px;");
        what.addWidget(why);
        //how: each way, chosen by a radio button where there's more than one
        WContainerWidget how = table.getElementAt(row, 2);
        WButtonGroup group = new WButtonGroup();
        int current = chosen.getOrDefault(key, 0);
        for (int index = 0; index < suggestion.choices.size(); index++)
        {
            SelinuxAdvice.Choice choice = suggestion.choices.get(index);
            WContainerWidget way = new WContainerWidget();
            way.setAttributeValue("style", "margin-bottom: 4px;" + (suggestion.choices.size() > 1 && index != current ? " opacity: 0.6;" : ""));
            if (suggestion.choices.size() > 1)
            {
                WRadioButton pick = new WRadioButton(choice.label);
                group.addButton(pick, index);
                pick.setChecked(index == current);
                int picked = index;
                pick.checked().addListener(this, () -> {
                    chosen.put(key, picked);
                    ticked.add(key);
                    draw();
                    changed.run();
                });
                way.addWidget(pick);
            }
            else if (choice.label.isEmpty() == false && (choice.lines.size() != 1 || choice.lines.get(0).equals(choice.label) == false && choice.lines.get(0).startsWith(choice.label + "(") == false))
            {
                WText label = new WText(choice.label, TextFormat.Plain);
                label.setMargin(6, Side.Right);
                way.addWidget(label);
            }
            way.addWidget(badge(choice.breadth));
            for (String line : choice.lines)
            {
                WText text = new WText(line, TextFormat.Plain);
                text.setInline(false);
                text.setAttributeValue("style", "font-family: monospace; font-size: 12px; margin-left: 12px; overflow-wrap: anywhere;");
                way.addWidget(text);
            }
            if (choice.lines.isEmpty())
            {
                WText nothing = new WText("(adds nothing)", TextFormat.Plain);
                nothing.setInline(false);
                nothing.setAttributeValue("style", "font-size: 12px; margin-left: 12px; color: #6c757d;");
                way.addWidget(nothing);
            }
            for (String line : choice.replaced)
            {
                WText out = new WText("takes out: " + line, TextFormat.Plain);
                out.setInline(false);
                out.setAttributeValue("style", "font-family: monospace; font-size: 12px; margin-left: 12px; color: #a94442; overflow-wrap: anywhere;");
                way.addWidget(out);
            }
            if (choice.grants.isEmpty() == false)
            {
                WText grants = new WText(choice.grants, TextFormat.Plain);
                grants.setInline(false);
                grants.setAttributeValue("style", "font-size: 12px; color: #555; margin-left: 12px;");
                way.addWidget(grants);
            }
            how.addWidget(way);
        }
        cells(table, row, 3);
    }

    /** tighter, as asked, wider: green, grey, amber */
    private WText badge(String breadth)
    {
        Map<String, String[]> looks = new LinkedHashMap<String, String[]>();
        looks.put("tighter", new String[] { "tighter", "#dff0d8", "#3c763d" });
        looks.put("as-asked", new String[] { "as asked", "#eeeeee", "#555555" });
        looks.put("wider", new String[] { "wider", "#fcf8e3", "#8a6d3b" });
        String[] look = looks.getOrDefault(breadth, new String[] { breadth, "#eeeeee", "#555555" });
        WText badge = new WText(look[0], TextFormat.Plain);
        badge.setAttributeValue("style", "font-size: 11px; padding: 0 5px; border-radius: 3px; background: " + look[1] + "; color: " + look[2] + "; white-space: nowrap;");
        return badge;
    }
}
