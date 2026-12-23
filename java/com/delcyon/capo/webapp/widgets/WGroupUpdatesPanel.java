package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resources.PackageService;
import com.delcyon.capo.resources.PackageService.InstalledPackage;
import com.delcyon.capo.resources.PackageService.PackageJob;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WTableCell;
import eu.webtoolkit.jwt.WText;

/**
 * Updates and control for several clients at once (the Group page's ticked ones): check them for updates, apply all
 * or the ticked packages on each, reboot them, restart capo on them - each client in parallel, its state and output
 * shown as it goes. Anything that changes a machine asks first.
 */
public class WGroupUpdatesPanel extends WContainerWidget implements ClientNames, com.delcyon.capo.security.Secured, HeadedTables
{
    private static final String MUTED = " color: #6c757d;";
    private final Supplier<List<String>> ticked;
    /** a client as the page names it: its hostname */
    private final java.util.function.Function<String, String> label;
    private final BusyButtons busy = new BusyButtons(this::notice);
    private final WPushButton check = new WPushButton("Check the ticked clients for updates");
    private final WPushButton applyAll = new WPushButton("Apply all their updates");
    private final WPushButton applyTicked = new WPushButton("Apply the ticked packages");
    private final WPushButton reboot = new WPushButton("Reboot the ticked clients");
    private final WPushButton restart = new WPushButton("Restart capo on the ticked clients");
    private final WText message = new WText("", TextFormat.Plain);
    /** what the last updates did, a line a host */
    private final WResultLines results = new WResultLines();
    /** the package managers' questions, put to whoever's on the page */
    private final WPackageQuestions questions;
    private final WTable status = headed();
    private final WText checkedSummary = new WText("", TextFormat.Plain);
    private final WContainerWidget updatesBox = new WContainerWidget();
    private final WTable updatesTable = headed();
    private final WContainerWidget output = new WContainerWidget();

    /** client -> its available updates, from the last check */
    private Map<String, List<InstalledPackage>> updates = new LinkedHashMap<String, List<InstalledPackage>>();
    /** package key -> ticked */
    private final Map<String, WCheckBox> packageTicks = new LinkedHashMap<String, WCheckBox>();
    /** client -> what it's doing now (shown in the status table) */
    private final Map<String, String> states = new ConcurrentHashMap<String, String>();
    /** client -> the output of its last change, or what went wrong */
    private final Map<String, String> outputs = new ConcurrentHashMap<String, String>();
    /** the button waiting for its second click, and for which clients */
    private WPushButton confirming;
    private String confirmingLabel = "";
    private String shownOutput;

    /** ticked: the clients ticked on the Group page now */
    public WGroupUpdatesPanel(Supplier<List<String>> ticked, java.util.function.Function<String, String> label)
    {
        this.label = label;
        this.ticked = ticked;
        this.questions = new WPackageQuestions(label);
        setMargin(6, Side.Top);
        WContainerWidget buttons = new WContainerWidget();
        check.addStyleClass("btn-primary");
        check.clicked().addListener(this, this::checkUpdates);
        buttons.addWidget(check);
        applyAll.setMargin(6, Side.Left);
        applyAll.setHidden(true);
        applyAll.clicked().addListener(this, () -> confirmThen(applyAll, () -> applyUpdates(false)));
        buttons.addWidget(applyAll);
        applyTicked.setMargin(6, Side.Left);
        applyTicked.setHidden(true);
        applyTicked.clicked().addListener(this, () -> confirmThen(applyTicked, () -> applyUpdates(true)));
        buttons.addWidget(applyTicked);
        reboot.setMargin(18, Side.Left);
        reboot.clicked().addListener(this, () -> confirmThen(reboot, this::rebootThem));
        buttons.addWidget(reboot);
        restart.setMargin(6, Side.Left);
        restart.clicked().addListener(this, () -> confirmThen(restart, this::restartThem));
        buttons.addWidget(restart);
        addWidget(buttons);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        addWidget(message);
        addWidget(questions);
        addWidget(results);
        status.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; margin-top: 8px;");
        addWidget(status);
        checkedSummary.setInline(false);
        checkedSummary.setAttributeValue("style", "margin-top: 10px; font-weight: bold;");
        addWidget(checkedSummary);
        updatesBox.setAttributeValue("style", "max-height: 480px; overflow: auto; border: 1px solid #ddd; margin-top: 6px;");
        updatesTable.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; width: 100%;");
        updatesBox.addWidget(updatesTable);
        updatesBox.setHidden(true);
        addWidget(updatesBox);
        output.setMargin(8, Side.Top);
        addWidget(output);
    }

