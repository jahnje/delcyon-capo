package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.resources.ServicesService;
import com.delcyon.capo.resources.ServicesService.ServiceList;
import com.delcyon.capo.resources.ServicesService.ServiceState;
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
 * A client's services, in one table: whether each is enabled, what its configuration policies say about that, whether
 * it's running and since when. Ticked ones are started, stopped, restarted, reloaded, enabled or disabled here - on the
 * machine only: a change that leaves one not as its policy says holds it (auto-update leaves it alone, Status says so)
 * until Apply policy puts it back. What a policy says is set only on purpose, as with files: Put in a policy (this
 * client, tagged clients, every client), Take out of policy, Import services (all of them into its own).
 */
public class WServicesPanel extends WContainerWidget implements ClientNames, QuietRefresh, HeadedTables, NavLinks, Located
{
    private static final String[] SHOWS = { "Everything", "Running", "Failed", "Enabled", "Not as its policy says", "In no policy" };
    /** the columns' widths: the checkbox, then Service, Enabled, Policy says, Active, Since, Description */
    private static final String[] WIDTHS = { "30px", "20%", "10%", "20%", "13%", "11%", "26%" };

    private String clientID;
    private ServiceList services;
    /** what its policies say, by service */
    private Map<String, ConfigurationService.ServiceStatus> policy = new LinkedHashMap<String, ConfigurationService.ServiceStatus>();
    private final Set<String> checked = new LinkedHashSet<String>();
    /** the services just acted on: shown (and so still checked) though Show would now hide them - say a stopped one under
     * Running - so the next action can follow, until Show or the filter changes */
    private final Set<String> actedOn = new LinkedHashSet<String>();
    /** what was last done to each, shown on its row */
    private final Map<String, String> done = new LinkedHashMap<String, String>();

    private final WText status = new WText("", TextFormat.Plain);
    private final WPushButton listNow = new WPushButton("List now");
    private final WPushButton importServices = new WPushButton("Import services");
    private final WText message = new WText("", TextFormat.Plain);
    private final WText heading = new WText("", TextFormat.Plain);
    private final WText policyNote = new WText("", TextFormat.Plain);
    private final WContainerWidget listBar = new WContainerWidget();
    private final WPushButton start = new WPushButton("Start");
    private final WPushButton stop = new WPushButton("Stop");
    private final WPushButton restart = new WPushButton("Restart");
    private final WPushButton reload = new WPushButton("Reload");
    private final WPushButton enable = new WPushButton("Enable");
    private final WPushButton disable = new WPushButton("Disable");
    private final WPushButton apply = new WPushButton("Apply policy");
    private final WPushButton put = new WPushButton("Put in a policy\u2026");
    private final WComboBox show = new WComboBox();
    private final WLineEdit filter = new WLineEdit();
    /** the status of the one clicked */
    private final WContainerWidget detail = new WContainerWidget();
    private String detailOf;
    private final WTable table = headed();
    private final BusyButtons busy = new BusyButtons(text -> {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; color: #8a6d3b;");
    });

    public WServicesPanel()
    {
        setMargin(10);
        WText title = new WText("Services", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 17px; font-weight: bold;");
        addWidget(title);
        addWidget(new WText("The machine's services (systemd units, or init scripts). Start, Stop, Restart, Reload, Enable and Disable change the machine only - one left not as its policy says is held (\u23f8: auto-update leaves it alone, Status says so) until Apply policy puts it back. What a policy says - enabled or disabled, running or stopped - is set on purpose: Put in a policy (this client, tagged clients or every client, as Add to library does for a file), Take out of policy, or Import services (all of them, as they are, into its own).", TextFormat.Plain));
        WContainerWidget statusBar = new WContainerWidget();
        statusBar.setMargin(8, Side.Top);
        status.setMargin(8, Side.Right);
        statusBar.addWidget(status);
        listNow.setToolTip("List its services again now");
        listNow.clicked().addListener(this, this::listNow);
        statusBar.addWidget(listNow);
        importServices.setMargin(6, Side.Left);
        importServices.setToolTip("All of them into its own configuration policy (this client only), as Import does for a file: whether each is enabled now - those a policy already says, or a shared policy says otherwise, left as they are. Put in a policy does chosen ones, for this client, tagged clients or every client");
        importServices.clicked().addListener(this, this::importNow);
        statusBar.addWidget(importServices);
        addWidget(statusBar);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        addWidget(message);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 12px; font-size: 15px;");
        addWidget(heading);
        policyNote.setInline(false);
        policyNote.setAttributeValue("style", "color: #6c757d; margin-bottom: 4px;");
        addWidget(policyNote);
        //what acts on the checked rows: each says how many
        listBar.setMargin(4, Side.Bottom);
        for (WPushButton button : List.of(start, stop, restart, reload, enable, disable, apply, put))
        {
            button.setMargin(6, Side.Right);
            listBar.addWidget(button);
        }
        put.setToolTip("Say in a configuration policy - this client's own, tagged clients' or every client's - whether the checked services are enabled and running (as they are now, at first)");
        put.clicked().addListener(this, () -> openPut(new ArrayList<String>(checked)));
        start.addStyleClass("btn-primary");
        start.setToolTip("Start the checked services");
        start.clicked().addListener(this, () -> change("start", start, new ArrayList<String>(checked)));
        stop.setToolTip("Stop the checked services (press it twice)");
        stop.clicked().addListener(this, () -> change("stop", stop, new ArrayList<String>(checked)));
        restart.setToolTip("Restart the checked services (press it twice)");
        restart.clicked().addListener(this, () -> change("restart", restart, new ArrayList<String>(checked)));
        reload.setToolTip("Have the checked services read their configuration again, without stopping");
        reload.clicked().addListener(this, () -> change("reload", reload, new ArrayList<String>(checked)));
        enable.setToolTip("Enable the checked services (started at boot) on the machine - not in any policy: one its policy says otherwise is held until Apply policy");
        enable.clicked().addListener(this, () -> change("enable", enable, new ArrayList<String>(checked)));
        disable.setToolTip("Disable the checked services (not started at boot) on the machine - not in any policy: one its policy says otherwise is held until Apply policy - press it twice");
        disable.clicked().addListener(this, () -> change("disable", disable, new ArrayList<String>(checked)));
        apply.setToolTip("Put the checked services as their configuration policies say - enabled or disabled, started or stopped - and lift their holds");
        apply.clicked().addListener(this, this::applyPolicy);
        addWidget(listBar);
        WContainerWidget filterBar = new WContainerWidget();
        filterBar.setMargin(4, Side.Bottom);
        for (String one : SHOWS)
        {
            show.addItem(one);
        }
        show.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        show.changed().addListener(this, () -> {
            actedOn.clear();
            showServices();
        });
        filterBar.addWidget(show);
        filter.setPlaceholderText("filter: name, state or description");
        filter.setAttributeValue("style", "width: 300px; display: inline-block;");
        filter.keyWentUp().addListener(this, () -> {
            actedOn.clear();
            showServices();
        });
        filterBar.addWidget(filter);
        addWidget(filterBar);
        detail.setHidden(true);
        detail.setAttributeValue("style", "border: 1px solid #ddd; padding: 6px 10px; margin-bottom: 6px; background: #fafbfc;");
        addWidget(detail);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: max(320px, calc(100vh - 360px)); overflow: auto; border: 1px solid #ddd;");
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px; table-layout: fixed;");
        tableBox.addWidget(table);
        addWidget(tableBox);
    }

    private ServicesService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getServicesService();
    }

