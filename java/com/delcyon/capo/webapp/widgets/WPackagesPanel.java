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
import com.delcyon.capo.resources.PackageService.PackageDifference;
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
 * A client's installed packages: read them now, look through them, and compare them with another client's (only here,
 * only there, a different version), checking the ones to act on.
 */
public class WPackagesPanel extends WContainerWidget implements QuietRefresh
{
    /**
     * Its package list was read again (by a change finishing, another page, the group pages): the newest list shown,
     * what's ticked, searched and compared kept. Not while something's running here - that shows its own result.
     */
    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        if (clientID == null || busy.isBusy() || changes.touches("/clients/" + clientID + "/" + com.delcyon.capo.resources.PackageService.PACKAGES) == false)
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
    private final WComboBox otherClient = new WComboBox();
    private final WLineEdit filter = new WLineEdit();
    private final WContainerWidget kinds = new WContainerWidget();
    private final WCheckBox showOnlyHere = new WCheckBox("only here");
    private final WCheckBox showOnlyThere = new WCheckBox("only there");
    private final WCheckBox showDifferent = new WCheckBox("different version");
    private final WText heading = new WText("", TextFormat.Plain);
    private final WText checkedText = new WText("", TextFormat.Plain);
    private final WTable table = new WTable();
    private PackageList packages;
    private PackageList otherPackages;
    private List<PackageDifference> differences;
    private final Set<String> checked = new LinkedHashSet<String>();
    //making one side match the other
    private final WContainerWidget matchBar = new WContainerWidget();
    private final WPushButton matchThere = new WPushButton("");
    private final WPushButton matchHere = new WPushButton("");
    private final WContainerWidget planBox = new WContainerWidget();
    private final eu.webtoolkit.jwt.WTimer jobTimer = new eu.webtoolkit.jwt.WTimer();
    //the job shown, and its parts, kept between refreshes
    private WContainerWidget shownJobBox;
    private PackageService.PackageJob shownJob;
    private WText jobState;
    private WText jobOutput;
    private eu.webtoolkit.jwt.WMemoryResource jobLog;
    private eu.webtoolkit.jwt.WAnchor jobSave;
    //the machine: whether it needs a reboot, and rebooting it
    private final WPushButton reboot = new WPushButton("Reboot\u2026");
    private final WText rebootState = new WText("", TextFormat.Plain);
    //said once, after it comes back from a reboot
    private String backFromReboot = "";
    //old kernels, once it's running the newest
    private final WContainerWidget kernelBox = new WContainerWidget();
    private PackageService.PackagePlan plan;
    //the plan's Preview and Apply: hidden while it runs, and for good once a real change is done
    private WContainerWidget planButtons;
    private WPushButton applyButton;
    //this client on its own: remove what's installed, find what to install
    private final Set<String> checkedInstalled = new LinkedHashSet<String>();
    private final WContainerWidget listBar = new WContainerWidget();
    private final WPushButton removeChecked = new WPushButton("Remove checked");
    private final WContainerWidget searchBox = new WContainerWidget();
    private final WLineEdit searchTerm = new WLineEdit();
    private final WComboBox searchBy = new WComboBox();
    private final WText searchStatus = new WText("", TextFormat.Plain);
    private final WTable searchTable = new WTable();
    private final WPushButton installChecked = new WPushButton("Install checked");
    private final Set<String> checkedAvailable = new LinkedHashSet<String>();
    private List<InstalledPackage> found = new ArrayList<InstalledPackage>();
    //updates: the newer versions its repositories have
    private boolean viewUpdates = false;
    private List<InstalledPackage> updates = new ArrayList<InstalledPackage>();
    private final Set<String> checkedUpdates = new LinkedHashSet<String>();
    private final WPushButton updateChecked = new WPushButton("Update checked");
    private final WPushButton updateAll = new WPushButton("Update all");
    private final WPushButton read = new WPushButton("Read now");
    private final WPushButton checkForUpdates = new WPushButton("Check for updates");
    private final WPushButton compare = new WPushButton("Compare");
    private final WPushButton searchButton = new WPushButton("Search");
    //slow work (asking the client) runs off the request; its button says it's going
    private final BusyButtons busy = new BusyButtons(text -> {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; color: #8a6d3b;");
    });

