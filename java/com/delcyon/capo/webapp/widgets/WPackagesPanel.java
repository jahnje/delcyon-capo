package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resources.PackageService;
import com.delcyon.capo.resources.PackageService.InstalledPackage;
import com.delcyon.capo.resources.PackageService.PackageList;
import com.delcyon.capo.resources.ServerPackages;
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
 * A client's installed packages: read them now, look through them, update them, remove what's checked, and find and
 * install more. Comparing them with another client's, and making them match, is on the Compare tab.
 */
public class WPackagesPanel extends WContainerWidget implements ClientNames, QuietRefresh, HeadedTables, NavLinks, Located
{
    /**
     * Its package list was read again (by a change finishing, another page, the group pages): the newest list shown,
     * what's ticked and searched kept. Not while something's running here - that shows its own result.
     */
    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        if (clientID == null || busy.isBusy())
        {
            return;
        }
        //its updates were checked somewhere else (Check them all now, its Status tab, the daily check): what's shown is what was found
        if (changes.touches("/clients/" + clientID + "/" + com.delcyon.capo.server.ClientStatusService.HEALTH))
        {
            if (takeRecorded())
            {
                showPackages();
            }
        }
        if (changes.touches("/clients/" + clientID + "/" + com.delcyon.capo.resources.PackageService.PACKAGES) == false)
        {
            return;
        }
        try
        {
            PackageList newest = service().latest(clientID);
            if (newest != null && (packages == null || newest.id.equals(packages.id) == false))
            {
                packages = newest;
                showPackages();
            }
        }
        catch (Exception exception)
        {
            //what's showing stays
        }
    }

    private static final int MAXIMUM_ROWS = 3000;

    private String clientID;
    private final WText message = new WText("", TextFormat.Plain);
    private final WText status = new WText("", TextFormat.Plain);
    private final WLineEdit filter = new WLineEdit();
    private final WText heading = new WText("", TextFormat.Plain);
    private final WTable table = headed();
    private PackageList packages;
    private final WPushButton reboot = new WPushButton("Reboot\u2026");
    private final WText rebootState = new WText("", TextFormat.Plain);
    //said once, after it comes back from a reboot
    private String backFromReboot = "";
    //old kernels, once it's running the newest
    private final WContainerWidget kernelBox = new WContainerWidget();
    /** a change to make here, and how it's going */
    private final WPackagePlan planner = new WPackagePlan(this::failed, this::finished);
    //one table: what's installed, what it updates to, and what a search found to install - checked rows acted on
    private final Set<String> checked = new LinkedHashSet<String>();
    private final WContainerWidget listBar = new WContainerWidget();
    private final WPushButton updateChecked = new WPushButton("Update checked");
    private final WPushButton updateAll = new WPushButton("Update all");
    private final WPushButton removeChecked = new WPushButton("Remove checked");
    private final WPushButton installChecked = new WPushButton("Install checked");
    private final WComboBox show = new WComboBox();
    private final WComboBox searchBy = new WComboBox();
    private final WText searchStatus = new WText("", TextFormat.Plain);
    /** what the last search of its repositories found */
    private List<InstalledPackage> found = new ArrayList<InstalledPackage>();
    //updates: the newer versions its repositories have, as last checked (here or anywhere)
    private List<InstalledPackage> updates = new ArrayList<InstalledPackage>();
    /** when the updates shown were found; 0: none known */
    private long updatesTime;
    private final WText updatesNote = new WText("", TextFormat.Plain);
    private final WPushButton read = new WPushButton("Read now");
    private final WPushButton checkForUpdates = new WPushButton("Check for updates");
    private final WPushButton searchButton = new WPushButton("Search");
    //slow work (asking the client) runs off the request; its button says it's going
    private final BusyButtons busy = new BusyButtons(text -> {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; color: #8a6d3b;");
    });

    public WPackagesPanel()
    {
        setMargin(10);
        WText title = new WText("Packages", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 17px; font-weight: bold;");
        addWidget(title);
        addWidget(new WText("What's installed, read from the machine with its package manager's own list (rpm or dpkg). Kept here each time it's read; the Compare tab compares it with another machine's and makes them match.", TextFormat.Plain));
        WContainerWidget statusBar = new WContainerWidget();
        statusBar.setMargin(8, Side.Top);
        status.setMargin(8, Side.Right);
        statusBar.addWidget(status);
        read.clicked().addListener(this, this::readNow);
        statusBar.addWidget(read);
        checkForUpdates.setMargin(6, Side.Left);
        checkForUpdates.setToolTip("Ask " + "the client's repositories for newer versions of what's installed");
        checkForUpdates.clicked().addListener(this, this::checkUpdates);
        statusBar.addWidget(checkForUpdates);
        reboot.setMargin(6, Side.Left);
        reboot.setToolTip("Reboot the machine (not just the capo client); it checks in again when it's back");
        reboot.clicked().addListener(this, this::reboot);
        statusBar.addWidget(reboot);
        addWidget(statusBar);
        rebootState.setInline(false);
        addWidget(rebootState);
        kernelBox.setMargin(4, Side.Top);
        addWidget(kernelBox);

        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        addWidget(message);
        addWidget(planner);
        //how many: installed, with updates (and when they were checked), found
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 12px; font-size: 15px;");
        addWidget(heading);
        updatesNote.setInline(false);
        updatesNote.setAttributeValue("style", "color: #6c757d; margin-bottom: 4px;");
        addWidget(updatesNote);
        //what acts on the checked rows: each says how many it applies to
        listBar.setMargin(4, Side.Bottom);
        updateChecked.addStyleClass("btn-primary");
        updateChecked.setToolTip("Update the checked packages that have an update");
        updateChecked.clicked().addListener(this, () -> planner.show(service().planUpdates(clientID, updatesFor(checked)), "Update on " + nameOf(clientID) + ":"));
        listBar.addWidget(updateChecked);
        updateAll.setMargin(6, Side.Left);
        updateAll.setToolTip("Update everything that has an update");
        updateAll.clicked().addListener(this, () -> {
            Set<String> all = new LinkedHashSet<String>();
            updates.forEach(update -> all.add(update.key()));
            planner.show(service().planUpdates(clientID, updatesFor(all)), "Update everything on " + nameOf(clientID) + ":");
        });
        listBar.addWidget(updateAll);
        removeChecked.setMargin(6, Side.Left);
        removeChecked.setToolTip("Remove the checked packages that are installed");
        removeChecked.clicked().addListener(this, () -> planner.show(service().planFor(clientID, List.of(), installedChecked()), "Remove from " + nameOf(clientID) + ":"));
        listBar.addWidget(removeChecked);
        installChecked.setMargin(6, Side.Left);
        installChecked.setToolTip("Install the checked packages found in its repositories, or that the capo server makes available (from capo server: its public files' packages/, by the install-server-package task)");
        installChecked.clicked().addListener(this, () -> planner.show(service().planFor(clientID, availableChecked(), List.of()), "Install on " + nameOf(clientID) + ":"));
        listBar.addWidget(installChecked);
        addWidget(listBar);
        //the filter sits on the table it filters; the same words find packages to install
        WContainerWidget filterBar = new WContainerWidget();
        filterBar.setMargin(4, Side.Bottom);
        show.addItem("Everything");
        show.addItem("With updates");
        show.addItem("Installed, up to date");
        show.addItem("Available, not installed");
        show.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        show.changed().addListener(this, this::showPackages);
        filterBar.addWidget(show);
        filter.setPlaceholderText("filter: name, version, vendor or summary - or find to install");
        filter.setAttributeValue("style", "width: 340px; display: inline-block;");
        filter.keyWentUp().addListener(this, this::showPackages);
        filter.enterPressed().addListener(this, this::search);
        filterBar.addWidget(filter);
        searchButton.setText("Find to install");
        searchButton.setMargin(6, Side.Left);
        searchButton.setToolTip("Search its repositories for these words: what's found joins the table, to check and install");
        searchButton.clicked().addListener(this, this::search);
        filterBar.addWidget(searchButton);
        searchBy.addItem("by name");
        searchBy.addItem("by a file or capability it provides");
        searchBy.setAttributeValue("style", "width: auto; display: inline-block; margin-left: 6px;");
        filterBar.addWidget(searchBy);
        searchStatus.setInline(false);
        searchStatus.setMargin(2, Side.Top);
        filterBar.addWidget(searchStatus);
        addWidget(filterBar);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: 640px; overflow: auto; border: 1px solid #ddd;");
        //fixed columns, long text cut short with its whole in a tooltip: it never scrolls sideways
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px; table-layout: fixed;");
        tableBox.addWidget(table);
        addWidget(tableBox);
    }

    private PackageService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getPackageService();
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID) == false)
        {
            packages = null;
            updates = new ArrayList<InstalledPackage>();
            updatesTime = 0;
            found = new ArrayList<InstalledPackage>();
            checked.clear();
            searchStatus.setText("");
            planner.clear();
            message.setText("");
            rebootState.setText("");
            kernelBox.clear();
            reboot.setText("Reboot\u2026");
            reboot.removeStyleClass("btn-danger");
        }
        this.clientID = clientID;
    }

    /** the last list read (read now if there's none), and a change running there */
    public void load()
    {
        try
        {
            if (packages == null)
            {
                packages = service().latest(clientID);
            }
            //the view the address asks for (Installed: from before there was one table)
            String view = requested("Packages", "view");
            if (view != null)
            {
                show.setCurrentIndex(Math.max(0, java.util.Arrays.asList(SHOWS).indexOf(view)));
            }
            //the updates as last checked, wherever that was
            takeRecorded();
            showPackages();
            planner.follow(clientID);
        }
        catch (Exception exception)
        {
            fail("Couldn't load the packages", exception);
        }
    }

    private void readNow()
    {
        String client = clientID;
        busy.run(read, "Reading " + client, () -> service().refresh(client), (PackageList read) -> {
            packages = read;
            showPackages();
        }, exception -> fail("Couldn't read " + nameOf(client) + "'s packages", exception));
    }

    /** a change couldn't start */
    private void failed(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #a94442;");
    }

    /** a change shown here is done: what it changed read again */
    private void finished(PackageService.PackagePlan plan, PackageService.PackageJob job)
    {
        if (job.changed)
        {
            //what it said about old kernels may be out of date now (Check for updates says again)
            kernelBox.clear();
        }
        if (job.preview || plan.target.equals(clientID) == false)
        {
            return;
        }
        try
        {
            packages = service().latest(clientID);
            checked.clear();
            //what's left to update: reading what's installed took those done off the record
            updatesTime = 0;
            takeRecorded();
            showPackages();
        }
        catch (Exception exception)
        {
            fail("Couldn't read the packages again", exception);
        }
    }

    private void fail(String what, Exception exception)
    {
        if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false && exception instanceof SecurityException == false && exception instanceof java.util.concurrent.TimeoutException == false)
        {
            CapoApplication.logger.log(Level.WARNING, what, exception);
        }
        message.setText(what + ": " + exception.getMessage());
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #a94442;");
    }

    // ===================================== showing them =====================================

    private static final String[] SHOWS = { "Everything", "Updates", "Current", "Found" };

    @Override
    public void reportLocation()
    {
        located("view", show.getCurrentIndex() <= 0 ? null : SHOWS[show.getCurrentIndex()]);
    }

    /** one package in the table: what's installed of it, what it updates to, what a search found */
    private static final class Row
    {
        final List<InstalledPackage> installed = new ArrayList<InstalledPackage>();
        InstalledPackage update;
        InstalledPackage available;

        InstalledPackage any()
        {
            return installed.isEmpty() == false ? installed.get(0) : update != null ? update : available;
        }
    }

    /** every package, by key: installed, its update, and what the last search found that isn't installed */
    private Map<String, Row> rows()
    {
        Map<String, Row> rows = new java.util.TreeMap<String, Row>(String.CASE_INSENSITIVE_ORDER);
        for (InstalledPackage installed : packages.packages)
        {
            rows.computeIfAbsent(installed.key(), key -> new Row()).installed.add(installed);
        }
        for (InstalledPackage update : updates)
        {
            rows.computeIfAbsent(update.key(), key -> new Row()).update = update;
        }
        for (InstalledPackage available : offered())
        {
            Row row = rows.computeIfAbsent(available.key(), key -> new Row());
            if (row.installed.isEmpty() && row.update == null)
            {
                row.available = available;
            }
        }
        return rows;
    }

    private void showPackages()
    {
        reportLocation();
        table.clear();
        if (packages == null)
        {
            status.setText(nameOf(clientID) + ": not read yet.");
            heading.setText("");
            updatesNote.setText("");
            listBar.setHidden(true);
            return;
        }
        listBar.setHidden(false);
        status.setText(nameOf(clientID) + ": " + packages.manager + ", read " + when(packages.id) + "." + (((CapoServer) CapoApplication.getApplication()).getOnDemandService().isConnected(clientID) ? "" : " Not connected now: what's here is as last read."));
        fromServer = service().fromServer(clientID);
        Map<String, Row> rows = rows();
        long availableCount = rows.values().stream().filter(row -> row.available != null).count();
        heading.setText(String.format("%,d", packages.packages.size()) + " installed  \u00b7  " + (updatesTime == 0 ? "updates not checked" : String.format("%,d", updates.size()) + (updates.size() == 1 ? " update" : " updates")) + (availableCount > 0 ? "  \u00b7  " + String.format("%,d", availableCount) + " found to install" : ""));
        updatesNote.setText(updatesTime == 0 ? "Check for updates asks its repositories what's newer." : "Updates as checked " + new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(updatesTime)) + " (here, on its Status tab or by Check them all now).");
        List<Map.Entry<String, Row>> shown = new ArrayList<Map.Entry<String, Row>>();
        int kind = Math.max(0, show.getCurrentIndex());
        for (Map.Entry<String, Row> entry : rows.entrySet())
        {
            Row row = entry.getValue();
            boolean fits = switch (kind)
            {
                case 1 -> row.update != null;
                case 2 -> row.update == null && row.available == null;
                case 3 -> row.available != null;
                default -> true;
            };
            InstalledPackage any = row.any();
            //what a search found shows whatever its words: they were the search (the server's are always offered, so filtered)
            if (fits && ((row.available != null && ServerPackages.FROM.equals(row.available.vendor) == false) || matches(any.name + " " + versions(row.installed) + " " + (row.update == null ? "" : row.update.evr()) + " " + any.vendor + " " + any.summary)))
            {
                shown.add(entry);
            }
        }
        //what was just searched for first, then what has an update, then the rest - each by name
        shown.sort(java.util.Comparator.comparing((Map.Entry<String, Row> entry) -> entry.getValue().available != null ? 0 : entry.getValue().update != null ? 1 : 2));
        header("", "Package", "Installed", "Update to", "Arch", "Vendor / repository", "Installed on", "Summary");
        WCheckBox all = new WCheckBox();
        all.setToolTip("Check every row shown");
        List<String> shownKeys = new ArrayList<String>();
        shown.forEach(entry -> shownKeys.add(entry.getKey()));
        //what's checked is what's shown: a row the filter or Show hides isn't acted on (nor counted)
        checked.retainAll(shownKeys);
        all.setChecked(shownKeys.isEmpty() == false && checked.containsAll(shownKeys));
        eu.webtoolkit.jwt.Signal.Listener allToggled = () -> {
            if (all.isChecked())
            {
                checked.addAll(shownKeys);
            }
            else
            {
                checked.removeAll(shownKeys);
            }
            showPackages();
        };
        all.checked().addListener(this, allToggled);
        all.unChecked().addListener(this, allToggled);
        table.getElementAt(0, 0).clear();
        table.getElementAt(0, 0).addWidget(all);
        int number = 1;
        for (Map.Entry<String, Row> entry : shown.subList(0, Math.min(shown.size(), MAXIMUM_ROWS)))
        {
            String key = entry.getKey();
            Row row = entry.getValue();
            InstalledPackage any = row.any();
            WCheckBox check = new WCheckBox();
            check.setChecked(checked.contains(key));
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (check.isChecked())
                {
                    checked.add(key);
                }
                else
                {
                    checked.remove(key);
                }
                updateButtons();
            };
            check.checked().addListener(this, toggled);
            check.unChecked().addListener(this, toggled);
            long installTime = row.installed.isEmpty() ? 0 : row.installed.get(0).installTime;
            String vendor = row.update != null ? row.update.vendor : any.vendor;
            cells(number, check, any.name, row.installed.isEmpty() ? (row.available != null ? "not installed" : "-") : versions(row.installed), row.update != null ? row.update.evr() : row.available != null ? row.available.evr() + " (available)" : "", any.arch, vendor, installTime == 0 ? "" : new SimpleDateFormat("yyyy-MM-dd").format(new Date(installTime * 1000)), any.summary);
            if (row.update != null)
            {
                table.getElementAt(number, 3).setAttributeValue("style", table.getElementAt(number, 3).getAttributeValue("style") + " color: #0b62a4; font-weight: bold;");
            }
            else if (row.available != null)
            {
                table.getElementAt(number, 3).setAttributeValue("style", table.getElementAt(number, 3).getAttributeValue("style") + " color: #3c763d;");
            }
            number++;
        }
        if (shown.size() > MAXIMUM_ROWS)
        {
            searchStatus.setText(String.format("The first %,d of %,d shown - filter to narrow it.", MAXIMUM_ROWS, shown.size()));
        }
        updateButtons();
    }

    private boolean matches(String text)
    {
        String find = filter.getText().trim().toLowerCase();
        return find.isEmpty() || text.toLowerCase().contains(find);
    }

    /** the checked rows' actions, each with how many it applies to */
    private void updateButtons()
    {
        int toUpdate = updatesFor(checked).size();
        int toRemove = installedChecked().size();
        int toInstall = availableChecked().size();
        updateChecked.setText("Update checked (" + toUpdate + ")");
        updateChecked.setDisabled(toUpdate == 0);
        updateAll.setText("Update all " + String.format("%,d", updates.size()));
        updateAll.setDisabled(updates.isEmpty());
        removeChecked.setText("Remove checked (" + toRemove + ")");
        removeChecked.setDisabled(toRemove == 0);
        installChecked.setText("Install checked (" + toInstall + ")");
        installChecked.setDisabled(toInstall == 0);
        installChecked.setHidden(offered().isEmpty());
    }

    /** the checked packages that are installed: what Remove checked removes */
    private List<String> installedChecked()
    {
        List<String> keys = new ArrayList<String>();
        if (packages != null)
        {
            Map<String, List<InstalledPackage>> installed = packages.byKey();
            checked.stream().filter(installed::containsKey).forEach(keys::add);
        }
        return keys;
    }

    /** what can be installed: what the last search found, and what the capo server makes available (always shown) */
    private List<InstalledPackage> offered()
    {
        List<InstalledPackage> offered = new ArrayList<InstalledPackage>(found);
        for (InstalledPackage onServer : fromServer)
        {
            if (offered.stream().noneMatch(one -> one.key().equals(onServer.key())))
            {
                offered.add(onServer);
            }
        }
        return offered;
    }

    /** the packages the capo server makes available for it, read as the panel's shown */
    private List<InstalledPackage> fromServer = new ArrayList<InstalledPackage>();

    /** the checked packages the search found that aren't installed: what Install checked installs (the version found; apt finds names only) */
    private List<String> availableChecked()
    {
        List<String> install = new ArrayList<String>();
        if (packages == null)
        {
            return install;
        }
        Map<String, List<InstalledPackage>> installed = packages.byKey();
        for (InstalledPackage available : offered())
        {
            if (checked.contains(available.key()) && installed.containsKey(available.key()) == false)
            {
                install.add(available.version.isEmpty() ? available.name : available.nevra());
            }
        }
        return install;
    }

    // ===================================== updates =====================================

    /** the updates as last checked, those since installed gone; null when there's no such list (checked before it was kept) */
    private com.delcyon.capo.server.ClientStatusService.RecordedUpdates recorded()
    {
        try
        {
            return ((CapoServer) CapoApplication.getApplication()).getClientStatusService().recordedUpdates(clientID);
        }
        catch (Exception exception)
        {
            return null;
        }
    }

    /** the updates as last checked anywhere, when newer than those here */
    private boolean takeRecorded()
    {
        com.delcyon.capo.server.ClientStatusService.RecordedUpdates recorded = recorded();
        //older, or the same (a list read since takes off what's been installed, keeping its time)
        if (recorded == null || recorded.time < updatesTime || (recorded.time == updatesTime && recorded.updates.size() == updates.size()))
        {
            return false;
        }
        updates = recorded.updates;
        updatesTime = recorded.time;
        return true;
    }

    private void checkUpdates()
    {
        String client = clientID;
        PackageList mine = packages;
        busy.run(checkForUpdates, "Checking " + nameOf(client) + " for updates", () -> {
            List<InstalledPackage> newer = service().updates(client, planner.getQuestions());
            return new Object[] { newer, mine != null ? mine : service().latestOrRead(client), rebootNeeded(client), oldKernels(client) };
        }, (Object[] answer) -> {
            showRebootNeeded((String[]) answer[2]);
            showOldKernels((PackageService.OldKernels) answer[3]);
            updates = (List<InstalledPackage>) answer[0];
            updatesTime = System.currentTimeMillis();
            packages = (PackageList) answer[1];
            showPackages();
        }, exception -> fail("Couldn't check for updates", exception));
    }

    // ===================================== reboot =====================================

    /** whether it needs a reboot; null when the client can't say (an older release) */
    private String[] rebootNeeded(String client)
    {
        try
        {
            return service().rebootNeeded(client);
        }
        catch (Exception exception)
        {
            return null;
        }
    }

    /** its old kernels; null when it can't say (no dnf, an older release) */
    private PackageService.OldKernels oldKernels(String client)
    {
        try
        {
            return service().oldKernels(client, planner.getQuestions());
        }
        catch (Exception exception)
        {
            return null;
        }
    }

    /** the old kernels, and removing them - only once it's running the newest */
    private void showOldKernels(PackageService.OldKernels old)
    {
        kernelBox.clear();
        if (old == null || old.packages.isEmpty())
        {
            return;
        }
        String client = clientID;
        if (old.runningOld)
        {
            kernelBox.addWidget(line(client + " has " + old.packages.size() + " old kernel packages, but it's running one of them (" + old.running + "): reboot into the newest before removing them."));
            return;
        }
        kernelBox.addWidget(new WText(client + " is running its newest kernel (" + old.running + "); " + old.packages.size() + " old kernel packages are still installed. ", TextFormat.Plain));
        WPushButton remove = new WPushButton("Remove old kernels\u2026");
        remove.setToolTip("Plan dnf remove of " + String.join(" ", old.packages) + " - Preview, then Apply");
        remove.clicked().addListener(this, () -> {
            planner.show(service().planFor(client, List.of(), old.packages), "Remove " + nameOf(client) + "'s old kernels (it's running " + old.running + "):");
        });
        kernelBox.addWidget(remove);
    }

    /** a button asking "Really ...?" goes back to what it said if it isn't pressed again in a few seconds */
    private void revertLater(WPushButton button, String text)
    {
        eu.webtoolkit.jwt.WTimer timer = new eu.webtoolkit.jwt.WTimer();
        timer.setSingleShot(true);
        timer.setInterval(java.time.Duration.ofSeconds(8));
        timer.timeout().addListener(this, () -> {
            if (button.getText().toString().startsWith("Really"))
            {
                button.setText(text);
                button.removeStyleClass("btn-danger");
            }
        });
        timer.start();
    }

    private void showRebootNeeded(String[] needed)
    {
        if (needed == null || needed[0].equals("unknown"))
        {
            rebootState.setText("");
            return;
        }
        String back = backFromReboot;
        backFromReboot = "";
        rebootState.setText(back + (needed[0].equals("true") ? nameOf(clientID) + " needs a reboot" + (needed[1].isEmpty() ? "" : ": " + needed[1]) : nameOf(clientID) + " doesn't need a reboot."));
        rebootState.setAttributeValue("style", "margin-top: 4px; white-space: pre-wrap; " + (needed[0].equals("true") ? "font-weight: bold; color: #8a6d3b;" : "color: #6c757d;"));
    }

    private void reboot()
    {
        if (reboot.getText().toString().startsWith("Reboot\u2026"))
        {
            reboot.setText("Really reboot " + nameOf(clientID) + " now?");
            reboot.addStyleClass("btn-danger");
            revertLater(reboot, "Reboot\u2026");
            return;
        }
        reboot.removeStyleClass("btn-danger");
        String client = clientID;
        kernelBox.clear();
        rebootState.setText(client + " is rebooting - this updates itself when it's back.");
        rebootState.setAttributeValue("style", "margin-top: 4px; font-weight: bold; color: #8a6d3b;");
        busy.run(reboot, "Rebooting " + nameOf(client) + " and waiting for it to come back", () -> service().rebootAndWait(client), (String[] needed) -> {
            reboot.setText("Reboot\u2026");
            if (client.equals(clientID) == false)
            {
                return;
            }
            backFromReboot = client + " is back from its reboot (" + new SimpleDateFormat("HH:mm").format(new java.util.Date()) + "). ";
            rebootState.setText(backFromReboot + "Checking it for updates...");
            //what's installed (read again as it came back), what's newer, and whether it needs a reboot still
            packages = null;
            checkUpdates();
        }, exception -> {
            reboot.setText("Reboot\u2026");
            fail("Couldn't reboot " + client, exception);
        });
    }

    /** the update versions (name-version-release.arch) of the keys given */
    private List<String> updatesFor(java.util.Collection<String> keys)
    {
        List<String> nevras = new ArrayList<String>();
        for (InstalledPackage update : updates)
        {
            if (keys.contains(update.key()))
            {
                nevras.add(update.nevra());
            }
        }
        return nevras;
    }

    // ===================================== finding what to install =====================================

    /** its repositories searched for the filter's words: what's found and not installed joins the table */
    private void search()
    {
        String term = filter.getText().trim();
        if (term.isEmpty())
        {
            searchStatus.setText("Give a name, part of one, a glob (nginx*), a path or a capability.");
            return;
        }
        String client = clientID;
        boolean provides = searchBy.getCurrentIndex() == 1;
        searchStatus.setText("");
        busy.run(searchButton, "Searching " + nameOf(client) + "'s repositories", () -> service().search(client, term, provides, planner.getQuestions()), (List<InstalledPackage> answer) -> {
            found = answer;
            Set<String> installed = packages == null ? Set.of() : packages.byKey().keySet();
            long fresh = found.stream().filter(available -> installed.contains(available.key()) == false).count();
            searchStatus.setText(found.isEmpty() ? "Nothing in its repositories matches '" + term + "'." : "'" + term + "': " + found.size() + " in its repositories" + (found.size() >= 500 ? " (the first 500 - narrow it)" : "") + ", " + fresh + " not installed - listed first.");
            //the words were a search, not a filter on what's installed
            filter.setText("");
            showPackages();
        }, exception -> searchStatus.setText("Couldn't search: " + exception.getMessage()));
    }

    private WText line(String text)
    {
        WText line = new WText(text, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", "margin: 2px 0;");
        return line;
    }

    private String versions(List<InstalledPackage> packages)
    {
        List<String> versions = new ArrayList<String>();
        for (InstalledPackage installed : packages)
        {
            versions.add(installed.evr());
        }
        return versions.isEmpty() ? "-" : String.join(", ", versions);
    }

    /** the columns' widths: the checkbox, then Package, Installed, Update to, Arch, Vendor / repository, Installed on, Summary */
    private static final String[] WIDTHS = { "30px", "19%", "14%", "14%", "7%", "11%", "9%", "26%" };

    private void header(String... headers)
    {
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; z-index: 1; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;" + (column < WIDTHS.length ? " width: " + WIDTHS[column] + ";" : ""));
        }
    }

    /** a striped row: a checkbox first, if there is one, then text */
    private void cells(int row, WCheckBox check, String... texts)
    {
        String background = row % 2 == 0 ? "#f4f6f8" : "#ffffff";
        int column = 0;
        if (check != null)
        {
            table.getElementAt(row, column).addWidget(check);
            table.getElementAt(row, column).setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + background + ";");
            column++;
        }
        for (String text : texts)
        {
            WText cell = new WText(text, TextFormat.Plain);
            cell.setToolTip(text);
            table.getElementAt(row, column).addWidget(cell);
            table.getElementAt(row, column).setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + background + "; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;");
            column++;
        }
    }

    /** "20261217-064500" -> "2026-12-17 06:45" */
    private String when(String id)
    {
        try
        {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new SimpleDateFormat("yyyyMMdd-HHmmss").parse(id));
        }
        catch (Exception exception)
        {
            return id;
        }
    }
}