    private ConfigurationService configuration()
    {
        return ((CapoServer) CapoApplication.getApplication()).getConfigurationService();
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID) == false)
        {
            services = null;
            policy.clear();
            checked.clear();
            actedOn.clear();
            done.clear();
            detailOf = null;
            detail.clear();
            detail.setHidden(true);
            message.setText("");
        }
        this.clientID = clientID;
    }

    /** the last list kept, at once; then listed again now */
    public void load()
    {
        String view = requested("Services", "view");
        if (view != null && java.util.Arrays.asList(SHOWS).contains(view))
        {
            show.setCurrentIndex(java.util.Arrays.asList(SHOWS).indexOf(view));
        }
        String item = requested("Services", "item");
        try
        {
            services = service().latest(clientID);
            readPolicy();
            showServices();
            if (item != null && services != null && services.services.stream().anyMatch(one -> one.name.equals(item)))
            {
                showStatus(item);
            }
        }
        catch (Exception exception)
        {
            fail("Couldn't read its services", exception);
        }
        listNow();
    }

    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        if (clientID == null || busy.isBusy())
        {
            return;
        }
        boolean listed = changes.touches("/clients/" + clientID + "/" + ServicesService.SERVICES);
        if (listed == false && changes.touches("/configuration") == false)
        {
            return;
        }
        try
        {
            if (listed)
            {
                services = service().latest(clientID);
            }
            readPolicy();
            showServices();
        }
        catch (Exception exception)
        {
            //what's showing stays
        }
    }

    private void readPolicy() throws Exception
    {
        policy = new LinkedHashMap<String, ConfigurationService.ServiceStatus>();
        for (ConfigurationService.ServiceStatus one : configuration().serviceStatus(configuration().servicesAppliedFor(clientID), services, "not listed yet"))
        {
            policy.put(one.applied.wanted.name, one);
        }
    }

    private void listNow()
    {
        String client = clientID;
        busy.run(listNow, "Listing " + nameOf(client) + "'s services", () -> service().list(client), (ServiceList listed) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            services = listed;
            message.setText("");
            try
            {
                readPolicy();
            }
            catch (Exception exception)
            {
                fail("Couldn't read its policies", exception);
            }
            showServices();
        }, exception -> {
            fail("Couldn't list " + nameOf(client) + "'s services" + (services == null ? "" : " - showing them as last listed"), exception);
            showServices();
        });
    }

    private void importNow()
    {
        String client = clientID;
        busy.run(importServices, "Importing " + nameOf(client) + "'s services into its own policy", () -> configuration().importServices(client), (ConfigurationService.ServicesImport imported) -> {
            say("Imported: " + imported.describe() + ".", "#3c763d");
            try
            {
                readPolicy();
            }
            catch (Exception exception)
            {
                fail("Couldn't read its policies", exception);
            }
            showServices();
        }, exception -> fail("Couldn't import its services", exception));
    }

    // ===================================== the table =====================================

    @Override
    public void reportLocation()
    {
        located("view", show.getCurrentIndex() <= 0 ? null : SHOWS[show.getCurrentIndex()]);
        //the service whose status is open: so its address (and a ticket opened from it) says which
        if (detailOf != null && detail.isHidden() == false)
        {
            located("item", detailOf);
        }
    }

    private void showServices()
    {
        reportLocation();
        table.clear();
        if (services == null)
        {
            status.setText(nameOf(clientID) + ": not listed yet.");
            heading.setText("");
            policyNote.setText("");
            listBar.setHidden(true);
            return;
        }
        listBar.setHidden(false);
        boolean connected = ((CapoServer) CapoApplication.getApplication()).getOnDemandService().isConnected(clientID);
        status.setText(nameOf(clientID) + ": " + services.manager + ", listed " + new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(services.time())) + "." + (connected ? "" : " Not connected now: this is as last listed."));
        long running = services.services.stream().filter(ServiceState::isRunning).count();
        long failed = services.services.stream().filter(ServiceState::isFailed).count();
        long enabled = services.services.stream().filter(ServiceState::isEnabled).count();
        long notSo = policy.values().stream().filter(one -> one.inPlace == false).count();
        heading.setText(String.format("%,d", services.services.size()) + " services  \u00b7  " + running + " running  \u00b7  " + enabled + " enabled" + (failed > 0 ? "  \u00b7  " + failed + " failed" : "") + "  \u00b7  " + (notSo == 0 ? "all as policy says" : notSo + " not as policy says"));
        long imported = 0;
        try
        {
            imported = service().importedAt(clientID);
        }
        catch (Exception exception)
        {
            //can't say
        }
        policyNote.setText(policy.size() + " in its configuration policies" + (imported > 0 ? "; imported " + new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(imported)) : "; never imported - Import services takes in how they are now"));
        int kind = Math.max(0, show.getCurrentIndex());
        String find = filter.getText().trim().toLowerCase();
        List<ServiceState> shown = new ArrayList<ServiceState>();
        for (ServiceState one : services.services)
        {
            ConfigurationService.ServiceStatus said = policy.get(one.name);
            boolean fits = switch (kind)
            {
                case 1 -> one.isRunning();
                case 2 -> one.isFailed();
                case 3 -> one.isEnabled();
                case 4 -> said != null && said.inPlace == false;
                case 5 -> said == null && one.isSwitchable();
                default -> true;
            };
            if (actedOn.contains(one.name) || fits && (find.isEmpty() || (one.name + " " + one.enabled + " " + one.active + " " + one.sub + " " + one.description).toLowerCase().contains(find)))
            {
                shown.add(one);
            }
        }
        //failed first, then not as policy says, then by name
        shown.sort(java.util.Comparator.comparing((ServiceState one) -> one.isFailed() ? 0 : policy.containsKey(one.name) && policy.get(one.name).inPlace == false ? 1 : 2));
        String[] headers = { "", "Service", "Enabled", "Policy says", "Active", "Since", "Description" };
        for (int column = 0; column < headers.length; column++)
        {
            if (column > 0)
            {
                table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            }
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; z-index: 1; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; width: " + WIDTHS[column] + ";");
        }
        WCheckBox all = new WCheckBox();
        all.setToolTip("Check every row shown");
        List<String> names = shown.stream().map(one -> one.name).toList();
        //what's checked is what's shown: a row the filter or Show hides isn't acted on (nor counted)
        checked.retainAll(names);
        all.setChecked(names.isEmpty() == false && checked.containsAll(names));
        eu.webtoolkit.jwt.Signal.Listener allToggled = () -> {
            if (all.isChecked())
            {
                checked.addAll(names);
            }
            else
            {
                checked.removeAll(names);
            }
            showServices();
        };
        all.checked().addListener(this, allToggled);
        all.unChecked().addListener(this, allToggled);
        table.getElementAt(0, 0).addWidget(all);
        int row = 1;
        for (ServiceState one : shown)
        {
            String background = one.name.equals(detailOf) ? "#d9edf7" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            String cell = "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + background + "; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;";
            WCheckBox check = new WCheckBox();
            check.setChecked(checked.contains(one.name));
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (check.isChecked())
                {
                    checked.add(one.name);
                }
                else
                {
                    checked.remove(one.name);
                }
                updateButtons();
            };
            check.checked().addListener(this, toggled);
            check.unChecked().addListener(this, toggled);
            table.getElementAt(row, 0).addWidget(check);
            //its name opens its status
            WText name = navLink(one.name, "Its status (systemctl status, or its script's)", () -> showStatus(one.name));
            table.getElementAt(row, 1).addWidget(name);
            table.getElementAt(row, 2).addWidget(colored(one.enabled, one.isEnabled() ? "#3c763d" : "#6c757d"));
            table.getElementAt(row, 3).addWidget(policyCell(one));
            String active = one.active + (one.sub.isEmpty() || one.sub.equals(one.active) ? "" : " (" + one.sub + ")") + (done.containsKey(one.name) ? " - " + done.get(one.name) : "");
            WText activeText = colored(active + (one.isFailed() && one.isGone() ? " - its unit file is gone (failed before it was removed), so not counted as down; Stop clears it" : one.isFailed() && one.isDown() == false ? " - disabled, so not counted as down; Stop clears it" : ""), one.isDown() ? "#a94442" : one.isFailed() ? "#8a6d3b" : one.isRunning() ? "#3c763d" : "#6c757d");
            if (one.isFailed())
            {
                activeText.setToolTip("It stopped without cleaning up: systemd keeps it failed until it's reset; an init script says dead while its pid or lock file is left. Stop clears it (systemd: reset-failed).");
            }
            table.getElementAt(row, 4).addWidget(activeText);
            table.getElementAt(row, 5).addWidget(colored(one.since > 0 ? new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(one.since)) : "", "#333"));
            table.getElementAt(row, 6).addWidget(colored(one.description, "#333"));
            for (int column = 0; column < headers.length; column++)
            {
                table.getElementAt(row, column).setAttributeValue("style", cell);
            }
            row++;
        }
        updateButtons();
    }

    /** what its policies say: enabled or disabled (from which), whether it's so - and changing what its own policy says */
    private WContainerWidget policyCell(ServiceState one)
    {
        WContainerWidget box = new WContainerWidget();
        ConfigurationService.ServiceStatus said = policy.get(one.name);
        String own = configuration().clientPolicyName(clientID);
        if (said != null)
        {
            String from = said.applied.wanted.policy.equals(own) ? "its own" : said.applied.wanted.policy;
            WText text = colored((said.inPlace ? "\u2713 " : said.hold != null ? "\u23f8 " : "\u2260 ") + said.applied.wanted.describe() + " (" + from + ")", said.inPlace ? "#3c763d" : said.hold != null ? "#8a6d3b" : "#a94442");
            text.setToolTip(said.applied.wanted.describe() + " in " + said.applied.wanted.policy + ", " + said.update.label + (said.inPlace ? " - and it is" : said.hold != null ? " - it isn't, and it's " + said.hold.describe() + ": auto-update leaves it alone; Apply policy puts it back" : " - it isn't: Apply policy, or its configuration check (by its mode)"));
            box.addWidget(text);
        }
        else if (one.isSwitchable())
        {
            WText none = colored("none", "#6c757d");
            none.setToolTip("No configuration policy says whether it's enabled - Put in a policy, or Import services (all of them into its own)");
            box.addWidget(none);
        }
        return box;
    }

    private WText colored(String text, String color)
    {
        WText widget = new WText(text, TextFormat.Plain);
        widget.setToolTip(text);
        widget.setAttributeValue("style", "color: " + color + ";");
        return widget;
    }

    private void updateButtons()
    {
        int notSo = (int) checked.stream().filter(name -> policy.containsKey(name) && policy.get(name).inPlace == false).count();
        for (WPushButton button : List.of(start, stop, restart, reload, enable, disable))
        {
            if (button.getText().toString().startsWith("Really") == false)
            {
                button.setText(label(button) + " (" + checked.size() + ")");
            }
            button.setDisabled(checked.isEmpty());
        }
        int held = (int) checked.stream().filter(name -> policy.containsKey(name) && policy.get(name).hold != null).count();
        apply.setText("Apply policy (" + Math.max(notSo, held) + ")");
        apply.setDisabled(notSo == 0 && held == 0);
        put.setText("Put in a policy\u2026 (" + checked.size() + ")");
        put.setDisabled(checked.isEmpty());
    }

    private String label(WPushButton button)
    {
        return button == start ? "Start" : button == stop ? "Stop" : button == restart ? "Restart" : button == reload ? "Reload" : button == enable ? "Enable" : "Disable";
    }

    // ===================================== acting =====================================

    /** the toolbar's buttons say how many are checked; the status box's act on its one service and say only what they do */
    private String plainLabel(WPushButton button, String action, List<String> names)
    {
        String label = action.substring(0, 1).toUpperCase() + action.substring(1);
        return List.of(start, stop, restart, reload, enable, disable).contains(button) ? label + " (" + names.size() + ")" : label;
    }

    /** stop, restart and disable are pressed twice: true when this is the second press */
    private boolean confirmed(WPushButton button, String action, List<String> names)
    {
        if (List.of("stop", "restart", "disable").contains(action) == false || button.getText().toString().startsWith("Really"))
        {
            button.removeStyleClass("btn-danger");
            //back from "Really ...?" first: it's what the button says again when it's done
            button.setText(plainLabel(button, action, names));
            return true;
        }
        button.setText("Really " + action + " " + (names.size() == 1 ? names.get(0) : names.size() + " services") + "?");
        button.addStyleClass("btn-danger");
        eu.webtoolkit.jwt.WTimer timer = new eu.webtoolkit.jwt.WTimer();
        timer.setSingleShot(true);
        timer.setInterval(java.time.Duration.ofSeconds(8));
        timer.timeout().addListener(this, () -> {
            button.removeStyleClass("btn-danger");
            if (button.getText().toString().startsWith("Really"))
            {
                button.setText(plainLabel(button, action, names));
            }
            updateButtons();
        });
        timer.start();
        return false;
    }

    /** start, stop, restart or reload these services, one at a time; stop and restart are pressed twice */
    private void change(String action, WPushButton button, List<String> names)
    {
        if (names.isEmpty() || confirmed(button, action, names) == false)
        {
            return;
        }
        String client = clientID;
        //from its status box: that box comes back when it's done, with its status then
        String statusOf = names.size() == 1 && names.get(0).equals(detailOf) ? detailOf : null;
        String doing = action.equals("stop") ? "Stopping" : action.substring(0, 1).toUpperCase() + action.substring(1) + "ing";
        //each one's row says where it's got to, and the box above the table shows what each said, as it goes
        Map<String, String> progress = java.util.Collections.synchronizedMap(new LinkedHashMap<String, String>());
        names.forEach(name -> progress.put(name, "waiting"));
        StringBuffer log = new StringBuffer();
        java.util.concurrent.atomic.AtomicInteger changes = new java.util.concurrent.atomic.AtomicInteger();
        int[] seen = { -1 };
        WText output = showLog(doing + " " + (names.size() == 1 ? names.get(0) : names.size() + " services") + " on " + nameOf(client));
        Runnable ticking = () -> {
            if (seen[0] == changes.get())
            {
                return;
            }
            seen[0] = changes.get();
            output.setText(log.toString());
            output.doJavaScript(output.getJsRef() + ".scrollTop = " + output.getJsRef() + ".scrollHeight;");
            done.clear();
            synchronized (progress)
            {
                done.putAll(progress);
            }
            showServices();
        };
        busy.run(button, doing + " " + (names.size() == 1 ? names.get(0) : names.size() + " services") + " on " + nameOf(client), () -> {
            Map<String, String> said = new LinkedHashMap<String, String>();
            SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss");
            int count = 0;
            for (String name : names)
            {
                count++;
                long started = System.currentTimeMillis();
                progress.put(name, doing.toLowerCase() + "...");
                log.append(clock.format(new Date(started)) + "  " + action + " " + name + (names.size() > 1 ? "  (" + count + " of " + names.size() + ")" : "") + "\n");
                changes.incrementAndGet();
                try
                {
                    ServicesService.Result result = service().change(client, name, action, false);
                    String took = String.format("%.1f s", (System.currentTimeMillis() - started) / 1000.0);
                    said.put(name, result.exit == 0 ? action + " \u2713" : action + " failed (exit " + result.exit + ")" + firstLine(result.output));
                    log.append("    " + (result.exit == 0 ? "done" : "failed, exit " + result.exit) + " in " + took + (result.active.isEmpty() ? "" : " - now " + result.active) + "\n");
                    result.output.lines().filter(line -> line.isBlank() == false).forEach(line -> log.append("    " + line + "\n"));
                    progress.put(name, said.get(name) + " - its status...");
                    changes.incrementAndGet();
                    //what it says now: its Active line and its last log lines
                    ServicesService.Result status = service().status(client, name);
                    status.output.lines().filter(line -> line.isBlank() == false).limit(25).forEach(line -> log.append("    | " + line + "\n"));
                }
                catch (Exception exception)
                {
                    said.put(name, action + " failed: " + exception.getMessage());
                    log.append("    failed: " + exception.getMessage() + "\n");
                }
                progress.put(name, said.get(name));
                changes.incrementAndGet();
            }
            log.append(clock.format(new Date()) + "  listing its services again\n");
            changes.incrementAndGet();
            try
            {
                service().list(client);
            }
            catch (Exception exception)
            {
                log.append("    couldn't: " + exception.getMessage() + "\n");
            }
            //a hand change: the machine only - one left not as its policy says is held (until Apply policy), one back as it says is let go
            if (List.of("start", "stop", "enable", "disable").contains(action))
            {
                for (String name : names)
                {
                    try
                    {
                        String holding = configuration().heldAfterHandChange(client, name, action);
                        if (holding.isEmpty() == false)
                        {
                            said.put(name, said.get(name) + " - " + holding);
                            log.append("    " + name + ": " + holding + "\n");
                        }
                    }
                    catch (Exception exception)
                    {
                        log.append("    " + name + ": couldn't hold it - " + exception.getMessage() + "\n");
                    }
                }
            }
            return said;
        }, (Map<String, String> said) -> {
            output.setText(log.toString());
            done.clear();
            done.putAll(said);
            actedOn.clear();
            actedOn.addAll(said.keySet());
            long failed = said.values().stream().filter(text -> text.contains("failed")).count();
            String summary = action.substring(0, 1).toUpperCase() + action.substring(1) + ": " + (said.size() - failed) + " done" + (failed > 0 ? ", " + failed + " failed - " + (said.size() == 1 ? said.values().iterator().next().replaceAll("[.\\s]+$", "") : "see their rows") : "") + ".";
            String summaryColor = failed > 0 ? "#a94442" : "#3c763d";
            say(summary, summaryColor);
            try
            {
                services = service().latest(client);
                readPolicy();
            }
            catch (Exception exception)
            {
                //the rows say what was done
            }
            if (statusOf != null)
            {
                showStatus(statusOf, summary, summaryColor);
            }
            else
            {
                showServices();
            }
        }, exception -> fail("Couldn't " + action, exception), ticking);
    }

    /** enable or disable the checked services that aren't as their policies say */
    private void applyPolicy()
    {
        List<String> names = checked.stream().filter(name -> policy.containsKey(name) && (policy.get(name).inPlace == false || policy.get(name).hold != null)).toList();
        String client = clientID;
        busy.run(apply, "Putting " + names.size() + " services as their policies say", () -> configuration().applyServices(client, names), (List<String> said) -> {
            done.clear();
            for (String line : said)
            {
                int colon = line.indexOf(": ");
                if (colon > 0)
                {
                    done.put(line.substring(0, colon), line.substring(colon + 2));
                }
            }
            actedOn.clear();
            actedOn.addAll(names);
            say(said.isEmpty() ? "Nothing to change." : String.join("\n", said), said.stream().anyMatch(line -> line.contains("couldn't")) ? "#a94442" : "#3c763d");
            try
            {
                services = service().latest(client);
                readPolicy();
            }
            catch (Exception exception)
            {
                //the rows say what was done
            }
            showServices();
        }, exception -> fail("Couldn't apply its policies", exception));
    }

    /** in its status box: its journal (systemd) - since, until, how many lines, only those matching - read-only */
    private void journalRow(String name)
    {
        String client = clientID;
        WContainerWidget row = new WContainerWidget();
        row.setMargin(4, Side.Top);
        WLineEdit since = new WLineEdit("1 hour ago");
        since.setWidth(new eu.webtoolkit.jwt.WLength(150));
        since.setToolTip("journalctl's forms: 3 hours ago, today, 2026-12-29 05:00; empty: from its start");
        WLineEdit until = new WLineEdit();
        until.setPlaceholderText("now");
        until.setWidth(new eu.webtoolkit.jwt.WLength(150));
        WLineEdit lines = new WLineEdit("200");
        lines.setWidth(new eu.webtoolkit.jwt.WLength(60));
        lines.setToolTip("The last this many (at most " + com.delcyon.capo.controller.elements.ServicesElement.MOST_JOURNAL_LINES + ")");
        WLineEdit grep = new WLineEdit();
        grep.setPlaceholderText("only lines matching (a regular expression)");
        grep.setWidth(new eu.webtoolkit.jwt.WLength(240));
        WPushButton look = new WPushButton("Journal");
        look.setToolTip("Its journal (journalctl -u " + name + ") - read-only");
        WText shown = new WText("", TextFormat.Plain);
        shown.setInline(false);
        shown.setHidden(true);
        shown.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; max-height: 400px; border: 1px solid #ddd; padding: 5px; margin-top: 4px;");
        row.addWidget(look);
        row.addWidget(new WText(" since ", TextFormat.Plain));
        row.addWidget(since);
        row.addWidget(new WText(" until ", TextFormat.Plain));
        row.addWidget(until);
        row.addWidget(new WText(" the last ", TextFormat.Plain));
        row.addWidget(lines);
        row.addWidget(new WText(" lines ", TextFormat.Plain));
        row.addWidget(grep);
        WPushButton java = new WPushButton("Java");
        java.setMargin(10, Side.Left);
        java.setToolTip("Its Java processes, read-only: heap and GC flags, memory and threads now, and jcmd GC.heap_info, jstat -gcutil and its threads' stacks (jcmd Thread.print) where a JDK has them");
        java.clicked().addListener(this, () -> {
            try
            {
                shown.setText(service().jvm(client, name).output);
            }
            catch (Exception exception)
            {
                shown.setText("Couldn't look at its Java: " + exception.getMessage());
            }
            shown.setHidden(false);
        });
        row.addWidget(java);
        row.addWidget(shown);
        look.clicked().addListener(this, () -> {
            int count;
            try
            {
                count = Integer.parseInt(lines.getText().trim());
            }
            catch (NumberFormatException exception)
            {
                count = 200;
            }
            try
            {
                ServicesService.Result result = service().journal(client, name, since.getText(), until.getText(), count, grep.getText());
                shown.setText(result.output.isBlank() ? "(nothing in its journal then)" : result.output);
            }
            catch (Exception exception)
            {
                shown.setText("Couldn't read its journal: " + exception.getMessage());
            }
            shown.setHidden(false);
            shown.doJavaScript(shown.getJsRef() + ".scrollTop = " + shown.getJsRef() + ".scrollHeight;");
        });
        detail.addWidget(row);
    }

    /** in its status box: what its policy says (Take out of policy), and its hold (Lift the hold, or Hold it) - as a file's */
    private void policyRows(String name)
    {
        ConfigurationService.ServiceStatus said = policy.get(name);
        String client = clientID;
        WContainerWidget policyRow = new WContainerWidget();
        policyRow.setMargin(4, Side.Top);
        if (said == null)
        {
            policyRow.addWidget(new WText("No configuration policy says anything about " + name + ". ", TextFormat.Plain));
        }
        else
        {
            String where = said.applied.wanted.policy;
            policyRow.addWidget(new WText(where + " says " + said.applied.wanted.describe() + " (" + said.update.label + ")" + (said.inPlace ? " - and it is. " : " - it isn't. "), TextFormat.Plain));
            WPushButton takeOut = new WPushButton("Take out of " + where);
            takeOut.setToolTip("Stop saying anything about " + name + " in " + where + " (nothing on the machine changes" + (said.applied.overridden.isEmpty() ? "" : "; " + said.applied.overridden.get(0).policy + " then says " + said.applied.overridden.get(0).describe()) + ")");
            policyRow.addWidget(takeOut);
            takeOut.clicked().addListener(this, () -> {
                try
                {
                    configuration().removeService(where, name);
                    configuration().releaseService(client, name);
                    readPolicy();
                    say("Took " + name + " out of " + where + ".", "#3c763d");
                    showStatus(name);
                }
                catch (Exception exception)
                {
                    fail("Couldn't take " + name + " out of " + where, exception);
                }
            });
        }
        detail.addWidget(policyRow);
        if (said == null)
        {
            return;
        }
        WContainerWidget holdRow = new WContainerWidget();
        holdRow.setMargin(4, Side.Top);
        if (said.hold != null)
        {
            holdRow.addWidget(new WText("\u23f8 " + said.hold.describe().substring(0, 1).toUpperCase() + said.hold.describe().substring(1) + " on " + nameOf(client) + " - a local override auto-update leaves alone. ", TextFormat.Plain));
            WPushButton lift = new WPushButton("Lift the hold");
            lift.setToolTip("Auto-update puts it as its policy says again (by its mode); Apply policy does it now");
            lift.clicked().addListener(this, () -> holdChanged(name, () -> configuration().releaseService(client, name), "Lifted the hold on " + name + "."));
            holdRow.addWidget(lift);
        }
        else
        {
            WCheckBox holdIt = new WCheckBox("Hold on " + nameOf(client) + " (a local override: auto-update leaves it alone)");
            WContainerWidget form = new WContainerWidget();
            form.setHidden(true);
            form.setMargin(20, Side.Left);
            WLineEdit until = new WLineEdit();
            until.setPlaceholderText("yyyy-mm-dd, or empty");
            until.setWidth(new eu.webtoolkit.jwt.WLength(130));
            WLineEdit note = new WLineEdit();
            note.setPlaceholderText("why (optional)");
            note.setWidth(new eu.webtoolkit.jwt.WLength(300));
            WPushButton save = new WPushButton("Hold it");
            save.setMargin(6, Side.Left);
            form.addWidget(new WText("Until ", TextFormat.Plain));
            form.addWidget(until);
            form.addWidget(new WText(" (the last day; empty: until lifted) ", TextFormat.Plain));
            form.addWidget(note);
            form.addWidget(save);
            holdIt.checked().addListener(this, () -> form.setHidden(false));
            holdIt.unChecked().addListener(this, () -> form.setHidden(true));
            save.clicked().addListener(this, () -> {
                java.time.LocalDate day;
                try
                {
                    day = until.getText().isBlank() ? null : java.time.LocalDate.parse(until.getText().trim());
                }
                catch (java.time.format.DateTimeParseException exception)
                {
                    fail("Not a day", new IllegalArgumentException(until.getText() + " - write it as yyyy-mm-dd"));
                    return;
                }
                holdChanged(name, () -> configuration().holdService(client, name, day, note.getText()), "Holding " + name + " on " + nameOf(client) + (day == null ? " until it's lifted." : " until " + day + "."));
            });
            holdRow.addWidget(holdIt);
            holdRow.addWidget(form);
        }
        detail.addWidget(holdRow);
    }

    private interface HoldChange
    {
        void make() throws Exception;
    }

    private void holdChanged(String name, HoldChange change, String said)
    {
        try
        {
            change.make();
            readPolicy();
            say(said, "#3c763d");
            showStatus(name);
        }
        catch (Exception exception)
        {
            fail("Couldn't change its hold", exception);
        }
    }

    /** Put in a policy: whom (this client, tagged clients, every client - as Add to library), what (enabled, running), what it would mean here; then said in that policy */
    private void openPut(List<String> names)
    {
        if (names.isEmpty())
        {
            return;
        }
        detailOf = null;
        detail.clear();
        detail.setHidden(false);
        String client = clientID;
        WContainerWidget bar = new WContainerWidget();
        bar.addWidget(closeLink("Close", () -> {
            detail.clear();
            detail.setHidden(true);
        }));
        WText title = new WText("Put " + (names.size() == 1 ? names.get(0) : names.size() + " services") + " in a configuration policy", TextFormat.Plain);
        title.setAttributeValue("style", "font-weight: bold;");
        bar.addWidget(title);
        detail.addWidget(bar);
        java.util.Collection<String> tags = List.of();
        java.util.Collection<String> clientTags = List.of();
        try
        {
            tags = ((CapoServer) CapoApplication.getApplication()).getReleaseService().listTags();
            clientTags = ((CapoServer) CapoApplication.getApplication()).getReleaseService().getTags(client);
        }
        catch (Exception exception)
        {
            //for this client, or every client
        }
        WContainerWidget whoRow = new WContainerWidget();
        whoRow.setMargin(4, Side.Top);
        whoRow.addWidget(new WText("For ", TextFormat.Plain));
        WAudienceChooser who = new WAudienceChooser(List.of(client), tags, clientTags);
        whoRow.addWidget(who);
        detail.addWidget(whoRow);
        WContainerWidget whatRow = new WContainerWidget();
        whatRow.setMargin(4, Side.Top);
        WComboBox enabledChoice = new WComboBox();
        for (String one : List.of("enabled or disabled, as each is now", "enabled", "disabled"))
        {
            enabledChoice.addItem(one);
        }
        WComboBox runningChoice = new WComboBox();
        for (String one : List.of("running or stopped, as each is now", "running", "stopped", "running or not: not said"))
        {
            runningChoice.addItem(one);
        }
        for (WComboBox box : List.of(enabledChoice, runningChoice))
        {
            box.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 8px;");
        }
        whatRow.addWidget(new WText("Say ", TextFormat.Plain));
        whatRow.addWidget(enabledChoice);
        whatRow.addWidget(new WText(" and ", TextFormat.Plain));
        whatRow.addWidget(runningChoice);
        detail.addWidget(whatRow);
        WText plan = new WText("", TextFormat.Plain);
        plan.setInline(false);
        plan.setAttributeValue("style", "white-space: pre-wrap; font-size: 12px; margin-top: 6px; max-height: 200px; overflow: auto;");
        detail.addWidget(plan);
        //clients whose own policy says otherwise: theirs beats it
        WContainerWidget theirs = new WContainerWidget();
        theirs.setMargin(4, Side.Top);
        detail.addWidget(theirs);
        WPushButton save = new WPushButton("Put in the policy");
        save.addStyleClass("btn-primary");
        save.setMargin(6, Side.Top);
        detail.addWidget(save);
        java.util.function.Supplier<List<ConfigurationService.ServiceWanted>> wanted = () -> {
            List<ConfigurationService.ServiceWanted> list = new ArrayList<ConfigurationService.ServiceWanted>();
            for (String name : names)
            {
                ServiceState state = services == null ? null : services.services.stream().filter(one -> one.name.equals(name)).findFirst().orElse(null);
                boolean enabledNow = state != null && state.isEnabled();
                boolean runningNow = state != null && state.isRunning();
                boolean enabledSaid = enabledChoice.getCurrentIndex() == 0 ? enabledNow : enabledChoice.getCurrentIndex() == 1;
                Boolean runningSaid = runningChoice.getCurrentIndex() == 0 ? Boolean.valueOf(runningNow) : runningChoice.getCurrentIndex() == 1 ? Boolean.TRUE : runningChoice.getCurrentIndex() == 2 ? Boolean.FALSE : null;
                list.add(new ConfigurationService.ServiceWanted(name, enabledSaid, runningSaid));
            }
            return list;
        };
        Runnable[] replanned = new Runnable[1];
        Runnable showTheirs = () -> {
            theirs.clear();
            try
            {
                List<String[]> own = configuration().ownSayingOtherwise(who.isEveryClient(), new LinkedHashSet<String>(who.getTags()), who.getClient() == null ? new LinkedHashSet<String>() : new LinkedHashSet<String>(List.of(who.getClient())), wanted.get());
                if (own.isEmpty())
                {
                    return;
                }
                List<String> said = new ArrayList<String>();
                for (String[] one : own)
                {
                    said.add(nameOf(one[1]) + ": " + one[2] + " " + one[3] + " (" + one[0] + ")");
                }
                WText note = new WText("Their own policies say otherwise, and a client's own beats a tag's or every client's - this won't apply there till it's taken out of theirs:\n" + String.join("\n", said), TextFormat.Plain);
                note.setInline(false);
                note.setAttributeValue("style", "white-space: pre-wrap; font-size: 12px; color: #8a6d3b;");
                theirs.addWidget(note);
                WPushButton takeOut = new WPushButton("Take it out of theirs (" + own.size() + ")");
                takeOut.setToolTip("Take " + (own.size() == 1 ? "it" : "them") + " out of those clients' own policies (and lift their holds), so the policy it's put in applies there - nothing on the machines changes");
                takeOut.clicked().addListener(this, () -> {
                    try
                    {
                        for (String[] one : own)
                        {
                            configuration().removeService(one[0], one[2]);
                            configuration().releaseService(one[1], one[2]);
                        }
                        readPolicy();
                        say("Took " + own.size() + " out of clients' own policies: " + String.join("; ", said) + ".", "#3c763d");
                        replanned[0].run();
                        showServices();
                    }
                    catch (Exception exception)
                    {
                        fail("Couldn't take them out of their own policies", exception);
                    }
                });
                theirs.addWidget(takeOut);
            }
            catch (Exception exception)
            {
                theirs.addWidget(new WText("Couldn't look at clients' own policies: " + exception.getMessage(), TextFormat.Plain));
            }
        };
        Runnable replan = () -> {
            showTheirs.run();
            try
            {
                List<String> lines = configuration().putServicesPlan(client, who.isEveryClient(), new LinkedHashSet<String>(who.getTags()), who.getClient() == null ? new LinkedHashSet<String>() : new LinkedHashSet<String>(List.of(who.getClient())), wanted.get());
                plan.setText(String.join("\n", lines));
                plan.setAttributeValue("style", "white-space: pre-wrap; font-size: 12px; margin-top: 6px; max-height: 200px; overflow: auto; color: #333;");
                save.setDisabled(who.isEveryClient() == false && who.getClient() == null && who.getTags().isEmpty());
            }
            catch (Exception exception)
            {
                plan.setText("Couldn't work out what it means: " + exception.getMessage());
                save.setDisabled(true);
            }
        };
        replanned[0] = replan;
        who.onChange(replan);
        enabledChoice.changed().addListener(this, replan::run);
        runningChoice.changed().addListener(this, replan::run);
        replan.run();
        save.clicked().addListener(this, () -> {
            try
            {
                String into = configuration().putServices(who.isEveryClient(), new LinkedHashSet<String>(who.getTags()), who.getClient() == null ? new LinkedHashSet<String>() : new LinkedHashSet<String>(List.of(who.getClient())), wanted.get());
                readPolicy();
                String put = "Put " + (names.size() == 1 ? names.get(0) : names.size() + " services") + " in " + into + ". Nothing on the machine changed: one not as it says now shows \u2260 (Apply policy, or auto-update by its mode).";
                //clients' own policies still beating it: left open, to take it out of theirs
                if (configuration().ownSayingOtherwise(who.isEveryClient(), new LinkedHashSet<String>(who.getTags()), who.getClient() == null ? new LinkedHashSet<String>() : new LinkedHashSet<String>(List.of(who.getClient())), wanted.get()).isEmpty() == false)
                {
                    replan.run();
                    say(put + " Some clients' own policies still say otherwise - below.", "#8a6d3b");
                    showServices();
                    return;
                }
                detail.clear();
                detail.setHidden(true);
                say(put, "#3c763d");
                showServices();
            }
            catch (Exception exception)
            {
                fail("Couldn't put them in a policy", exception);
            }
        });
        showServices();
    }

    /** a service's status, above the table */
    private void showStatus(String name)
    {
        showStatus(name, null, null);
    }

    /** its status; what was just done to it (said, in color) stays said once its status is back */
    private void showStatus(String name, String said, String color)
    {
        detailOf = name;
        detail.clear();
        detail.setHidden(false);
        reportLocation();
        WContainerWidget bar = new WContainerWidget();
        //close, on the right (as the other boxes')
        bar.addWidget(closeLink("Close", () -> {
            detailOf = null;
            detail.clear();
            detail.setHidden(true);
            showServices();
        }));
        WText title = new WText(name, TextFormat.Plain);
        title.setAttributeValue("style", "font-weight: bold; margin-right: 8px;");
        bar.addWidget(title);
        detail.addWidget(bar);
        WText output = new WText("Asking " + nameOf(clientID) + "...", TextFormat.Plain);
        output.setInline(false);
        output.setAttributeValue("style", "white-space: pre-wrap; overflow-wrap: anywhere; font-family: monospace; font-size: 12px; max-height: 300px; overflow: auto; margin-top: 4px;");
        detail.addWidget(output);
        journalRow(name);
        policyRows(name);
        showServices();
        String client = clientID;
        WPushButton refresh = new WPushButton("Refresh");
        refresh.setToolTip("Ask for its status again");
        refresh.clicked().addListener(this, () -> showStatus(name));
        bar.addWidget(refresh);
        //what the toolbar does, to this one service
        List<String> only = List.of(name);
        ServiceState state = services == null ? null : services.services.stream().filter(one -> one.name.equals(name)).findFirst().orElse(null);
        for (String action : List.of("start", "stop", "restart"))
        {
            WPushButton button = new WPushButton(action.substring(0, 1).toUpperCase() + action.substring(1));
            button.setToolTip(action.substring(0, 1).toUpperCase() + action.substring(1) + " " + name + (action.equals("start") ? "" : " (press it twice)"));
            button.clicked().addListener(this, () -> change(action, button, only));
            bar.addWidget(button);
        }
        if (state == null || state.isSwitchable())
        {
            boolean enabledNow = state != null && state.isEnabled();
            WPushButton switchIt = new WPushButton(enabledNow ? "Disable" : "Enable");
            switchIt.setToolTip((enabledNow ? "Disable " : "Enable ") + name + " on the machine - not in any policy" + (enabledNow ? " - press it twice" : ""));
            switchIt.clicked().addListener(this, () -> change(enabledNow ? "disable" : "enable", switchIt, only));
            bar.addWidget(switchIt);
        }
        WPushButton putIt = new WPushButton("Put in a policy\u2026");
        putIt.setToolTip("Say in a configuration policy whether " + name + " is enabled and running");
        putIt.clicked().addListener(this, () -> openPut(only));
        bar.addWidget(putIt);
        for (int index = 0; index < bar.getCount(); index++)
        {
            if (bar.getWidget(index) instanceof WPushButton button)
            {
                button.setMargin(6, Side.Left);
            }
        }
        busy.run(refresh, "Asking for " + name + "'s status", () -> service().status(client, name), (ServicesService.Result result) -> {
            if (name.equals(detailOf))
            {
                output.setText(result.output.isBlank() ? "(it said nothing; exit " + result.exit + ")" : result.output);
            }
            if (said != null)
            {
                say(said, color);
            }
        }, exception -> output.setText("Couldn't: " + exception.getMessage()));
    }

    /** the box above the table, showing what's being done as it goes; its output text is returned */
    private WText showLog(String title)
    {
        detailOf = null;
        detail.clear();
        detail.setHidden(false);
        WContainerWidget bar = new WContainerWidget();
        WText heading = new WText(title, TextFormat.Plain);
        heading.setAttributeValue("style", "font-weight: bold; margin-right: 8px;");
        bar.insertWidget(0, closeLink("Close", () -> {
            detail.clear();
            detail.setHidden(true);
        }));
        bar.addWidget(heading);
        detail.addWidget(bar);
        WText output = new WText("", TextFormat.Plain);
        output.setInline(false);
        output.setAttributeValue("style", "white-space: pre-wrap; overflow-wrap: anywhere; font-family: monospace; font-size: 12px; max-height: 300px; overflow: auto; margin-top: 4px;");
        detail.addWidget(output);
        return output;
    }

    private String firstLine(String output)
    {
        String trimmed = output.trim();
        return trimmed.isEmpty() ? "" : ": " + trimmed.split("\n")[0];
    }

    private void say(String text, String color)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: " + color + ";");
    }

    private void fail(String what, Exception exception)
    {
        say(what + ": " + exception.getMessage(), "#a94442");
    }
}
