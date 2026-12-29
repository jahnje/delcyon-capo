package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resources.SelinuxService;
import com.delcyon.capo.resources.SelinuxTrace;
import com.delcyon.capo.resources.ServicesService;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * The SELinux tab's Trace view: how a service - or the processes in a domain - got the domain they run in, from
 * systemd on: the program the unit starts and its label (and, with sesearch, the rule that takes systemd into a domain
 * by running it), then each process and whether it kept its parent's domain; what looks wrong; and the commands each
 * domain's denials since boot show. Put the label right runs restorecon on a mislabeled program.
 */
public class WSelinuxTrace extends WContainerWidget implements ClientNames, HeadedTables, NavLinks
{
    private final WComboBox service = new WComboBox();
    private final WLineEdit domain = new WLineEdit();
    private final WPushButton traceButton = new WPushButton("Trace");
    private final WText message = new WText("", TextFormat.Plain);
    private final WText heading = new WText("", TextFormat.Plain);
    private final WContainerWidget problems = new WContainerWidget();
    private final WContainerWidget fixes = new WContainerWidget();
    private final WText stepsTitle = new WText("How it starts, and what runs", TextFormat.Plain);
    private final WContainerWidget stepsBox = new WContainerWidget();
    private final WTable steps = headed();
    private final WContainerWidget seenTitle = new WContainerWidget();
    private final WContainerWidget seenBox = new WContainerWidget();
    private final WTable seen = headed();
    private final List<String> services = new ArrayList<String>();
    private final BusyButtons busy = new BusyButtons(text -> say(text, "#8a6d3b"));
    /** goes to Denials, filtered to a domain */
    private final Consumer<String> showDenials;
    private String clientID;
    private SelinuxTrace.Trace trace;
    /** the rows opened to their denials: a step's pid, or seen|domain|command */
    private final java.util.Set<String> open = new java.util.LinkedHashSet<String>();
    /** what audit2why said of each denial, by its key */
    private final java.util.Map<String, SelinuxService.Why> whys = new java.util.HashMap<String, SelinuxService.Why>();
    /** the denials ticked, to allow: by key */
    private final java.util.Map<String, SelinuxService.Denial> ticked = new java.util.LinkedHashMap<String, SelinuxService.Denial>();
    /** the module being worked on (shared with Library): what's ticked is added to it */
    private WModuleWorkspace workspace;
    private final WContainerWidget workspaceSlot = new WContainerWidget();
    /** what's ticked, as rules and macro calls, to add to the module */
    private final List<com.delcyon.capo.resources.PolicyModule.Allow> pendingRules = new ArrayList<com.delcyon.capo.resources.PolicyModule.Allow>();
    private final List<String> pendingCalls = new ArrayList<String>();
    private final WPushButton addTicked = new WPushButton("Add the ticked to the module");
    /** narrower ways than a rule each for what's traced */
    private final WSelinuxAdvice advice = new WSelinuxAdvice(() -> {
        updateRules();
        draw();
    });
    /** what the ticked narrower ways take out of the module, as its lines say it */
    private final List<String> pendingReplaced = new ArrayList<String>();
    private final List<com.delcyon.capo.resources.PolicyModule.TypeDeclaration> pendingTypes = new ArrayList<com.delcyon.capo.resources.PolicyModule.TypeDeclaration>();
    private final SelinuxTrace tracer = new SelinuxTrace();
    /** the macros (reference policy interfaces) that would allow each denial, by its key: the closest first */
    private final java.util.Map<String, List<SelinuxService.Macro>> macros = new java.util.HashMap<String, List<SelinuxService.Macro>>();
    /** the rows macros were looked for, and why they couldn't be, where they couldn't */
    private final java.util.Map<String, String> searched = new java.util.HashMap<String, String>();
    /** the macro picked for each denial (the one covering most of its row), by its key */
    private final java.util.Map<String, String> chosen = new java.util.HashMap<String, String>();
    /** denials of one class and permissions on several targets, under a process: one tick, written as a rule for each, a macro, or a rule on an attribute they share */
    private static class Group
    {
        String source = "";
        String targetClass = "";
        String permissions = "";
        final List<SelinuxService.Denial> denials = new ArrayList<SelinuxService.Denial>();
    }

    /** the groups as last drawn, by key (the row's key, class and permissions) */
    private final java.util.Map<String, Group> groups = new java.util.HashMap<String, Group>();
    /** the groups ticked, and how each is written: each, macro:call, attribute:name */
    private final java.util.Map<String, String> tickedGroups = new java.util.LinkedHashMap<String, String>();
    /** how a group is to be written, when chosen */
    private final java.util.Map<String, String> groupChoice = new java.util.HashMap<String, String>();
    private final java.util.Set<String> openGroups = new java.util.HashSet<String>();
    /** each target's attributes, and each attribute's size (from finding macros) */
    private final java.util.Map<String, java.util.Set<String>> attributes = new java.util.HashMap<String, java.util.Set<String>>();
    private final java.util.Map<String, Integer> attributeSizes = new java.util.HashMap<String, Integer>();
    /** the macros ticked, to call */
    private final java.util.Set<String> tickedCalls = new java.util.LinkedHashSet<String>();
    /** each interface's summary, by name */
    private final java.util.Map<String, SelinuxService.Interface> interfaces = new java.util.HashMap<String, SelinuxService.Interface>();
    /** which denials: since the service started, since its module was installed, today, since boot (SelinuxService.SINCE) */
    private final WComboBox since = new WComboBox();
    private final WText sinceText = new WText("", TextFormat.Plain);