    private PackageService packages()
    {
        return ((CapoServer) CapoApplication.getApplication()).getPackageService();
    }

    private void notice(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #a94442;");
    }

    private void say(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #31708f;");
    }

    /** a change to machines takes two clicks: the first says what it'll do to which clients */
    private void confirmThen(WPushButton button, Runnable action)
    {
        List<String> clients = ticked.get();
        if (clients.isEmpty())
        {
            notice("Tick at least one client.");
            return;
        }
        if (busy.isBusy())
        {
            notice("Something's still running on them - wait for it.");
            return;
        }
        if (confirming == button)
        {
            resetConfirm();
            action.run();
            return;
        }
        resetConfirm();
        confirming = button;
        confirmingLabel = button.getText().toString();
        String what = button == applyAll ? "apply every update each has" : button == applyTicked ? "apply the " + tickedPackages().size() + " ticked packages' updates where each has them" : button == reboot ? "reboot" : "restart capo's client on";
        button.setText("Really " + what + (button == reboot || button == restart ? " " : " on ") + clients.size() + " client" + (clients.size() == 1 ? "" : "s") + "?");
        button.addStyleClass("btn-danger");
        say("Click again to go ahead: " + String.join(", ", clients) + ".");
    }

    private void resetConfirm()
    {
        if (confirming != null)
        {
            confirming.setText(confirmingLabel);
            confirming.removeStyleClass("btn-danger");
            confirming = null;
        }
    }

    // ===================================== checking =====================================

    private void checkUpdates()
    {
        resetConfirm();
        List<String> clients = ticked.get();
        if (clients.isEmpty())
        {
            notice("Tick at least one client.");
            return;
        }
        message.setText("");
        states.clear();
        clients.forEach(clientID -> states.put(clientID, "checking for updates"));
        showStatus(clients);
        Map<String, List<InstalledPackage>> found = new ConcurrentHashMap<String, List<InstalledPackage>>();
        Map<String, String> reboots = new ConcurrentHashMap<String, String>();
        busy.run(check, "Checking for updates", () -> {
            eachAtOnce(clients, clientID -> {
                found.put(clientID, packages().updates(clientID, questions));
                String[] needed = packages().rebootNeeded(clientID);
                reboots.put(clientID, needed[0]);
                states.put(clientID, found.get(clientID).size() + " update" + (found.get(clientID).size() == 1 ? "" : "s") + ("true".equals(needed[0]) ? "; needs a reboot (" + needed[1] + ")" : ""));
            });
            return found;
        }, result -> {
            updates = new LinkedHashMap<String, List<InstalledPackage>>();
            clients.forEach(clientID -> {
                if (found.containsKey(clientID))
                {
                    updates.put(clientID, found.get(clientID));
                }
            });
            showStatus(clients);
            showUpdates();
        }, this::failed, () -> showStatus(clients));
    }

    /** runs work for each client, all at once; one failing says so in its state and the rest go on */
    private void eachAtOnce(List<String> clients, ClientWork work) throws InterruptedException
    {
        List<Thread> threads = new ArrayList<Thread>();
        for (String clientID : clients)
        {
            Thread thread = new Thread(security().carry(() -> {
                try
                {
                    work.run(clientID);
                }
                catch (Exception exception)
                {
                    String why = exception.getMessage() == null ? exception.toString() : exception.getMessage();
                    states.put(clientID, "couldn't: " + why);
                    outputs.put(clientID, why);
                    CapoApplication.logger.log(Level.WARNING, "Group work on " + clientID + " failed", exception);
                }
            }), "group work " + clientID);
            thread.setDaemon(true);
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads)
        {
            thread.join();
        }
    }

    private interface ClientWork
    {
        void run(String clientID) throws Exception;
    }

    private void failed(Exception exception)
    {
        notice("Couldn't: " + (exception.getMessage() == null ? exception.toString() : exception.getMessage()));
    }

