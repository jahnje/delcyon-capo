package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resources.SelinuxAdvice;
import com.delcyon.capo.resources.SelinuxService;
import com.delcyon.capo.resources.SelinuxTrace;
import com.delcyon.capo.resources.ServicesService;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * A module's Trace: how a service - or the processes in a domain - got the domain it runs in, from systemd on, and what
 * each was denied. Master and detail: the tree (each process, its denials by kind, each denial) says what there is and
 * its status; what's picked in it shows below - its denials, why, a narrower way, macros, and what to put in the module.
 * Or the denials by the narrower way that covers them.
 */
public class WSelinuxTrace extends WContainerWidget implements ClientNames, HeadedTables, NavLinks, Chips
{
    private static final String[] COLUMNS = { "Process, or what it was denied", "PID", "Domain, or the path", "Times", "Status" };

    private final WModuleWorkspace workspace;
    private final DenialFacts facts;
    /** the module's Denials, for all of a domain's */
    private final Runnable toDenials;
    private final WComboBox service = new WComboBox();
    private final WLineEdit domain = new WLineEdit();
    private final WComboBox since = new WComboBox();
    private final WPushButton traceButton = new WPushButton("Trace");
    private final WText message = new WText("", TextFormat.Plain);
    private final WText heading = new WText("", TextFormat.Plain);
    private final WText sinceText = new WText("", TextFormat.Plain);
    private final WContainerWidget problems = new WContainerWidget();
    private final WContainerWidget controls = new WContainerWidget();
    private final WComboBox showing = new WComboBox();
    private final WComboBox groupBy = new WComboBox();
    private final WContainerWidget masterBox = new WContainerWidget();
    private final WTable master = headed();
    private final WDenialDetails details;
    private final List<String> services = new ArrayList<String>();
    private final BusyButtons busy = new BusyButtons(text -> say(text, "#8a6d3b"));
    private String clientID;
    private SelinuxTrace.Trace trace;
    /** a trace asked for (it may still be running) */
    private boolean asked;
    /** the rows opened: step:, group: keys */
    private final java.util.Set<String> open = new java.util.LinkedHashSet<String>();
    /** the row picked, and what picking it again shows */
    private String selected;
    private final Map<String, Runnable> rows = new LinkedHashMap<String, Runnable>();

    public WSelinuxTrace(WModuleWorkspace workspace, DenialFacts facts, Runnable toDenials)
    {
        this.workspace = workspace;
        this.facts = facts;
        this.toDenials = toDenials;
        this.details = new WDenialDetails(workspace, facts, () -> clientID, this::draw);
        WText about = new WText("How a service gets its domain, from systemd on, and what it's denied. Pick a row: its details, and what to do, show below.", TextFormat.Plain);
        about.setInline(false);
        about.setAttributeValue("style", "font-size: 12px; color: #6c757d; margin: 2px 0 6px 0;");
        addWidget(about);
        WContainerWidget bar = new WContainerWidget();
        service.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        service.setToolTip("A service running on it, from its last list of services (its Services tab)");
        service.changed().addListener(this, () -> {
            if (service.getCurrentIndex() > 0)
            {
                domain.setText("");
            }
        });
        bar.addWidget(service);
        domain.setPlaceholderText("or a domain: wazuh_control_t");
        domain.setToolTip("Trace the processes running in a domain instead");
        domain.setAttributeValue("style", "width: 220px; display: inline-block; margin-right: 6px;");
        domain.enterPressed().addListener(this, this::trace);
        bar.addWidget(domain);
        for (String label : List.of("since it started", "since its module was installed", "today", "since boot"))
        {
            since.addItem(label);
        }
        since.setToolTip("Which denials: since the service last started, since the module was installed here, today, or since boot");
        since.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        since.changed().addListener(this, () -> {
            if (trace != null)
            {
                trace();
            }
        });
        bar.addWidget(since);
        traceButton.addStyleClass("btn-primary");
        traceButton.setToolTip("Read its processes, how the service starts, and its denials - nothing's changed");
        traceButton.clicked().addListener(this, this::trace);
        bar.addWidget(traceButton);
        addWidget(bar);
        message.setInline(false);
        addWidget(message);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 10px; font-size: 15px;");
        addWidget(heading);
        sinceText.setInline(false);
        sinceText.setAttributeValue("style", "font-size: 12px; color: #6c757d;");
        addWidget(sinceText);
        problems.setMargin(2, Side.Top);
        addWidget(problems);
        //what the tree shows, and how
        controls.setAttributeValue("style", "margin: 8px 0 4px 0;");
        showing.addItem("what needs a decision");
        showing.addItem("everything");
        showing.setAttributeValue("style", "width: auto; display: inline-block; margin: 0 16px 0 4px;");
        showing.changed().addListener(this, this::draw);
        groupBy.addItem("process");
        groupBy.addItem("narrower way");
        groupBy.setAttributeValue("style", "width: auto; display: inline-block; margin: 0 16px 0 4px;");
        groupBy.changed().addListener(this, this::draw);
        controls.addWidget(new WText("Show ", TextFormat.Plain));
        controls.addWidget(showing);
        controls.addWidget(new WText("By ", TextFormat.Plain));
        controls.addWidget(groupBy);
        controls.addWidget(navLink("all of its denials (Denials)", "The domain's denials, one a row, on Denials", toDenials));
        addWidget(controls);
        masterBox.setAttributeValue("style", "max-height: max(220px, calc(45vh - 120px)); overflow: auto; border: 1px solid #ddd;");
        master.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 14px;");
        masterBox.addWidget(master);
        addWidget(masterBox);
        addWidget(details);
        draw();
    }

