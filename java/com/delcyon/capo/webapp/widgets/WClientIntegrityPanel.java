package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.time.Duration;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.integrity.IntegrityService;
import com.delcyon.capo.integrity.IntegrityService.Progress;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;
import eu.webtoolkit.jwt.WTimer;

/**
 * One client's file integrity, on its node: bring it in (scan it and make that its baseline, then scan it every day),
 * scan it now, stop tracking it; how a scan is going, and the changes waiting since its baseline.
 */
public class WClientIntegrityPanel extends WContainerWidget implements UserActions, ClientNames, QuietRefresh, com.delcyon.capo.util.PathGlobs, HeadedTables, Located
{
    /** its scans, baseline or changes moved on: status and changes read again, ticks and the selected change kept */
    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        if (clientID != null && changes.touchesClient(clientID))
        {
            refreshStatus();
            loadChanges();
            taskBaselines.load();
        }
    }

    /** its task baselines, under the files' */
    private final WTaskBaselines taskBaselines = new WTaskBaselines();
    /** what's mounted, and which filesystems are walked into (a network one isn't by default) */
    private final WFilesystemsPanel filesystems = new WFilesystemsPanel();
    private boolean filesystemsRead;

    /** opens a repository path in the tree: a task's file, from its baseline */
    public void setOpenPath(java.util.function.Consumer<String> openPath)
    {
        taskBaselines.setOpenPath(openPath);
    }

    /** the most changes listed */
    private static final int MAXIMUM_ROWS = 500;

    private String clientID;
    private final WText message = new WText("", TextFormat.Plain);
    private final WTable statusTable = new WTable();
    private final WPushButton startTracking = new WPushButton("Start tracking");
    private final WPushButton scanNow = new WPushButton("Scan now");
    private final WPushButton stopTracking = new WPushButton("Stop tracking");
    private final WPushButton cancelScan = new WPushButton("Cancel the scan");
    private final WText changesHeading = new WText("", TextFormat.Plain);
    private final WTable changesTable = new WTable();
    private final WContainerWidget changeDetail = new WContainerWidget();
    /** the selected change's contents, or its diff, in a tab of its own */
    private final WContainerWidget changeContent = new WContainerWidget();
    /** the changes (or approvals) in one tab; the selected one's details and its contents in the next two */
    private final eu.webtoolkit.jwt.WTabWidget changeTabs = new eu.webtoolkit.jwt.WTabWidget();
    private static final int LIST_TAB = 0;
    private static final int DETAILS_TAB = 1;
    private static final int CONTENT_TAB = 2;
    /** the list tab's own box: the heading, what acts on the changes, the filters, the table */
    private final WContainerWidget listTab = new WContainerWidget();
    private final WPushButton approveAll = new WPushButton("Approve all");
    /** the changes listed, in order, and the one selected */
    private List<Element> listedChanges = new java.util.ArrayList<Element>();
    /** every pending change, for counting what's under a directory */
    private List<Element> allChanges = new java.util.ArrayList<Element>();
    private final eu.webtoolkit.jwt.WLineEdit approveUnderPath = new eu.webtoolkit.jwt.WLineEdit();
    private String selectedPath;
    /** Waiting: the changes since the baseline; Approved: the approvals, to look back on and undo */
    private boolean viewWaiting = true;
    /** the files' changes, and the tasks' baselines */
    private final eu.webtoolkit.jwt.WTabWidget kindTabs = new eu.webtoolkit.jwt.WTabWidget();
    private final WPushButton waitingTab = new WPushButton("Waiting");
    private final WPushButton approvedTab = new WPushButton("Approved");
    private final WContainerWidget waitingBar = new WContainerWidget();
    private final WPushButton approveChecked = new WPushButton("Approve checked");
    private final java.util.Set<String> checkedPaths = new java.util.LinkedHashSet<String>();
    /** which changes to list, by the package they're from */
    private final eu.webtoolkit.jwt.WComboBox packageFilter = new eu.webtoolkit.jwt.WComboBox();
    private static final String[] PACKAGE_FILTERS = { "Every change", "From a package", "Just as their signed package has them", "As the client's package database has them", "From a package, but changed from it", "From no package" };
    /** a package's name (or part of one) to list only its changes */
    private final eu.webtoolkit.jwt.WLineEdit packageName = new eu.webtoolkit.jwt.WLineEdit();
    private final WPushButton lookUpPackages = new WPushButton("Look up packages");
    private final WPushButton approveMatching = new WPushButton("Approve those just as signed");
    private final WText packagesNote = new WText("", TextFormat.Plain);
    /** which changes to list by what happened, ticked: added, removed, changed - any of them together */
    private final java.util.Set<String> shownKinds = new java.util.HashSet<String>(List.of("added", "removed", "changed"));
    private final WContainerWidget kindBoxes = new WContainerWidget();
    private static final String[] KINDS = { "added", "removed", "changed" };
    /** paths to list: globs (* within a name, ** across directories, ? one character), comma separated, ! to leave out */
    private final eu.webtoolkit.jwt.WLineEdit pathFilter = new eu.webtoolkit.jwt.WLineEdit();
    /** the changes the filter lets through */
    private List<Element> shownChanges = new java.util.ArrayList<Element>();
    private List<Element> batches = new java.util.ArrayList<Element>();
    /** what the two sides of a path's detail are: the baseline and now, or another client and this one */
    private String beforeLabel = "Baseline";
    private String afterLabel = "Now";
    private String beforeMissing = "in the baseline";
    private String afterMissing = "there any more";
    private String selectedBatch;
    private final WTimer timer = new WTimer();
    private final eu.webtoolkit.jwt.WProgressBar progressBar = new eu.webtoolkit.jwt.WProgressBar();
    private final WText progressText = new WText("", TextFormat.Plain);

    public WClientIntegrityPanel()
    {
        setMargin(10);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-bottom: 10px;");
        addWidget(message);
        statusTable.addStyleClass("table table-condensed capo-keyvalue");
        addWidget(statusTable);
        progressBar.setRange(0, 100);
        progressBar.setWidth(new eu.webtoolkit.jwt.WLength(600));
        progressBar.setHidden(true);
        addWidget(progressBar);
        progressText.setInline(false);
        progressText.setMargin(5, Side.Top);
        progressText.setMargin(10, Side.Bottom);
        progressText.setHidden(true);
        addWidget(progressText);
        WContainerWidget buttons = new WContainerWidget();
        startTracking.clicked().addListener(this, () -> act("start"));
        scanNow.setMargin(5, Side.Left);
        scanNow.clicked().addListener(this, () -> act("scan"));
        stopTracking.setMargin(5, Side.Left);
        stopTracking.clicked().addListener(this, () -> act("stop"));
        buttons.addWidget(startTracking);
        buttons.addWidget(scanNow);
        buttons.addWidget(stopTracking);
        cancelScan.setMargin(5, Side.Left);
        cancelScan.setHidden(true);
        cancelScan.clicked().addListener(this, () -> act("cancel"));
        buttons.addWidget(cancelScan);
        addWidget(buttons);
        //two views of the same place: what waits, and what's been approved
        WContainerWidget views = new WContainerWidget();
        views.setMargin(15, Side.Top);
        waitingTab.clicked().addListener(this, () -> showView(true));
        approvedTab.clicked().addListener(this, () -> showView(false));
        approvedTab.setMargin(4, Side.Left);
        views.addWidget(waitingTab);
        views.addWidget(approvedTab);
        //what's tracked, in two tabs: the files' changes, and the tasks' baselines
        WContainerWidget filesTab = new WContainerWidget();
        filesTab.addWidget(views);
        kindTabs.addStyleClass("capo-subtabs");
        kindTabs.setMargin(12, Side.Top);
        kindTabs.addTab(filesTab, "Changes to files", eu.webtoolkit.jwt.ContentLoading.Eager);
        kindTabs.addTab(taskBaselines, "Changes to task output", eu.webtoolkit.jwt.ContentLoading.Eager);
        kindTabs.addTab(filesystems, "Filesystems", eu.webtoolkit.jwt.ContentLoading.Eager);
        //what's mounted is read (a task on the client) when it's first looked at
        kindTabs.currentChanged().addListener(this, (Integer index) -> {
            if (index == 2 && filesystemsRead == false)
            {
                filesystemsRead = true;
                filesystems.load();
            }
        });
        addWidget(kindTabs);
        styleViewTabs();
        changesHeading.setInline(false);
        changesHeading.setMargin(8, Side.Top);
        changesHeading.setAttributeValue("style", "font-weight: bold;");
        listTab.addWidget(changesHeading);
        waitingBar.setMargin(4, Side.Bottom);
        approveChecked.addStyleClass("btn-primary");
        approveChecked.clicked().addListener(this, this::approveCheckedPaths);
        waitingBar.addWidget(approveChecked);
        approveAll.setMargin(4, Side.Left);
        approveAll.clicked().addListener(this, this::approveAll);
        waitingBar.addWidget(approveAll);
        //a directory and everything under it into the baseline
        waitingBar.addWidget(new WText(" or everything under ", TextFormat.Plain));
        approveUnderPath.setPlaceholderText("/home/jeremiah");
        approveUnderPath.setAttributeValue("style", "width: 320px; display: inline-block;");
        approveUnderPath.enterPressed().addListener(this, () -> approveUnder(approveUnderPath.getText().trim()));
        waitingBar.addWidget(approveUnderPath);
        WPushButton approveUnderButton = new WPushButton("Approve");
        approveUnderButton.setMargin(4, Side.Left);
        approveUnderButton.clicked().addListener(this, () -> approveUnder(approveUnderPath.getText().trim()));
        waitingBar.addWidget(approveUnderButton);
        //by what happened and where
        WContainerWidget filterBar = new WContainerWidget();
        filterBar.setMargin(6, Side.Top);
        filterBar.setAttributeValue("style", "display: flex; align-items: center; gap: 6px; flex-wrap: wrap;");
        filterBar.addWidget(new WText("Show", TextFormat.Plain));
        filterBar.addWidget(kindBoxes);
        filterBar.addWidget(new WText(" filter ", TextFormat.Plain));
        pathFilter.setPlaceholderText("/etc/**, **/*.conf, !/var/cache/** - or part of a path");
        pathFilter.setToolTip("Only these paths: * is any name or part of one, ** any directories, ? one character; part of a path with no wildcards matches anywhere in it. Several, comma separated; one starting with ! leaves its paths out.");
        pathFilter.setAttributeValue("style", "width: 380px; display: inline-block;");
        pathFilter.enterPressed().addListener(this, this::loadChanges);
        pathFilter.blurred().addListener(this, this::loadChanges);
        filterBar.addWidget(pathFilter);
        WText clearFilters = new WText("clear", TextFormat.Plain);
        clearFilters.setAttributeValue("style", "cursor: pointer; color: #337ab7; text-decoration: underline; margin-left: 4px;");
        clearFilters.setToolTip("Show every change again: no change, path or package filter");
        clearFilters.clicked().addListener(this, () -> {
            shownKinds.addAll(List.of(KINDS));
            pathFilter.setText("");
            packageFilter.setCurrentIndex(0);
            packageName.setText("");
            loadChanges();
        });
        filterBar.addWidget(clearFilters);
        waitingBar.addWidget(filterBar);
        //by the package each is from
        WContainerWidget packagesBar = new WContainerWidget();
        packagesBar.setMargin(6, Side.Top);
        packagesBar.addWidget(new WText("Show ", TextFormat.Plain));
        for (String filter : PACKAGE_FILTERS)
        {
            packageFilter.addItem(filter);
        }
        packageFilter.setAttributeValue("style", "width: auto; display: inline-block;");
        packageFilter.changed().addListener(this, this::loadChanges);
        packagesBar.addWidget(packageFilter);
        packagesBar.addWidget(new WText(" package ", TextFormat.Plain));
        packageName.setPlaceholderText("any - or part of a name: openssh");
        packageName.setAttributeValue("style", "width: 240px; display: inline-block;");
        packageName.enterPressed().addListener(this, this::loadChanges);
        packageName.blurred().addListener(this, this::loadChanges);
        packagesBar.addWidget(packageName);
        approveMatching.setMargin(8, Side.Left);
        approveMatching.setToolTip("Every waiting change whose file is just as its package's signed header has it - the same contents, mode, owner and group - the header fetched from the repository and its signature checked with a trusted key");
        approveMatching.clicked().addListener(this, this::approveMatchingPackages);
        packagesBar.addWidget(approveMatching);
        lookUpPackages.setMargin(4, Side.Left);
        lookUpPackages.setToolTip("Ask the client which package each waiting change is from, then check them against the packages' signed headers (each scan does this itself)");
        lookUpPackages.clicked().addListener(this, () -> {
            act(new WText(), () -> service().lookUpAndVerifyPackages(clientID));
            if (timer.isActive() == false)
            {
                timer.start();
            }
        });
        packagesBar.addWidget(lookUpPackages);
        packagesNote.setMargin(8, Side.Left);
        packagesNote.setAttributeValue("style", "color: #6c757d; font-size: 12px;");
        packagesBar.addWidget(packagesNote);
        waitingBar.addWidget(packagesBar);
        listTab.addWidget(waitingBar);
        //the list, the width of the page
        WContainerWidget listColumn = new WContainerWidget();
        listColumn.setAttributeValue("style", "max-height: 720px; overflow: auto; border: 1px solid #ddd;");
        changesTable.setHeaderCount(1);
        changesTable.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        listColumn.addWidget(changesTable);
        listTab.addWidget(listColumn);
        //then the one selected: what it is and what to do about it, and its contents or diff
        changeDetail.setAttributeValue("style", "padding: 10px 4px;");
        changeContent.setAttributeValue("style", "padding: 10px 4px; overflow-x: auto;");
        changeTabs.addTab(listTab, "Changes", eu.webtoolkit.jwt.ContentLoading.Eager);
        changeTabs.addTab(changeDetail, "Details", eu.webtoolkit.jwt.ContentLoading.Eager);
        changeTabs.addTab(changeContent, "Content / diff", eu.webtoolkit.jwt.ContentLoading.Eager);
        changeTabs.setTabHidden(DETAILS_TAB, true);
        changeTabs.setTabHidden(CONTENT_TAB, true);
        changeTabs.setMargin(8, Side.Top);
        changeTabs.addStyleClass("capo-subtabs");
        changeTabs.currentChanged().addListener(this, (Integer index) -> reportLocation());
        kindTabs.currentChanged().addListener(this, (Integer index) -> reportLocation());
        filesTab.addWidget(changeTabs);
        timer.setInterval(Duration.ofSeconds(3));
        timer.timeout().addListener(this, this::refreshStatus);
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID) == false)
        {
            message.setText("");
            timer.stop();
        }
        if (clientID.equals(this.clientID) == false)
        {
            filesystemsRead = false;
        }
        this.clientID = clientID;
        taskBaselines.setClient(clientID);
        filesystems.setClient(clientID);
    }

    private IntegrityService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getIntegrityService();
    }

    public void load()
    {
        //the address can ask for a view, a path and its details or content (?tab=Integrity&view=...&item=/etc/x&with=Content)
        String view = requested("Integrity", "view");
        String item = requested("Integrity", "item");
        String with = requested("Integrity", "with");
        if (view != null)
        {
            kindTabs.setCurrentIndex(view.equals(TASK_VIEW) ? 1 : 0);
            viewWaiting = view.endsWith(": Approved") == false;
            styleViewTabs();
        }
        refreshStatus();
        loadChanges();
        taskBaselines.load();
        if (item != null && item.startsWith("/"))
        {
            selectChange(item);
            changeTabs.setCurrentIndex("Content".equals(with) ? CONTENT_TAB : DETAILS_TAB);
        }
        reportLocation();
    }

    private static final String TASK_VIEW = "Changes to task output";

    @Override
    public void reportLocation()
    {
        located("view", kindTabs.getCurrentIndex() == 1 ? TASK_VIEW : "Changes to files: " + (viewWaiting ? "Waiting" : "Approved"));
        if (kindTabs.getCurrentIndex() == 0 && selectedPath != null)
        {
            located("item", selectedPath);
            located("with", changeTabs.getCurrentIndex() == CONTENT_TAB ? "Content" : changeTabs.getCurrentIndex() == DETAILS_TAB ? "Details" : null);
        }
    }

    private void act(String action)
    {
        try
        {
            logAction("integrity " + action + " on " + nameOf(clientID));
            switch (action)
            {
                case "start":
                    service().startTracking(clientID);
                    message.setText("Bringing " + nameOf(clientID) + " in: scanning it now; that scan becomes its baseline, and it's scanned every day after.");
                    break;
                case "scan":
                    service().scanNow(clientID);
                    message.setText("Scanning " + nameOf(clientID) + ".");
                    break;
                case "cancel":
                    message.setText(service().cancelScan(clientID) ? "Cancelling the scan of " + nameOf(clientID) + "; nothing of it is kept." : "No scan of " + nameOf(clientID) + " is running.");
                    break;
                case "stop":
                    service().stopTracking(clientID);
                    message.setText(nameOf(clientID) + " isn't scanned on a schedule any more; its baseline and changes stay.");
                    break;
            }
        }
        catch (Exception exception)
        {
            if (exception instanceof IllegalStateException == false && exception instanceof IllegalArgumentException == false)
            {
                CapoApplication.logger.log(Level.WARNING, "Integrity " + action + " of " + clientID + " failed", exception);
            }
            message.setText("Couldn't: " + exception.getMessage());
        }
        refreshStatus();
    }

    /** the tracking status and the current scan's progress; keeps refreshing while a scan runs */
    private void refreshStatus()
    {
        try
        {
            Element tracking = service().getTracking(clientID);
            Progress progress = service().getProgress(clientID);
            boolean tracked = "true".equals(tracking.getAttribute("tracked"));
            boolean running = progress != null && progress.running;
            statusTable.clear();
            int row = 0;
            row(row++, "Tracked", tracked ? "yes, since " + when(tracking.getAttribute("since")) + ", scanned every " + tracking.getAttribute("intervalHours") + " hours" : "no");
            row(row++, "Baseline", tracking.getAttribute("baseline").isEmpty() ? "none yet" : "scan " + tracking.getAttribute("baseline") + " (" + when(tracking.getAttribute("baselineTime")) + ")");
            row(row++, "Last scan", tracking.getAttribute("lastScan").isEmpty() ? "none yet" : tracking.getAttribute("lastScan") + " - " + tracking.getAttribute("lastResult"));
            if (progress != null && running == false)
            {
                row(row++, "This server's last scan", progress.scanID + ": " + progress + " (" + when(progress.finished + "") + ")");
            }
            progressBar.setHidden(running == false);
            progressText.setHidden(running == false);
            if (running)
            {
                progressBar.setValue(progress.getPercent());
                progressText.setText("Scan " + progress.scanID + ": " + progress.describe() + (progress.path.isEmpty() || progress.stage.equals("scanning") == false ? "" : "\nat " + progress.path));
                progressText.setAttributeValue("style", "white-space: pre-wrap;");
            }
            startTracking.setText(tracked ? "Start again (new baseline)" : "Start tracking");
            startTracking.setDisabled(running);
            scanNow.setDisabled(running);
            stopTracking.setHidden(tracked == false);
            cancelScan.setHidden(running == false);
            cancelScan.setDisabled(running && progress.cancelRequested);
            String checking = service().getVerifying(clientID);
            if (checking != null)
            {
                packagesNote.setText("Checking signatures: " + checking);
            }
            if (running || checking != null)
            {
                if (timer.isActive() == false)
                {
                    timer.start();
                }
            }
            else if (timer.isActive())
            {
                timer.stop();
                loadChanges();
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load " + clientID + "'s integrity", exception);
            message.setText("Couldn't load: " + exception.getMessage());
            timer.stop();
        }
    }

    // ===================================== waiting and approved =====================================

    /**
     * Shows a path - from the file browser's Open in Integrity - on the Waiting view: its change if one waits, otherwise
     * what's known of it (the baseline, the last scan, how the policy treats it, its approvals).
     */
    public void showPath(String path)
    {
        beforeLabel = "Baseline";
        afterLabel = "Now";
        beforeMissing = "in the baseline";
        afterMissing = "there any more";
        viewWaiting = true;
        styleViewTabs();
        selectedPath = path;
        refreshStatus();
        loadChanges();
        //it's the one asked about: its details
        changeTabs.setCurrentIndex(DETAILS_TAB);
    }

    private void showView(boolean waiting)
    {
        beforeLabel = "Baseline";
        afterLabel = "Now";
        beforeMissing = "in the baseline";
        afterMissing = "there any more";
        viewWaiting = waiting;
        styleViewTabs();
        loadChanges();
        //a different list: start at it
        changeTabs.setCurrentIndex(LIST_TAB);
        reportLocation();
    }

    private void styleViewTabs()
    {
        waitingTab.setAttributeValue("style", viewWaiting ? "font-weight: bold; border-bottom: 3px solid #0b62a4;" : "");
        approvedTab.setAttributeValue("style", viewWaiting ? "" : "font-weight: bold; border-bottom: 3px solid #0b62a4;");
    }

    /** the current view: the pending changes (most severe first) or the approvals, beside the selected one */
    private void loadChanges()
    {
        try
        {
            List<Element> changes = service().getPendingChanges(clientID);
            changes.sort(Comparator.comparingInt((Element change) -> Integer.parseInt(change.getAttribute("severity"))).reversed().thenComparing(change -> change.getAttribute("path")));
            allChanges = changes;
            waitingTab.setText("Waiting (" + String.format("%,d", changes.size()) + ")");
            waitingBar.setHidden(viewWaiting == false);
            if (viewWaiting == false)
            {
                loadApprovals();
                return;
            }
            //the package and path filters, then what happened - counted among what the others let through
            List<Element> wherever = filterByPath(filterByPackage(changes));
            showKindButtons(wherever);
            shownChanges = shownKinds.size() == KINDS.length ? wherever : wherever.stream().filter(change -> shownKinds.contains(change.getAttribute("kind"))).collect(java.util.stream.Collectors.toList());
            long signed = changes.stream().filter(change -> "true".equals(change.getAttribute("packageVerified"))).count();
            long fromPackages = changes.stream().filter(change -> change.hasAttribute("packages")).count();
            boolean checkedSignatures = changes.stream().anyMatch(change -> change.hasAttribute("packageVerified"));
            approveMatching.setText("Approve the " + String.format("%,d", signed) + " just as signed");
            approveMatching.setDisabled(signed == 0);
            packagesNote.setText(changes.stream().anyMatch(change -> change.hasAttribute("packageMatch") || change.hasAttribute("packages")) ? String.format("%,d", fromPackages) + " from packages" + (checkedSignatures ? ", " + String.format("%,d", signed) + " just as signed" : ", signatures not checked yet") : "packages not looked up yet");
            listedChanges = shownChanges.subList(0, Math.min(shownChanges.size(), MAXIMUM_ROWS));
            java.util.Set<String> waiting = new java.util.HashSet<String>();
            for (Element change : changes)
            {
                waiting.add(change.getAttribute("path"));
            }
            checkedPaths.retainAll(waiting);
            changesTable.clear();
            boolean filtered = shownChanges.size() != changes.size();
            changesHeading.setText(changes.isEmpty() ? "No changes waiting since the baseline." : String.format("%,d", changes.size()) + " changes waiting since the baseline" + (filtered ? ", " + String.format("%,d", shownChanges.size()) + " of them shown" : "") + (shownChanges.size() > MAXIMUM_ROWS ? " (the " + MAXIMUM_ROWS + " most severe listed)" : "") + ":");
            approveAll.setText("Approve all " + String.format("%,d", shownChanges.size()) + (filtered ? " shown" : ""));
            approveAll.setHidden(shownChanges.isEmpty());
            approveAll.removeStyleClass("btn-danger");
            updateApproveChecked();
            if (changes.isEmpty() == false)
            {
                eu.webtoolkit.jwt.WCheckBox all = new eu.webtoolkit.jwt.WCheckBox();
                all.setToolTip("Check every change shown");
                all.setChecked(listedChanges.stream().allMatch(change -> checkedPaths.contains(change.getAttribute("path"))));
                eu.webtoolkit.jwt.Signal.Listener allToggled = () -> {
                    for (Element change : listedChanges)
                    {
                        if (all.isChecked())
                        {
                            checkedPaths.add(change.getAttribute("path"));
                        }
                        else
                        {
                            checkedPaths.remove(change.getAttribute("path"));
                        }
                    }
                    loadChanges();
                };
                all.checked().addListener(this, allToggled);
                all.unChecked().addListener(this, allToggled);
                changesTable.getElementAt(0, 0).addWidget(all);
                String[] headers = { "Severity", "Change", "Path", "What changed", "Package", "First seen" };
                for (int column = 0; column < headers.length; column++)
                {
                    changesTable.getElementAt(0, column + 1).addWidget(new WText(headers[column], TextFormat.Plain));
                }
                for (int column = 0; column <= headers.length; column++)
                {
                    changesTable.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; z-index: 1;");
                }
                int row = 1;
                for (Element change : listedChanges)
                {
                    String path = change.getAttribute("path");
                    eu.webtoolkit.jwt.WCheckBox check = new eu.webtoolkit.jwt.WCheckBox();
                    check.setChecked(checkedPaths.contains(path));
                    eu.webtoolkit.jwt.Signal.Listener checkToggled = () -> {
                        if (check.isChecked())
                        {
                            checkedPaths.add(path);
                        }
                        else
                        {
                            checkedPaths.remove(path);
                        }
                        updateApproveChecked();
                    };
                    check.checked().addListener(this, checkToggled);
                    check.unChecked().addListener(this, checkToggled);
                    changesTable.getElementAt(row, 0).addWidget(check);
                    String[] cells = { change.getAttribute("severity"), change.getAttribute("kind") + ("directory".equals(change.getAttribute("type")) ? " directory" : ""), path, describe(change), packageCell(change), firstSeen(change.getAttribute("firstSeen")) };
                    for (int column = 0; column < cells.length; column++)
                    {
                        eu.webtoolkit.jwt.WTableCell cell = changesTable.getElementAt(row, column + 1);
                        cell.addWidget(new WText(cells[column], TextFormat.Plain));
                        cell.clicked().addListener(this, () -> selectChange(path));
                    }
                    row++;
                }
            }
            if (selectedPath == null && listedChanges.isEmpty() == false)
            {
                selectedPath = listedChanges.get(0).getAttribute("path");
            }
            styleRows();
            showPathDetail();
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load " + clientID + "'s changes", exception);
            changesHeading.setText("Couldn't load the changes: " + exception.getMessage());
        }
    }

    private void updateApproveChecked()
    {
        approveChecked.setText("Approve checked (" + checkedPaths.size() + ")");
        approveChecked.setDisabled(checkedPaths.isEmpty());
        approveChecked.setHidden(allChanges.isEmpty());
    }

    private void approveCheckedPaths()
    {
        List<String> paths = new java.util.ArrayList<String>(checkedPaths);
        act(new WText(), () -> {
            String result = service().approve(clientID, paths, List.of(), paths.size() == 1 ? "approved" : "approved " + paths.size() + " checked");
            checkedPaths.clear();
            return result;
        });
    }

    /** alternate rows shaded, the selected one highlighted */
    private void styleRows()
    {
        for (int row = 1; row <= listedChanges.size(); row++)
        {
            boolean selected = listedChanges.get(row - 1).getAttribute("path").equals(selectedPath);
            String background = selected ? "#d9edf7" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            for (int column = 0; column < 7; column++)
            {
                changesTable.getElementAt(row, column).setAttributeValue("style", "padding: 4px 8px; cursor: pointer; border-bottom: 1px solid #eee; background: " + background + ";" + (column == 3 ? " word-break: break-all;" : "") + (column == 1 ? " text-align: right;" : "") + (column == 6 ? " white-space: nowrap;" : ""));
            }
        }
    }

    private void selectChange(String path)
    {
        selectedPath = path;
        styleRows();
        //its tabs are filled in; the list stays where it is
        showPathDetail();
        reportLocation();
    }

    /** the change waiting for the selected path, or null */
    private Element selectedChange()
    {
        for (Element change : allChanges)
        {
            if (change.getAttribute("path").equals(selectedPath))
            {
                return change;
            }
        }
        return null;
    }

    // ===================================== a path =====================================

    /** the selected path: its change if one waits, what to do, its approvals, its properties and contents */
    private void showPathDetail()
    {
        changeDetail.clear();
        changeContent.clear();
        changeTabs.setTabText(LIST_TAB, "Changes");
        if (selectedPath == null)
        {
            hideSelectedTabs();
            return;
        }
        String path = selectedPath;
        changeTabs.setTabHidden(DETAILS_TAB, false);
        changeTabs.setTabText(DETAILS_TAB, "Details: " + name(path));
        changeTabs.setTabHidden(CONTENT_TAB, false);
        Element change = selectedChange();
        WText heading = new WText(path, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-family: monospace; font-weight: bold; font-size: 15px; word-break: break-all;");
        changeDetail.addWidget(heading);
        IntegrityService.ChangeDetail detail = null;
        try
        {
            detail = service().getChangeDetail(clientID, path);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load " + path + " of " + clientID, exception);
        }
        if (change != null)
        {
            changeDetail.addWidget(line(change.getAttribute("kind") + ("directory".equals(change.getAttribute("type")) ? " directory" : "") + " - severity " + change.getAttribute("severity") + ", compared as " + change.getAttribute("criteria") + " - first seen "
                    + firstSeen(change.getAttribute("firstSeen")), "color: #6c757d;"));
            if (change.hasAttribute("packages"))
            {
                String match = change.getAttribute("packageMatch");
                String color = "matches".equals(match) ? "#006c10" : "differs".equals(match) ? "#8a5d00" : "#6c757d";
                changeDetail.addWidget(line("Package: " + change.getAttribute("packages").replace(",", ", ") + ("true".equals(change.getAttribute("packageConfig")) ? " (a config file)" : "") + " - " + change.getAttribute("packageWhy") + " (the client's package database)", "color: " + color + ";"));
                if (change.hasAttribute("packageVerified"))
                {
                    boolean signedMatch = "true".equals(change.getAttribute("packageVerified"));
                    changeDetail.addWidget(line("Signed: " + change.getAttribute("packageVerifiedWhy"), "color: " + (signedMatch ? "#006c10" : change.getAttribute("packageVerifiedWhy").startsWith("differs") ? "#a94442" : "#6c757d") + ";"));
                }
            }
            else if (change.hasAttribute("packageMatch") == false && allChanges.stream().anyMatch(other -> other.hasAttribute("packages")))
            {
                changeDetail.addWidget(line("Package: none - no installed package has it", "color: #6c757d;"));
            }
        }
        else
        {
            changeDetail.addWidget(line("No change waiting for it" + (detail == null || detail.before == null ? " - it isn't in the baseline" : " - it's in the baseline as below") + ".", "color: #6c757d;"));
        }
        try
        {
            boolean directory = (change != null && "directory".equals(change.getAttribute("type"))) || (detail != null && ((detail.after != null && "directory".equals(detail.after.type)) || (detail.before != null && "directory".equals(detail.before.type))));
            com.delcyon.capo.integrity.IntegrityPolicy.Decision decision = ((CapoServer) CapoApplication.getApplication()).getIntegrityPolicyService().getEffectivePolicy(clientID).decide(path, directory);
            changeDetail.addWidget(line("Policy: " + (decision.watched ? "watched by " + decision.reason + ", compared as " + decision.criteria.name + ", severity " + decision.severity + (decision.autoApprove ? ", auto-approved" : "") : "not watched - " + decision.reason), "color: #6c757d; font-size: 12px;"));
        }
        catch (Exception exception)
        {
            //the policy line is a help, not essential
        }

        WText feedback = new WText("", TextFormat.Plain);
        feedback.setInline(false);
        WContainerWidget managed = copyRuleSection(path, change, feedback);
        if (managed != null)
        {
            changeDetail.addWidget(managed);
        }
        changeDetail.addWidget(approveSection(path, change, feedback));
        changeDetail.addWidget(policyActions(path, feedback));
        changeDetail.addWidget(feedback);
        changeDetail.addWidget(history(path, feedback));
        if (detail != null)
        {
            changeDetail.addWidget(section("Properties"));
            changeDetail.addWidget(properties(detail));
        }
        //its contents, or the diff, in their own tab
        WText contentHeading = new WText(path, TextFormat.Plain);
        contentHeading.setInline(false);
        contentHeading.setAttributeValue("style", "font-family: monospace; font-weight: bold; font-size: 15px; word-break: break-all; margin-bottom: 6px;");
        changeContent.addWidget(contentHeading);
        if (detail != null)
        {
            changeContent.addWidget(contents(path, detail));
        }
        else
        {
            changeContent.addWidget(line("Nothing known of its contents.", "color: #6c757d;"));
        }
    }

    /** nothing selected: just the list */
    private void hideSelectedTabs()
    {
        changeTabs.setCurrentIndex(LIST_TAB);
        changeTabs.setTabHidden(DETAILS_TAB, true);
        changeTabs.setTabHidden(CONTENT_TAB, true);
    }

    /** a path's last part, for a tab's label */
    private String name(String path)
    {
        String trimmed = path.endsWith("/") && path.length() > 1 ? path.substring(0, path.length() - 1) : path;
        return trimmed.substring(trimmed.lastIndexOf('/') + 1);
    }

    /**
     * A file a copy rule puts here: a change to it is drift from the library. Put the library's version back, or take
     * the client's into the library (and approve it). Null when no rule manages the path.
     */
    private WContainerWidget copyRuleSection(String path, Element change, WText feedback)
    {
        com.delcyon.capo.configuration.ConfigurationService configuration = ((CapoServer) CapoApplication.getApplication()).getConfigurationService();
        com.delcyon.capo.configuration.ConfigurationService.Rule rule;
        try
        {
            rule = configuration.ruleForPath(clientID, path);
        }
        catch (Exception exception)
        {
            return null;
        }
        if (rule == null)
        {
            return null;
        }
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "margin-top: 8px; padding: 6px 10px; border-left: 4px solid #f0ad4e; background: #fcf8e3;");
        box.addWidget(line("Managed by copy rule " + rule.name + " (library file " + rule.file + ")" + (change != null ? " - this change is drift from the library." : "."), "font-weight: bold;"));
        WPushButton pushBack = new WPushButton("Put the library's version back");
        pushBack.setToolTip("Write the library file (filled in for " + nameOf(clientID) + ") to " + path + " again, and approve it");
        pushBack.clicked().addListener(this, () -> onClient(pushBack, "Writing it on " + nameOf(clientID), feedback, path, () -> configuration.push(clientID, rule)));
        WPushButton takeIn = new WPushButton("Take this into the library");
        takeIn.setMargin(6, Side.Left);
        takeIn.setToolTip("Make " + nameOf(clientID) + "'s copy the library's new version of " + rule.file + " (every client the rule applies to gets it on its next push), and approve it here");
        takeIn.clicked().addListener(this, () -> onClient(takeIn, "Reading it from " + nameOf(clientID), feedback, path, () -> {
            configuration.takeIntoLibrary(clientID, rule);
            String approved = change != null ? "; " + service().approve(clientID, List.of(path), java.util.Set.of(), "taken into the library (copy rule " + rule.name + ")") : "";
            return "Took " + nameOf(clientID) + "'s " + path + " into the library as " + rule.file + approved;
        }));
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(4, Side.Top);
        buttons.addWidget(pushBack);
        buttons.addWidget(takeIn);
        box.addWidget(buttons);
        return box;
    }

    /**
     * Approve: this change, and - checked - everything waiting under any of the directories around it, as one approval.
     */
    private WContainerWidget approveSection(String path, Element change, WText feedback)
    {
        WContainerWidget box = new WContainerWidget();
        box.setMargin(8, Side.Top);
        List<String> directories = new java.util.ArrayList<String>();
        if (allChanges.stream().anyMatch(pending -> pending.getAttribute("path").startsWith(path + "/")))
        {
            directories.add(path);
        }
        for (String directory = parentOf(path); directory.equals("/") == false; directory = parentOf(directory))
        {
            directories.add(directory);
        }
        java.util.Set<String> checkedDirectories = new java.util.LinkedHashSet<String>();
        WPushButton approve = new WPushButton(change != null ? "Approve - make this the baseline" : "Approve what's checked");
        approve.addStyleClass("btn-primary");
        approve.setToolTip("Into the baseline as the last scan found it" + (directories.isEmpty() ? "" : ", with everything under the directories checked below"));
        approve.setDisabled(change == null);
        approve.clicked().addListener(this, () -> act(feedback, () -> service().approve(clientID, change != null ? List.of(path) : List.of(), checkedDirectories,
                checkedDirectories.isEmpty() ? "approved" : "approved " + (change != null ? path + " and " : "") + "everything under " + String.join(", ", checkedDirectories))));
        box.addWidget(approve);
        WContainerWidget under = new WContainerWidget();
        under.setMargin(4, Side.Top);
        boolean any = false;
        for (String directory : directories)
        {
            long count = allChanges.stream().filter(pending -> isAtOrUnder(pending.getAttribute("path"), directory)).count();
            if (count == 0 || (count == 1 && change != null && directory.equals(path) == false && isAtOrUnder(path, directory)))
            {
                continue;
            }
            if (any == false)
            {
                under.addWidget(new WText("With everything waiting under:", TextFormat.Plain));
                any = true;
            }
            eu.webtoolkit.jwt.WCheckBox check = new eu.webtoolkit.jwt.WCheckBox(directory + "  (" + String.format("%,d", count) + ")");
            check.setInline(false);
            check.setToolTip("Every change waiting at or under " + directory);
            eu.webtoolkit.jwt.Signal.Listener checkToggled = () -> {
                if (check.isChecked())
                {
                    checkedDirectories.add(directory);
                }
                else
                {
                    checkedDirectories.remove(directory);
                }
                approve.setDisabled(change == null && checkedDirectories.isEmpty());
            };
            check.checked().addListener(this, checkToggled);
            check.unChecked().addListener(this, checkToggled);
            under.addWidget(check);
        }
        box.addWidget(under);
        return box;
    }

    /** the approvals of this path, each one undoable */
    private WContainerWidget history(String path, WText feedback)
    {
        WContainerWidget box = new WContainerWidget();
        try
        {
            List<Element> approvals = service().getApprovalHistory(clientID, path);
            if (approvals.isEmpty())
            {
                return box;
            }
            box.addWidget(section("Approvals"));
            for (Element batch : approvals)
            {
                boolean undone = service().getUndonePaths(batch).contains(path);
                WContainerWidget row = new WContainerWidget();
                row.setAttributeValue("style", "margin: 3px 0;" + (undone ? " color: #999;" : ""));
                row.addWidget(new WText(when(batch.getAttribute("time")) + " - " + batch.getAttribute("how") + (undone ? " (undone)" : "") + " ", TextFormat.Plain));
                if (undone == false)
                {
                    WPushButton unapprove = small("Unapprove", "The baseline gets back what it had for this path before, and the change waits again");
                    unapprove.clicked().addListener(this, () -> act(feedback, () -> service().unapprove(clientID, batch.getAttribute("id"), List.of(path))));
                    row.addWidget(unapprove);
                }
                box.addWidget(row);
            }
        }
        catch (Exception exception)
        {
            box.addWidget(line("Couldn't read its approvals: " + exception.getMessage(), "color: #a94442;"));
        }
        return box;
    }

    // ===================================== approvals =====================================

    /** the approvals, newest first, beside the selected one's paths */
    private void loadApprovals() throws Exception
    {
        batches = service().getApprovalBatches(clientID);
        changesTable.clear();
        changesHeading.setText(batches.isEmpty() ? "Nothing approved yet (that can be undone)." : batches.size() + " approvals, newest first - select one to see its paths and undo it:");
        changeDetail.clear();
        changeContent.clear();
        changeTabs.setTabText(LIST_TAB, "Approvals");
        changeTabs.setTabHidden(CONTENT_TAB, true);
        if (changeTabs.getCurrentIndex() == CONTENT_TAB)
        {
            changeTabs.setCurrentIndex(LIST_TAB);
        }
        if (batches.isEmpty())
        {
            hideSelectedTabs();
            return;
        }
        String[] headers = { "When", "How", "Paths", "Undone", "For example" };
        for (int column = 0; column < headers.length; column++)
        {
            changesTable.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            changesTable.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left;");
        }
        if (selectedBatch == null || batches.stream().noneMatch(batch -> batch.getAttribute("id").equals(selectedBatch)))
        {
            selectedBatch = batches.get(0).getAttribute("id");
        }
        int row = 1;
        for (Element batch : batches)
        {
            String id = batch.getAttribute("id");
            int undone = service().getUndonePaths(batch).size();
            String[] cells = { when(batch.getAttribute("time")), batch.getAttribute("how"), String.format("%,d", Integer.parseInt(batch.getAttribute("count"))), undone == 0 ? "" : String.format("%,d", undone), batch.getAttribute("sample") };
            String background = id.equals(selectedBatch) ? "#d9edf7" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            for (int column = 0; column < cells.length; column++)
            {
                eu.webtoolkit.jwt.WTableCell cell = changesTable.getElementAt(row, column);
                cell.addWidget(new WText(cells[column], TextFormat.Plain));
                cell.setAttributeValue("style", "padding: 4px 8px; cursor: pointer; border-bottom: 1px solid #eee; background: " + background + ";" + (column == 4 ? " word-break: break-all;" : "") + (column == 0 ? " white-space: nowrap;" : ""));
                cell.clicked().addListener(this, () -> {
                    selectedBatch = id;
                    try
                    {
                        loadApprovals();
                    }
                    catch (Exception exception)
                    {
                        message.setText("Couldn't: " + exception.getMessage());
                    }
                });
            }
            row++;
        }
        showBatch();
    }

    /** an approval's paths, checkable, with Unapprove all and Unapprove checked */
    private void showBatch() throws Exception
    {
        Element batch = batches.stream().filter(candidate -> candidate.getAttribute("id").equals(selectedBatch)).findFirst().orElse(null);
        if (batch == null)
        {
            return;
        }
        changeTabs.setTabHidden(DETAILS_TAB, false);
        changeTabs.setTabText(DETAILS_TAB, "Approval: " + when(batch.getAttribute("time")));
        WText heading = new WText(when(batch.getAttribute("time")) + " - " + batch.getAttribute("how"), TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; font-size: 15px;");
        changeDetail.addWidget(heading);
        WText feedback = new WText("", TextFormat.Plain);
        feedback.setInline(false);
        com.delcyon.capo.integrity.ScanArchive before;
        try
        {
            before = service().getApprovalBatch(clientID, selectedBatch);
        }
        catch (IllegalArgumentException missing)
        {
            changeDetail.addWidget(line(missing.getMessage(), "color: #6c757d;"));
            return;
        }
        java.util.Set<String> undone = service().getUndonePaths(batch);
        java.util.Set<String> checked = new java.util.LinkedHashSet<String>();
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(8, Side.Top);
        WPushButton unapproveAll = new WPushButton("Unapprove all " + String.format("%,d", before.entries.size() - undone.size()));
        unapproveAll.setToolTip("The baseline gets back what it had for every path in this approval, and they wait again");
        unapproveAll.setDisabled(undone.size() >= before.entries.size());
        unapproveAll.clicked().addListener(this, () -> {
            if (unapproveAll.getText().toString().startsWith("Unapprove all"))
            {
                unapproveAll.setText("Really unapprove them all?");
                unapproveAll.addStyleClass("btn-danger");
                return;
            }
            act(feedback, () -> service().unapprove(clientID, selectedBatch, null));
        });
        WPushButton unapproveChecked = new WPushButton("Unapprove checked (0)");
        unapproveChecked.setMargin(4, Side.Left);
        unapproveChecked.setDisabled(true);
        unapproveChecked.clicked().addListener(this, () -> act(feedback, () -> service().unapprove(clientID, selectedBatch, new java.util.ArrayList<String>(checked))));
        buttons.addWidget(unapproveAll);
        buttons.addWidget(unapproveChecked);
        changeDetail.addWidget(buttons);
        changeDetail.addWidget(feedback);
        changeDetail.addWidget(section("Paths" + (before.entries.size() > MAXIMUM_ROWS ? " (the first " + MAXIMUM_ROWS + ")" : "")));
        int shown = 0;
        for (com.delcyon.capo.integrity.ScanEntry entry : before.entries.values())
        {
            if (shown++ >= MAXIMUM_ROWS)
            {
                break;
            }
            boolean pathUndone = undone.contains(entry.path);
            WContainerWidget row = new WContainerWidget();
            row.setAttributeValue("style", "padding: 2px 4px;" + (shown % 2 == 0 ? " background: #f4f6f8;" : ""));
            eu.webtoolkit.jwt.WCheckBox check = new eu.webtoolkit.jwt.WCheckBox();
            check.setDisabled(pathUndone);
            eu.webtoolkit.jwt.Signal.Listener checkToggled = () -> {
                if (check.isChecked())
                {
                    checked.add(entry.path);
                }
                else
                {
                    checked.remove(entry.path);
                }
                unapproveChecked.setText("Unapprove checked (" + checked.size() + ")");
                unapproveChecked.setDisabled(checked.isEmpty());
            };
            check.checked().addListener(this, checkToggled);
            check.unChecked().addListener(this, checkToggled);
            row.addWidget(check);
            WText pathText = new WText(" " + entry.path + ("absent".equals(entry.type) ? "  (new then)" : "") + (pathUndone ? "  (undone)" : ""), TextFormat.Plain);
            pathText.setAttributeValue("style", "cursor: pointer; font-family: monospace; font-size: 12px;" + (pathUndone ? " color: #999;" : " color: #0b62a4;"));
            pathText.setToolTip("Look at it");
            pathText.clicked().addListener(this, () -> showPath(entry.path));
            row.addWidget(pathText);
            changeDetail.addWidget(row);
        }
    }

    private void approveUnder(String directory)
    {
        if (directory.startsWith("/") == false)
        {
            message.setText("Give an absolute directory, like /home/jeremiah");
            return;
        }
        act(new WText(), () -> service().approveUnder(clientID, directory));
    }

    private String parentOf(String path)
    {
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    private boolean isAtOrUnder(String path, String directory)
    {
        return path.equals(directory) || directory.equals("/") || path.startsWith(directory + "/");
    }

    /** policy for this path, saved into the client's (or one of its tags') modification, then the changes judged again */
    private WContainerWidget policyActions(String path, WText feedback)
    {
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "margin-top: 8px; padding: 8px; background: #f8f9fa; border: 1px solid #e3e3e3;");
        WContainerWidget forBar = new WContainerWidget();
        forBar.addWidget(new WText("Policy for this path, for ", TextFormat.Plain));
        eu.webtoolkit.jwt.WComboBox target = new eu.webtoolkit.jwt.WComboBox();
        target.addItem("this client (" + nameOf(clientID) + ")");
        try
        {
            for (String tag : ((CapoServer) CapoApplication.getApplication()).getReleaseService().getTags(clientID))
            {
                target.addItem("every client tagged " + tag);
            }
        }
        catch (Exception exception)
        {
            //just this client then
        }
        forBar.addWidget(target);
        box.addWidget(forBar);
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(6, Side.Top);
        java.util.function.BiConsumer<String, java.util.Map<String, String>> apply = (elementName, attributes) -> act(feedback, () -> {
            String choice = target.getCurrentText().toString();
            com.delcyon.capo.integrity.IntegrityPolicyService policyService = ((CapoServer) CapoApplication.getApplication()).getIntegrityPolicyService();
            if (choice.startsWith("every client tagged "))
            {
                policyService.addToModification(com.delcyon.capo.integrity.IntegrityPolicyService.Target.tag, choice.substring("every client tagged ".length()), elementName, attributes);
            }
            else
            {
                policyService.addToModification(com.delcyon.capo.integrity.IntegrityPolicyService.Target.client, clientID, elementName, attributes);
            }
            return "Policy saved; " + service().reconsider(clientID);
        });
        WPushButton ignore = small("Ignore it", "A stop point: this path (and anything under it) isn't watched any more");
        ignore.clicked().addListener(this, () -> apply.accept("stop", java.util.Map.of("path", path)));
        WPushButton dynamic = small("Permissions only", "Compare only its type, permissions and owner (Dynamic): for a file whose content churns");
        dynamic.clicked().addListener(this, () -> apply.accept("override", java.util.Map.of("path", path, "criteria", "Dynamic")));
        WPushButton growing = small("Growing", "It may get bigger, not smaller (logs and the like)");
        growing.clicked().addListener(this, () -> apply.accept("override", java.util.Map.of("path", path, "criteria", "Growing")));
        WPushButton autoApprove = small("Auto-approve", "Its changes are still recorded, but go straight into the baseline");
        autoApprove.clicked().addListener(this, () -> apply.accept("override", java.util.Map.of("path", path, "autoApprove", "true")));
        for (WPushButton button : List.of(ignore, dynamic, growing, autoApprove))
        {
            buttons.addWidget(button);
        }
        eu.webtoolkit.jwt.WLineEdit severity = new eu.webtoolkit.jwt.WLineEdit();
        severity.setPlaceholderText("severity 0-10000");
        severity.setAttributeValue("style", "width: 130px; display: inline-block; margin-left: 6px;");
        WPushButton setSeverity = small("Set", "Its own severity");
        setSeverity.clicked().addListener(this, () -> {
            String value = severity.getText().trim();
            if (value.matches("\\d{1,5}") == false || Integer.parseInt(value) > 10000)
            {
                feedback.setText("A severity is 0 to 10000");
                return;
            }
            apply.accept("override", java.util.Map.of("path", path, "severity", value));
        });
        buttons.addWidget(severity);
        buttons.addWidget(setSeverity);
        box.addWidget(buttons);
        return box;
    }

    /** work that waits on the client (writing a file there, reading one), off the request */
    private final BusyButtons busy = new BusyButtons(text -> {
        if (text.isEmpty() == false)
        {
            message.setText(text);
        }
    });

    /**
     * Something done on the client for the selected path (Put the library's version back, Take this into the library):
     * the button says what's going on, with the seconds, while it waits; then the path stays shown - approved now,
     * not waiting - with what happened at the top of its detail, rather than moving on to the next change.
     */
    private void onClient(WPushButton button, String doing, WText feedback, String path, java.util.concurrent.Callable<String> action)
    {
        feedback.setText(doing + "...");
        feedback.setAttributeValue("style", "color: #8a6d3b; font-weight: bold; margin-top: 6px;");
        busy.run(button, doing, action, (String result) -> {
            selectedPath = path;
            loadChanges();
            changeDetail.insertWidget(0, line("\u2713 " + result, "color: #3c763d; font-weight: bold; margin-bottom: 6px; white-space: pre-wrap;"));
            message.setText(result);
            refreshStatus();
        }, exception -> {
            if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false)
            {
                CapoApplication.logger.log(Level.WARNING, "Integrity action on " + clientID + " failed", exception);
            }
            feedback.setText("Couldn't: " + exception.getMessage());
            feedback.setAttributeValue("style", "color: #a94442; font-weight: bold; margin-top: 6px; white-space: pre-wrap;");
        });
    }

    /** runs an action that returns a summary, says how it went, and shows the changes as they are now */
    private void act(WText feedback, java.util.concurrent.Callable<String> action)
    {
        try
        {
            String result = action.call();
            logOutcome(selectedPath == null ? "" : selectedPath, result, null);
            //on Waiting, the next change takes the place of one that's gone
            int index = -1;
            for (int position = 0; position < listedChanges.size(); position++)
            {
                if (listedChanges.get(position).getAttribute("path").equals(selectedPath))
                {
                    index = position;
                }
            }
            boolean wasWaiting = selectedChange() != null;
            loadChanges();
            if (viewWaiting && wasWaiting && selectedChange() == null && listedChanges.isEmpty() == false)
            {
                selectChange(listedChanges.get(Math.max(0, Math.min(index, listedChanges.size() - 1))).getAttribute("path"));
            }
            message.setText(result);
            refreshStatus();
        }
        catch (Exception exception)
        {
            logOutcome(selectedPath == null ? "" : selectedPath, null, exception);
            if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false)
            {
                CapoApplication.logger.log(Level.WARNING, "Integrity action on " + clientID + " failed", exception);
            }
            feedback.setText("Couldn't: " + exception.getMessage());
            feedback.setAttributeValue("style", "color: #a94442; font-weight: bold; margin-top: 6px; white-space: pre-wrap;");
            message.setText("Couldn't: " + exception.getMessage());
        }
    }

    /** every change shown (all of them, or those the package filter lets through) */
    private void approveAll()
    {
        boolean filtered = shownChanges.size() != allChanges.size();
        if (approveAll.getText().toString().startsWith("Approve all"))
        {
            approveAll.setText("Really approve " + (filtered ? "these " : "all ") + String.format("%,d", shownChanges.size()) + "?");
            approveAll.addStyleClass("btn-danger");
            return;
        }
        List<String> paths = new java.util.ArrayList<String>();
        for (Element change : shownChanges)
        {
            paths.add(change.getAttribute("path"));
        }
        List<String> filters = new java.util.ArrayList<String>();
        if (shownKinds.size() != KINDS.length)
        {
            filters.add(shownKinds.isEmpty() ? "none" : String.join(" or ", java.util.Arrays.stream(KINDS).filter(shownKinds::contains).toList()));
        }
        if (pathFilter.getText().isBlank() == false)
        {
            filters.add("paths " + pathFilter.getText().trim());
        }
        if (packageFilter.getCurrentIndex() != 0)
        {
            filters.add(PACKAGE_FILTERS[packageFilter.getCurrentIndex()].toLowerCase());
        }
        if (packageName.getText().isBlank() == false)
        {
            filters.add("package " + packageName.getText().trim());
        }
        String how = filtered ? "approved " + paths.size() + " shown - " + String.join(", ", filters) : "approved all " + paths.size();
        act(new WText(), () -> service().approve(clientID, paths, List.of(), how));
    }

    /** Added / Removed / Changed boxes, each with how many of these there are; the ticked ones are listed */
    private void showKindButtons(List<Element> changes)
    {
        //made once, then only relabelled: a reload (leaving the path box, say) mustn't swallow a click on one
        if (kindBoxes.getCount() == 0)
        {
            kindBoxes.setAttributeValue("style", "display: inline-flex; gap: 14px; margin: 0 8px;");
            for (String kind : KINDS)
            {
                //a label from the start: one added to a box already shown doesn't appear
                eu.webtoolkit.jwt.WCheckBox box = new eu.webtoolkit.jwt.WCheckBox(kind);
                box.setToolTip("List the " + kind + " ones");
                box.checked().addListener(this, () -> {
                    shownKinds.add(kind);
                    loadChanges();
                });
                box.unChecked().addListener(this, () -> {
                    shownKinds.remove(kind);
                    loadChanges();
                });
                kindBoxes.addWidget(box);
            }
        }
        java.util.Map<String, Long> counts = changes.stream().collect(java.util.stream.Collectors.groupingBy(change -> change.getAttribute("kind"), java.util.stream.Collectors.counting()));
        for (int index = 0; index < KINDS.length; index++)
        {
            String kind = KINDS[index];
            eu.webtoolkit.jwt.WCheckBox box = (eu.webtoolkit.jwt.WCheckBox) kindBoxes.getWidget(index);
            box.setText(kind.substring(0, 1).toUpperCase() + kind.substring(1) + " (" + String.format("%,d", counts.getOrDefault(kind, 0L)) + ")");
            box.setChecked(shownKinds.contains(kind));
        }
    }

    /** the changes the path filter lets through: any of its patterns (or none given), and none of its ! ones */
    private List<Element> filterByPath(List<Element> changes)
    {
        List<java.util.regex.Pattern> wanted = new java.util.ArrayList<java.util.regex.Pattern>();
        List<java.util.regex.Pattern> unwanted = new java.util.ArrayList<java.util.regex.Pattern>();
        for (String pattern : pathFilter.getText().split(","))
        {
            pattern = pattern.trim();
            if (pattern.startsWith("!"))
            {
                if (pattern.length() > 1)
                {
                    unwanted.add(pathPattern(pattern.substring(1).trim()));
                }
            }
            else if (pattern.isEmpty() == false)
            {
                wanted.add(pathPattern(pattern));
            }
        }
        if (wanted.isEmpty() && unwanted.isEmpty())
        {
            return changes;
        }
        List<Element> shown = new java.util.ArrayList<Element>();
        for (Element change : changes)
        {
            String path = change.getAttribute("path");
            if ((wanted.isEmpty() || wanted.stream().anyMatch(pattern -> pattern.matcher(path).matches())) && unwanted.stream().noneMatch(pattern -> pattern.matcher(path).matches()))
            {
                shown.add(change);
            }
        }
        return shown;
    }

    /** the changes the package filter lets through */
    private List<Element> filterByPackage(List<Element> changes)
    {
        int filter = packageFilter.getCurrentIndex();
        String name = packageName.getText().trim().toLowerCase();
        List<Element> shown = new java.util.ArrayList<Element>();
        for (Element change : changes)
        {
            String packages = change.getAttribute("packages");
            String match = change.getAttribute("packageMatch");
            boolean wanted = switch (filter)
            {
                case 1 -> packages.isEmpty() == false;
                case 2 -> "true".equals(change.getAttribute("packageVerified"));
                case 3 -> "matches".equals(match);
                case 4 -> packages.isEmpty() == false && "matches".equals(match) == false;
                case 5 -> packages.isEmpty();
                default -> true;
            };
            if (wanted && name.isEmpty() == false)
            {
                wanted = packages.toLowerCase().contains(name);
            }
            if (wanted)
            {
                shown.add(change);
            }
        }
        return shown;
    }

    /** the package a change is from, short: its name, and whether it's as installed */
    private String packageCell(Element change)
    {
        String packages = change.getAttribute("packages");
        if (packages.isEmpty())
        {
            return "";
        }
        String first = packages.split(",")[0];
        String mark = switch (change.getAttribute("packageMatch"))
        {
            case "matches" -> "\u2713 ";
            case "differs" -> "\u2260 ";
            default -> "? ";
        };
        String signed = "true".equals(change.getAttribute("packageVerified")) ? " \u00b7 signed" : change.getAttribute("packageVerifiedWhy").startsWith("differs") ? " \u00b7 not as signed" : "";
        return mark + packageName(first) + (packages.contains(",") ? " +" + (packages.split(",").length - 1) : "") + ("true".equals(change.getAttribute("packageConfig")) ? " (config)" : "") + signed;
    }

    /** openssh-server from openssh-server-9.9p1-23.el10_2.alma.1.x86_64 */
    private String packageName(String nevra)
    {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("^(.+)-[^-]+-[^-]+$").matcher(nevra);
        return matcher.matches() ? matcher.group(1) : nevra;
    }

    /** every waiting change just as its signed package has it, as one approval */
    private void approveMatchingPackages()
    {
        List<String> paths = new java.util.ArrayList<String>();
        for (Element change : allChanges)
        {
            if ("true".equals(change.getAttribute("packageVerified")))
            {
                paths.add(change.getAttribute("path"));
            }
        }
        act(new WText(), () -> service().approve(clientID, paths, List.of(), "approved " + paths.size() + " just as their signed package has them"));
    }

    /** the path as the baseline has it beside how the last scan found it, the differences marked */
    private WTable properties(IntegrityService.ChangeDetail detail)
    {
        WTable table = headed();
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px; margin-top: 4px;");
        String[] headers = { "", beforeLabel, afterLabel };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 3px 6px; border-bottom: 2px solid #bbb; text-align: left;");
        }
        int row = 1;
        java.util.Set<String> compared = new java.util.LinkedHashSet<String>();
        if (detail.after != null)
        {
            compared.addAll(detail.after.attributes);
        }
        else if (detail.before != null)
        {
            compared.addAll(detail.before.attributes);
        }
        for (String attribute : com.delcyon.capo.integrity.IntegrityPolicy.ATTRIBUTES)
        {
            String before = detail.before == null ? "" : display(attribute, detail.before.value(attribute));
            String after = detail.after == null ? "" : display(attribute, detail.after.value(attribute));
            boolean differs = detail.before != null && detail.after != null && before.equals(after) == false;
            String background = differs && compared.contains(attribute) ? "#fcf8e3" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            String[] cells = { attribute + (compared.contains(attribute) ? "" : " (not compared)"), detail.before == null ? "(not " + beforeMissing + ")" : before, detail.after == null ? "(not " + afterMissing + ")" : after };
            for (int column = 0; column < cells.length; column++)
            {
                table.getElementAt(row, column).addWidget(new WText(cells[column], TextFormat.Plain));
                table.getElementAt(row, column).setAttributeValue("style", "padding: 3px 6px; border-bottom: 1px solid #eee; background: " + background + "; word-break: break-all;" + (column == 0 ? " white-space: nowrap; font-weight: bold;" + (compared.contains(attribute) ? "" : " color: #999; font-weight: normal;") : ""));
            }
            row++;
        }
        return table;
    }

    private String display(String attribute, String value)
    {
        if (value.isEmpty())
        {
            return "";
        }
        if (attribute.equals("mtime") || attribute.equals("ctime"))
        {
            return when(value);
        }
        if (attribute.equals("size"))
        {
            return String.format("%,d", Long.parseLong(value));
        }
        return value;
    }

    /** the change's text when both sides were archived (a diff), one side's, or the file read from the client now */
    private WContainerWidget contents(String path, IntegrityService.ChangeDetail detail)
    {
        WContainerWidget contents = new WContainerWidget();
        boolean secret = (detail.after != null && detail.after.secret) || (detail.before != null && detail.before.secret);
        if (secret)
        {
            contents.addWidget(line("It's a secret: never read, so there's no content to show.", "color: #6c757d;"));
            return contents;
        }
        if (detail.beforeContent != null && detail.afterContent != null)
        {
            try
            {
                com.delcyon.capo.util.diff.Diff diff = new com.delcyon.capo.util.diff.Diff(new java.io.ByteArrayInputStream(detail.beforeContent), new java.io.ByteArrayInputStream(detail.afterContent), com.delcyon.capo.util.diff.InputStreamTokenizer.TokenList.NEW_LINE);
                WDiffWidget diffWidget = new WDiffWidget();
                diffWidget.setHeaders(beforeLabel, afterLabel);
                diffWidget.setDiff(diff.getDifferences(), WDiffWidget.DiffFormat.CAPO);
                diffWidget.setPath(path);
                contents.addWidget(diffWidget);
            }
            catch (Exception exception)
            {
                contents.addWidget(line("Couldn't compare them: " + exception.getMessage(), "color: #a94442;"));
            }
        }
        else if (detail.afterContent != null || detail.beforeContent != null)
        {
            contents.addWidget(line((detail.afterContent != null ? afterLabel : beforeLabel) + ":", "color: #6c757d;"));
            contents.addWidget(text(new String(detail.afterContent != null ? detail.afterContent : detail.beforeContent, java.nio.charset.StandardCharsets.UTF_8), path));
        }
        else
        {
            contents.addWidget(line(detail.after == null ? "It's gone, and its content wasn't kept." : "Its content isn't archived (not text, too big, or its rule doesn't keep content).", "color: #6c757d;"));
        }
        if (detail.after != null && "file".equals(detail.after.type))
        {
            WPushButton read = new WPushButton("Read it from the client now");
            read.setMargin(6, Side.Top);
            WContainerWidget live = new WContainerWidget();
            read.clicked().addListener(this, () -> {
                live.clear();
                try
                {
                    com.delcyon.capo.server.OnDemandService onDemand = ((CapoServer) CapoApplication.getApplication()).getOnDemandService();
                    byte[] content = onDemand.read(clientID, path, 1024 * 1024, 20000);
                    live.addWidget(line("On " + nameOf(clientID) + " now (" + content.length + " bytes):", "color: #6c757d;"));
                    live.addWidget(onDemand.isText(content) ? text(new String(content, java.nio.charset.StandardCharsets.UTF_8), path) : line("It isn't text.", "color: #6c757d;"));
                }
                catch (Exception exception)
                {
                    live.addWidget(line("Couldn't read it: " + exception.getMessage(), "color: #a94442;"));
                }
            });
            contents.addWidget(read);
            contents.addWidget(live);
        }
        return contents;
    }

    /** a file's text, colored for its kind (js/capo-highlight.js) */
    private WText text(String content, String path)
    {
        WText text = new WText(content, TextFormat.Plain);
        text.setInline(false);
        text.addStyleClass("capo-hl");
        text.setAttributeValue("data-ace-path", path == null ? "" : path);
        text.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; max-height: 360px; border: 1px solid #ddd; padding: 5px; margin-top: 4px;");
        return text;
    }

    private WText section(String title)
    {
        WText section = new WText(title, TextFormat.Plain);
        section.setInline(false);
        section.setAttributeValue("style", "font-weight: bold; margin-top: 14px; border-bottom: 1px solid #ddd;");
        return section;
    }

    private WText line(String content, String style)
    {
        WText line = new WText(content, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", style + " margin: 2px 0;");
        return line;
    }

    private WPushButton small(String label, String toolTip)
    {
        WPushButton button = new WPushButton(label);
        button.setToolTip(toolTip);
        button.setMargin(4, Side.Right);
        return button;
    }

    /** when a change was first seen: "Dec 16 13:58" (older records hold the scan's id, 20261216-135801) */
    private String firstSeen(String value)
    {
        try
        {
            Date date = value.matches("\\d{8}-\\d{6}") ? new SimpleDateFormat("yyyyMMdd-HHmmss").parse(value) : new Date(Long.parseLong(value));
            return new SimpleDateFormat("MMM d HH:mm").format(date);
        }
        catch (Exception exception)
        {
            return value;
        }
    }

    /** "mode 0644 -> 0600, sha256" */
    private String describe(Element change)
    {
        StringBuilder description = new StringBuilder();
        for (String attribute : change.getAttribute("attributes").split(" "))
        {
            if (attribute.isEmpty())
            {
                continue;
            }
            String name = attribute.replace(" (shrank)", "");
            if (description.length() > 0)
            {
                description.append(", ");
            }
            description.append(attribute);
            String before = change.getAttribute("before." + name);
            String after = change.getAttribute("after." + name);
            if (name.equals("sha256") == false && (before.length() + after.length()) < 80)
            {
                description.append(' ').append(name.endsWith("time") ? when(before) : before).append(" -> ").append(name.endsWith("time") ? when(after) : after);
            }
        }
        return description.toString();
    }

    private void row(int row, String label, String value)
    {
        WText labelText = new WText(label, TextFormat.Plain);
        labelText.setAttributeValue("style", "font-weight: bold;");
        statusTable.getElementAt(row, 0).addWidget(labelText);
        statusTable.getElementAt(row, 1).addWidget(new WText(value == null ? "" : value, TextFormat.Plain));
    }

    private String when(String milliseconds)
    {
        try
        {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(Long.parseLong(milliseconds)));
        }
        catch (NumberFormatException numberFormatException)
        {
            return "";
        }
    }
}
