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
            com.delcyon.capo.server.ClientStatusService.RecordedUpdates found = recorded();
            if (viewUpdates && found != null && found.time > updatesTime)
            {
                updates = found.updates;
                updatesTime = found.time;
                checkedUpdates.clear();
                showPackages();
            }
            else
            {
                noteUpdates();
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
    //this client on its own: remove what's installed, find what to install
    private final Set<String> checkedInstalled = new LinkedHashSet<String>();
    private final WContainerWidget listBar = new WContainerWidget();
    private final WPushButton removeChecked = new WPushButton("Remove checked");
    private final WContainerWidget searchBox = new WContainerWidget();
    private final WLineEdit searchTerm = new WLineEdit();
    private final WComboBox searchBy = new WComboBox();
    private final WText searchStatus = new WText("", TextFormat.Plain);
    private final WTable searchTable = headed();
    private final WPushButton installChecked = new WPushButton("Install checked");
    private final Set<String> checkedAvailable = new LinkedHashSet<String>();
    private List<InstalledPackage> found = new ArrayList<InstalledPackage>();
    //updates: the newer versions its repositories have
    private boolean viewUpdates = false;
    private List<InstalledPackage> updates = new ArrayList<InstalledPackage>();
    /** when the updates shown were found */
    private long updatesTime;
    /** the updates it's waiting for, as last checked (wherever that was), with a link to them */
    private final WText updatesNote = new WText("", TextFormat.Plain);
    private final WText showFound = navLink("show them", "List the updates found by the last check (Check for updates asks again)", this::showFoundUpdates);
    private final Set<String> checkedUpdates = new LinkedHashSet<String>();
    private final WPushButton updateChecked = new WPushButton("Update checked");
    private final WPushButton updateAll = new WPushButton("Update all");
    private final WText backToList = navLink("\u2190 Back to the installed list", "Leave the updates and list what's installed", () -> {
        viewUpdates = false;
        showPackages();
    });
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
        updatesNote.setMargin(4, Side.Right);
        statusBar.addWidget(updatesNote);
        showFound.setMargin(8, Side.Right);
        statusBar.addWidget(showFound);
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

        WContainerWidget filterBar = new WContainerWidget();
        filterBar.setMargin(8, Side.Top);
        filterBar.addWidget(new WText("Search installed packages ", TextFormat.Plain));
        filter.setPlaceholderText("name, version, vendor or summary");
        filter.setAttributeValue("style", "width: 260px; display: inline-block;");
        filter.keyWentUp().addListener(this, this::showPackages);
        filterBar.addWidget(filter);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        addWidget(message);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 12px; font-size: 15px;");
        //this client on its own: remove what's checked in its list
        removeChecked.setDisabled(true);
        removeChecked.clicked().addListener(this, () -> planner.show(service().planFor(clientID, List.of(), new ArrayList<String>(checkedInstalled)), "Remove from " + nameOf(clientID) + ":"));
        listBar.setMargin(4, Side.Bottom);
        listBar.addWidget(removeChecked);
        //updates, checked or all
        updateChecked.addStyleClass("btn-primary");
        updateChecked.setDisabled(true);
        updateChecked.clicked().addListener(this, () -> planner.show(service().planUpdates(clientID, updatesFor(checkedUpdates)), "Update on " + nameOf(clientID) + ":"));
        updateAll.setMargin(6, Side.Left);
        updateAll.clicked().addListener(this, () -> {
            java.util.Set<String> all = new LinkedHashSet<String>();
            for (InstalledPackage update : updates)
            {
                all.add(update.key());
            }
            planner.show(service().planUpdates(clientID, updatesFor(all)), "Update everything on " + nameOf(clientID) + ":");
        });
        listBar.addWidget(updateChecked);
        listBar.addWidget(updateAll);
        //back from the updates to what's installed
        backToList.setMargin(12, Side.Left);
        listBar.addWidget(backToList);
        //and find what its repositories offer, to install
        searchBox.setAttributeValue("style", "border: 1px solid #ddd; padding: 8px 12px; margin: 8px 0;");
        WText searchTitle = new WText("Find packages to install", TextFormat.Plain);
        searchTitle.setInline(false);
        searchTitle.setAttributeValue("style", "font-weight: bold;");
        searchBox.addWidget(searchTitle);
        WContainerWidget searchBar = new WContainerWidget();
        searchBar.setMargin(4, Side.Top);
        searchTerm.setPlaceholderText("htop, nginx*, /usr/bin/zip, libssl.so.3");
        searchTerm.setAttributeValue("style", "width: 300px; display: inline-block;");
        searchTerm.enterPressed().addListener(this, this::search);
        searchBar.addWidget(searchTerm);
        searchBy.addItem("by name");
        searchBy.addItem("by a file or capability it provides");
        searchBy.setMargin(6, Side.Left);
        searchBar.addWidget(searchBy);
        searchButton.setMargin(6, Side.Left);
        searchButton.clicked().addListener(this, this::search);
        searchBar.addWidget(searchButton);
        searchBox.addWidget(searchBar);
        searchStatus.setInline(false);
        searchStatus.setAttributeValue("style", "margin: 4px 0;");
        searchBox.addWidget(searchStatus);
        WContainerWidget searchResults = new WContainerWidget();
        searchResults.setAttributeValue("style", "max-height: 320px; overflow: auto;");
        searchTable.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        searchResults.addWidget(searchTable);
        searchBox.addWidget(searchResults);
        installChecked.addStyleClass("btn-primary");
        installChecked.setDisabled(true);
        installChecked.setMargin(4, Side.Top);
        installChecked.clicked().addListener(this, () -> {
            List<String> install = new ArrayList<String>();
            for (InstalledPackage available : found)
            {
                if (checkedAvailable.contains(available.key()))
                {
                    //the version found; apt finds names only
                    install.add(available.version.isEmpty() ? available.name : available.nevra());
                }
            }
            planner.show(service().planFor(clientID, install, List.of()), "Install on " + nameOf(clientID) + ":");
        });
        searchBox.addWidget(installChecked);
        addWidget(searchBox);
        addWidget(planner);
        //the list, with what acts on it right above it
        addWidget(heading);
        addWidget(listBar);
        //the filter sits on the table it filters
        addWidget(filterBar);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: 640px; overflow: auto; border: 1px solid #ddd;");
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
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
            checkedInstalled.clear();
            checkedAvailable.clear();
            if (viewUpdates)
            {
                //what's left to update
                checkUpdates();
                return;
            }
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

    @Override
    public void reportLocation()
    {
        located("view", viewUpdates ? "Updates" : "Installed");
    }

    private void showPackages()
    {
        reportLocation();
        table.clear();
        searchBox.setHidden(viewUpdates);
        removeChecked.setHidden(viewUpdates);
        updateChecked.setHidden(viewUpdates == false);
        updateAll.setHidden(viewUpdates == false);
        backToList.setHidden(viewUpdates == false);
        if (packages == null)
        {
            status.setText(nameOf(clientID) + ": not read yet.");
            heading.setText("");
            return;
        }
        status.setText(nameOf(clientID) + ": " + String.format("%,d", packages.packages.size()) + " packages (" + packages.manager + "), read " + when(packages.id) + "." + (((com.delcyon.capo.server.CapoServer) com.delcyon.capo.CapoApplication.getApplication()).getOnDemandService().isStandingBy(clientID) ? "" : " Not connected now: this and its updates are as last read."));
        noteUpdates();
        if (viewUpdates)
        {
            showUpdates();
        }
        else
        {
            showList();
        }
    }

    private boolean matches(String text)
    {
        String find = filter.getText().trim().toLowerCase();
        return find.isEmpty() || text.toLowerCase().contains(find);
    }

    private void showList()
    {
        List<InstalledPackage> shown = new ArrayList<InstalledPackage>();
        for (InstalledPackage installed : packages.packages)
        {
            if (matches(installed.name + " " + installed.evr() + " " + installed.vendor + " " + installed.summary))
            {
                shown.add(installed);
            }
        }
        heading.setText(String.format("%,d", shown.size()) + (shown.size() == packages.packages.size() ? " packages" : " of " + String.format("%,d", packages.packages.size()) + " packages"));
        header("", "Package", "Version", "Arch", "Vendor", "Installed", "Summary");
        updateRemoveChecked();
        int row = 1;
        for (InstalledPackage installed : shown.subList(0, Math.min(shown.size(), MAXIMUM_ROWS)))
        {
            WCheckBox check = new WCheckBox();
            String key = installed.key();
            check.setChecked(checkedInstalled.contains(key));
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (check.isChecked())
                {
                    checkedInstalled.add(key);
                }
                else
                {
                    checkedInstalled.remove(key);
                }
                updateRemoveChecked();
            };
            check.checked().addListener(this, toggled);
            check.unChecked().addListener(this, toggled);
            cells(row, check, installed.name, installed.evr(), installed.arch, installed.vendor, installed.installTime == 0 ? "" : new SimpleDateFormat("yyyy-MM-dd").format(new Date(installed.installTime * 1000)), installed.summary);
            row++;
        }
    }

    private void updateRemoveChecked()
    {
        removeChecked.setText("Remove checked (" + checkedInstalled.size() + ")");
        removeChecked.setDisabled(checkedInstalled.isEmpty());
    }

    // ===================================== updates =====================================

    /** what the last check of its updates found - here, on its Status tab or Check them all now - and when */
    private void noteUpdates()
    {
        com.delcyon.capo.server.ClientStatusService.Summary summary = clientID == null ? null : ((com.delcyon.capo.server.CapoServer) com.delcyon.capo.CapoApplication.getApplication()).getClientStatusService().summary(clientID);
        if (summary == null || summary.updates < 0)
        {
            updatesNote.setText("");
            showFound.setHidden(true);
            return;
        }
        String checked = summary.updatesChecked > 0 ? " (checked " + new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(summary.updatesChecked)) + ")" : "";
        updatesNote.setText(summary.updates == 0 ? "Up to date" + checked + "." : String.format("%,d", summary.updates) + (summary.updates == 1 ? " update" : " updates") + " waiting" + checked + ":");
        showFound.setHidden(viewUpdates || summary.updates == 0);
    }

    /** the updates as last checked, those since installed gone; null when there's no such list (checked before it was kept) */
    private com.delcyon.capo.server.ClientStatusService.RecordedUpdates recorded()
    {
        try
        {
            return ((com.delcyon.capo.server.CapoServer) com.delcyon.capo.CapoApplication.getApplication()).getClientStatusService().recordedUpdates(clientID);
        }
        catch (Exception exception)
        {
            return null;
        }
    }

    /** the updates the last check found, wherever it was asked - or, when there's no list of them kept, checked now */
    private void showFoundUpdates()
    {
        com.delcyon.capo.server.ClientStatusService.RecordedUpdates found = recorded();
        if (found == null)
        {
            checkUpdates();
            return;
        }
        updates = found.updates;
        updatesTime = found.time;
        viewUpdates = true;
        checkedUpdates.clear();
        showPackages();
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
            viewUpdates = true;
            checkedUpdates.clear();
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

    private void showUpdates()
    {
        Map<String, List<InstalledPackage>> installed = packages.byKey();
        List<InstalledPackage> shown = new ArrayList<InstalledPackage>();
        for (InstalledPackage update : updates)
        {
            if (matches(update.name + " " + update.evr() + " " + update.vendor + " " + update.summary))
            {
                shown.add(update);
            }
        }
        heading.setText(updates.isEmpty() ? clientID + " is up to date - its repositories have nothing newer." : String.format("%,d", updates.size()) + " updates for " + nameOf(clientID) + (shown.size() == updates.size() ? "" : String.format(" - %,d shown", shown.size())) + ":");
        updateUpdateButtons();
        WCheckBox all = new WCheckBox();
        all.setToolTip("Check every update shown");
        all.setChecked(shown.isEmpty() == false && shown.stream().allMatch(update -> checkedUpdates.contains(update.key())));
        eu.webtoolkit.jwt.Signal.Listener allToggled = () -> {
            for (InstalledPackage update : shown)
            {
                if (all.isChecked())
                {
                    checkedUpdates.add(update.key());
                }
                else
                {
                    checkedUpdates.remove(update.key());
                }
            }
            showPackages();
        };
        all.checked().addListener(this, allToggled);
        all.unChecked().addListener(this, allToggled);
        header("", "Package", "Installed", "Update to", "Arch", "Repository", "Summary");
        table.getElementAt(0, 0).clear();
        table.getElementAt(0, 0).addWidget(all);
        int row = 1;
        for (InstalledPackage update : shown.subList(0, Math.min(shown.size(), MAXIMUM_ROWS)))
        {
            WCheckBox check = new WCheckBox();
            String key = update.key();
            check.setChecked(checkedUpdates.contains(key));
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (check.isChecked())
                {
                    checkedUpdates.add(key);
                }
                else
                {
                    checkedUpdates.remove(key);
                }
                updateUpdateButtons();
            };
            check.checked().addListener(this, toggled);
            check.unChecked().addListener(this, toggled);
            List<String> now = new ArrayList<String>();
            for (InstalledPackage installedPackage : installed.getOrDefault(key, List.of()))
            {
                now.add(installedPackage.evr());
            }
            cells(row, check, update.name, now.isEmpty() ? "-" : String.join(", ", now), update.evr(), update.arch, update.vendor, update.summary);
            row++;
        }
    }

    private void updateUpdateButtons()
    {
        updateChecked.setText("Update checked (" + checkedUpdates.size() + ")");
        updateChecked.setDisabled(checkedUpdates.isEmpty());
        updateAll.setText("Update all " + updates.size());
        updateAll.setDisabled(updates.isEmpty());
    }

    // ===================================== finding what to install =====================================

    private void search()
    {
        searchTable.clear();
        checkedAvailable.clear();
        installChecked.setDisabled(true);
        String term = searchTerm.getText().trim();
        if (term.isEmpty())
        {
            searchStatus.setText("Give a name, part of one, a glob (nginx*), a path or a capability.");
            return;
        }
        String client = clientID;
        boolean provides = searchBy.getCurrentIndex() == 1;
        searchStatus.setText("");
        busy.run(searchButton, "Searching", () -> service().search(client, term, provides, planner.getQuestions()), (List<InstalledPackage> answer) -> {
            found = answer;
            searchStatus.setText(found.isEmpty() ? "Nothing in " + nameOf(client) + "'s repositories matches." : found.size() + " in " + nameOf(client) + "'s repositories" + (found.size() >= 500 ? " (the first 500 - narrow it)" : "") + ":");
            searchStatus.setAttributeValue("style", "margin: 4px 0;");
            showFound();
        }, exception -> {
            searchStatus.setText("Couldn't search: " + exception.getMessage());
            searchStatus.setAttributeValue("style", "margin: 4px 0; color: #a94442; font-weight: bold;");
        });
    }

    /** what the search found, to check and install */
    private void showFound()
    {
        Set<String> installedKeys = packages == null ? Set.of() : packages.byKey().keySet();
        String[] headers = { "", "Package", "Version", "Arch", "Repository", "Summary" };
        for (int column = 0; column < headers.length; column++)
        {
            searchTable.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            searchTable.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 4px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; text-align: left;");
        }
        int row = 1;
        for (InstalledPackage available : found)
        {
            String key = available.key();
            boolean installed = installedKeys.contains(key);
            WCheckBox check = new WCheckBox();
            check.setDisabled(installed);
            check.setToolTip(installed ? "Already installed" : "Install it");
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (check.isChecked())
                {
                    checkedAvailable.add(key);
                }
                else
                {
                    checkedAvailable.remove(key);
                }
                installChecked.setText("Install checked (" + checkedAvailable.size() + ")");
                installChecked.setDisabled(checkedAvailable.isEmpty());
            };
            check.checked().addListener(this, toggled);
            check.unChecked().addListener(this, toggled);
            String background = row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            String[] texts = { available.name + (installed ? "  (installed)" : ""), available.evr(), available.arch, available.vendor, available.summary };
            searchTable.getElementAt(row, 0).addWidget(check);
            searchTable.getElementAt(row, 0).setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + background + ";");
            for (int column = 0; column < texts.length; column++)
            {
                searchTable.getElementAt(row, column + 1).addWidget(new WText(texts[column], TextFormat.Plain));
                searchTable.getElementAt(row, column + 1).setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + background + ";" + (column == texts.length - 1 ? "" : " white-space: nowrap;") + (installed ? " color: #999;" : ""));
            }
            row++;
        }
        installChecked.setText("Install checked (0)");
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

    private void header(String... headers)
    {
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; z-index: 1;");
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
            table.getElementAt(row, column).addWidget(new WText(text, TextFormat.Plain));
            table.getElementAt(row, column).setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + background + ";" + (column == texts.length - 1 + (check == null ? 0 : 1) ? "" : " white-space: nowrap;"));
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
