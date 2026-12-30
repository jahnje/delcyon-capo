package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Supplier;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.elements.SelinuxElement;
import com.delcyon.capo.resources.SelinuxAdvice;
import com.delcyon.capo.resources.SelinuxService;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * A module's Denials: what its domains were denied on the machine, one a row - pick one, and its details and what to do
 * with it show below (as in Trace).
 */
public class WModuleDenials extends WContainerWidget implements ClientNames, HeadedTables, NavLinks, Chips
{
    private static final String[] COLUMNS = { "Last", "Times", "Command", "Domain \u2192 target", "Class", "Permissions", "Path", "Status" };
    private static final String[] SINCE_LABELS = { "recently (10 minutes)", "today", "yesterday", "this week", "this month", "since boot" };
    private static final List<String> SINCE = List.of("recent", "today", "yesterday", "this-week", "this-month", "boot");

    private final DenialFacts facts;
    private final WModuleWorkspace workspace;
    /** the domains it's for: the module's, or those given */
    private final Supplier<java.util.Set<String>> domains;
    private final WComboBox since = new WComboBox();
    private final WLineEdit filter = new WLineEdit();
    private final WComboBox showing = new WComboBox();
    private final WPushButton search = new WPushButton("Search the audit log");
    private final WText message = new WText("", TextFormat.Plain);
    private final WText heading = new WText("", TextFormat.Plain);
    private final WContainerWidget box = new WContainerWidget();
    private final WTable table = headed();
    private final WDenialDetails details;
    private final BusyButtons busy = new BusyButtons(text -> say(text, "#8a6d3b"));
    private String clientID;
    private List<SelinuxService.Denial> denials;
    private String selected;

    public WModuleDenials(WModuleWorkspace workspace, DenialFacts facts, Supplier<java.util.Set<String>> domains)
    {
        this.workspace = workspace;
        this.facts = facts;
        this.domains = domains;
        this.details = new WDenialDetails(workspace, facts, () -> clientID, this::draw);
        WContainerWidget bar = new WContainerWidget();
        for (String label : SINCE_LABELS)
        {
            since.addItem(label);
        }
        since.setCurrentIndex(1);
        since.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        since.changed().addListener(this, this::read);
        bar.addWidget(since);
        search.addStyleClass("btn-primary");
        search.setToolTip("ausearch on the machine: what its domains were denied - nothing's changed");
        search.clicked().addListener(this, this::read);
        bar.addWidget(search);
        showing.addItem("what needs a decision");
        showing.addItem("everything");
        showing.setAttributeValue("style", "width: auto; display: inline-block; margin: 0 6px 0 16px;");
        showing.changed().addListener(this, this::draw);
        bar.addWidget(showing);
        filter.setPlaceholderText("filter: command, type, class, permission or path");
        filter.setAttributeValue("style", "width: 280px; display: inline-block; margin-left: 6px;");
        filter.keyWentUp().addListener(this, this::draw);
        bar.addWidget(filter);
        addWidget(bar);
        message.setInline(false);
        addWidget(message);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin: 8px 0 4px 0;");
        addWidget(heading);
        box.setAttributeValue("style", "max-height: max(220px, calc(45vh - 120px)); overflow: auto; border: 1px solid #ddd;");
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        box.addWidget(table);
        addWidget(box);
        addWidget(details);
    }

    private SelinuxService selinux()
    {
        return ((CapoServer) CapoApplication.getApplication()).getSelinuxService();
    }

    public void setClient(String clientID)
    {
        if (java.util.Objects.equals(clientID, this.clientID) == false)
        {
            this.clientID = clientID;
            denials = null;
            selected = null;
            message.setText("");
            draw();
        }
    }

    /** shown: read the first time */
    public void shown()
    {
        if (denials == null)
        {
            read();
        }
        else
        {
            draw();
        }
    }

    /** read again (another module, say) */
    public void reset()
    {
        denials = null;
        selected = null;
        draw();
    }