    /** a row a package: which clients have an update for it, and to what */
    private void showUpdates()
    {
        TreeMap<String, Map<String, String>> byPackage = new TreeMap<String, Map<String, String>>();
        updates.forEach((clientID, list) -> list.forEach(update -> byPackage.computeIfAbsent(update.key(), key -> new LinkedHashMap<String, String>()).put(clientID, update.evr())));
        int total = updates.values().stream().mapToInt(List::size).sum();
        long withUpdates = updates.values().stream().filter(list -> list.isEmpty() == false).count();
        checkedSummary.setText(byPackage.isEmpty() ? "No updates on any of them." : String.format("%,d packages have updates, %,d updates in all, on %d of the %d client%s.", byPackage.size(), total, withUpdates, updates.size(), updates.size() == 1 ? "" : "s"));
        applyAll.setHidden(byPackage.isEmpty());
        applyTicked.setHidden(byPackage.isEmpty());
        updatesBox.setHidden(byPackage.isEmpty());
        updatesTable.clear();
        packageTicks.clear();
        if (byPackage.isEmpty())
        {
            return;
        }
        List<String> clients = new ArrayList<String>(updates.keySet());
        List<String> headers = new ArrayList<String>(List.of("", "Package", "on"));
        headers.addAll(clients);
        for (int column = 0; column < headers.size(); column++)
        {
            updatesTable.getElementAt(0, column).addWidget(new WText(headers.get(column), TextFormat.Plain));
            updatesTable.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 4px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; white-space: nowrap;");
        }
        WCheckBox all = new WCheckBox();
        all.setChecked(true);
        all.changed().addListener(this, () -> packageTicks.values().forEach(tick -> tick.setChecked(all.isChecked())));
        updatesTable.getElementAt(0, 0).clear();
        updatesTable.getElementAt(0, 0).addWidget(all);
        int row = 1;
        for (Map.Entry<String, Map<String, String>> each : byPackage.entrySet())
        {
            String background = row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            WCheckBox tick = new WCheckBox();
            tick.setChecked(true);
            packageTicks.put(each.getKey(), tick);
            updatesTable.getElementAt(row, 0).addWidget(tick);
            List<String> cells = new ArrayList<String>(List.of(each.getKey(), each.getValue().size() == clients.size() ? "all" : each.getValue().size() + " of " + clients.size()));
            clients.forEach(clientID -> cells.add(each.getValue().getOrDefault(clientID, "-")));
            for (int column = 0; column < headers.size(); column++)
            {
                WTableCell cell = updatesTable.getElementAt(row, column);
                if (column > 0)
                {
                    cell.addWidget(new WText(cells.get(column - 1), TextFormat.Plain));
                }
                cell.setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee; white-space: nowrap; background: " + background + ";" + (column > 2 && cells.get(column - 1).equals("-") ? MUTED : ""));
            }
            row++;
        }
    }

    private Set<String> tickedPackages()
    {
        Set<String> keys = new LinkedHashSet<String>();
        packageTicks.forEach((key, tick) -> {
            if (tick.isChecked())
            {
                keys.add(key);
            }
        });
        return keys;
    }

    // ===================================== changing =====================================

    /** each ticked client that was checked gets its updates (all, or the ticked packages') at once */
    private void applyUpdates(boolean onlyTicked)
    {
        Set<String> keys = onlyTicked ? tickedPackages() : null;
        List<String> clients = new ArrayList<String>();
        for (String clientID : ticked.get())
        {
            if (updates.containsKey(clientID))
            {
                clients.add(clientID);
            }
        }
        if (clients.isEmpty())
        {
            notice("Check the ticked clients for updates first.");
            return;
        }
        message.setText("");
        Map<String, PackageJob> jobs = new ConcurrentHashMap<String, PackageJob>();
        for (String clientID : clients)
        {
            List<String> nevras = new ArrayList<String>();
            updates.get(clientID).forEach(update -> {
                if (keys == null || keys.contains(update.key()))
                {
                    nevras.add(update.nevra());
                }
            });
            if (nevras.isEmpty())
            {
                states.put(clientID, "nothing to update");
                continue;
            }
            try
            {
                PackageJob job = packages().apply(packages().planUpdates(clientID, nevras), false);
                job.questions = questions;
                jobs.put(clientID, job);
                states.put(clientID, "updating " + nevras.size() + " package" + (nevras.size() == 1 ? "" : "s"));
            }
            catch (Exception exception)
            {
                states.put(clientID, "couldn't start: " + exception.getMessage());
            }
        }
        showStatus(clients);
        CapoApplication.logger.log(Level.INFO, "Updates applied from the web pages to " + String.join(", ", jobs.keySet()));
        busy.run(onlyTicked ? applyTicked : applyAll, "Updating", () -> {
            while (jobs.values().stream().anyMatch(job -> job.running))
            {
                Thread.sleep(1000);
                jobs.forEach((clientID, job) -> follow(clientID, job));
            }
            jobs.forEach((clientID, job) -> follow(clientID, job));
            return jobs;
        }, result -> {
            showStatus(clients);
            message.setText("");
            results.clearLines();
            jobs.forEach((clientID, job) -> results.add(job.failed == false, label.apply(clientID), job.summary.length() > 80 ? job.summary.substring(0, 80) + "..." : job.summary, job.output.length() > 4000 ? job.output.substring(job.output.length() - 4000) : job.output));
            updates.clear();
            applyAll.setHidden(true);
            applyTicked.setHidden(true);
            updatesBox.setHidden(true);
            checkedSummary.setText("");
        }, this::failed, () -> showStatus(clients));
    }