    public WSelinuxTrace(Consumer<String> showDenials)
    {
        this.showDenials = showDenials;
        WText about = new WText("How a service got the SELinux domain it runs in: systemd (init_t) runs the program its unit starts; that program's label (and the policy's rule for it) decides the domain; each process it starts keeps that domain unless what it runs has one of its own. Beside each step, what looks wrong and its denials - since the service last started, by default: install a module, restart the service, and trace it again to see what's still denied. Or trace a domain: the processes running in it.", TextFormat.Plain);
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
        since.setToolTip("Which denials: since the service last started (a domain: since its module was installed), since the domain's module was installed here, today, or since boot");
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
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        addWidget(message);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 12px; font-size: 15px;");
        addWidget(heading);
        sinceText.setInline(false);
        sinceText.setAttributeValue("style", "font-size: 12px; color: #6c757d; margin-top: 2px;");
        addWidget(sinceText);
        problems.setMargin(4, Side.Top);
        addWidget(problems);
        fixes.setMargin(6, Side.Top);
        addWidget(fixes);
        addTicked.addStyleClass("btn-primary");
        addTicked.setMargin(8, Side.Top);
        addTicked.setToolTip("The ticked denials (as rules) and macros put in the module below: then build it, install it, restart the service and trace it again");
        addTicked.clicked().addListener(this, this::addTickedToModule);
        stepsTitle.setInline(false);
        stepsTitle.setAttributeValue("style", "font-weight: 600; margin-top: 12px;");
        addWidget(stepsTitle);
        stepsBox.setAttributeValue("style", "max-height: max(200px, calc(50vh - 200px)); overflow: auto; border: 1px solid #ddd;");
        steps.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        stepsBox.addWidget(steps);
        addWidget(stepsBox);
        //what's ticked in the tree, and the narrower ways ticked, go into the module under it
        addWidget(advice);
        addWidget(addTicked);
        addWidget(workspaceSlot);
        seenTitle.setAttributeValue("style", "font-weight: 600; margin-top: 12px;");
        addWidget(seenTitle);
        seenBox.setAttributeValue("style", "max-height: max(200px, calc(50vh - 200px)); overflow: auto; border: 1px solid #ddd;");
        seen.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        seenBox.addWidget(seen);
        addWidget(seenBox);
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
            open.clear();
            whys.clear();
            ticked.clear();
            macros.clear();
            searched.clear();
            tickedCalls.clear();
            groups.clear();
            tickedGroups.clear();
            groupChoice.clear();
            openGroups.clear();
            attributes.clear();
            attributeSizes.clear();
            interfaces.clear();
            pendingRules.clear();
            pendingCalls.clear();
            pendingReplaced.clear();
            pendingTypes.clear();
            advice.clear();
            domain.setText("");
            message.setText("");
            this.clientID = clientID;
            loadServices();
            draw();
        }
    }

    /** the services running on it, from its last list (nothing's asked of it) */
    private void loadServices()
    {
        services.clear();
        service.clear();
        service.addItem("a running service…");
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

    /** traces a domain (from Denials) */
    public void traceDomain(String type)
    {
        service.setCurrentIndex(0);
        domain.setText(type);
        trace();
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
        busy.run(traceButton, "Tracing " + (unit.isEmpty() ? type : unit) + " on " + nameOf(client), () -> selinux().trace(client, unit, type, SelinuxService.SINCE.get(Math.max(0, since.getCurrentIndex()))), (SelinuxTrace.Trace read) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            message.setText("");
            trace = read;
            //what was ticked and asked about stays, where it's still there
            java.util.Set<String> keys = new java.util.HashSet<String>();
            read.steps.forEach(step -> step.denials.forEach(denial -> keys.add(denial.key())));
            read.seen.forEach(one -> one.denials.forEach(denial -> keys.add(denial.key())));
            ticked.keySet().retainAll(keys);
            whys.clear();
            openModuleFor(unit, read.domains.isEmpty() ? null : read.domains.iterator().next());
            updateRules();
            draw();
            advise(read);
            //what was open is asked about again: an install may have allowed some
            List<SelinuxService.Denial> reopen = new ArrayList<SelinuxService.Denial>();
            read.steps.stream().filter(step -> open.contains(stepKey(step))).forEach(step -> reopen.addAll(step.denials));
            explain(reopen);
        }, exception -> say("Couldn't trace it: " + exception.getMessage(), "#a94442"));
    }

    private void draw()
    {
        problems.clear();
        fixes.clear();
        steps.clear();
        seen.clear();
        seenTitle.clear();
        boolean have = trace != null;
        for (eu.webtoolkit.jwt.WWidget widget : List.of(stepsTitle, stepsBox, seenTitle, seenBox))
        {
            widget.setHidden(have == false);
        }
        if (have == false)
        {
            heading.setText("");
            sinceText.setText("");
            return;
        }
        String when = trace.since.replaceAll(",.*$", "").replaceAll(" \\(.*$", "");
        sinceText.setText("Denials " + trace.since + (trace.earlierKinds > 0 ? " - " + trace.earlierKinds + " kind" + (trace.earlierKinds == 1 ? "" : "s") + " from before then aren't shown (since boot shows them)" : "") + ".");
        //wazuh-agent.service runs as wazuh_control_t (permissive) - 297 kinds of denial since boot
        List<String> parts = new ArrayList<String>();
        for (String one : trace.domains)
        {
            int[] counts = trace.denials.getOrDefault(one, new int[2]);
            parts.add(one + (trace.permissive.contains(one) ? " (permissive - only logged)" : "") + (counts[0] == 0 ? "" : ", " + counts[0] + " kinds of denial " + when));
        }
        long running = trace.steps.stream().filter(step -> step.pid.isEmpty() == false && step.pid.equals("1") == false).count();
        heading.setText(trace.unit != null ? trace.subject + (parts.isEmpty() ? " - nothing running" : " runs as " + String.join("; ", parts)) : String.join("; ", parts) + " - " + (running == 0 ? "nothing running in it" : running + " process" + (running == 1 ? "" : "es") + " running in it"));
        for (String problem : trace.problems)
        {
            WText line = new WText("\u2022 " + problem, TextFormat.Plain);
            line.setInline(false);
            line.setAttributeValue("style", "color: #8a6d3b;");
            problems.addWidget(line);
        }
        if (trace.permissiveUnknown.isEmpty() == false)
        {
            problems.addWidget(grey("Which domains are permissive isn't known: " + trace.permissiveUnknown));
        }
        for (String module : trace.modules.values())
        {
            problems.addWidget(grey(module + (module.endsWith("not in the library") ? " - Library, Import from the machine, keeps its sources (.te, .if, .fc)" : "")));
        }
        for (SelinuxTrace.Step step : trace.steps)
        {
            if (step.relabel.isEmpty() == false)
            {
                WPushButton relabel = new WPushButton("Put the label right: " + step.relabel);
                relabel.setToolTip("restorecon -v " + step.relabel + ": labeled as the policy says - the service gets its domain at its next start - press it twice");
                relabel.setMargin(6, Side.Right);
                relabel.clicked().addListener(this, () -> relabel(relabel, step.relabel));
                fixes.addWidget(relabel);
            }
        }
        if (trace.unit != null && trace.unit.found())
        {
            //the loop when working on its module: install it, restart the service, trace again
            WPushButton restart = new WPushButton("Restart " + trace.unit.id());
            restart.setToolTip("systemctl restart " + trace.unit.id() + ", then trace it again: what's denied since it started shows - press it twice");
            restart.setMargin(6, Side.Right);
            restart.clicked().addListener(this, () -> restart(restart, trace.unit.id()));
            fixes.addWidget(restart);
        }
        if (trace.unit != null && trace.unit.programs.stream().anyMatch(program -> program.rulesUnknown.isEmpty() == false))
        {
            fixes.addWidget(grey("The policy's rules for each program aren't shown: sesearch isn't installed here (setools-console). The domain is seen from what runs."));
        }
        header(steps, "Process, or what it was denied", "PID", "Domain", "How it got there, or the path", "Denials", "What's wrong");
        int row = 1;
        for (SelinuxTrace.Step step : trace.steps)
        {
            String key = stepKey(step);
            boolean opened = open.contains(key);
            WContainerWidget name = treeCell(steps, row, step.depth);
            name.addWidget(step.denials.isEmpty() ? leaf() : toggle(key, step.denials));
            name.addWidget(new WText(step.what + (step.main ? " (main)" : ""), TextFormat.Plain));
            if (step.depth == 1)
            {
                SelinuxTrace.Step program = step;
                WText domainLink = navLink("start it in a domain\u2026", "The domain " + step.what + " starts in: its entry type and the way in", () -> workspace.openStart(program.what, trace.domains.isEmpty() ? "" : trace.domains.iterator().next(), program.domain.endsWith("_exec_t") ? program.domain : "", "", false, program.domain));
                domainLink.setMargin(8, Side.Left);
                domainLink.setAttributeValue("style", "font-size: 12px;");
                name.addWidget(domainLink);
            }
            steps.getElementAt(row, 1).addWidget(new WText(step.pid, TextFormat.Plain));
            steps.getElementAt(row, 2).addWidget(new WText(step.depth == 1 ? "labeled " + step.domain : step.domain, TextFormat.Plain));
            steps.getElementAt(row, 3).addWidget(new WText(step.how, TextFormat.Plain));
            steps.getElementAt(row, 4).addWidget(new WText(step.depth == 1 || step.depth == 0 && trace.unit != null ? "" : step.denialKinds == 0 ? "none" : step.denialKinds + " kinds, " + step.denialTimes + " times", TextFormat.Plain));
            WText wrong = new WText(step.problem, TextFormat.Plain);
            wrong.setAttributeValue("style", "color: #a94442;");
            steps.getElementAt(row, 5).addWidget(wrong);
            if (opened)
            {
                List<SelinuxService.Denial> denials = step.denials;
                WText plain = navLink("tick the plain ones", "Tick those no rule allows now (audit2why) and with nothing to be careful of", () -> {
                    for (SelinuxService.Denial denial : denials)
                    {
                        SelinuxService.Why why = whys.get(denial.key());
                        if (why != null && why.state.equals("missing") && tracer.caution(denial).isEmpty())
                        {
                            ticked.put(denial.key(), denial);
                        }
                    }
                    updateRules();
                    draw();
                });
                WText none = navLink("untick them", "Untick its denials", () -> {
                    denials.forEach(denial -> ticked.remove(denial.key()));
                    updateRules();
                    draw();
                });
                WText find = navLink("find macros", "The reference policy's interfaces (macros) that would allow these denials, as audit2allow -R matches them: one macro can cover many - tick it in place of the allow rules", () -> findMacros(key, denials));
                for (WText link : List.of(plain, none, find))
                {
                    link.setAttributeValue("style", "font-size: 12px; margin-right: 10px; white-space: nowrap;");
                    steps.getElementAt(row, 5).addWidget(link);
                }
            }
            cells(steps, row, 6);
            nowrap(steps, row, 1, 2, 4);
            indent(steps, row, step.depth);
            row++;
            if (opened)
            {
                row = macroRows(steps, row, key, step.denials, step.depth + 1);
                row = groupRows(steps, row, key, step.denials, step.depth + 1);
            }
        }
        //the commands each domain's denials show, and a way to them on Denials
        WText title = new WText("Commands seen in its denials " + when, TextFormat.Plain);
        title.setMargin(12, Side.Right);
        seenTitle.addWidget(title);
        for (String one : trace.domains)
        {
            int[] counts = trace.denials.getOrDefault(one, new int[2]);
            if (counts[0] > 0)
            {
                WText link = navLink(one + "'s " + counts[0] + " on Denials", "Denials, filtered to " + one + ": tick them for audit2allow (with a module name: a whole module, to keep in the library)", () -> showDenials.accept(one));
                link.setMargin(12, Side.Right);
                link.setAttributeValue("style", "font-weight: normal;");
                seenTitle.addWidget(link);
            }
        }
        header(seen, "Domain", "Command", "Kinds", "Times", "Last", "Running now", "Its own domain?");
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        row = 1;
        for (SelinuxTrace.Seen one : trace.seen)
        {
            seen.getElementAt(row, 0).addWidget(new WText(one.domain, TextFormat.Plain));
            seen.getElementAt(row, 1).addWidget(new WText(one.command, TextFormat.Plain));
            seen.getElementAt(row, 2).addWidget(new WText(one.kinds + "", TextFormat.Plain));
            seen.getElementAt(row, 3).addWidget(new WText(one.times + "", TextFormat.Plain));
            seen.getElementAt(row, 4).addWidget(new WText(one.last > 0 ? format.format(new Date(one.last)) : "", TextFormat.Plain));
            seen.getElementAt(row, 5).addWidget(new WText(one.running ? "yes" : "", TextFormat.Plain));
            WText own = new WText(one.inherited ? "no - run without leaving " + one.domain + " (execute_no_trans)" : "", TextFormat.Plain);
            own.setAttributeValue("style", "color: #8a6d3b;");
            seen.getElementAt(row, 6).addWidget(own);
            cells(seen, row, 7);
            row++;
        }
        seenBox.setHidden(trace.seen.isEmpty());
        if (trace.seen.isEmpty())
        {
            title.setText("No denials " + when + " in " + (trace.domains.isEmpty() ? "its domains" : String.join(", ", trace.domains)));
        }
    }

    /** a step's key: its pid, or for a command that ran and ended, its domain and command */
    private String stepKey(SelinuxTrace.Step step)
    {
        return step.pid.isEmpty() ? "ran|" + step.domain + "|" + step.what : step.pid;
    }

    /** the tree's look (the tree on the left): a +/- or a leaf's space, then the name, in by its depth */
    private WContainerWidget treeCell(WTable table, int row, int depth)
    {
        WContainerWidget cell = new WContainerWidget();
        cell.setAttributeValue("style", "white-space: nowrap;");
        table.getElementAt(row, 0).addWidget(cell);
        return cell;
    }

    private void indent(WTable table, int row, int depth)
    {
        table.getElementAt(row, 0).setAttributeValue("style", table.getElementAt(row, 0).getAttributeValue("style") + " padding-left: " + (8 + depth * 18) + "px;");
    }

    private void nowrap(WTable table, int row, int... columns)
    {
        for (int column : columns)
        {
            table.getElementAt(row, column).setAttributeValue("style", table.getElementAt(row, column).getAttributeValue("style") + " white-space: nowrap;");
        }
    }

    private WText leaf()
    {
        WText leaf = new WText("", TextFormat.Plain);
        leaf.setAttributeValue("style", "display: inline-block; width: 16px;");
        return leaf;
    }

    /** looks for the macros that would allow a row's denials (those not allowed now) */
    private void findMacros(String key, List<SelinuxService.Denial> denials)
    {
        String client = clientID;
        List<SelinuxService.Denial> asking = denials.stream().filter(denial -> whys.containsKey(denial.key()) == false || whys.get(denial.key()).state.equals("allowed") == false).toList();
        if (client == null || asking.isEmpty())
        {
            return;
        }
        busy.run(traceButton, "Finding macros for " + asking.size() + " kind" + (asking.size() == 1 ? "" : "s") + " of denial (audit2allow -R's matching)", () -> {
            if (interfaces.isEmpty())
            {
                try
                {
                    selinux().interfaces(client).forEach(one -> interfaces.put(one.name, one));
                }
                catch (Exception exception)
                {
                    //summaries aren't shown
                }
            }
            return selinux().macros(client, asking);
        }, (SelinuxService.Macros found) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            macros.putAll(found.byDenial);
            searched.put(key, found.problem);
            attributes.putAll(found.attributes);
            attributeSizes.putAll(found.sizes);
            if (found.note.isEmpty() == false)
            {
                say(found.note, "#8a6d3b");
            }
            draw();
        }, exception -> say("Couldn't find macros: " + exception.getMessage(), "#a94442"));
    }

    /** the macros found for a row's denials: each a row under it - tick it, see what it grants - the ones covering most first */
    private int macroRows(WTable table, int row, String key, List<SelinuxService.Denial> denials, int depth)
    {
        if (searched.containsKey(key) == false)
        {
            return row;
        }
        String problem = searched.get(key);
        //the fewest macros covering the most: each time the one covering most of what's left (then the closest), till none covers any
        List<SelinuxService.Denial> left = new ArrayList<SelinuxService.Denial>();
        for (SelinuxService.Denial denial : denials)
        {
            SelinuxService.Why why = whys.get(denial.key());
            if (why != null && why.state.equals("allowed"))
            {
                continue;
            }
            left.add(denial);
        }
        java.util.Map<String, List<SelinuxService.Denial>> covers = new java.util.LinkedHashMap<String, List<SelinuxService.Denial>>();
        java.util.Map<String, SelinuxService.Macro> byCall = new java.util.HashMap<String, SelinuxService.Macro>();
        while (true)
        {
            java.util.Map<String, List<SelinuxService.Denial>> could = new java.util.LinkedHashMap<String, List<SelinuxService.Denial>>();
            java.util.Map<String, SelinuxService.Macro> closest = new java.util.HashMap<String, SelinuxService.Macro>();
            for (SelinuxService.Denial denial : left)
            {
                for (SelinuxService.Macro macro : macros.getOrDefault(denial.key(), List.of()))
                {
                    could.computeIfAbsent(macro.call, call -> new ArrayList<SelinuxService.Denial>()).add(denial);
                    closest.merge(macro.call, macro, (one, other) -> one.distance <= other.distance ? one : other);
                }
            }
            String best = could.keySet().stream().min((one, other) -> could.get(one).size() != could.get(other).size() ? Integer.compare(could.get(other).size(), could.get(one).size()) : Integer.compare(closest.get(one).distance, closest.get(other).distance)).orElse(null);
            if (best == null)
            {
                break;
            }
            covers.put(best, could.get(best));
            could.get(best).forEach(denial -> chosen.put(denial.key(), best));
            byCall.put(best, closest.get(best));
            left.removeAll(could.get(best));
        }
        int without = left.size();
        if (problem.isEmpty() == false || covers.isEmpty())
        {
            WContainerWidget name = treeCell(table, row, depth);
            name.addWidget(leaf());
            name.addWidget(grey(problem.isEmpty() ? "No macro covers these: allow rules it is" : "Macros can't be found here: " + problem));
            cells(table, row, 6);
            indent(table, row, depth);
            return row + 1;
        }
        List<String> calls = new ArrayList<String>(covers.keySet());
        for (String call : calls)
        {
            SelinuxService.Macro macro = byCall.get(call);
            WContainerWidget name = treeCell(table, row, depth);
            name.addWidget(leaf());
            WCheckBox tick = new WCheckBox();
            tick.setChecked(tickedCalls.contains(call));
            tick.setMargin(4, Side.Right);
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (tick.isChecked())
                {
                    tickedCalls.add(call);
                }
                else
                {
                    tickedCalls.remove(call);
                }
                updateRules();
                draw();
            };
            tick.checked().addListener(this, toggled);
            tick.unChecked().addListener(this, toggled);
            name.addWidget(tick);
            WText text = new WText("macro " + call, TextFormat.Plain);
            text.setAttributeValue("style", "font-family: monospace; font-size: 12px; color: #31708f; font-weight: 600;");
            text.setToolTip((macro.broad ? "On an attribute its targets have (every type with it), " : "") + (macro.distance == 0 ? "grants just what was asked" : "grants more than was asked (" + macro.distance + " more)") + " - covers: " + String.join(", ", covers.get(call).stream().map(denial -> denial.target + ":" + denial.targetClass).distinct().toList()));
            name.addWidget(text);
            SelinuxService.Interface known = interfaces.get(macro.name());
            table.getElementAt(row, 3).addWidget(new WText(known == null ? "" : known.summary, TextFormat.Plain));
            int count = covers.get(call).size();
            table.getElementAt(row, 4).addWidget(new WText("covers " + count + " kind" + (count == 1 ? "" : "s"), TextFormat.Plain));
            String careful = selinux().caution(macro);
            if (careful.isEmpty() == false)
            {
                WText carefulText = new WText("careful: " + careful, TextFormat.Plain);
                carefulText.setAttributeValue("style", "color: #a94442; margin-right: 8px;");
                table.getElementAt(row, 5).addWidget(carefulText);
            }
            table.getElementAt(row, 5).addWidget(action("what it grants\u2026", "The interface as it's written: its comment and its body", () -> workspace.showDefinition(macro.name())));
            cells(table, row, 6);
            nowrap(table, row, 4);
            indent(table, row, depth);
            for (int column = 0; column < 6; column++)
            {
                table.getElementAt(row, column).setAttributeValue("style", table.getElementAt(row, column).getAttributeValue("style") + " background: #f4f8fb;");
            }
            row++;
        }
        if (without > 0)
        {
            WContainerWidget name = treeCell(table, row, depth);
            name.addWidget(leaf());
            name.addWidget(grey(without + " kind" + (without == 1 ? "" : "s") + " no macro covers: allow rules for those"));
            cells(table, row, 6);
            indent(table, row, depth);
            row++;
        }
        return row;
    }

    /** a row's denials grouped by class and permissions: a group of several targets is one row (tick it, choose how it's written, +/- for its targets); one alone is its denial's row */
    private int groupRows(WTable table, int row, String key, List<SelinuxService.Denial> denials, int depth)
    {
        java.util.Map<String, Group> mine = new java.util.LinkedHashMap<String, Group>();
        for (SelinuxService.Denial denial : denials)
        {
            Group group = mine.computeIfAbsent(key + "|" + denial.targetClass + "|" + denial.permissions, ignored -> new Group());
            group.source = denial.source;
            group.targetClass = denial.targetClass;
            group.permissions = denial.permissions;
            group.denials.add(denial);
        }
        //the biggest groups first
        List<String> keys = new ArrayList<String>(mine.keySet());
        keys.sort((one, other) -> Integer.compare(mine.get(other).denials.size(), mine.get(one).denials.size()));
        for (String groupKey : keys)
        {
            Group group = mine.get(groupKey);
            groups.put(groupKey, group);
            if (group.denials.size() == 1)
            {
                denialRow(table, row, group.denials.get(0), depth);
                row++;
                continue;
            }
            List<SelinuxService.Denial> open = group.denials.stream().filter(denial -> whys.containsKey(denial.key()) == false || whys.get(denial.key()).state.equals("allowed") == false).toList();
            //how it can be written: each, a macro covering them all, an attribute they all have (the fewest types first)
            java.util.LinkedHashMap<String, String> choices = new java.util.LinkedHashMap<String, String>();
            java.util.Set<String> commonCalls = null;
            java.util.Set<String> commonAttributes = null;
            for (SelinuxService.Denial denial : open)
            {
                java.util.Set<String> its = new java.util.LinkedHashSet<String>();
                macros.getOrDefault(denial.key(), List.of()).forEach(macro -> its.add(macro.call));
                commonCalls = commonCalls == null ? its : commonCalls;
                commonCalls.retainAll(its);
                java.util.Set<String> has = new java.util.HashSet<String>(attributes.getOrDefault(denial.target, java.util.Set.of()));
                commonAttributes = commonAttributes == null ? has : commonAttributes;
                commonAttributes.retainAll(has);
            }
            for (String call : commonCalls == null ? java.util.Set.<String>of() : commonCalls)
            {
                choices.put("macro:" + call, "macro " + call.replaceAll("\\(.*", ""));
            }
            List<String> shared = new ArrayList<String>(commonAttributes == null ? java.util.Set.<String>of() : commonAttributes);
            shared.sort((one, other) -> Integer.compare(attributeSizes.getOrDefault(one, Integer.MAX_VALUE), attributeSizes.getOrDefault(other, Integer.MAX_VALUE)));
            for (String attribute : shared.subList(0, Math.min(5, shared.size())))
            {
                Integer size = attributeSizes.get(attribute);
                choices.put("attribute:" + attribute, "allow on " + attribute + (size == null || size < 0 ? "" : " (" + size + " types)"));
            }
            choices.put("each", "a rule each (" + open.size() + ")");
            String choice = groupChoice.getOrDefault(groupKey, choices.keySet().iterator().next());
            if (choices.containsKey(choice) == false)
            {
                choice = choices.keySet().iterator().next();
            }
            String chosen = choice;
            boolean opened = openGroups.contains(groupKey);
            WContainerWidget name = treeCell(table, row, depth);
            WText toggle = new WText(opened ? "&minus;" : "+", TextFormat.UnsafeXHTML);
            toggle.setToolTip(opened ? "Close its targets" : "Its targets, one a row");
            toggle.setAttributeValue("style", "display: inline-block; width: 16px; text-align: center; cursor: pointer; color: #555; font-family: monospace; user-select: none;");
            toggle.clicked().addListener(this, () -> {
                if (openGroups.remove(groupKey) == false)
                {
                    openGroups.add(groupKey);
                }
                draw();
            });
            name.addWidget(toggle);
            WCheckBox tick = new WCheckBox();
            tick.setChecked(tickedGroups.containsKey(groupKey));
            tick.setDisabled(open.isEmpty());
            tick.setMargin(4, Side.Right);
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (tick.isChecked())
                {
                    tickedGroups.put(groupKey, groupChoice.getOrDefault(groupKey, chosen));
                }
                else
                {
                    tickedGroups.remove(groupKey);
                }
                updateRules();
            };
            tick.checked().addListener(this, toggled);
            tick.unChecked().addListener(this, toggled);
            name.addWidget(tick);
            WText what = new WText(group.targetClass + " { " + group.permissions + " } on " + group.denials.size() + " types", TextFormat.Plain);
            what.setAttributeValue("style", "font-family: monospace; font-size: 12px; font-weight: 600;");
            what.setToolTip(String.join(", ", group.denials.stream().map(denial -> denial.target).toList()));
            name.addWidget(what);
            WComboBox how = new WComboBox();
            choices.values().forEach(how::addItem);
            List<String> ids = new ArrayList<String>(choices.keySet());
            how.setCurrentIndex(ids.indexOf(choice));
            how.setToolTip("How it's written in the module" + (searched.containsKey(key) ? "" : " - find macros (on the process) for macros and attributes they share"));
            how.setAttributeValue("style", "width: auto; max-width: 260px; display: inline-block; font-size: 12px; padding: 0 4px; height: auto;");
            how.changed().addListener(this, () -> {
                String picked = ids.get(Math.max(0, how.getCurrentIndex()));
                groupChoice.put(groupKey, picked);
                if (tickedGroups.containsKey(groupKey))
                {
                    tickedGroups.put(groupKey, picked);
                }
                updateRules();
                draw();
            });
            table.getElementAt(row, 3).addWidget(how);
            int times = group.denials.stream().mapToInt(denial -> denial.count).sum();
            table.getElementAt(row, 4).addWidget(new WText(times + (times == 1 ? " time" : " times"), TextFormat.Plain));
            long allowed = group.denials.size() - open.size();
            String now = allowed == 0 ? "no rule allows them" : open.isEmpty() ? "allowed now" : allowed + " allowed now";
            WText nowText = new WText(now, TextFormat.Plain);
            nowText.setAttributeValue("style", (open.isEmpty() ? "color: #3c763d;" : "color: #333;") + " margin-right: 8px;");
            table.getElementAt(row, 5).addWidget(nowText);
            if (chosen.startsWith("attribute:") || chosen.startsWith("macro:"))
            {
                String careful = chosen.startsWith("attribute:") ? "all " + chosen.substring("attribute:".length()) + ", not just these" : "all of a kind";
                WText carefulText = new WText("careful: " + careful, TextFormat.Plain);
                carefulText.setToolTip(chosen.startsWith("attribute:") ? "The rule reaches every type with the attribute " + chosen.substring("attribute:".length()) + ", not just the " + group.denials.size() + " denied" : selinux().caution(new SelinuxService.Macro(chosen.substring("macro:".length()), 0, true)));
                carefulText.setAttributeValue("style", "color: #a94442; margin-right: 8px;");
                table.getElementAt(row, 5).addWidget(carefulText);
                if (chosen.startsWith("macro:"))
                {
                    table.getElementAt(row, 5).addWidget(action("what it grants\u2026", "The interface as it's written", () -> workspace.showDefinition(chosen.substring("macro:".length()).replaceAll("\\(.*", ""))));
                }
            }
            cells(table, row, 6);
            nowrap(table, row, 4);
            indent(table, row, depth);
            row++;
            if (opened)
            {
                for (SelinuxService.Denial denial : group.denials)
                {
                    denialRow(table, row, denial, depth + 1);
                    row++;
                }
            }
        }
        return row;
    }

    /** the macros ticked that cover a denial */
    private boolean coveredByMacro(SelinuxService.Denial denial)
    {
        List<SelinuxService.Macro> found = macros.get(denial.key());
        return found != null && found.stream().anyMatch(macro -> tickedCalls.contains(macro.call));
    }

    /** restarts the service (pressed twice), then traces it again - since it started */
    private void restart(WPushButton button, String unit)
    {
        String client = clientID;
        if (button.getText().toString().startsWith("Really") == false)
        {
            button.setText("Really restart " + unit + " on " + nameOf(client) + "?");
            button.addStyleClass("btn-danger");
            eu.webtoolkit.jwt.WTimer timer = new eu.webtoolkit.jwt.WTimer();
            timer.setSingleShot(true);
            timer.setInterval(java.time.Duration.ofSeconds(8));
            timer.timeout().addListener(this, () -> {
                button.removeStyleClass("btn-danger");
                button.setText("Restart " + unit);
            });
            timer.start();
            return;
        }
        button.removeStyleClass("btn-danger");
        button.setText("Restart " + unit);
        busy.run(button, "Restarting " + unit + " on " + nameOf(client), () -> ((CapoServer) CapoApplication.getApplication()).getServicesService().change(client, unit, "restart"), (ServicesService.Result result) -> {
            if (result.exit != 0)
            {
                say("Couldn't restart " + unit + " (exit " + result.exit + "): " + result.output.trim(), "#a94442");
                return;
            }
            say("Restarted " + unit + ". Tracing it again: what's denied since it started.", "#3c763d");
            since.setCurrentIndex(0);
            trace();
        }, exception -> say("Couldn't restart " + unit + ": " + exception.getMessage(), "#a94442"));
    }

    /** +/- opening a row to its denials (asking audit2why about them the first time) */
    private WText toggle(String key, List<SelinuxService.Denial> denials)
    {
        boolean opened = open.contains(key);
        WText toggle = new WText(opened ? "&minus;" : "+", TextFormat.UnsafeXHTML);
        toggle.setToolTip(opened ? "Close its denials" : "Its denials, one kind a row: tick the ones to allow, and add them to a module");
        toggle.clicked().addListener(this, () -> {
            if (open.remove(key) == false)
            {
                open.add(key);
                explain(denials);
            }
            draw();
        });
        //as the tree on the left draws it
        toggle.setAttributeValue("style", "display: inline-block; width: 16px; text-align: center; cursor: pointer; color: #555; font-family: monospace; user-select: none;");
        return toggle;
    }

    /** audit2why on the denials not yet asked about: allowed now, a missing rule, a boolean */
    private void explain(List<SelinuxService.Denial> denials)
    {
        List<SelinuxService.Denial> asking = denials.stream().filter(denial -> whys.containsKey(denial.key()) == false).toList();
        String client = clientID;
        if (asking.isEmpty() || client == null)
        {
            return;
        }
        busy.run(traceButton, "Asking audit2why about " + asking.size() + " kind" + (asking.size() == 1 ? "" : "s") + " of denial", () -> selinux().why(client, asking), (java.util.Map<String, SelinuxService.Why> said) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            whys.putAll(said);
            //allowed now: nothing to add
            said.forEach((key, why) -> {
                if (why.state.equals("allowed"))
                {
                    ticked.remove(key);
                }
            });
            updateRules();
            draw();
        }, exception -> say("Couldn't ask audit2why: " + exception.getMessage(), "#a94442"));
    }

    /** one denial, a leaf under its process: ticked to allow; what it was denied (the rule that allows it in its tooltip), the path, how often, whether it's allowed now, what to be careful of */
    private void denialRow(WTable table, int row, SelinuxService.Denial denial, int depth)
    {
        SelinuxService.Why why = whys.get(denial.key());
        WContainerWidget name = treeCell(table, row, depth);
        name.addWidget(leaf());
        WCheckBox tick = new WCheckBox();
        tick.setChecked(ticked.containsKey(denial.key()));
        tick.setDisabled(why != null && why.state.equals("allowed"));
        tick.setMargin(4, Side.Right);
        eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
            if (tick.isChecked())
            {
                ticked.put(denial.key(), denial);
            }
            else
            {
                ticked.remove(denial.key());
            }
            updateRules();
        };
        tick.checked().addListener(this, toggled);
        tick.unChecked().addListener(this, toggled);
        name.addWidget(tick);
        WText what = new WText((denial.target.equals(denial.source) ? "self" : denial.target) + ":" + denial.targetClass + " { " + denial.permissions + " }", TextFormat.Plain);
        what.setAttributeValue("style", "font-family: monospace; font-size: 12px;");
        what.setToolTip(new com.delcyon.capo.resources.PolicyModule.Allow(denial.source, denial.target, denial.targetClass, List.of(denial.permissions.split("\\s+"))).text() + " - " + denial.command + (denial.permissive ? ", only logged" : ", blocked"));
        name.addWidget(what);
        WText path = new WText(denial.path, TextFormat.Plain);
        path.setAttributeValue("style", "overflow-wrap: anywhere;");
        table.getElementAt(row, 3).addWidget(path);
        table.getElementAt(row, 4).addWidget(new WText(denial.count + (denial.count == 1 ? " time" : " times"), TextFormat.Plain));
        String now = why == null ? "\u2026" : switch (why.state)
        {
            case "allowed" -> "allowed now";
            case "missing" -> "no rule allows it";
            case "boolean" -> "the boolean " + why.booleanName + " would allow it";
            default -> why.said;
        };
        List<SelinuxService.Macro> found = macros.get(denial.key());
        boolean reopened = why != null && why.state.equals("allowed") && (workspace == null ? List.<com.delcyon.capo.resources.PolicyModule.Allow>of() : workspace.removedAllows()).stream().anyMatch(allow -> allow.source.equals(denial.source) && allow.target.equals(denial.target) && allow.targetClass.equals(denial.targetClass) && List.of(denial.permissions.split("\\s+")).stream().anyMatch(allow.permissions::contains));
        if (reopened)
        {
            now += " \u2013 a rule taken out allowed it";
        }
        String narrower = advice.coveredBy(denial);
        if (narrower != null)
        {
            now += " \u2013 a ticked narrower way covers it: " + narrower;
        }
        else if (coveredByMacro(denial))
        {
            now += " \u2013 a ticked macro covers it";
        }
        else if (found != null && found.isEmpty() == false && (why == null || why.state.equals("allowed") == false))
        {
            now += " \u2013 macro: " + chosen.getOrDefault(denial.key(), found.get(0).call).replaceAll("\\(.*", "");
        }
        WText nowText = new WText(now, TextFormat.Plain);
        if (found != null && found.size() > 1)
        {
            nowText.setToolTip("Macros that would allow it, closest first: " + String.join(", ", found.stream().map(macro -> macro.call).toList()));
        }
        nowText.setAttributeValue("style", (why == null ? "color: #6c757d;" : reopened ? "color: #a94442;" : why.state.equals("allowed") ? "color: #3c763d;" : why.state.equals("boolean") ? "color: #8a6d3b;" : "color: #333;") + " margin-right: 8px;");
        table.getElementAt(row, 5).addWidget(nowText);
        String careful = tracer.caution(denial);
        if (careful.isEmpty() == false)
        {
            WText carefulText = new WText("careful: " + careful, TextFormat.Plain);
            carefulText.setAttributeValue("style", "color: #a94442; margin-right: 8px;");
            table.getElementAt(row, 5).addWidget(carefulText);
        }
        //what else to do with it: a domain of its own for what it runs, a label for what it reaches
        if (denial.permissions.contains("execute_no_trans") && denial.path.startsWith("/"))
        {
            boolean existing = denial.target.endsWith("_exec_t") && denial.target.equals("bin_t") == false;
            String base = denial.path.substring(denial.path.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9]+", "_").toLowerCase();
            String suggested = existing ? denial.target.substring(0, denial.target.length() - "_exec_t".length()) + "_t" : denial.source.replaceAll("_t$", "") + "_" + base + "_t";
            table.getElementAt(row, 5).addWidget(action("give it a domain\u2026", "Start " + denial.path + " in a domain of its own when " + denial.source + " runs it", () -> workspace.openStart(denial.path, suggested, existing ? denial.target : "", denial.source, existing == false, denial.target)));
        }
        if (SelinuxTrace.CATCH_ALL.containsKey(denial.target) && denial.permissions.contains("execute_no_trans") == false)
        {
            //its directory (two levels down: /var/ossec) and all in it, a type of the program's own (wazuh_var_t), in place of the catch-all
            String[] parts = denial.path.split("/");
            String pattern = denial.path.startsWith("/") ? (parts.length > 3 ? "/" + parts[1] + "/" + parts[2] + "(/.*)?" : denial.path) : "";
            String type = denial.source.replaceAll("_.*$", "") + "_" + denial.target;
            table.getElementAt(row, 5).addWidget(action("label it\u2026", "Give " + (pattern.isEmpty() ? "its path" : pattern) + " a type of its own (an .fc line) in place of " + denial.target + ": rules on " + denial.target + " move to it", () -> workspace.openLabel(pattern, "", type, denial.target)));
        }
        cells(table, row, 6);
        nowrap(table, row, 4);
        indent(table, row, depth);
    }

    private WText action(String label, String tip, Runnable go)
    {
        WText link = navLink(label, tip, go);
        link.setAttributeValue("style", "font-size: 12px; margin-left: 6px; white-space: nowrap;");
        return link;
    }

    /** the narrower ways for what's traced: its domains' denials */
    private void advise(SelinuxTrace.Trace read)
    {
        String client = clientID;
        java.util.Map<String, SelinuxService.Denial> denials = new java.util.LinkedHashMap<String, SelinuxService.Denial>();
        read.steps.forEach(step -> step.denials.forEach(denial -> denials.putIfAbsent(denial.key(), denial)));
        read.seen.forEach(one -> one.denials.forEach(denial -> denials.putIfAbsent(denial.key(), denial)));
        List<SelinuxService.Denial> theirs = denials.values().stream().filter(denial -> read.domains.contains(denial.source)).toList();
        if (theirs.isEmpty())
        {
            advice.clear();
            return;
        }
        com.delcyon.capo.resources.PolicyModule module = workspace == null ? null : workspace.module();
        busy.run(traceButton, "Looking for narrower ways for " + theirs.size() + " kind" + (theirs.size() == 1 ? "" : "s") + " of denial", () -> selinux().advise(client, theirs, module), (com.delcyon.capo.resources.SelinuxAdvice.Advice found) -> {
            if (client.equals(clientID) && trace == read)
            {
                advice.show(found, theirs.size());
                updateRules();
                draw();
            }
        }, exception -> advice.failed(exception.getMessage()));
    }

    /** the rules the ticked denials become, into the module change */
    private void updateRules()
    {
        List<com.delcyon.capo.resources.PolicyModule.Allow> rules = new ArrayList<com.delcyon.capo.resources.PolicyModule.Allow>();
        //a group ticked: its denials as a macro, a rule on an attribute, or each
        java.util.Set<String> calls = new java.util.LinkedHashSet<String>(tickedCalls);
        java.util.Set<String> inGroups = new java.util.HashSet<String>();
        for (java.util.Map.Entry<String, String> one : tickedGroups.entrySet())
        {
            Group group = groups.get(one.getKey());
            if (group == null)
            {
                continue;
            }
            String choice = one.getValue();
            if (choice.startsWith("macro:"))
            {
                calls.add(choice.substring("macro:".length()));
                group.denials.forEach(denial -> inGroups.add(denial.key()));
            }
            else if (choice.startsWith("attribute:"))
            {
                com.delcyon.capo.resources.PolicyModule.Allow rule = new com.delcyon.capo.resources.PolicyModule.Allow(group.source, choice.substring("attribute:".length()), group.targetClass, List.of(group.permissions.split("\\s+")));
                rule.onAttribute = true;
                rules.add(rule);
                group.denials.forEach(denial -> inGroups.add(denial.key()));
            }
            else
            {
                for (SelinuxService.Denial denial : group.denials)
                {
                    SelinuxService.Why why = whys.get(denial.key());
                    if ((why == null || why.state.equals("allowed") == false) && coveredByMacro(denial) == false)
                    {
                        rules.add(new com.delcyon.capo.resources.PolicyModule.Allow(denial.source, denial.target, denial.targetClass, List.of(denial.permissions.split("\\s+"))));
                    }
                    inGroups.add(denial.key());
                }
            }
        }
        //the narrower ways ticked
        List<String> replaced = new ArrayList<String>();
        List<com.delcyon.capo.resources.PolicyModule.TypeDeclaration> types = new ArrayList<com.delcyon.capo.resources.PolicyModule.TypeDeclaration>();
        for (com.delcyon.capo.resources.SelinuxAdvice.Choice choice : advice.tickedChoices())
        {
            calls.addAll(choice.change.calls);
            rules.addAll(choice.change.rules);
            types.addAll(choice.change.types);
            replaced.addAll(choice.replaced);
        }
        for (SelinuxService.Denial denial : ticked.values())
        {
            if (coveredByMacro(denial) || inGroups.contains(denial.key()) || advice.coveredBy(denial) != null)
            {
                continue;
            }
            rules.add(new com.delcyon.capo.resources.PolicyModule.Allow(denial.source, denial.target, denial.targetClass, List.of(denial.permissions.split("\\s+"))));
        }
        pendingRules.clear();
        pendingRules.addAll(rules);
        pendingCalls.clear();
        pendingCalls.addAll(calls);
        pendingTypes.clear();
        pendingTypes.addAll(types);
        pendingReplaced.clear();
        pendingReplaced.addAll(replaced);
        int count = rules.size() + calls.size() + types.size() + replaced.size();
        String module = workspace == null ? "" : workspace.moduleName();
        addTicked.setText("Add the ticked (" + count + ") to " + (module.isEmpty() ? "the module" : module));
        addTicked.setDisabled(count == 0 || module.isEmpty());
        addTicked.setHidden(trace == null);
    }

    /** the module below given what's ticked; the ticks cleared */
    private void addTickedToModule()
    {
        if (workspace == null || workspace.isOpen() == false)
        {
            say("Open a module first (Library, or + New module there)", "#a94442");
            return;
        }
        com.delcyon.capo.resources.PolicyModule.Change added = new com.delcyon.capo.resources.PolicyModule.Change();
        added.rules.addAll(pendingRules);
        added.calls.addAll(pendingCalls);
        added.types.addAll(pendingTypes);
        //what a narrower way takes the place of: the module's lines as they are now
        com.delcyon.capo.resources.PolicyModule module = workspace.module();
        if (module != null)
        {
            module.statements().stream().filter(statement -> pendingReplaced.contains(statement.text.trim())).forEach(statement -> added.removeTe.add(statement.line));
        }
        try
        {
            com.delcyon.capo.resources.PolicyModule.Changed changed = workspace.apply(added);
            say("Added to " + workspace.moduleName() + ": " + pendingRules.size() + " rule" + (pendingRules.size() == 1 ? "" : "s") + ", " + pendingCalls.size() + " macro call" + (pendingCalls.size() == 1 ? "" : "s") + (pendingTypes.isEmpty() ? "" : ", " + pendingTypes.size() + " type" + (pendingTypes.size() == 1 ? "" : "s")) + (added.removeTe.isEmpty() ? "" : "; " + added.removeTe.size() + " of its lines taken out") + (changed.notes.isEmpty() ? "" : " (" + String.join("; ", changed.notes) + ")") + ". Check it builds, install it, restart the service and trace again.", "#3c763d");
            ticked.clear();
            tickedCalls.clear();
            tickedGroups.clear();
            advice.untick();
            updateRules();
            draw();
        }
        catch (Exception exception)
        {
            say("Couldn't add them: " + exception.getMessage(), "#a94442");
        }
    }

    /** the module worked on, shown under the trace (Library shows it otherwise) */
    public void host(WModuleWorkspace workspace)
    {
        this.workspace = workspace;
        if (workspace.getParent() != workspaceSlot)
        {
            workspace.removeFromParent();
            workspaceSlot.addWidget(workspace);
        }
        workspace.setHidden(workspace.isOpen() == false);
        updateRules();
    }

    /** the library's module for what's traced opened below, unless one is open: the one for the service, or named for the domain */
    private void openModuleFor(String unit, String domain)
    {
        if (workspace == null || workspace.isOpen())
        {
            return;
        }
        try
        {
            String module = selinux().moduleFor(unit, domain);
            if (module != null)
            {
                workspace.openFromLibrary(module);
            }
        }
        catch (Exception exception)
        {
            say("Couldn't open its module: " + exception.getMessage(), "#a94442");
        }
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

    /** restorecon on a program: pressed twice */
    private void relabel(WPushButton button, String path)
    {
        if (button.getText().toString().startsWith("Really") == false)
        {
            button.setText("Really relabel " + path + "?");
            button.addStyleClass("btn-danger");
            eu.webtoolkit.jwt.WTimer timer = new eu.webtoolkit.jwt.WTimer();
            timer.setSingleShot(true);
            timer.setInterval(java.time.Duration.ofSeconds(8));
            timer.timeout().addListener(this, () -> {
                button.removeStyleClass("btn-danger");
                button.setText("Put the label right: " + path);
            });
            timer.start();
            return;
        }
        button.removeStyleClass("btn-danger");
        button.setText("Put the label right: " + path);
        String client = clientID;
        busy.run(button, "Relabeling " + path + " on " + nameOf(client), () -> selinux().restorecon(client, path), (SelinuxService.Changed changed) -> {
            say((changed.worked() ? "" : "restorecon failed (exit " + changed.exit + "): ") + changed.output.trim() + (changed.worked() ? " - the service gets its domain at its next start (Services tab, Restart); then Trace again." : ""), changed.worked() ? "#3c763d" : "#a94442");
        }, exception -> say("Couldn't relabel it: " + exception.getMessage(), "#a94442"));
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
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: " + color + ";");
    }
}
