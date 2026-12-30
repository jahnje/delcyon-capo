package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resources.PolicyModule;
import com.delcyon.capo.resources.SelinuxAdvice;
import com.delcyon.capo.resources.SelinuxService;
import com.delcyon.capo.resources.SelinuxTrace;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WButtonGroup;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WRadioButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * The details of what's selected in Trace's tree or the Denials list, below it: the denials (each one's path, how often,
 * its status), why each was denied, the narrower way that covers them (its ways, tighter / as asked / wider), the
 * macros that would allow them, and what to do - each goes straight into the module (not saved till Save).
 */
public class WDenialDetails extends WContainerWidget implements ClientNames, HeadedTables, NavLinks, Chips, PressTwice
{
    private final WModuleWorkspace workspace;
    private final DenialFacts facts;
    private final Supplier<String> client;
    /** the master: drawn again after anything's added */
    private final Runnable changed;
    private final WText title = new WText("", TextFormat.Plain);
    private final WText message = new WText("", TextFormat.Plain);
    private final WContainerWidget body = new WContainerWidget();
    /** a form (a start domain, a label) opened here */
    private final WContainerWidget forms = new WContainerWidget();
    private final WText definition = new WText("", TextFormat.Plain);
    private final WPushButton busyButton = new WPushButton("");
    private final BusyButtons busy = new BusyButtons(text -> say(text, "#8a6d3b"));
    /** what was shown when something was last added for it */
    private String addedFor;
    /** what's shown, to show it again */
    private Runnable again = () -> {
    };

    public WDenialDetails(WModuleWorkspace workspace, DenialFacts facts, Supplier<String> client, Runnable changed)
    {
        this.workspace = workspace;
        this.facts = facts;
        this.client = client;
        this.changed = changed;
        setAttributeValue("style", "border: 1px solid #ccc; border-top: 3px solid #337ab7; padding: 8px 12px; margin-top: 8px; background: #fcfcfd;");
        title.setInline(false);
        title.setAttributeValue("style", "font-weight: bold; font-size: 15px;");
        addWidget(title);
        message.setInline(false);
        addWidget(message);
        addWidget(forms);
        addWidget(body);
        definition.setInline(false);
        definition.setHidden(true);
        definition.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; max-height: 260px; overflow: auto; background: white; border: 1px solid #e3e3e3; padding: 4px 8px; margin-top: 6px;");
        addWidget(definition);
        busyButton.setHidden(true);
        addWidget(busyButton);
        nothing("Pick something above: its details and what can be done with it show here.");
    }

    private SelinuxService selinux()
    {
        return ((CapoServer) CapoApplication.getApplication()).getSelinuxService();
    }

    /** nothing picked */
    public void nothing(String hint)
    {
        again = () -> nothing(hint);
        title.setText("Details");
        body.clear();
        forms.clear();
        definition.setHidden(true);
        message.setText("");
        body.addWidget(grey(hint));
    }

    /** shown again as it is (what's known of it has changed) */
    public void redraw()
    {
        again.run();
    }

    // ===================================== a process =====================================