    private void read()
    {
        String client = clientID;
        java.util.Set<String> theirs = domains.get();
        if (client == null)
        {
            return;
        }
        if (theirs.isEmpty())
        {
            say("The module declares no domain yet: its denials can't be told apart. Trace a service or a domain.", "#8a6d3b");
            return;
        }
        String when = SINCE.get(Math.max(0, since.getCurrentIndex()));
        com.delcyon.capo.resources.PolicyModule module = workspace.module();
        busy.run(search, "Searching " + nameOf(client) + "'s audit log for " + String.join(", ", theirs), () -> {
            List<SelinuxService.Denial> found = selinux().denials(client, when).stream().filter(denial -> theirs.contains(denial.source)).toList();
            java.util.Map<String, SelinuxService.Why> said = found.isEmpty() ? java.util.Map.of() : selinux().why(client, found.stream().filter(denial -> facts.whys.containsKey(denial.key()) == false).toList());
            SelinuxAdvice.Advice advice = found.isEmpty() ? null : selinux().advise(client, found, module);
            return new Object[] { found, said, advice };
        }, (Object[] read) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            @SuppressWarnings("unchecked")
            List<SelinuxService.Denial> found = (List<SelinuxService.Denial>) read[0];
            @SuppressWarnings("unchecked")
            java.util.Map<String, SelinuxService.Why> said = (java.util.Map<String, SelinuxService.Why>) read[1];
            denials = new ArrayList<SelinuxService.Denial>(found);
            facts.whys.putAll(said);
            if (read[2] != null)
            {
                facts.suggested((SelinuxAdvice.Advice) read[2]);
            }
            message.setText("");
            draw();
            details.redraw();
        }, exception -> say("Couldn't search its audit log: " + exception.getMessage(), "#a94442"));
    }

    private void draw()
    {
        table.clear();
        boolean have = denials != null;
        box.setHidden(have == false);
        details.setHidden(have == false);
        if (have == false)
        {
            heading.setText("");
            return;
        }
        boolean all = showing.getCurrentIndex() == 1;
        String words = filter.getText().trim().toLowerCase();
        List<SelinuxService.Denial> shown = denials.stream().filter(denial -> (all || facts.decided(denial) == false) && (words.isEmpty() || (denial.command + " " + denial.source + " " + denial.target + " " + denial.targetClass + " " + denial.permissions + " " + denial.path).toLowerCase().contains(words))).toList();
        long open = denials.stream().filter(denial -> facts.decided(denial) == false).count();
        long installed = workspace.lastInstalled();
        long before = installed == 0 ? 0 : denials.stream().filter(denial -> facts.decided(denial) == false && denial.last > 0 && denial.last < installed).count();
        heading.setText(String.join(", ", domains.get()) + ": " + denials.size() + " kinds of denial " + SINCE_LABELS[Math.max(0, since.getCurrentIndex())] + " - " + open + " need" + (open == 1 ? "s" : "") + " a decision" + (before == 0 ? "" : ", " + (before == open ? "all" : before + "") + " from before " + workspace.moduleName() + " was last installed (" + new SimpleDateFormat("MM-dd HH:mm").format(new Date(installed)) + ")") + (shown.size() == denials.size() ? "" : " (" + shown.size() + " shown)"));
        if (selected == null || shown.stream().noneMatch(denial -> denial.key().equals(selected)))
        {
            selected = shown.isEmpty() ? null : shown.get(0).key();
            if (selected == null)
            {
                details.nothing(all ? "Nothing was denied then." : "Nothing needs a decision. Show everything to see it all.");
            }
            else
            {
                SelinuxService.Denial first = shown.get(0);
                details.showDenials(title(first), List.of(first));
            }
        }
        header(table, COLUMNS);
        SimpleDateFormat format = new SimpleDateFormat("MM-dd HH:mm:ss");
        int row = 1;
        for (SelinuxService.Denial denial : shown)
        {
            table.getElementAt(row, 0).addWidget(new WText(denial.last > 0 ? format.format(new Date(denial.last)) : "", TextFormat.Plain));
            table.getElementAt(row, 1).addWidget(new WText(denial.count + "", TextFormat.Plain));
            table.getElementAt(row, 2).addWidget(new WText(denial.command, TextFormat.Plain));
            table.getElementAt(row, 3).addWidget(new WText(denial.source + " \u2192 " + (denial.target.equals(denial.source) ? "self" : denial.target), TextFormat.Plain));
            table.getElementAt(row, 4).addWidget(new WText(denial.targetClass, TextFormat.Plain));
            table.getElementAt(row, 5).addWidget(new WText(denial.permissions, TextFormat.Plain));
            WText path = new WText(denial.path, TextFormat.Plain);
            path.setAttributeValue("style", "overflow-wrap: anywhere;");
            table.getElementAt(row, 6).addWidget(path);
            table.getElementAt(row, 7).addWidget(chip(facts.status(denial)));
            cells(table, row, COLUMNS.length);
            boolean picked = denial.key().equals(selected);
            for (int column = 0; column < COLUMNS.length; column++)
            {
                WContainerWidget cell = table.getElementAt(row, column);
                cell.setAttributeValue("style", cell.getAttributeValue("style") + " cursor: pointer;" + (column < 2 ? " white-space: nowrap;" : "") + (picked ? " background: #d9edf7;" + (column == 0 ? " box-shadow: inset 3px 0 0 #337ab7;" : "") : ""));
                cell.clicked().addListener(this, () -> {
                    if (denial.key().equals(selected) == false)
                    {
                        selected = denial.key();
                        details.showDenials(title(denial), List.of(denial));
                        draw();
                    }
                });
            }
            row++;
        }
    }

    private String title(SelinuxService.Denial denial)
    {
        return denial.command + ": " + (denial.target.equals(denial.source) ? "self" : denial.target) + ":" + denial.targetClass + " { " + denial.permissions + " }";
    }

    private void say(String text, String color)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: " + color + ";");
    }
}
