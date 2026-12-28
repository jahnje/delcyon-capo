package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.elements.SelinuxElement;
import com.delcyon.capo.resources.SelinuxService;
import com.delcyon.capo.resources.SelinuxService.Denial;
import com.delcyon.capo.resources.SelinuxService.Module;
import com.delcyon.capo.resources.SelinuxService.SeBoolean;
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
 * A client's SELinux, its views as sub-tabs: whether it's enforcing now and at boot (Status), its booleans, the denials in its audit log -
 * ticked ones put through audit2allow (the rules that would allow them) or audit2why (why, and whether a boolean would)
 * - and its policy modules. Each view is read from the machine when it's shown.
 */
public class WSelinuxPanel extends WContainerWidget implements ClientNames, HeadedTables, NavLinks, Located
{
    private static final String[] VIEWS = { "Status", "Booleans", "Denials", "Modules" };
    private static final String[] BOOLEAN_SHOWS = { "Everything", "Changed from default", "On", "Off" };
    private static final String[] MODULE_SHOWS = { "Added here", "Everything", "Disabled" };
    private static final String[] SINCE_LABELS = { "since boot", "in the last 10 minutes", "today", "since yesterday", "this week", "this month" };

    private String clientID;
    private int view;
    private SelinuxService.Status status;
    private List<SeBoolean> booleans;
    private List<Denial> denials;
    private List<Module> modules;
    /** the denials ticked, by key */
    private final Set<String> checked = new LinkedHashSet<String>();

    /** the views, as sub-tabs (as Configuration's); the one body - its bar, table and output - moves into the one showing */
    private final eu.webtoolkit.jwt.WTabWidget views = new eu.webtoolkit.jwt.WTabWidget();
    private final List<WContainerWidget> viewBoxes = new ArrayList<WContainerWidget>();
    private final WContainerWidget body = new WContainerWidget();
    private final WText statusLine = new WText("", TextFormat.Plain);
    private final WPushButton readNow = new WPushButton("Read now");
    private final WText message = new WText("", TextFormat.Plain);
    private final WText heading = new WText("", TextFormat.Plain);
    private final WContainerWidget toolBar = new WContainerWidget();
    private final WComboBox show = new WComboBox();
    private final WComboBox since = new WComboBox();
    private final WLineEdit filter = new WLineEdit();
    private final WLineEdit moduleName = new WLineEdit();
    private final WPushButton audit2allow = new WPushButton("audit2allow");
    private final WPushButton audit2why = new WPushButton("audit2why");
    /** command output: sestatus, audit2allow, audit2why */
    private final WContainerWidget detail = new WContainerWidget();
    private final WTable table = headed();
    private final BusyButtons busy = new BusyButtons(text -> {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; color: #8a6d3b;");
    });