    /** a process (or the program a unit starts): how it got its domain, what's wrong, its denials */
    public void showProcess(SelinuxTrace.Step step, SelinuxTrace.Trace trace)
    {
        again = () -> showProcess(step, trace);
        title.setText(step.what + (step.pid.isEmpty() ? "" : " (pid " + step.pid + ")"));
        body.clear();
        definition.setHidden(true);
        WTable facts = new WTable();
        facts.setAttributeValue("style", "font-size: 13px; margin: 4px 0;");
        int row = 0;
        row = fact(facts, row, "Domain", step.depth == 1 ? "labeled " + step.domain : step.domain);
        row = fact(facts, row, "How it got there", step.how);
        if (step.problem.isEmpty() == false)
        {
            row = fact(facts, row, "What's wrong", step.problem);
        }
        if (step.denials.isEmpty() == false)
        {
            fact(facts, row, "Denials", step.denialKinds + " kinds, " + step.denialTimes + " times - " + this.facts.status(step.denials)[0] + " (open it with + in the tree, and pick one)");
        }
        body.addWidget(facts);
        WContainerWidget actions = actionBar();
        if (step.depth == 1)
        {
            String domain = trace.domains.isEmpty() ? "" : trace.domains.iterator().next();
            actions.addWidget(actionLink("Start it in a domain\u2026", "The domain " + step.what + " starts in: its entry type, and the way in (a form below)", () -> workspace.openStart(step.what, domain, step.domain.endsWith("_exec_t") ? step.domain : "", "", false, step.domain, forms)));
        }
        if (step.relabel.isEmpty() == false)
        {
            WPushButton relabel = new WPushButton("Put the label right: " + step.relabel);
            relabel.setToolTip("restorecon -v " + step.relabel + ": labeled as the policy says - the service gets its domain at its next start - press it twice");
            relabel.clicked().addListener(this, () -> relabel(relabel, step.relabel));
            actions.addWidget(relabel);
        }
        if (actions.getCount() > 0)
        {
            body.addWidget(actions);
        }
    }

    private int fact(WTable table, int row, String label, String value)
    {
        WText name = new WText(label, TextFormat.Plain);
        name.setAttributeValue("style", "color: #6c757d; padding-right: 12px; white-space: nowrap;");
        table.getElementAt(row, 0).addWidget(name);
        table.getElementAt(row, 1).addWidget(new WText(value, TextFormat.Plain));
        table.getElementAt(row, 0).setAttributeValue("style", "vertical-align: top; padding: 2px 0;");
        table.getElementAt(row, 1).setAttributeValue("style", "vertical-align: top; padding: 2px 0;");
        return row + 1;
    }

    // ===================================== denials =====================================