    private SelinuxService selinux()
    {
        return ((CapoServer) CapoApplication.getApplication()).getSelinuxService();
    }

    public void setClient(String clientID)
    {
        if (clientID != null && clientID.equals(this.clientID) == false)
        {
            trace = null;
            asked = false;
            open.clear();
            selected = null;
            domain.setText("");
            message.setText("");
            this.clientID = clientID;
            loadServices();
            details.nothing("Trace a service or a domain.");
            draw();
        }
    }

    /** the domains traced, or none */
    public java.util.Set<String> domains()
    {
        return trace == null ? java.util.Set.of() : trace.domains;
    }

    /** the services running on it, from its last list (nothing's asked of it) */
    private void loadServices()
    {
        services.clear();
        service.clear();
        service.addItem("a running service\u2026");
        try
        {
            ServicesService.ServiceList list = ((CapoServer) CapoApplication.getApplication()).getServicesService().latest(clientID);
            for (ServicesService.ServiceState state : list == null ? List.<ServicesService.ServiceState>of() : list.services)
            {
                if (state.isRunning() && state.name.matches(".*\\.(timer|socket|mount|path|target|slice|swap|device|automount)") == false)
                {
                    services.add(state.name);
                }
            }
        }
        catch (Exception exception)
        {
            say("Couldn't read its last list of services: " + exception.getMessage(), "#a94442");
        }
        services.sort(String::compareTo);
        services.forEach(service::addItem);
    }

    /** a domain traced */
    public void traceDomain(String type)
    {
        service.setCurrentIndex(0);
        domain.setText(type);
        trace();
    }

    /** a service traced: picked, then traced (one not running is added to the list) */
    public void traceService(String unit)
    {
        int at = services.indexOf(unit);
        if (at < 0)
        {
            services.add(unit);
            service.addItem(unit);
            at = services.size() - 1;
        }
        domain.setText("");
        service.setCurrentIndex(at + 1);
        trace();
    }

    /** traced already: nothing; else the module's first service, or its domain */
    public void traceIfNot(List<String> moduleServices, String moduleDomain)
    {
        if (trace != null || asked || clientID == null)
        {
            return;
        }
        if (moduleServices.isEmpty() == false)
        {
            traceService(moduleServices.get(0));
        }
        else if (moduleDomain != null)
        {
            traceDomain(moduleDomain);
        }
    }