    /** a job's state and output, into the status table */
    private void follow(String clientID, PackageJob job)
    {
        outputs.put(clientID, job.output);
        if (job.running)
        {
            String[] lines = job.output.strip().split("\n");
            states.put(clientID, "updating: " + (lines.length == 0 ? "" : lines[lines.length - 1]));
        }
        else
        {
            states.put(clientID, (job.failed ? "FAILED: " : "") + job.summary);
        }
    }

    private void rebootThem()
    {
        List<String> clients = ticked.get();
        message.setText("");
        clients.forEach(clientID -> states.put(clientID, "rebooting - waiting for it to come back"));
        showStatus(clients);
        CapoApplication.logger.log(Level.INFO, "Reboot asked from the web pages for " + String.join(", ", clients));
        busy.run(reboot, "Rebooting", () -> {
            eachAtOnce(clients, clientID -> {
                String[] needed = packages().rebootAndWait(clientID);
                states.put(clientID, "back" + ("true".equals(needed[0]) ? " - still needs a reboot (" + needed[1] + ")" : ""));
            });
            return clients;
        }, result -> {
            showStatus(clients);
            say("Rebooted - each is back as its line says.");
        }, this::failed, () -> showStatus(clients));
    }

    private void restartThem()
    {
        List<String> clients = ticked.get();
        message.setText("");
        clients.forEach(clientID -> states.put(clientID, "restarting capo"));
        showStatus(clients);
        busy.run(restart, "Restarting capo", () -> {
            eachAtOnce(clients, clientID -> {
                ((CapoServer) CapoApplication.getApplication()).getOnDemandService().restart(clientID, 30000);
                states.put(clientID, "restarted - it checks in again in a moment");
            });
            return clients;
        }, result -> showStatus(clients), this::failed, () -> showStatus(clients));
    }

    // ===================================== status =====================================

    private void showStatus(List<String> clients)
    {
        status.clear();
        String[] headers = { "Client", "State" };
        for (int column = 0; column < headers.length; column++)
        {
            status.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            status.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 4px 10px; border-bottom: 2px solid #bbb; background: #f5f5f5; text-align: left;");
        }
        int row = 1;
        for (String clientID : clients)
        {
            String state = states.getOrDefault(clientID, "");
            String color = state.startsWith("FAILED") || state.startsWith("couldn't") ? " color: #a94442; font-weight: bold;" : state.contains("needs a reboot") ? " color: #8a6d3b;" : "";
            String background = clientID.equals(shownOutput) ? "#d9edf7" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            for (int column = 0; column < 2; column++)
            {
                WTableCell cell = status.getElementAt(row, column);
                cell.addWidget(new WText(column == 0 ? nameOf(clientID) : state, TextFormat.Plain));
                cell.setAttributeValue("style", "padding: 3px 10px; border-bottom: 1px solid #eee; cursor: pointer; background: " + background + ";" + (column == 0 ? " font-weight: bold; white-space: nowrap;" : color + " word-break: break-word;"));
                cell.setToolTip("Click to see its output");
                cell.clicked().addListener(this, () -> {
                    shownOutput = clientID;
                    showStatus(clients);
                });
            }
            row++;
        }
        showOutput();
    }

    private void showOutput()
    {
        output.clear();
        if (shownOutput == null || outputs.containsKey(shownOutput) == false)
        {
            return;
        }
        WText title = new WText(shownOutput + "'s output", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-weight: bold;");
        output.addWidget(title);
        WText text = new WText(outputs.get(shownOutput), TextFormat.Plain);
        text.setInline(false);
        text.setAttributeValue("style", "white-space: pre-wrap; font-family: monospace; font-size: 12px; max-height: 360px; overflow: auto; border: 1px solid #ddd; padding: 6px; background: #fafafa;");
        output.addWidget(text);
    }
}