    /** denials (one, or a group of one kind): each, why, a narrower way, macros, and what to do */
    public void showDenials(String heading, List<SelinuxService.Denial> denials)
    {
        again = () -> showDenials(heading, denials);
        title.setText(heading);
        body.clear();
        explain(denials);
        //each: what, its path, the command, how often, its status
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "max-height: 220px; overflow: auto; border: 1px solid #ddd; margin: 6px 0;");
        WTable table = headed();
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        header(table, "Denied", "Path", "Command", "Times", "Status", "Why");
        int row = 1;
        for (SelinuxService.Denial denial : denials)
        {
            WText what = new WText((denial.target.equals(denial.source) ? "self" : denial.target) + ":" + denial.targetClass + " { " + denial.permissions + " }", TextFormat.Plain);
            what.setAttributeValue("style", "font-family: monospace; font-size: 12px;");
            table.getElementAt(row, 0).addWidget(what);
            WText path = new WText(denial.path, TextFormat.Plain);
            path.setAttributeValue("style", "overflow-wrap: anywhere;");
            table.getElementAt(row, 1).addWidget(path);
            table.getElementAt(row, 2).addWidget(new WText(denial.command, TextFormat.Plain));
            table.getElementAt(row, 3).addWidget(new WText(denial.count + "", TextFormat.Plain));
            table.getElementAt(row, 4).addWidget(chip(facts.status(denial)));
            String careful = new SelinuxTrace().caution(denial);
            WText said = new WText(facts.why(denial), TextFormat.Plain);
            said.setAttributeValue("style", "font-size: 12px; color: #555;");
            table.getElementAt(row, 5).addWidget(said);
            if (careful.isEmpty() == false)
            {
                WText carefulText = new WText(" - careful: " + careful, TextFormat.Plain);
                carefulText.setAttributeValue("style", "font-size: 12px; color: #a94442;");
                table.getElementAt(row, 5).addWidget(carefulText);
            }
            cells(table, row, 6);
            row++;
        }
        box.addWidget(table);
        body.addWidget(box);
        List<SelinuxService.Denial> open = denials.stream().filter(denial -> facts.decided(denial) == false).toList();
        //a narrower way covering them
        Map<String, SelinuxAdvice.Suggestion> ways = new LinkedHashMap<String, SelinuxAdvice.Suggestion>();
        for (SelinuxService.Denial denial : denials)
        {
            SelinuxAdvice.Suggestion suggestion = facts.suggestionFor(denial);
            if (suggestion != null)
            {
                ways.putIfAbsent(facts.key(suggestion), suggestion);
            }
        }
        for (SelinuxAdvice.Suggestion suggestion : ways.values())
        {
            body.addWidget(way(suggestion, false));
        }
        body.addWidget(macroSection(denials));
        //what else: as asked, not logged, a label, a domain
        body.addWidget(section("Or write it yourself", null));
        WContainerWidget actions = actionBar();
        WPushButton allow = new WPushButton("Allow as asked (" + open.size() + ")");
        allow.setToolTip("An allow rule for each one that needs a decision: just what it was denied");
        allow.setDisabled(open.isEmpty());
        allow.clicked().addListener(this, () -> addRules(open, false));
        actions.addWidget(allow);
        actions.addWidget(badge("as-asked"));
        WPushButton quiet = new WPushButton("Don't log it (" + open.size() + ")");
        quiet.setToolTip("dontaudit: still not allowed, and not logged - for what a program tries and does fine without. Once the domain is enforced, these don't show (semodule -DB shows them till semodule -B)");
        quiet.setDisabled(open.isEmpty());
        quiet.setMargin(12, Side.Left);
        quiet.clicked().addListener(this, () -> addRules(open, true));
        actions.addWidget(quiet);
        actions.addWidget(badge("tighter"));
        SelinuxService.Denial first = denials.isEmpty() ? null : denials.get(0);
        if (first != null && SelinuxTrace.CATCH_ALL.containsKey(first.target) && first.permissions.contains("execute_no_trans") == false)
        {
            String[] parts = first.path.split("/");
            String pattern = first.path.startsWith("/") ? (parts.length > 3 ? "/" + parts[1] + "/" + parts[2] + "(/.*)?" : first.path) : "";
            String type = first.source.replaceAll("_.*$", "") + "_" + first.target;
            WText label = actionLink("Label its path\u2026", "Give " + (pattern.isEmpty() ? "its path" : pattern) + " a type of its own (an .fc line) in place of " + first.target + ": rules on " + first.target + " move to it", () -> workspace.openLabel(pattern, "", type, first.target, forms));
            label.setMargin(16, Side.Left);
            actions.addWidget(label);
        }
        if (first != null && first.permissions.contains("execute_no_trans") && first.path.startsWith("/"))
        {
            boolean existing = first.target.endsWith("_exec_t") && first.target.equals("bin_t") == false;
            String base = first.path.substring(first.path.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9]+", "_").toLowerCase();
            String suggested = existing ? first.target.substring(0, first.target.length() - "_exec_t".length()) + "_t" : first.source.replaceAll("_t$", "") + "_" + base + "_t";
            WText domain = actionLink("Give it a domain\u2026", "Start " + first.path + " in a domain of its own when " + first.source + " runs it", () -> workspace.openStart(first.path, suggested, existing ? first.target : "", first.source, existing == false, first.target, forms));
            domain.setMargin(16, Side.Left);
            actions.addWidget(domain);
        }
        body.addWidget(actions);
    }

    /** a narrower way, as a whole: its denials, why, its ways (tighter / as asked / wider) and Use this way */
    public void showWay(SelinuxAdvice.Suggestion suggestion)
    {
        again = () -> showWay(suggestion);
        title.setText(suggestion.title);
        body.clear();
        explain(suggestion.covers);
        body.addWidget(way(suggestion, true));
    }

    /** a narrower way's box: why, its ways to pick from, and Use this way */
    private WContainerWidget way(SelinuxAdvice.Suggestion suggestion, boolean withDenials)
    {
        WContainerWidget box = new WContainerWidget();
        box.addWidget(section("A narrower way: " + suggestion.title, null));
        WText by = grey((suggestion.from.equals("program") ? "found on the machine" : "the library's advice (selinux/_advice.xml)") + " - " + suggestion.covers.size() + " kind" + (suggestion.covers.size() == 1 ? "" : "s") + " of denial by " + String.join(", ", suggestion.commands()));
        box.addWidget(by);
        WText why = new WText(suggestion.why, TextFormat.Plain);
        why.setInline(false);
        why.setAttributeValue("style", "margin: 2px 0 6px 0;");
        box.addWidget(why);
        if (withDenials)
        {
            WContainerWidget list = new WContainerWidget();
            list.setAttributeValue("style", "max-height: 160px; overflow: auto; border: 1px solid #ddd; padding: 2px 6px; margin-bottom: 6px;");
            for (SelinuxService.Denial denial : suggestion.covers)
            {
                WContainerWidget one = new WContainerWidget();
                WText text = new WText(denial.describe() + (denial.command.isEmpty() ? "" : " - " + denial.command) + (denial.path.isEmpty() ? "" : " " + denial.path) + " (" + denial.count + "\u00d7) ", TextFormat.Plain);
                text.setAttributeValue("style", "font-family: monospace; font-size: 12px; overflow-wrap: anywhere;");
                one.addWidget(text);
                one.addWidget(chip(facts.status(denial)));
                list.addWidget(one);
            }
            box.addWidget(list);
        }
        String key = facts.key(suggestion);
        int current = facts.chosenIndex(suggestion);
        WButtonGroup group = new WButtonGroup();
        for (int index = 0; index < suggestion.choices.size(); index++)
        {
            SelinuxAdvice.Choice choice = suggestion.choices.get(index);
            WContainerWidget way = new WContainerWidget();
            way.setAttributeValue("style", "margin: 2px 0 6px 0;" + (index == current ? "" : " opacity: 0.65;"));
            if (suggestion.choices.size() > 1)
            {
                WRadioButton pick = new WRadioButton(choice.label);
                group.addButton(pick, index);
                pick.setChecked(index == current);
                int picked = index;
                pick.checked().addListener(this, () -> {
                    facts.chosen.put(key, picked);
                    redraw();
                });
                way.addWidget(pick);
            }
            else
            {
                WText label = new WText(choice.label, TextFormat.Plain);
                label.setMargin(6, Side.Right);
                way.addWidget(label);
            }
            way.addWidget(badge(choice.breadth));
            for (String line : choice.lines)
            {
                way.addWidget(code(line, ""));
            }
            for (String line : choice.replaced)
            {
                way.addWidget(code("takes out: " + line, "color: #a94442;"));
            }
            if (choice.grants.isEmpty() == false)
            {
                WText grants = new WText(choice.grants, TextFormat.Plain);
                grants.setInline(false);
                grants.setAttributeValue("style", "font-size: 12px; color: #555; margin-left: 16px;");
                way.addWidget(grants);
            }
            box.addWidget(way);
        }
        boolean done = suggestion.covers.stream().allMatch(facts::decided);
        boolean added = suggestion.covers.stream().anyMatch(denial -> facts.added.containsKey(denial.key()));
        WPushButton use = new WPushButton(done ? (added ? "Added" : "Nothing to decide") : "Use this way");
        use.addStyleClass("btn-primary");
        use.setDisabled(done);
        use.setToolTip("Put the way picked into " + moduleName() + " (not saved till Save)");
        use.clicked().addListener(this, () -> useWay(suggestion));
        box.addWidget(use);
        return box;
    }

    private void useWay(SelinuxAdvice.Suggestion suggestion)
    {
        SelinuxAdvice.Choice choice = facts.choice(suggestion);
        PolicyModule.Change change = new PolicyModule.Change();
        change.calls.addAll(choice.change.calls);
        change.rules.addAll(choice.change.rules);
        change.types.addAll(choice.change.types);
        PolicyModule module = workspace.module();
        if (module != null)
        {
            module.statements().stream().filter(statement -> choice.replaced.contains(statement.text.trim())).forEach(statement -> change.removeTe.add(statement.line));
        }
        if (apply(change, suggestion.covers, "the narrower way (" + choice.breadth.replace('-', ' ') + ")"))
        {
            say("Added to " + moduleName() + ": " + suggestion.title + " - " + choice.label + ". Not saved yet: Save to library keeps it.", "#3c763d");
        }
    }

    // ===================================== macros =====================================

    private WContainerWidget macroSection(List<SelinuxService.Denial> denials)
    {
        WContainerWidget box = new WContainerWidget();
        box.addWidget(section("Macros (the reference policy's interfaces)", null));
        List<SelinuxService.Denial> asked = denials.stream().filter(denial -> facts.allowed(denial) == false).toList();
        boolean searched = asked.stream().allMatch(denial -> facts.macrosSearched.containsKey(denial.key()));
        if (searched == false)
        {
            WPushButton find = new WPushButton("Find macros");
            find.setToolTip("The interfaces that would allow these, as audit2allow -R matches them: one macro can say many rules");
            find.clicked().addListener(this, () -> findMacros(asked, find));
            box.addWidget(find);
            return box;
        }
        String problem = asked.stream().map(denial -> facts.macrosSearched.get(denial.key())).filter(one -> one != null && one.isEmpty() == false).findFirst().orElse("");
        if (problem.isEmpty() == false)
        {
            box.addWidget(grey("Macros can't be found here: " + problem));
            return box;
        }
        //each macro, with the denials it covers: the most first
        Map<String, List<SelinuxService.Denial>> covers = new LinkedHashMap<String, List<SelinuxService.Denial>>();
        Map<String, SelinuxService.Macro> byCall = new LinkedHashMap<String, SelinuxService.Macro>();
        for (SelinuxService.Denial denial : asked)
        {
            for (SelinuxService.Macro macro : facts.macros.getOrDefault(denial.key(), List.of()))
            {
                covers.computeIfAbsent(macro.call, call -> new ArrayList<SelinuxService.Denial>()).add(denial);
                byCall.merge(macro.call, macro, (one, other) -> one.distance <= other.distance ? one : other);
            }
        }
        if (covers.isEmpty())
        {
            box.addWidget(grey("No macro covers these: write them yourself, below."));
            return box;
        }
        List<String> calls = new ArrayList<String>(covers.keySet());
        calls.sort((one, other) -> covers.get(one).size() != covers.get(other).size() ? Integer.compare(covers.get(other).size(), covers.get(one).size()) : Integer.compare(byCall.get(one).distance, byCall.get(other).distance));
        WTable table = headed();
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px; margin-bottom: 6px;");
        header(table, "Macro", "What it's for", "Covers", "", "");
        int row = 1;
        for (String call : calls.subList(0, Math.min(8, calls.size())))
        {
            SelinuxService.Macro macro = byCall.get(call);
            List<SelinuxService.Denial> its = covers.get(call);
            table.getElementAt(row, 0).addWidget(code(call, "margin-left: 0;"));
            SelinuxService.Interface known = facts.interfaces.get(macro.name());
            table.getElementAt(row, 1).addWidget(new WText(known == null ? "" : known.summary, TextFormat.Plain));
            table.getElementAt(row, 2).addWidget(new WText(its.size() + " of " + asked.size(), TextFormat.Plain));
            table.getElementAt(row, 3).addWidget(badge(macro.broad ? "wider" : macro.distance == 0 ? "as-asked" : "wider"));
            String careful = selinux().caution(macro);
            if (careful.isEmpty() == false)
            {
                WText carefulText = new WText(" careful: " + careful, TextFormat.Plain);
                carefulText.setAttributeValue("style", "font-size: 12px; color: #a94442;");
                table.getElementAt(row, 3).addWidget(carefulText);
            }
            WText grants = actionLink("what it grants", "The interface as it's written: its comment and its body", () -> showDefinition(macro.name()));
            grants.setMargin(8, Side.Right);
            table.getElementAt(row, 4).addWidget(grants);
            boolean done = its.stream().allMatch(facts::decided);
            WPushButton use = new WPushButton(done ? (its.stream().anyMatch(denial -> facts.added.containsKey(denial.key())) ? "Added" : "Nothing to decide") : "Use this macro");
            use.setDisabled(done);
            use.clicked().addListener(this, () -> {
                PolicyModule.Change change = new PolicyModule.Change();
                change.calls.add(call);
                if (apply(change, its, "macro " + macro.name()))
                {
                    say("Added " + call + " to " + moduleName() + ". Not saved yet: Save to library keeps it.", "#3c763d");
                }
            });
            table.getElementAt(row, 4).addWidget(use);
            cells(table, row, 5);
            row++;
        }
        box.addWidget(table);
        return box;
    }

    private void findMacros(List<SelinuxService.Denial> asking, WPushButton button)
    {
        String clientID = client.get();
        busy.run(button, "Finding macros for " + asking.size() + " kind" + (asking.size() == 1 ? "" : "s") + " of denial (audit2allow -R's matching)", () -> {
            if (facts.interfaces.isEmpty())
            {
                try
                {
                    selinux().interfaces(clientID).forEach(one -> facts.interfaces.put(one.name, one));
                }
                catch (Exception exception)
                {
                    //summaries aren't shown
                }
            }
            return selinux().macros(clientID, asking);
        }, (SelinuxService.Macros found) -> {
            facts.macros.putAll(found.byDenial);
            asking.forEach(denial -> facts.macrosSearched.put(denial.key(), found.problem));
            say(found.note, "#8a6d3b");
            redraw();
        }, exception -> say("Couldn't find macros: " + exception.getMessage(), "#a94442"));
    }

    private void showDefinition(String name)
    {
        try
        {
            definition.setText(selinux().interfaceDefinition(client.get(), name));
            definition.setHidden(false);
        }
        catch (Exception exception)
        {
            say("Couldn't read " + name + ": " + exception.getMessage(), "#a94442");
        }
    }

    // ===================================== putting it in the module =====================================

    /** each undecided denial as an allow rule, or a dontaudit */
    private void addRules(List<SelinuxService.Denial> denials, boolean quiet)
    {
        PolicyModule.Change change = new PolicyModule.Change();
        for (SelinuxService.Denial denial : denials)
        {
            PolicyModule.Allow rule = new PolicyModule.Allow(denial.source, denial.target, denial.targetClass, List.of(denial.permissions.split("\\s+")));
            rule.dontaudit = quiet;
            change.rules.add(rule);
        }
        if (apply(change, denials, quiet ? "not logged" : "a rule"))
        {
            say("Added to " + moduleName() + ": " + denials.size() + (quiet ? " dontaudit" : " allow") + " rule" + (denials.size() == 1 ? "" : "s") + ". Not saved yet: Save to library keeps it.", "#3c763d");
        }
    }

    /** the change into the module; its denials marked added - false, said why, when it couldn't be */
    private boolean apply(PolicyModule.Change change, List<SelinuxService.Denial> denials, String how)
    {
        if (workspace.isOpen() == false)
        {
            say("Open a module first.", "#a94442");
            return false;
        }
        String forWhat = title.getText().toString();
        try
        {
            PolicyModule.Changed done = workspace.apply(change);
            denials.stream().filter(denial -> facts.allowed(denial) == false).forEach(denial -> facts.added.put(denial.key(), how));
            redraw();
            changed.run();
            addedFor = forWhat;
            if (done.notes.isEmpty() == false)
            {
                WText notes = grey(String.join("; ", done.notes));
                body.addWidget(notes);
            }
            return true;
        }
        catch (Exception exception)
        {
            String said = exception.getMessage() == null ? "" : exception.getMessage();
            if (said.contains("already"))
            {
                //nothing new: the module has it - these were denied before it was installed, or it isn't yet
                denials.stream().filter(denial -> facts.allowed(denial) == false).forEach(denial -> facts.added.put(denial.key(), "in the module already"));
                redraw();
                changed.run();
                say("It's in " + moduleName() + " already (" + said + "). If it's installed, these were denied before: trace since it was installed.", "#8a6d3b");
                return false;
            }
            say("Couldn't add it: " + said, "#a94442");
            return false;
        }
    }

    /** audit2why on those not asked about yet */
    private void explain(List<SelinuxService.Denial> denials)
    {
        List<SelinuxService.Denial> asking = denials.stream().filter(denial -> facts.whys.containsKey(denial.key()) == false).toList();
        String clientID = client.get();
        if (asking.isEmpty() || clientID == null)
        {
            return;
        }
        busy.run(busyButton, "Asking audit2why about " + asking.size() + " kind" + (asking.size() == 1 ? "" : "s") + " of denial", () -> selinux().why(clientID, asking), (Map<String, SelinuxService.Why> said) -> {
            facts.whys.putAll(said);
            message.setText("");
            redraw();
            changed.run();
        }, exception -> say("Couldn't ask audit2why: " + exception.getMessage(), "#a94442"));
    }

    private void relabel(WPushButton button, String path)
    {
        if (confirmed(button, "Really relabel " + path + "?") == false)
        {
            return;
        }
        button.setText("Put the label right: " + path);
        String clientID = client.get();
        busy.run(button, "Relabeling " + path + " on " + nameOf(clientID), () -> selinux().restorecon(clientID, path), (SelinuxService.Changed done) -> {
            say((done.worked() ? "" : "restorecon failed (exit " + done.exit + "): ") + done.output.trim() + (done.worked() ? " - the service gets its domain at its next start; then trace again." : ""), done.worked() ? "#3c763d" : "#a94442");
        }, exception -> say("Couldn't relabel it: " + exception.getMessage(), "#a94442"));
    }

    // ===================================== looks =====================================

    private String moduleName()
    {
        String name = workspace.moduleName();
        return name.isEmpty() ? "the module" : name;
    }

    private WText section(String text, String tip)
    {
        WText heading = new WText(text, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: 600; margin-top: 10px; border-bottom: 1px solid #e3e3e3;");
        if (tip != null)
        {
            heading.setToolTip(tip);
        }
        return heading;
    }

    private WContainerWidget actionBar()
    {
        WContainerWidget bar = new WContainerWidget();
        bar.setAttributeValue("style", "margin: 6px 0;");
        return bar;
    }

    private WText actionLink(String label, String tip, Runnable go)
    {
        WText link = navLink(label, tip, go);
        link.setAttributeValue("style", "white-space: nowrap; margin-right: 12px;");
        return link;
    }

    private WText code(String text, String style)
    {
        WText line = new WText(text, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", "font-family: monospace; font-size: 12px; margin-left: 16px; overflow-wrap: anywhere; " + style);
        return line;
    }

    private WText grey(String text)
    {
        WText line = new WText(text, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", "color: #6c757d; font-size: 12px;");
        return line;
    }

    private void say(String text, String color)
    {
        //an addition said for what it was added for: the picked row may have moved on since
        if (addedFor != null && text != null && text.startsWith("Added"))
        {
            text = text.replaceFirst("^Added( to [^ :]+)?", "Added$1 for " + addedFor.replace("$", "\\$"));
        }
        addedFor = null;
        message.setText(text == null ? "" : text);
        message.setAttributeValue("style", "font-weight: bold; margin: 4px 0; white-space: pre-wrap; color: " + color + ";");
    }

    /** the denials' unique keys, to keep a selection */
    public Set<String> keys(List<SelinuxService.Denial> denials)
    {
        Set<String> keys = new LinkedHashSet<String>();
        denials.forEach(denial -> keys.add(denial.key()));
        return keys;
    }
}