    private void trace()
    {
        String client = clientID;
        String type = domain.getText().trim();
        String unit = type.isEmpty() && service.getCurrentIndex() > 0 ? services.get(service.getCurrentIndex() - 1) : "";
        if (type.isEmpty() && unit.isEmpty())
        {
            say("Pick a service, or say a domain.", "#a94442");
            return;
        }
        asked = true;
        busy.run(traceButton, "Tracing " + (unit.isEmpty() ? type : unit) + " on " + nameOf(client), () -> selinux().trace(client, unit, type, SelinuxService.SINCE.get(Math.max(0, since.getCurrentIndex()))), (SelinuxTrace.Trace read) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            message.setText("");
            boolean first = trace == null;
            trace = read;
            //the processes with denials open at first
            if (first)
            {
                read.steps.stream().filter(step -> step.denials.isEmpty() == false).forEach(step -> open.add("step:" + stepKey(step)));
            }
            draw();
            learn(read);
        }, exception -> say("Couldn't trace it: " + exception.getMessage(), "#a94442"));
    }

    /** what's needed for each denial's status: audit2why on them all, and the narrower ways */
    private void learn(SelinuxTrace.Trace read)
    {
        String client = clientID;
        List<SelinuxService.Denial> all = denials(read);
        if (all.isEmpty())
        {
            return;
        }
        com.delcyon.capo.resources.PolicyModule module = workspace.module();
        busy.run(traceButton, "Asking audit2why, and looking for narrower ways, for " + all.size() + " kind" + (all.size() == 1 ? "" : "s") + " of denial", () -> {
            Map<String, SelinuxService.Why> said = selinux().why(client, all.stream().filter(denial -> facts.whys.containsKey(denial.key()) == false).toList());
            SelinuxAdvice.Advice advice = selinux().advise(client, all.stream().filter(denial -> read.domains.contains(denial.source)).toList(), module);
            return new Object[] { said, advice };
        }, (Object[] found) -> {
            if (client.equals(clientID) == false || trace != read)
            {
                return;
            }
            @SuppressWarnings("unchecked")
            Map<String, SelinuxService.Why> said = (Map<String, SelinuxService.Why>) found[0];
            facts.whys.putAll(said);
            facts.suggested((SelinuxAdvice.Advice) found[1]);
            message.setText("");
            draw();
            details.redraw();
        }, exception -> say("Couldn't ask about its denials: " + exception.getMessage(), "#a94442"));
    }

    /** the trace's denials, each once */
    private List<SelinuxService.Denial> denials(SelinuxTrace.Trace read)
    {
        Map<String, SelinuxService.Denial> all = new LinkedHashMap<String, SelinuxService.Denial>();
        read.steps.forEach(step -> step.denials.forEach(denial -> all.putIfAbsent(denial.key(), denial)));
        read.seen.forEach(one -> one.denials.forEach(denial -> all.putIfAbsent(denial.key(), denial)));
        return new ArrayList<SelinuxService.Denial>(all.values());
    }

    // ===================================== the master =====================================

    private void draw()
    {
        master.clear();
        rows.clear();
        problems.clear();
        boolean have = trace != null;
        controls.setHidden(have == false);
        masterBox.setHidden(have == false);
        details.setHidden(have == false);
        if (have == false)
        {
            heading.setText("");
            sinceText.setText("");
            return;
        }
        List<String> parts = new ArrayList<String>();
        for (String one : trace.domains)
        {
            int[] counts = trace.denials.getOrDefault(one, new int[2]);
            parts.add(one + (trace.permissive.contains(one) ? " (permissive)" : "") + " - " + counts[0] + " kinds of denial");
        }
        heading.setText((trace.unit != null ? trace.subject + " runs as " : "") + (parts.isEmpty() ? "nothing running" : String.join("; ", parts)));
        sinceText.setText("Denials " + trace.since.replaceAll(" \\(.*$", "") + (trace.earlierKinds > 0 ? " (" + trace.earlierKinds + " kinds from before aren't shown)" : ""));
        for (String problem : trace.problems)
        {
            if (problem.contains("is permissive") == false)
            {
                WText line = new WText("\u2022 " + problem, TextFormat.Plain);
                line.setInline(false);
                line.setAttributeValue("style", "color: #8a6d3b; font-size: 13px;");
                problems.addWidget(line);
            }
        }
        //denied before the module was last installed: what it says now may allow them
        long installed = workspace.lastInstalled();
        long before = installed == 0 || since.getCurrentIndex() == 1 ? 0 : denials(trace).stream().filter(denial -> denial.last > 0 && denial.last < installed).count();
        if (before > 0)
        {
            WContainerWidget line = new WContainerWidget();
            line.setAttributeValue("style", "color: #8a6d3b; font-size: 13px; margin-top: 2px;");
            line.addWidget(new WText("\u2022 " + before + " kind" + (before == 1 ? " was" : "s were") + " denied before " + workspace.moduleName() + " was last installed (" + new java.text.SimpleDateFormat("MM-dd HH:mm").format(new java.util.Date(installed)) + "): ", TextFormat.Plain));
            line.addWidget(navLink("trace only since it was installed", "What's still denied with the module as it's installed", () -> {
                since.setCurrentIndex(1);
                trace();
            }));
            problems.addWidget(line);
        }
        if (groupBy.getCurrentIndex() == 1)
        {
            drawByWay();
        }
        else
        {
            drawByProcess();
        }
        //the selection kept; or the first that needs a decision; or the first
        if (selected == null || rows.containsKey(selected) == false)
        {
            selected = rows.keySet().stream().filter(key -> key.startsWith("denial:") || key.startsWith("group:") || key.startsWith("way:")).findFirst().orElse(rows.keySet().stream().findFirst().orElse(null));
            if (selected != null)
            {
                rows.get(selected).run();
            }
            else
            {
                details.nothing(denials(trace).isEmpty() ? "Nothing was denied " + trace.since.replaceAll(" \\(.*$", "").replaceFirst("^Denials ", "") + "." : showing.getCurrentIndex() == 0 ? "Nothing needs a decision. Show everything to see it all." : "Nothing was denied.");
            }
            //drawn again with it marked
            if (selected != null)
            {
                draw();
            }
        }
    }

    private void drawByProcess()
    {
        header(master, COLUMNS);
        boolean all = showing.getCurrentIndex() == 1;
        int row = 1;
        for (SelinuxTrace.Step step : trace.steps)
        {
            String key = "step:" + stepKey(step);
            List<SelinuxService.Denial> undecided = step.denials.stream().filter(denial -> facts.decided(denial) == false).toList();
            boolean opened = open.contains(key);
            WContainerWidget name = nameCell(row, step.depth);
            name.addWidget(step.denials.isEmpty() ? leaf() : toggle(key));
            name.addWidget(new WText(step.what + (step.main ? " (main)" : ""), TextFormat.Plain));
            master.getElementAt(row, 1).addWidget(new WText(step.pid, TextFormat.Plain));
            master.getElementAt(row, 2).addWidget(new WText(step.depth == 1 ? "labeled " + step.domain : step.domain, TextFormat.Plain));
            master.getElementAt(row, 3).addWidget(new WText(step.denials.isEmpty() ? "" : step.denialKinds + (step.denialKinds == 1 ? " kind" : " kinds"), TextFormat.Plain));
            if (step.problem.isEmpty() == false)
            {
                master.getElementAt(row, 4).addWidget(chip(new String[] { "something's wrong", "#f2dede", "#a94442" }));
            }
            else if (step.denials.isEmpty() == false)
            {
                master.getElementAt(row, 4).addWidget(chip(undecided.isEmpty() ? new String[] { "nothing to decide", "#dff0d8", "#3c763d" } : new String[] { undecided.size() + " need" + (undecided.size() == 1 ? "s" : "") + " a decision", "#f2dede", "#a94442" }));
            }
            pickable(row, key, () -> details.showProcess(step, trace));
            row++;
            if (opened == false)
            {
                continue;
            }
            //its denials by kind: one class and permissions on its targets
            Map<String, List<SelinuxService.Denial>> kinds = new LinkedHashMap<String, List<SelinuxService.Denial>>();
            for (SelinuxService.Denial denial : step.denials)
            {
                kinds.computeIfAbsent(denial.targetClass + " { " + denial.permissions + " }", ignored -> new ArrayList<SelinuxService.Denial>()).add(denial);
            }
            List<String> order = new ArrayList<String>(kinds.keySet());
            order.sort((one, other) -> Integer.compare(kinds.get(other).size(), kinds.get(one).size()));
            for (String kind : order)
            {
                List<SelinuxService.Denial> its = kinds.get(kind);
                if (all == false && its.stream().allMatch(facts::decided))
                {
                    continue;
                }
                if (its.size() == 1)
                {
                    row = denialRow(row, its.get(0), step.depth + 1);
                    continue;
                }
                String groupKey = "group:" + stepKey(step) + "|" + kind;
                boolean groupOpen = open.contains(groupKey);
                WContainerWidget groupName = nameCell(row, step.depth + 1);
                groupName.addWidget(toggle(groupKey));
                WText what = new WText(kind + " on " + its.size() + " types", TextFormat.Plain);
                what.setAttributeValue("style", "font-family: monospace; font-size: 13px;");
                groupName.addWidget(what);
                master.getElementAt(row, 2).addWidget(new WText(String.join(", ", its.stream().map(denial -> denial.target).distinct().limit(4).toList()) + (its.size() > 4 ? ", \u2026" : ""), TextFormat.Plain));
                master.getElementAt(row, 3).addWidget(new WText(its.stream().mapToInt(denial -> denial.count).sum() + "", TextFormat.Plain));
                master.getElementAt(row, 4).addWidget(chip(facts.status(its)));
                String title = step.what + ": " + kind + " on " + its.size() + " types";
                pickable(row, groupKey, () -> details.showDenials(title, its));
                row++;
                if (groupOpen)
                {
                    for (SelinuxService.Denial denial : its)
                    {
                        if (all || facts.decided(denial) == false)
                        {
                            row = denialRow(row, denial, step.depth + 2);
                        }
                    }
                }
            }
        }
    }

    /** one denial: what it was denied, its path, how often, its status */
    private int denialRow(int row, SelinuxService.Denial denial, int depth)
    {
        WContainerWidget name = nameCell(row, depth);
        name.addWidget(leaf());
        WText what = new WText((denial.target.equals(denial.source) ? "self" : denial.target) + ":" + denial.targetClass + " { " + denial.permissions + " }", TextFormat.Plain);
        what.setAttributeValue("style", "font-family: monospace; font-size: 13px;");
        name.addWidget(what);
        WText path = new WText(denial.path, TextFormat.Plain);
        path.setAttributeValue("style", "overflow-wrap: anywhere;");
        master.getElementAt(row, 2).addWidget(path);
        master.getElementAt(row, 3).addWidget(new WText(denial.count + "", TextFormat.Plain));
        master.getElementAt(row, 4).addWidget(chip(facts.status(denial)));
        String key = "denial:" + denial.key() + "|" + depth;
        pickable(row, key, () -> details.showDenials(denial.command + ": " + (denial.target.equals(denial.source) ? "self" : denial.target) + ":" + denial.targetClass + " { " + denial.permissions + " }", List.of(denial)));
        return row + 1;
    }

    /** each narrower way a row, and what no way covers */
    private void drawByWay()
    {
        header(master, "Narrower way", "Its way picked", "Commands", "Kinds", "Status");
        boolean all = showing.getCurrentIndex() == 1;
        int row = 1;
        java.util.Set<String> covered = new java.util.HashSet<String>();
        //only the ways for this trace's denials (another trace's are kept for its own)
        java.util.Set<String> traced = new java.util.HashSet<String>();
        denials(trace).forEach(denial -> traced.add(denial.key()));
        for (SelinuxAdvice.Suggestion suggestion : facts.suggestions.values())
        {
            if (trace.domains.contains(suggestion.domain) == false || suggestion.covers.stream().noneMatch(denial -> traced.contains(denial.key())))
            {
                continue;
            }
            suggestion.covers.forEach(denial -> covered.add(denial.key()));
            if (all == false && suggestion.covers.stream().allMatch(facts::decided))
            {
                continue;
            }
            WContainerWidget name = nameCell(row, 0);
            name.addWidget(leaf());
            name.addWidget(new WText(suggestion.title, TextFormat.Plain));
            master.getElementAt(row, 1).addWidget(badge(facts.choice(suggestion).breadth));
            master.getElementAt(row, 2).addWidget(new WText(String.join(", ", suggestion.commands()), TextFormat.Plain));
            master.getElementAt(row, 3).addWidget(new WText(suggestion.covers.size() + "", TextFormat.Plain));
            master.getElementAt(row, 4).addWidget(chip(facts.status(suggestion.covers)));
            pickable(row, "way:" + facts.key(suggestion), () -> details.showWay(suggestion));
            row++;
        }
        List<SelinuxService.Denial> rest = denials(trace).stream().filter(denial -> trace.domains.contains(denial.source) && covered.contains(denial.key()) == false && (all || facts.decided(denial) == false)).toList();
        if (rest.isEmpty() == false)
        {
            WContainerWidget name = nameCell(row, 0);
            name.addWidget(toggle("group:no-way"));
            name.addWidget(new WText("No narrower way known", TextFormat.Plain));
            master.getElementAt(row, 3).addWidget(new WText(rest.size() + "", TextFormat.Plain));
            master.getElementAt(row, 4).addWidget(chip(facts.status(rest)));
            pickable(row, "way:none", () -> details.showDenials("No narrower way known: " + rest.size() + " kind" + (rest.size() == 1 ? "" : "s"), rest));
            row++;
            if (open.contains("group:no-way"))
            {
                for (SelinuxService.Denial denial : rest)
                {
                    row = denialRow(row, denial, 1);
                }
            }
        }
        if (facts.suggestions.isEmpty() && traced.isEmpty() == false)
        {
            WContainerWidget name = nameCell(row, 0);
            name.addWidget(new WText("\u2026 looking for narrower ways", TextFormat.Plain));
        }
    }

    // ===================================== picking =====================================

    /** the row picked shows its details below; the picked one marked */
    private void pickable(int row, String key, Runnable show)
    {
        rows.put(key, show);
        cells(master, row, COLUMNS.length);
        boolean picked = key.equals(selected);
        for (int column = 0; column < COLUMNS.length; column++)
        {
            WContainerWidget cell = master.getElementAt(row, column);
            cell.setAttributeValue("style", cell.getAttributeValue("style") + " cursor: pointer;" + (column == 1 || column == 3 ? " white-space: nowrap;" : "") + (picked ? " background: #d9edf7;" + (column == 0 ? " box-shadow: inset 3px 0 0 #337ab7;" : "") : ""));
            cell.clicked().addListener(this, () -> {
                if (key.equals(selected) == false)
                {
                    selected = key;
                    show.run();
                    draw();
                }
            });
        }
    }

    private WContainerWidget nameCell(int row, int depth)
    {
        WContainerWidget cell = new WContainerWidget();
        cell.setAttributeValue("style", "white-space: nowrap; padding-left: " + (depth * 18) + "px;");
        master.getElementAt(row, 0).addWidget(cell);
        return cell;
    }

    /** +/- opening a row */
    private WText toggle(String key)
    {
        boolean opened = open.contains(key);
        WText toggle = new WText(opened ? "&minus;" : "+", TextFormat.UnsafeXHTML);
        toggle.setToolTip(opened ? "Close it" : "Open it");
        toggle.clicked().addListener(this, () -> {
            if (open.remove(key) == false)
            {
                open.add(key);
            }
            draw();
        });
        toggle.setAttributeValue("style", "display: inline-block; width: 18px; text-align: center; cursor: pointer; color: #555; font-family: monospace; user-select: none;");
        return toggle;
    }

    private WText leaf()
    {
        WText leaf = new WText("", TextFormat.Plain);
        leaf.setAttributeValue("style", "display: inline-block; width: 18px;");
        return leaf;
    }

    /** a step's key: its pid, or for a command that ran and ended, its domain and command */
    private String stepKey(SelinuxTrace.Step step)
    {
        return step.pid.isEmpty() ? "ran|" + step.domain + "|" + step.what : step.pid;
    }

    private void say(String text, String color)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: " + color + ";");
    }
}