    public WSelinuxPanel()
    {
        setMargin(10);
        WText title = new WText("SELinux", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 17px; font-weight: bold;");
        addWidget(title);
        addWidget(new WText("The machine's SELinux: whether it's enforcing now and at boot, its booleans, what it has denied (and audit2allow / audit2why on those), and its policy modules.", TextFormat.Plain));
        views.setMargin(8, Side.Top);
        views.addStyleClass("capo-subtabs");
        for (String name : VIEWS)
        {
            WContainerWidget box = new WContainerWidget();
            viewBoxes.add(box);
            views.addTab(box, name, eu.webtoolkit.jwt.ContentLoading.Eager);
        }
        viewBoxes.get(0).addWidget(body);
        views.currentChanged().addListener(this, (Integer index) -> {
            if (index != view)
            {
                switchTo(index);
            }
        });
        addWidget(views);
        WContainerWidget statusBar = new WContainerWidget();
        statusBar.setMargin(8, Side.Top);
        statusLine.setMargin(8, Side.Right);
        statusBar.addWidget(statusLine);
        readNow.clicked().addListener(this, this::readNow);
        statusBar.addWidget(readNow);
        body.addWidget(statusBar);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        body.addWidget(message);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 12px; font-size: 15px;");
        body.addWidget(heading);
        toolBar.setMargin(4, Side.Bottom);
        show.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        show.changed().addListener(this, this::showView);
        toolBar.addWidget(show);
        for (String label : SINCE_LABELS)
        {
            since.addItem(label);
        }
        since.setCurrentIndex(2);
        since.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        since.setToolTip("How far back to look in its audit log");
        since.changed().addListener(this, this::readNow);
        toolBar.addWidget(since);
        filter.setAttributeValue("style", "width: 260px; display: inline-block; margin-right: 12px;");
        filter.keyWentUp().addListener(this, this::showView);
        toolBar.addWidget(filter);
        moduleName.setPlaceholderText("module name (optional)");
        moduleName.setToolTip("With a name, audit2allow writes a whole module (.te): letters, digits and _");
        moduleName.setAttributeValue("style", "width: 180px; display: inline-block; margin-right: 6px;");
        toolBar.addWidget(moduleName);
        audit2allow.setToolTip("The rules that would allow the ticked denials - only shown, nothing's installed");
        audit2allow.setMargin(6, Side.Right);
        audit2allow.clicked().addListener(this, () -> explain(true));
        toolBar.addWidget(audit2allow);
        audit2why.setToolTip("Why each ticked denial happened, and whether a boolean would allow it");
        audit2why.clicked().addListener(this, () -> explain(false));
        toolBar.addWidget(audit2why);
        body.addWidget(toolBar);
        detail.setHidden(true);
        detail.setAttributeValue("style", "border: 1px solid #ddd; padding: 6px 10px; margin-bottom: 6px; background: #fafbfc;");
        body.addWidget(detail);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: max(320px, calc(100vh - 380px)); overflow: auto; border: 1px solid #ddd;");
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        tableBox.addWidget(table);
        body.addWidget(tableBox);
    }

    private SelinuxService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getSelinuxService();
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID) == false)
        {
            status = null;
            booleans = null;
            denials = null;
            modules = null;
            checked.clear();
            detail.clear();
            detail.setHidden(true);
            message.setText("");
        }
        this.clientID = clientID;
    }

    /** the view asked for (or Status), read from the machine */
    public void load()
    {
        String asked = requested("SELinux", "view");
        view = asked != null && java.util.Arrays.asList(VIEWS).contains(asked) ? java.util.Arrays.asList(VIEWS).indexOf(asked) : view;
        switchTo(view);
    }

    @Override
    public void reportLocation()
    {
        located("view", view == 0 ? null : VIEWS[view]);
    }

    private void switchTo(int to)
    {
        view = to;
        reportLocation();
        if (views.getCurrentIndex() != view)
        {
            views.setCurrentIndex(view);
        }
        //the body into the tab showing
        if (body.getParent() != viewBoxes.get(view))
        {
            if (body.getParent() instanceof WContainerWidget old)
            {
                old.removeWidget(body);
            }
            viewBoxes.get(view).addWidget(body);
        }
        detail.clear();
        detail.setHidden(true);
        show.clear();
        for (String one : view == 1 ? BOOLEAN_SHOWS : view == 3 ? MODULE_SHOWS : new String[0])
        {
            show.addItem(one);
        }
        show.setHidden(view != 1 && view != 3);
        since.setHidden(view != 2);
        moduleName.setHidden(view != 2);
        audit2allow.setHidden(view != 2);
        audit2why.setHidden(view != 2);
        filter.setHidden(view == 0);
        filter.setPlaceholderText(view == 1 ? "filter: name or description" : view == 2 ? "filter: command, type, class, permission or path" : "filter: name");
        readNow.setText(view == 0 ? "Read now" : view == 1 ? "List booleans" : view == 2 ? "Search the audit log" : "List modules");
        boolean have = view == 0 ? status != null : view == 1 ? booleans != null : view == 2 ? denials != null : modules != null;
        showView();
        if (have == false)
        {
            readNow();
        }
    }

    private void readNow()
    {
        String client = clientID;
        int reading = view;
        String sinceWhen = SelinuxElement.SINCE.get(Math.max(0, since.getCurrentIndex()));
        String doing = reading == 0 ? "Reading " + nameOf(client) + "'s SELinux status" : reading == 1 ? "Listing " + nameOf(client) + "'s booleans" : reading == 2 ? "Searching " + nameOf(client) + "'s audit log" : "Listing " + nameOf(client) + "'s modules";
        busy.run(readNow, doing, () -> switch (reading)
        {
            case 0 -> service().status(client);
            case 1 -> service().booleans(client);
            case 2 -> service().denials(client, sinceWhen);
            default -> service().modules(client);
        }, (Object read) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            message.setText("");
            switch (reading)
            {
                case 0 -> status = (SelinuxService.Status) read;
                case 1 -> booleans = castList(read);
                case 2 -> {
                    denials = castList(read);
                    checked.retainAll(denials.stream().map(Denial::key).toList());
                }
                default -> modules = castList(read);
            }
            if (reading == view)
            {
                showView();
            }
        }, exception -> fail("Couldn't read it", exception));
    }

    @SuppressWarnings("unchecked")
    private <T> List<T> castList(Object read)
    {
        return (List<T>) read;
    }

    private void showView()
    {
        table.clear();
        switch (view)
        {
            case 0 -> showStatus();
            case 1 -> showBooleans();
            case 2 -> showDenials();
            default -> showModules();
        }
    }

    // ===================================== status =====================================

    private void showStatus()
    {
        statusLine.setText(nameOf(clientID) + ":");
        if (status == null)
        {
            heading.setText("");
            return;
        }
        heading.setText(status.enabled == false ? "SELinux is disabled" : "SELinux is " + status.mode + (status.bootMode.isEmpty() || status.bootMode.equals(status.mode) ? "" : " now, " + status.bootMode + " at boot"));
        List<String[]> rows = new ArrayList<String[]>();
        rows.add(new String[] { "Now", status.mode, status.mode.equals("enforcing") ? "#3c763d" : "#a94442" });
        rows.add(new String[] { "At boot (/etc/selinux/config)", status.bootMode.isEmpty() ? "(not set)" : status.bootMode, status.bootMode.equals("enforcing") ? "#3c763d" : "#a94442" });
        rows.add(new String[] { "Policy", status.policyType, "#333" });
        rows.add(new String[] { "Relabel at next boot", status.relabel ? "waiting (/.autorelabel)" : "no", status.relabel ? "#8a6d3b" : "#333" });
        List<String> missing = new ArrayList<String>();
        for (String tool : List.of("semanage", "audit2allow", "checkmodule", "semodule_package", "ausearch"))
        {
            if (status.has(tool) == false)
            {
                missing.add(tool);
            }
        }
        rows.add(new String[] { "Tools missing", missing.isEmpty() ? "none" : String.join(", ", missing) + " - " + packagesFor(missing), missing.isEmpty() ? "#333" : "#8a6d3b" });
        headers("Setting", "Value");
        int row = 1;
        for (String[] one : rows)
        {
            table.getElementAt(row, 0).addWidget(colored(one[0], "#333"));
            table.getElementAt(row, 1).addWidget(colored(one[1], one[2]));
            style(row, 2);
            row++;
        }
        if (status.sestatus.isBlank() == false)
        {
            output("sestatus").setText(status.sestatus);
        }
    }

    private String packagesFor(List<String> missing)
    {
        Set<String> packages = new LinkedHashSet<String>();
        for (String tool : missing)
        {
            packages.add(List.of("checkmodule", "semodule_package").contains(tool) ? "checkpolicy" : tool.equals("ausearch") ? "audit" : "policycoreutils-python-utils");
        }
        return "in " + String.join(", ", packages);
    }

    // ===================================== booleans =====================================

    private void showBooleans()
    {
        if (booleans == null)
        {
            statusLine.setText(nameOf(clientID) + ": booleans not listed yet.");
            heading.setText("");
            return;
        }
        statusLine.setText(nameOf(clientID) + ":");
        long on = booleans.stream().filter(one -> one.on).count();
        long changed = booleans.stream().filter(SeBoolean::isChanged).count();
        heading.setText(booleans.size() + " booleans  \u00b7  " + on + " on  \u00b7  " + changed + " changed from default");
        int kind = Math.max(0, show.getCurrentIndex());
        String find = filter.getText().trim().toLowerCase();
        headers("Boolean", "Now", "Default", "Description");
        int row = 1;
        for (SeBoolean one : booleans)
        {
            boolean fits = switch (kind)
            {
                case 1 -> one.isChanged();
                case 2 -> one.on;
                case 3 -> one.on == false;
                default -> true;
            };
            if (fits == false || (find.isEmpty() == false && (one.name + " " + one.description).toLowerCase().contains(find) == false))
            {
                continue;
            }
            table.getElementAt(row, 0).addWidget(colored(one.name, "#333"));
            table.getElementAt(row, 1).addWidget(colored(one.on ? "on" : "off", one.isChanged() ? "#8a6d3b" : one.on ? "#3c763d" : "#6c757d"));
            table.getElementAt(row, 2).addWidget(colored(one.byDefault.isEmpty() ? "?" : one.byDefault, "#6c757d"));
            table.getElementAt(row, 3).addWidget(colored(one.description, "#333"));
            style(row, 4);
            row++;
        }
    }

    // ===================================== denials =====================================

    private void showDenials()
    {
        String when = SINCE_LABELS[Math.max(0, since.getCurrentIndex())];
        if (denials == null)
        {
            statusLine.setText(nameOf(clientID) + ": its audit log not searched yet.");
            heading.setText("");
            updateButtons();
            return;
        }
        statusLine.setText(nameOf(clientID) + ":");
        int times = denials.stream().mapToInt(one -> one.count).sum();
        heading.setText(denials.isEmpty() ? "Nothing denied " + when : denials.size() + " kinds of denial " + when + ", " + times + " times");
        String find = filter.getText().trim().toLowerCase();
        List<Denial> shown = new ArrayList<Denial>();
        for (Denial one : denials)
        {
            if (find.isEmpty() || (one.command + " " + one.describe() + " " + one.path).toLowerCase().contains(find))
            {
                shown.add(one);
            }
        }
        headers("", "Last", "Times", "Command", "Source \u2192 target", "Class", "Permissions", "Path or name");
        List<String> keys = shown.stream().map(Denial::key).toList();
        checked.retainAll(keys);
        WCheckBox all = new WCheckBox();
        all.setToolTip("Tick every row shown");
        all.setChecked(keys.isEmpty() == false && checked.containsAll(keys));
        eu.webtoolkit.jwt.Signal.Listener allToggled = () -> {
            if (all.isChecked())
            {
                checked.addAll(keys);
            }
            else
            {
                checked.removeAll(keys);
            }
            showView();
        };
        all.checked().addListener(this, allToggled);
        all.unChecked().addListener(this, allToggled);
        table.getElementAt(0, 0).addWidget(all);
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        int row = 1;
        for (Denial one : shown)
        {
            WCheckBox check = new WCheckBox();
            check.setChecked(checked.contains(one.key()));
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (check.isChecked())
                {
                    checked.add(one.key());
                }
                else
                {
                    checked.remove(one.key());
                }
                updateButtons();
            };
            check.checked().addListener(this, toggled);
            check.unChecked().addListener(this, toggled);
            table.getElementAt(row, 0).addWidget(check);
            table.getElementAt(row, 1).addWidget(colored(one.last > 0 ? format.format(new Date(one.last)) : "", "#333"));
            table.getElementAt(row, 2).addWidget(colored(one.count + "", "#333"));
            table.getElementAt(row, 3).addWidget(colored(one.command, "#333"));
            table.getElementAt(row, 4).addWidget(colored(one.source + " \u2192 " + one.target, "#333"));
            table.getElementAt(row, 5).addWidget(colored(one.targetClass, "#333"));
            WText permissions = colored(one.permissions + (one.permissive ? " (logged)" : ""), one.permissive ? "#8a6d3b" : "#a94442");
            permissions.setToolTip(one.permissive ? "Only logged, not blocked: its domain (or the machine) is permissive" : "Blocked");
            table.getElementAt(row, 6).addWidget(permissions);
            table.getElementAt(row, 7).addWidget(colored(one.path, "#333"));
            style(row, 8);
            //the short ones on one line
            for (int column : new int[] { 1, 2, 3, 5 })
            {
                table.getElementAt(row, column).setAttributeValue("style", table.getElementAt(row, column).getAttributeValue("style") + " white-space: nowrap;");
            }
            row++;
        }
        updateButtons();
    }

    private void updateButtons()
    {
        int count = ticked().size();
        audit2allow.setText("audit2allow (" + count + ")");
        audit2why.setText("audit2why (" + count + ")");
        audit2allow.setDisabled(count == 0);
        audit2why.setDisabled(count == 0);
    }

    private List<Denial> ticked()
    {
        List<Denial> ticked = new ArrayList<Denial>();
        if (denials != null)
        {
            for (Denial one : denials)
            {
                if (checked.contains(one.key()))
                {
                    ticked.add(one);
                }
            }
        }
        return ticked;
    }

    /** audit2allow (allow true) or audit2why on the ticked denials, shown above the table */
    private void explain(boolean allow)
    {
        List<Denial> chosen = ticked();
        String client = clientID;
        String name = moduleName.getText().trim();
        WPushButton button = allow ? audit2allow : audit2why;
        busy.run(button, (allow ? "Running audit2allow" : "Running audit2why") + " on " + nameOf(client), () -> allow ? service().audit2allow(client, chosen, name) : service().audit2why(client, chosen), (String said) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            message.setText("");
            output((allow ? "audit2allow" + (name.isEmpty() ? "" : " -m " + name) : "audit2why") + " - " + chosen.size() + " kind" + (chosen.size() == 1 ? "" : "s") + " of denial (nothing's installed)").setText(said.isBlank() ? "(it said nothing)" : said);
            updateButtons();
        }, exception -> {
            fail(allow ? "audit2allow couldn't" : "audit2why couldn't", exception);
            updateButtons();
        });
    }

    // ===================================== modules =====================================

    private void showModules()
    {
        if (modules == null)
        {
            statusLine.setText(nameOf(clientID) + ": modules not listed yet.");
            heading.setText("");
            return;
        }
        statusLine.setText(nameOf(clientID) + ":");
        long local = modules.stream().filter(Module::isLocal).count();
        long disabled = modules.stream().filter(one -> one.enabled == false).count();
        heading.setText(modules.size() + " modules  \u00b7  " + local + " added here  \u00b7  " + disabled + " disabled");
        int kind = Math.max(0, show.getCurrentIndex());
        String find = filter.getText().trim().toLowerCase();
        headers("Module", "Priority", "Kind", "State");
        int row = 1;
        for (Module one : modules)
        {
            boolean fits = switch (kind)
            {
                case 0 -> one.isLocal();
                case 2 -> one.enabled == false;
                default -> true;
            };
            if (fits == false || (find.isEmpty() == false && one.name.toLowerCase().contains(find) == false))
            {
                continue;
            }
            table.getElementAt(row, 0).addWidget(colored(one.name, "#333"));
            WText priority = colored(one.priority, "#333");
            priority.setToolTip(one.isLocal() ? "Added on this machine (priority " + one.priority + ")" : "The distribution's (priority " + one.priority + ")");
            table.getElementAt(row, 1).addWidget(priority);
            table.getElementAt(row, 2).addWidget(colored(one.kind, "#333"));
            table.getElementAt(row, 3).addWidget(colored(one.enabled ? "enabled" : "disabled", one.enabled ? "#3c763d" : "#a94442"));
            style(row, 4);
            row++;
        }
        if (row == 1 && kind == 0)
        {
            table.getElementAt(1, 0).addWidget(colored("No modules added on this machine - Show Everything for the distribution's", "#6c757d"));
            style(1, 4);
        }
    }

    // ===================================== drawing =====================================

    /** the header row; an empty title is the ticks' column (Denials) */
    private void headers(String... headers)
    {
        for (int column = 0; column < headers.length; column++)
        {
            if (headers[column].isEmpty() == false)
            {
                table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            }
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; z-index: 1; white-space: nowrap;" + (headers[column].isEmpty() ? " width: 30px;" : ""));
        }
    }

    private void style(int row, int columns)
    {
        String cell = "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + (row % 2 == 0 ? "#f4f6f8" : "#ffffff") + "; vertical-align: top;";
        for (int column = 0; column < columns; column++)
        {
            table.getElementAt(row, column).setAttributeValue("style", cell);
        }
    }

    private WText colored(String text, String color)
    {
        WText widget = new WText(text, TextFormat.Plain);
        widget.setAttributeValue("style", "color: " + color + ";");
        return widget;
    }

    /** a box above the table for a command's output, with a close link */
    private WText output(String title)
    {
        detail.clear();
        detail.setHidden(false);
        WContainerWidget bar = new WContainerWidget();
        WText heading = new WText(title, TextFormat.Plain);
        heading.setAttributeValue("style", "font-weight: bold; margin-right: 8px;");
        bar.addWidget(heading);
        bar.addWidget(iconLink("remove", "Close", () -> {
            detail.clear();
            detail.setHidden(true);
        }));
        detail.addWidget(bar);
        WText output = new WText("", TextFormat.Plain);
        output.setInline(false);
        output.setAttributeValue("style", "white-space: pre-wrap; overflow-wrap: anywhere; font-family: monospace; font-size: 12px; max-height: 320px; overflow: auto; margin-top: 4px;");
        detail.addWidget(output);
        return output;
    }

    private void fail(String what, Exception exception)
    {
        message.setText(what + ": " + exception.getMessage());
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #a94442;");
    }
}