    /** the package manager's questions, put to whoever's on the page */
    private final WPackageQuestions questions = new WPackageQuestions(null);

    public WPackagesPanel()
    {
        setMargin(10);
        WText title = new WText("Packages", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 17px; font-weight: bold;");
        addWidget(title);
        addWidget(new WText("What's installed, read from the machine with its package manager's own list (rpm or dpkg). Kept here each time it's read, to compare with other machines.", TextFormat.Plain));
        WText toFiles = new WText(" Which files were made or edited here? Files vs packages \u2193", TextFormat.Plain);
        toFiles.setAttributeValue("style", "cursor: pointer; color: #337ab7; text-decoration: underline; margin-left: 6px;");
        toFiles.setToolTip("Down to Files vs packages: its files beside what its packages installed");
        toFiles.clicked().addListener(this, () -> packageFiles.doJavaScript(packageFiles.getJsRef() + ".scrollIntoView({behavior: 'smooth'});"));
        addWidget(toFiles);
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

        WContainerWidget compareBar = new WContainerWidget();
        compareBar.setMargin(8, Side.Top);
        compareBar.addWidget(new WText("Compare with ", TextFormat.Plain));
        compareBar.addWidget(otherClient);
        compare.addStyleClass("btn-primary");
        compare.setMargin(6, Side.Left);
        compare.clicked().addListener(this, this::compare);
        compareBar.addWidget(compare);
        WPushButton listOnly = new WPushButton("Just this client's list");
        listOnly.setMargin(6, Side.Left);
        listOnly.clicked().addListener(this, () -> {
            differences = null;
            viewUpdates = false;
            checked.clear();
            showPackages();
        });
        compareBar.addWidget(listOnly);
        addWidget(compareBar);

        WContainerWidget filterBar = new WContainerWidget();
        filterBar.setMargin(8, Side.Top);
        filterBar.addWidget(new WText("Search installed packages ", TextFormat.Plain));
        filter.setPlaceholderText("name, version, vendor or summary");
        filter.setAttributeValue("style", "width: 260px; display: inline-block;");
        filter.keyWentUp().addListener(this, this::showPackages);
        filterBar.addWidget(filter);
        for (WCheckBox kind : List.of(showOnlyHere, showOnlyThere, showDifferent))
        {
            kind.setChecked(true);
            kind.setMargin(10, Side.Left);
            kind.checked().addListener(this, this::showPackages);
            kind.unChecked().addListener(this, this::showPackages);
            kinds.addWidget(kind);
        }
        kinds.setInline(true);
        filterBar.addWidget(kinds);

        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        addWidget(message);
        addWidget(questions);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 12px; font-size: 15px;");
        checkedText.setInline(false);
        checkedText.setAttributeValue("style", "margin: 4px 0; color: #6c757d;");
        //this client on its own: remove what's checked in its list
        removeChecked.setDisabled(true);
        removeChecked.clicked().addListener(this, () -> {
            plan = service().planFor(clientID, List.of(), new ArrayList<String>(checkedInstalled));
            showPlan("Remove from " + clientID + ":");
        });
        listBar.setMargin(4, Side.Bottom);
        listBar.addWidget(removeChecked);
        //updates, checked or all
        updateChecked.addStyleClass("btn-primary");
        updateChecked.setDisabled(true);
        updateChecked.clicked().addListener(this, () -> {
            plan = service().planUpdates(clientID, updatesFor(checkedUpdates));
            showPlan("Update on " + clientID + ":");
        });
        updateAll.setMargin(6, Side.Left);
        updateAll.clicked().addListener(this, () -> {
            java.util.Set<String> all = new LinkedHashSet<String>();
            for (InstalledPackage update : updates)
            {
                all.add(update.key());
            }
            plan = service().planUpdates(clientID, updatesFor(all));
            showPlan("Update everything on " + clientID + ":");
        });
        listBar.addWidget(updateChecked);
        listBar.addWidget(updateAll);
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
            plan = service().planFor(clientID, install, List.of());
            showPlan("Install on " + clientID + ":");
        });
        searchBox.addWidget(installChecked);
        addWidget(searchBox);
        //what's checked, made to match: either way round
        matchThere.addStyleClass("btn-primary");
        matchThere.clicked().addListener(this, () -> makePlan(true));
        matchHere.setMargin(6, Side.Left);
        matchHere.clicked().addListener(this, () -> makePlan(false));
        matchBar.addWidget(matchThere);
        matchBar.addWidget(matchHere);
        matchBar.setMargin(4, Side.Bottom);
        planBox.setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 8px 12px; margin: 6px 0;");
        planBox.setHidden(true);
        addWidget(planBox);
        jobTimer.setInterval(java.time.Duration.ofSeconds(2));
        jobTimer.timeout().addListener(this, this::showJob);
        //the list, with what acts on it right above it
        addWidget(heading);
        addWidget(filterBar);
        addWidget(checkedText);
        addWidget(listBar);
        addWidget(matchBar);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: 640px; overflow: auto; border: 1px solid #ddd;");
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        tableBox.addWidget(table);
        addWidget(tableBox);
        addWidget(packageFiles);
    }

    /** its files beside what its packages installed */
    private final WPackageFiles packageFiles = new WPackageFiles();

    private PackageService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getPackageService();
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID) == false)
        {
            packages = null;
            otherPackages = null;
            differences = null;
            checked.clear();
            message.setText("");
            rebootState.setText("");
            kernelBox.clear();
            reboot.setText("Reboot\u2026");
            reboot.removeStyleClass("btn-danger");
        }
        this.clientID = clientID;
    }

    /** the last list read (read now if there's none), and the other clients to compare with */
    public void load()
    {
        if (clientID != null)
        {
            packageFiles.setClient(clientID);
        }
        try
        {
            String current = otherClient.getCount() == 0 ? null : otherClient.getCurrentText().toString();
            otherClient.clear();
            List<String> others = new ArrayList<String>();
            for (String other : ((CapoServer) CapoApplication.getApplication()).getReleaseService().listClients())
            {
                if (other.equals(clientID) == false)
                {
                    others.add(other);
                    otherClient.addItem(other);
                }
            }
            String chosen = current != null && others.contains(current) ? current : ((CapoServer) CapoApplication.getApplication()).getLikelyOtherClient(clientID);
            if (others.contains(chosen))
            {
                otherClient.setCurrentIndex(others.indexOf(chosen));
            }
            if (packages == null)
            {
                packages = service().latest(clientID);
            }
            showPackages();
            showRunningJob();
        }
        catch (Exception exception)
        {
            fail("Couldn't load the packages", exception);
        }
    }

    /**
     * a change running on this client that this page didn't start - picked up after the server restarted, or started
     * from a group page or by someone else: its plan and its progress, followed here (and its questions put here, if
     * nobody else is answering them)
     */
    private void showRunningJob()
    {
        PackageService.PackageJob job = service().getJob(clientID);
        //one picked up after a restart is shown when it's done as well: nobody was watching it finish
        if (job == null || (job.running == false && job.resumed == false) || job.plan == plan)
        {
            return;
        }
        plan = job.plan;
        if (job.questions == null)
        {
            job.questions = questions;
        }
        showPlan((job.resumed ? "Picked up after the server restarted: " : "Running now: ") + (job.preview ? "a preview" : "a package change") + " on " + clientID + (job.running ? "" : " (finished)"));
        if (planButtons != null)
        {
            planButtons.setHidden(true);
        }
        jobTimer.start();
    }

    private void readNow()
    {
        String client = clientID;
        busy.run(read, "Reading " + client, () -> service().refresh(client), (PackageList read) -> {
            packages = read;
            if (differences != null && otherPackages != null)
            {
                differences = service().compare(packages, otherPackages);
            }
            showPackages();
        }, exception -> fail("Couldn't read " + client + "'s packages", exception));
    }

    private void compare()
    {
        String client = clientID;
        PackageList mine = packages;
        String other = otherClient.getCurrentText().toString();
        busy.run(compare, "Reading " + other + (mine == null ? " and " + client : ""), () -> {
            //the other side as it is now
            return new PackageList[] { mine != null ? mine : service().refresh(client), service().refresh(other) };
        }, (PackageList[] both) -> {
            packages = both[0];
            otherPackages = both[1];
            differences = service().compare(packages, otherPackages);
            viewUpdates = false;
            checked.clear();
            showPackages();
        }, exception -> fail("Couldn't compare", exception));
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

    private void showPackages()
    {
        table.clear();
        kinds.setHidden(differences == null);
        checkedText.setHidden(differences == null);
        matchBar.setHidden(differences == null);
        listBar.setHidden(differences != null);
        searchBox.setHidden(differences != null || viewUpdates);
        removeChecked.setHidden(viewUpdates);
        updateChecked.setHidden(viewUpdates == false);
        updateAll.setHidden(viewUpdates == false);
        if (packages == null)
        {
            status.setText(clientID + ": not read yet.");
            heading.setText("");
            return;
        }
        status.setText(clientID + ": " + String.format("%,d", packages.packages.size()) + " packages (" + packages.manager + "), read " + when(packages.id) + ".");
        if (viewUpdates)
        {
            showUpdates();
        }
        else if (differences == null)
        {
            showList();
        }
        else
        {
            showDifferences();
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

    private void showDifferences()
    {
        List<PackageDifference> shown = new ArrayList<PackageDifference>();
        int onlyHere = 0;
        int onlyThere = 0;
        int different = 0;
        for (PackageDifference difference : differences)
        {
            switch (difference.kind)
            {
                case onlyLeft:
                    onlyHere++;
                    break;
                case onlyRight:
                    onlyThere++;
                    break;
                default:
                    different++;
            }
            boolean kindShown = (difference.kind == PackageDifference.Kind.onlyLeft && showOnlyHere.isChecked()) || (difference.kind == PackageDifference.Kind.onlyRight && showOnlyThere.isChecked())
                    || (difference.kind == PackageDifference.Kind.differentVersion && showDifferent.isChecked());
            if (kindShown && matches(difference.key + " " + versions(difference.left) + " " + versions(difference.right)))
            {
                shown.add(difference);
            }
        }
        String other = otherPackages.clientID;
        int same = packages.byKey().size() - onlyHere - different;
        heading.setText(clientID + " compared with " + other + " (read " + when(otherPackages.id) + "): " + String.format("%,d the same, %,d only here, %,d only on %s, %,d in different versions", same, onlyHere, onlyThere, other, different)
                + (shown.size() == differences.size() ? "" : String.format(" - %,d shown", shown.size())));
        updateChecked();
        WCheckBox all = new WCheckBox();
        all.setToolTip("Check every package shown");
        all.setChecked(shown.isEmpty() == false && shown.stream().allMatch(difference -> checked.contains(difference.key)));
        eu.webtoolkit.jwt.Signal.Listener allToggled = () -> {
            for (PackageDifference difference : shown)
            {
                if (all.isChecked())
                {
                    checked.add(difference.key);
                }
                else
                {
                    checked.remove(difference.key);
                }
            }
            showPackages();
        };
        all.checked().addListener(this, allToggled);
        all.unChecked().addListener(this, allToggled);
        header("", "Package", "Here (" + clientID + ")", "On " + other, "");
        table.getElementAt(0, 0).clear();
        table.getElementAt(0, 0).addWidget(all);
        int row = 1;
        for (PackageDifference difference : shown.subList(0, Math.min(shown.size(), MAXIMUM_ROWS)))
        {
            WCheckBox check = new WCheckBox();
            check.setChecked(checked.contains(difference.key));
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (check.isChecked())
                {
                    checked.add(difference.key);
                }
                else
                {
                    checked.remove(difference.key);
                }
                updateChecked();
            };
            check.checked().addListener(this, toggled);
            check.unChecked().addListener(this, toggled);
            String kind = difference.kind == PackageDifference.Kind.onlyLeft ? "only here" : difference.kind == PackageDifference.Kind.onlyRight ? "only on " + other : "different version";
            cells(row, check, difference.key, versions(difference.left), versions(difference.right), kind);
            row++;
        }
    }

    private void updateChecked()
    {
        String other = otherPackages == null ? "the other client" : otherPackages.clientID;
        checkedText.setText(checked.size() + " checked.");
        matchThere.setText("Make " + other + " match " + clientID + " (" + checked.size() + ")");
        matchThere.setToolTip("On " + other + ": install what only " + clientID + " has, at its exact version; remove what only " + other + " has; move different versions to " + clientID + "'s");
        matchHere.setText("Make " + clientID + " match " + other + " (" + checked.size() + ")");
        matchHere.setToolTip("The other way round: change " + clientID + " to match " + other);
        matchThere.setDisabled(checked.isEmpty());
        matchHere.setDisabled(checked.isEmpty());
    }

    // ===================================== making them match =====================================

    /** the plan for what's checked: there = make the other client match this one */
    private void makePlan(boolean there)
    {
        plan = there ? service().plan(packages, otherPackages, checked) : service().plan(otherPackages, packages, checked);
        showPlan("Make " + plan.target + " match " + plan.source + ":");
    }

    /** the plan, with Preview and Apply */
    private void showPlan(String heading)
    {
        boolean matching = plan.source.equals(plan.target) == false;
        planBox.clear();
        planBox.setHidden(false);
        WText title = new WText(heading, TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-weight: bold;");
        planBox.addWidget(title);
        if (plan.isEmpty())
        {
            planBox.addWidget(line("Nothing to change for what's checked."));
        }
        group(matching ? "Install (at " + plan.source + "'s version)" : "Install", plan.install);
        group(matching ? "Upgrade to " + plan.source + "'s version" : "Update", plan.upgrade);
        group("Downgrade to " + plan.source + "'s version", plan.downgrade);
        group(matching ? "Remove (" + plan.source + " hasn't got them)" : "Remove (and anything that needs them - Preview shows what)", plan.remove);
        for (String alone : plan.leftAlone)
        {
            planBox.addWidget(line("Note: " + alone));
        }
        if (plan.isEmpty() == false)
        {
            WContainerWidget buttons = new WContainerWidget();
            buttons.setMargin(8, Side.Top);
            WPushButton preview = new WPushButton("Preview on " + plan.target);
            preview.setToolTip("Ask " + plan.target + "'s package manager what it would do, changing nothing");
            preview.clicked().addListener(this, () -> run(false));
            WPushButton apply = new WPushButton("Apply on " + plan.target);
            apply.setMargin(6, Side.Left);
            apply.setToolTip("Install, upgrade, downgrade and remove these on " + plan.target + " now (as root)");
            apply.clicked().addListener(this, () -> {
                if (apply.getText().toString().startsWith("Apply"))
                {
                    apply.setText("Really change " + plan.target + "'s packages?");
                    apply.addStyleClass("btn-danger");
                    revertLater(apply, "Apply on " + plan.target);
                    return;
                }
                run(true);
            });
            buttons.addWidget(preview);
            buttons.addWidget(apply);
            planBox.addWidget(buttons);
            planButtons = buttons;
            applyButton = apply;
        }
        else
        {
            planButtons = null;
            applyButton = null;
        }
        WContainerWidget jobBox = new WContainerWidget();
        jobBox.setObjectName("job");
        planBox.addWidget(jobBox);
        showJob();
        //it's above the list the button was pressed under: bring it into view
        planBox.doJavaScript(planBox.getJsRef() + ".scrollIntoView({behavior: 'smooth', block: 'start'});");
    }

    private void updateRemoveChecked()
    {
        removeChecked.setText("Remove checked (" + checkedInstalled.size() + ")");
        removeChecked.setDisabled(checkedInstalled.isEmpty());
    }

    // ===================================== updates =====================================

    private void checkUpdates()
    {
        String client = clientID;
        PackageList mine = packages;
        busy.run(checkForUpdates, "Checking " + client + " for updates", () -> {
            List<InstalledPackage> newer = service().updates(client, questions);
            return new Object[] { newer, mine != null ? mine : service().latestOrRead(client), rebootNeeded(client), oldKernels(client) };
        }, (Object[] answer) -> {
            showRebootNeeded((String[]) answer[2]);
            showOldKernels((PackageService.OldKernels) answer[3]);
            updates = (List<InstalledPackage>) answer[0];
            packages = (PackageList) answer[1];
            viewUpdates = true;
            differences = null;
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
            return service().oldKernels(client, questions);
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
            plan = service().planFor(client, List.of(), old.packages);
            showPlan("Remove " + client + "'s old kernels (it's running " + old.running + "):");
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
        rebootState.setText(back + (needed[0].equals("true") ? clientID + " needs a reboot" + (needed[1].isEmpty() ? "" : ": " + needed[1]) : clientID + " doesn't need a reboot."));
        rebootState.setAttributeValue("style", "margin-top: 4px; white-space: pre-wrap; " + (needed[0].equals("true") ? "font-weight: bold; color: #8a6d3b;" : "color: #6c757d;"));
    }

    private void reboot()
    {
        if (reboot.getText().toString().startsWith("Reboot\u2026"))
        {
            reboot.setText("Really reboot " + clientID + " now?");
            reboot.addStyleClass("btn-danger");
            revertLater(reboot, "Reboot\u2026");
            return;
        }
        reboot.removeStyleClass("btn-danger");
        String client = clientID;
        kernelBox.clear();
        rebootState.setText(client + " is rebooting - this updates itself when it's back.");
        rebootState.setAttributeValue("style", "margin-top: 4px; font-weight: bold; color: #8a6d3b;");
        busy.run(reboot, "Rebooting " + client + " and waiting for it to come back", () -> service().rebootAndWait(client), (String[] needed) -> {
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
        heading.setText(updates.isEmpty() ? clientID + " is up to date - its repositories have nothing newer." : String.format("%,d", updates.size()) + " updates for " + clientID + (shown.size() == updates.size() ? "" : String.format(" - %,d shown", shown.size())) + ":");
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
        busy.run(searchButton, "Searching", () -> service().search(client, term, provides, questions), (List<InstalledPackage> answer) -> {
            found = answer;
            searchStatus.setText(found.isEmpty() ? "Nothing in " + client + "'s repositories matches." : found.size() + " in " + client + "'s repositories" + (found.size() >= 500 ? " (the first 500 - narrow it)" : "") + ":");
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

    private void group(String title, List<String> names)
    {
        if (names.isEmpty())
        {
            return;
        }
        planBox.addWidget(line(title + " - " + names.size() + ":"));
        WText list = new WText(String.join("  ", names), TextFormat.Plain);
        list.setInline(false);
        list.setAttributeValue("style", "font-family: monospace; font-size: 12px; margin: 2px 0 6px 12px; max-height: 120px; overflow: auto; word-break: break-all;");
        planBox.addWidget(list);
    }

    private WText line(String text)
    {
        WText line = new WText(text, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", "margin: 2px 0;");
        return line;
    }

    private void run(boolean forReal)
    {
        try
        {
            service().apply(plan, forReal == false).questions = questions;
            //running: its progress takes the buttons' place
            if (planButtons != null)
            {
                planButtons.setHidden(true);
                applyButton.setText("Apply on " + plan.target);
                applyButton.removeStyleClass("btn-danger");
            }
            jobTimer.start();
            showJob();
        }
        catch (Exception exception)
        {
            fail("Couldn't start it", exception);
        }
    }

    /** how the plan's target's change is going: its output, kept up to date while it runs */
    private void showJob()
    {
        if (plan == null)
        {
            jobTimer.stop();
            return;
        }
        WContainerWidget jobBox = (WContainerWidget) planBox.find("job");
        if (jobBox == null)
        {
            return;
        }
        PackageService.PackageJob job = service().getJob(plan.target);
        if (job == null || job.plan != plan)
        {
            jobBox.clear();
            jobTimer.stop();
            return;
        }
        //made once per job and box, then only their text changes: the output keeps its scroll
        if (jobBox != shownJobBox || job != shownJob)
        {
            jobBox.clear();
            shownJobBox = jobBox;
            shownJob = job;
            jobState = new WText("", TextFormat.Plain);
            jobState.setInline(false);
            jobBox.addWidget(jobState);
            jobOutput = new WText("", TextFormat.Plain);
            jobOutput.setInline(false);
            jobOutput.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; max-height: 420px; border: 1px solid #ddd; background: #fff; padding: 6px; margin-top: 4px;");
            jobOutput.setHidden(true);
            jobBox.addWidget(jobOutput);
            //follows the end unless someone's scrolled up to read
            jobOutput.doJavaScript("var e = " + jobOutput.getJsRef() + "; e.onscroll = function() { e.dataset.follow = (e.scrollHeight - e.scrollTop - e.clientHeight < 40) ? 'yes' : 'no'; };");
            jobLog = new eu.webtoolkit.jwt.WMemoryResource("text/plain; charset=UTF-8");
            jobLog.suggestFileName(plan.target + "-packages-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date(job.started)) + (job.preview ? "-preview" : "") + ".log");
            jobSave = new eu.webtoolkit.jwt.WAnchor(new eu.webtoolkit.jwt.WLink(jobLog), "Save output");
            jobSave.addStyleClass("btn btn-default");
            jobSave.setToolTip("Download what the package manager wrote, as a text file");
            jobSave.setAttributeValue("style", "margin-top: 6px;");
            jobSave.setHidden(true);
            jobBox.addWidget(jobSave);
        }
        jobState.setText(job.running ? (job.preview ? "Asking " : "Changing packages on ") + plan.target + " - " + (System.currentTimeMillis() - job.started) / 1000 + " s" : job.summary);
        jobState.setAttributeValue("style", "font-weight: bold; margin-top: 8px;" + (job.running ? "" : job.failed ? " color: #a94442;" : " color: #3c763d;"));
        if (job.output.isEmpty() == false)
        {
            if (job.output.equals(jobOutput.getText().toString()) == false)
            {
                jobOutput.setText(job.output);
                jobOutput.doJavaScript("var e = " + jobOutput.getJsRef() + "; if (e.dataset.follow !== 'no') { e.scrollTop = e.scrollHeight; }");
            }
            jobOutput.setHidden(false);
            //what it wrote, as a file - so far, while it's running
            String started = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date(job.started));
            jobLog.setData(((job.preview ? "Preview" : "Package change") + " on " + plan.target + ", started " + started + "\n" + (job.running ? "(still running when saved)" : job.summary) + "\n\n" + job.output).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            jobSave.setHidden(false);
        }
        if (job.running == false)
        {
            jobTimer.stop();
            //a real change that's done leaves nothing to apply; after a preview, or a failure, they're back to go on or try again
            if (planButtons != null)
            {
                planButtons.setHidden(job.changed);
            }
            if (job.changed)
            {
                //what it said about old kernels may be out of date now (Check for updates says again)
                kernelBox.clear();
            }
            if (job.preview == false)
            {
                //the target's list was read again: show it, or compare afresh
                try
                {
                    if (differences == null)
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
                        return;
                    }
                    if (plan.target.equals(clientID))
                    {
                        packages = service().latest(clientID);
                    }
                    else
                    {
                        otherPackages = service().latest(plan.target);
                    }
                    differences = service().compare(packages, otherPackages);
                    checked.clear();
                    showPackages();
                }
                catch (Exception exception)
                {
                    fail("Couldn't compare again", exception);
                }
            }
        }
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
