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

    public WSelinuxTrace(Consumer<String> showDenials)
    {
        this.showDenials = showDenials;
        WText about = new WText("How a service got the SELinux domain it runs in: systemd (init_t) runs the program its unit starts; that program's label (and the policy's rule for it) decides the domain; each process it starts keeps that domain unless what it runs has one of its own. Beside each step, what looks wrong and its denials since boot. Or trace a domain: the processes running in it.", TextFormat.Plain);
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
        traceButton.addStyleClass("btn-primary");
        traceButton.setToolTip("Read its processes, how the service starts, and its denials since boot - nothing's changed");
        traceButton.clicked().addListener(this, this::trace);
        bar.addWidget(traceButton);
        addWidget(bar);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        addWidget(message);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 12px; font-size: 15px;");
        addWidget(heading);
        problems.setMargin(4, Side.Top);
        addWidget(problems);
        fixes.setMargin(6, Side.Top);
        addWidget(fixes);
        stepsTitle.setInline(false);
        stepsTitle.setAttributeValue("style", "font-weight: 600; margin-top: 12px;");
        addWidget(stepsTitle);
        stepsBox.setAttributeValue("style", "max-height: max(200px, calc(50vh - 200px)); overflow: auto; border: 1px solid #ddd;");
        steps.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        stepsBox.addWidget(steps);
        addWidget(stepsBox);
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
        busy.run(traceButton, "Tracing " + (unit.isEmpty() ? type : unit) + " on " + nameOf(client), () -> selinux().trace(client, unit, type), (SelinuxTrace.Trace read) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            message.setText("");
            trace = read;
            draw();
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
            return;
        }
        //wazuh-agent.service runs as wazuh_control_t (permissive) - 297 kinds of denial since boot
        List<String> parts = new ArrayList<String>();
        for (String one : trace.domains)
        {
            int[] counts = trace.denials.getOrDefault(one, new int[2]);
            parts.add(one + (trace.permissive.contains(one) ? " (permissive - only logged)" : "") + (counts[0] == 0 ? "" : ", " + counts[0] + " kinds of denial since boot"));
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
        if (trace.unit != null && trace.unit.programs.stream().anyMatch(program -> program.rulesUnknown.isEmpty() == false))
        {
            fixes.addWidget(grey("The policy's rules for each program aren't shown: sesearch isn't installed here (setools-console). The domain is seen from what runs."));
        }
        header(steps, "Process", "PID", "Domain", "How it got there", "Denials since boot", "What's wrong");
        int row = 1;
        for (SelinuxTrace.Step step : trace.steps)
        {
            String indent = step.depth == 0 ? "" : "\u2003".repeat(step.depth - 1) + "\u2514 ";
            steps.getElementAt(row, 0).addWidget(new WText(indent + step.what + (step.main ? " (main)" : ""), TextFormat.Plain));
            steps.getElementAt(row, 1).addWidget(new WText(step.pid, TextFormat.Plain));
            steps.getElementAt(row, 2).addWidget(new WText(step.depth == 1 ? "labeled " + step.domain : step.domain, TextFormat.Plain));
            steps.getElementAt(row, 3).addWidget(new WText(step.how, TextFormat.Plain));
            steps.getElementAt(row, 4).addWidget(new WText(step.depth == 1 || step.depth == 0 && trace.unit != null ? "" : step.denialKinds == 0 ? "none" : step.denialKinds + " kinds, " + step.denialTimes + " times", TextFormat.Plain));
            WText wrong = new WText(step.problem, TextFormat.Plain);
            wrong.setAttributeValue("style", "color: #a94442;");
            steps.getElementAt(row, 5).addWidget(wrong);
            cells(steps, row, 6);
            for (int column : new int[] { 1, 2, 4 })
            {
                steps.getElementAt(row, column).setAttributeValue("style", steps.getElementAt(row, column).getAttributeValue("style") + " white-space: nowrap;");
            }
            row++;
        }
        //the commands each domain's denials show, and a way to them on Denials
        WText title = new WText("Commands seen in its denials since boot", TextFormat.Plain);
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
            title.setText("No denials since boot in " + (trace.domains.isEmpty() ? "its domains" : String.join(", ", trace.domains)));
        }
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
