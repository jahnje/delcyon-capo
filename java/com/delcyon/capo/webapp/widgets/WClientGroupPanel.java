package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.compare.CompareService;
import com.delcyon.capo.compare.CompareService.Difference;
import com.delcyon.capo.compare.CompareService.GroupProgress;
import com.delcyon.capo.compare.CompareService.GroupResult;
import com.delcyon.capo.compare.CompareService.Result;
import com.delcyon.capo.integrity.ScanEntry;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.resources.PackageService;
import com.delcyon.capo.resources.PackageService.InstalledPackage;
import com.delcyon.capo.resources.PackageService.PackageDifference;
import com.delcyon.capo.resources.PackageService.PackageList;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.ReleaseService;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WTableCell;
import eu.webtoolkit.jwt.WText;

/**
 * Several clients at once - a tag's, from the tree's by-tag node, or several picked: who they are (hostname, tags,
 * release), and - one column a host, the reference first - compared with a reference client (a clean copy, by
 * default), files under one or more directories or packages; their configuration and integrity; and their updates and
 * control.
 */
public class WClientGroupPanel extends WContainerWidget implements UserActions, ClientNames, QuietRefresh, HeadedTables, Located
{
    /** says the tag's clients changed, rather than redoing a comparison someone may be reading */
    private WChangedNotice changedNotice;

    /** a tag's page whose clients changed (one tagged or untagged): a notice with Reload; comparisons stay as they are */
    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        if (tag == null || changes.touches("/clients") == false)
        {
            return;
        }
        try
        {
            List<String> now = server().getReleaseService().clientsTagged(tag);
            if (new java.util.HashSet<String>(now).equals(new java.util.HashSet<String>(clients)) == false)
            {
                if (changedNotice == null)
                {
                    changedNotice = new WChangedNotice();
                }
                String changedTag = tag;
                changedNotice.show("The clients tagged " + tag + " changed", () -> {
                    if (changedTag.equals(tag))
                    {
                        setTag(changedTag);
                    }
                });
            }
        }
        catch (Exception exception)
        {
            //what's showing stays
        }
    }

    /** the tag clients are given to make them a reference for the others */
    public static final String CLEAN = "clean";
    /** the most rows a comparison shows (the filters narrow them) */
    private static final int MAXIMUM_ROWS = 400;
    private static final long TIMEOUT = 30000;
    private static final String MUTED = " color: #6c757d;";
    /** a row's background, as a diff colors it: not there (removed), only there (added), different (changed) */
    private static final String NOT_THERE = "#f2dede";
    private static final String ONLY_THERE = "#dff0d8";
    private static final String DIFFERENT = "#fcf8e3";
    private static final String SELECTED = "#d9edf7";
    private static final String NOT_THERE_TEXT = "not there";
    private static final String ONLY_THERE_TEXT = "only there";

    private final WText heading = new WText("", TextFormat.Plain);
    private final WTable members = headed();
    private final Map<String, WCheckBox> ticks = new LinkedHashMap<String, WCheckBox>();
    private final WComboBox reference = new WComboBox();
    private final List<String> referenceClients = new ArrayList<String>();
    private final WComboBox what = new WComboBox();
    private final WLineEdit paths = new WLineEdit("/etc");
    private final WComboBox source = new WComboBox();
    private final WPushButton compareButton = new WPushButton("Compare the ticked clients");
    private final WPushButton cancelButton = new WPushButton("Cancel");
    private final WText progressText = new WText("", TextFormat.Plain);
    private final WText message = new WText("", TextFormat.Plain);
    /** what the last copy or package change did, a line a host */
    private final WResultLines results = new WResultLines();
    /** the package managers' questions while packages are made to match, put to whoever's on the page */
    private final WPackageQuestions questions = new WPackageQuestions(this::label);
    /** comparing again after a change: the row to open again, and the change's results kept */
    private String reselect;
    private boolean keepResults;
    private final WText summary = new WText("", TextFormat.Plain);
    private final WContainerWidget filters = new WContainerWidget();
    private final WText filterLabel = new WText("Show paths under ", TextFormat.Plain);
    private final WLineEdit filter = new WLineEdit();
    private final WCheckBox showNotThere = new WCheckBox("not there");
    private final WCheckBox showOnlyThere = new WCheckBox("only there");
    private final WCheckBox showDifferent = new WCheckBox("different");
    private final WContainerWidget byDirectory = new WContainerWidget();
    /** packages: make the hosts match the reference, for the rows shown */
    private final WContainerWidget packageActions = new WContainerWidget();
    private final WPushButton matchShown = new WPushButton("");
    private final WContainerWidget matrixBox = new WContainerWidget();
    private final WTable matrix = headed();
    private final WContainerWidget detail = new WContainerWidget();
    private final BusyButtons busy = new BusyButtons(this::notice);

    private List<String> clients = new ArrayList<String>();
    private String tag;
    /** the comparison running now (one a directory) and whether it was cancelled */
    private volatile GroupProgress running;
    private volatile boolean cancelled;
    /** the last comparison: its hosts (the reference first), their column labels, and its rows by key */
    private List<String> hosts = new ArrayList<String>();
    private final Map<String, String> labels = new LinkedHashMap<String, String>();
    private TreeMap<String, Row> rows = new TreeMap<String, Row>();
    /** a file comparison's results, one a directory; empty for packages */
    private List<GroupResult> fileGroups = new ArrayList<GroupResult>();
    private boolean comparingFiles = true;
    /** a package comparison's lists, by client */
    private Map<String, PackageList> packageLists = new LinkedHashMap<String, PackageList>();
    /** what's waiting for a second click to make hosts match: a package's key, or SHOWN for every row shown */
    private String confirmingMatch;
    private static final String SHOWN = "\u0000shown";
    private String selected;
    /** the detail's two sides and the host whose copy its actions use */
    private String leftHost;
    private String rightHost;
    private String actingHost;
    /** the path whose copy action is waiting for its second click */
    private String confirmingCopy;

    /** one path (or package) and how each host has it */
    private static class Row
    {
        final String key;
        /** host -> what its cell says */
        final Map<String, String> cells = new LinkedHashMap<String, String>();
        /** what its clients' differences are: not there, only there, different */
        final Set<String> kinds = new LinkedHashSet<String>();

        Row(String key)
        {
            this.key = key;
        }
    }

    /** what's done to the clients together: comparing them, their configuration, integrity, updates */
    private final eu.webtoolkit.jwt.WTabWidget tabs = new eu.webtoolkit.jwt.WTabWidget();

    /** its views, as the address names them (?tab=Group&view=Integrity) */
    private static final String[] VIEWS = { "Compare", "Configuration", "Integrity", "Updates and control" };

    @Override
    public void reportLocation()
    {
        located("view", VIEWS[Math.max(0, tabs.getCurrentIndex())]);
    }

    public WClientGroupPanel()
    {
        setMargin(10);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; font-size: 15px;");
        addWidget(heading);
        members.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; margin-top: 6px;");
        addWidget(members);
        tabs.setMargin(10, Side.Top);
        tabs.addStyleClass("capo-subtabs");
        WContainerWidget compareTab = new WContainerWidget();
        compareTab.setMargin(6, Side.Top);
        tabs.addTab(compareTab, "Compare", eu.webtoolkit.jwt.ContentLoading.Eager);
        tabs.addTab(new WGroupConfigurationPanel(this::allTicked, this::label), "Configuration", eu.webtoolkit.jwt.ContentLoading.Eager);
        tabs.addTab(new WGroupIntegrityPanel(this::allTicked, this::label), "Integrity", eu.webtoolkit.jwt.ContentLoading.Eager);
        tabs.addTab(new WGroupUpdatesPanel(this::allTicked, this::label), "Updates and control", eu.webtoolkit.jwt.ContentLoading.Eager);
        tabs.currentChanged().addListener(this, (Integer index) -> reportLocation());
        addWidget(tabs);

        WContainerWidget compareRow = new WContainerWidget();
        compareRow.addWidget(new WText("Compare with ", TextFormat.Plain));
        compareRow.addWidget(reference);
        what.addItem("files under");
        what.addItem("installed packages");
        what.setMargin(8, Side.Left);
        what.changed().addListener(this, () -> {
            paths.setHidden(what.getCurrentIndex() != 0);
            source.setHidden(what.getCurrentIndex() != 0);
        });
        compareRow.addWidget(what);
        paths.setMargin(6, Side.Left);
        paths.setPlaceholderText("/etc, /usr/lib/systemd");
        paths.setToolTip("One directory or file, or several separated by commas");
        paths.setAttributeValue("style", "width: 320px; display: inline-block;");
        paths.enterPressed().addListener(this, this::runComparison);
        compareRow.addWidget(paths);
        for (CompareService.Source each : List.of(CompareService.Source.live, CompareService.Source.scan, CompareService.Source.baseline))
        {
            source.addItem(each.label);
        }
        source.setMargin(6, Side.Left);
        source.setToolTip("now: read from each machine; last scan / baseline: what integrity has kept (no machine is read)");
        compareRow.addWidget(source);
        compareTab.addWidget(compareRow);
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(6, Side.Top);
        compareButton.addStyleClass("btn-primary");
        compareButton.clicked().addListener(this, this::runComparison);
        buttons.addWidget(compareButton);
        cancelButton.setMargin(6, Side.Left);
        cancelButton.setHidden(true);
        cancelButton.clicked().addListener(this, this::cancelComparison);
        buttons.addWidget(cancelButton);
        progressText.setInline(false);
        progressText.setAttributeValue("style", "margin-top: 6px; white-space: pre-wrap; font-family: monospace; font-size: 12px;" + MUTED);
        buttons.addWidget(progressText);
        compareTab.addWidget(buttons);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        compareTab.addWidget(message);
        compareTab.addWidget(questions);
        compareTab.addWidget(results);
        summary.setInline(false);
        summary.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        compareTab.addWidget(summary);

        //as Compare filters: by where, and by how they differ
        filters.setMargin(6, Side.Top);
        filters.addWidget(filterLabel);
        filter.setAttributeValue("style", "width: 240px; display: inline-block;");
        filter.enterPressed().addListener(this, this::showRows);
        filter.keyWentUp().addListener(this, () -> showRows());
        filters.addWidget(filter);
        for (WCheckBox show : List.of(showNotThere, showOnlyThere, showDifferent))
        {
            show.setChecked(true);
            show.setMargin(10, Side.Left);
            show.checked().addListener(this, this::showRows);
            show.unChecked().addListener(this, this::showRows);
            filters.addWidget(show);
        }
        showNotThere.setToolTip("Rows where a host hasn't what the reference has");
        showOnlyThere.setToolTip("Rows where a host has what the reference hasn't");
        showDifferent.setToolTip("Rows where a host has it, but not the same");
        byDirectory.setMargin(4, Side.Top);
        byDirectory.setAttributeValue("style", "font-size: 12px;");
        filters.addWidget(byDirectory);
        filters.setHidden(true);
        packageActions.setMargin(6, Side.Top);
        matchShown.setToolTip("Each host gets the reference's version of each package shown: installed, upgraded or downgraded to it, or removed where only the host has it - untick 'only there' to keep what they have that the reference hasn't");
        matchShown.clicked().addListener(this, () -> match(SHOWN, matchShown));
        packageActions.addWidget(matchShown);
        packageActions.setHidden(true);
        compareTab.addWidget(packageActions);
        //the filter sits on the table it filters
        compareTab.addWidget(filters);
        matrixBox.setAttributeValue("style", "max-height: 520px; overflow: auto; border: 1px solid #ddd; margin-top: 6px;");
        matrix.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; width: 100%;");
        matrixBox.addWidget(matrix);
        matrixBox.setHidden(true);
        compareTab.addWidget(matrixBox);
        detail.setMargin(10, Side.Top);
        compareTab.addWidget(detail);
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
    }

    /** a client as the page shows it: its hostname (its id when it has none, or shares it) */
    public String label(String clientID)
    {
        return nameOf(clientID);
    }

    /** the clients with a tag */
    public void setTag(String tag)
    {
        try
        {
            this.tag = tag;
            setClients(server().getReleaseService().clientsTagged(tag), "Clients tagged " + tag);
        }
        catch (Exception exception)
        {
            notice("Couldn't read the clients tagged " + tag + ": " + exception.getMessage());
        }
    }

    /** the clients aren't a tag's (the reference is then chosen by the first one's OS tag) */
    public void setTagless()
    {
        this.tag = null;
    }

    /** any clients: title says who they are */
    public void setClients(List<String> clients, String title)
    {
        if (busy.isBusy() == false)
        {
            this.clients = new ArrayList<String>(clients);
            rows.clear();
            fileGroups.clear();
            message.setText("");
            summary.setText("");
            filters.setHidden(true);
            matrixBox.setHidden(true);
            detail.clear();
        }
        heading.setText(title + " (" + clients.size() + ")");
        String view = requested("Group", "view");
        if (view != null && java.util.Arrays.asList(VIEWS).contains(view))
        {
            tabs.setCurrentIndex(java.util.Arrays.asList(VIEWS).indexOf(view));
        }
        showMembers();
        chooseReference();
    }

    private void showMembers()
    {
        ReleaseService releases = server().getReleaseService();
        members.clear();
        ticks.clear();
        //the client's id is a column only when asked for (User > Show client ids)
        boolean ids = showsClientIds();
        String[] headers = ids ? new String[] { "", "Host", "Client", "Tags", "Running", "Last update" } : new String[] { "", "Host", "Tags", "Running", "Last update" };
        for (int column = 0; column < headers.length; column++)
        {
            members.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            members.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 4px 10px; border-bottom: 2px solid #bbb; background: #f5f5f5; text-align: left;");
        }
        WCheckBox all = new WCheckBox();
        all.setChecked(true);
        all.setToolTip("Tick or untick them all");
        all.changed().addListener(this, () -> ticks.values().forEach(tick -> tick.setChecked(all.isChecked())));
        members.getElementAt(0, 0).clear();
        members.getElementAt(0, 0).addWidget(all);
        int row = 1;
        for (String clientID : clients)
        {
            String tags = "";
            String runs = "";
            String updated = "";
            try
            {
                tags = String.join(", ", releases.getTags(clientID));
                Element update = releases.getLastUpdate(clientID);
                runs = update == null ? "" : update.getAttribute("running");
                updated = update == null ? "" : when(update.getAttribute("time")) + " - " + update.getAttribute("result");
            }
            catch (Exception exception)
            {
                updated = "(couldn't read: " + exception.getMessage() + ")";
            }
            WCheckBox tick = new WCheckBox();
            tick.setChecked(true);
            ticks.put(clientID, tick);
            String background = row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            String hostname = releases.getHostname(clientID);
            String[] cells = ids ? new String[] { "", hostname.isEmpty() ? clientID : hostname, clientID, tags, runs, updated } : new String[] { "", hostname.isEmpty() ? clientID : hostname, tags, runs, updated };
            int tagColumn = ids ? 3 : 2;
            for (int column = 0; column < cells.length; column++)
            {
                WTableCell cell = members.getElementAt(row, column);
                if (column == 0)
                {
                    cell.addWidget(tick);
                }
                else
                {
                    WText text = new WText(cells[column], TextFormat.Plain);
                    if (column == tagColumn && (", " + cells[column] + ",").contains(", " + CLEAN + ","))
                    {
                        text.setToolTip("A clean copy: the reference the others are compared with, by default");
                    }
                    cell.addWidget(text);
                }
                cell.setAttributeValue("style", "padding: 3px 10px; border-bottom: 1px solid #eee; background: " + background + ";" + (column == 1 ? " font-weight: bold;" : ""));
            }
            row++;
        }
    }

    private String when(String millis)
    {
        try
        {
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(Long.parseLong(millis)));
        }
        catch (NumberFormatException notANumber)
        {
            return millis;
        }
    }

    /**
     * every client can be the reference; the first choice is a clean copy sharing the group's tag (or, for clients
     * picked, an OS tag of the first of them), else a clean one, else the first client
     */
    private void chooseReference()
    {
        ReleaseService releases = server().getReleaseService();
        String previous = reference.getCount() > 0 && reference.getCurrentIndex() >= 0 && reference.getCurrentIndex() < referenceClients.size() ? referenceClients.get(reference.getCurrentIndex()) : null;
        reference.clear();
        referenceClients.clear();
        String best = null;
        String anyClean = null;
        try
        {
            List<String> sharedTags = new ArrayList<String>();
            if (tag != null && tag.equals(CLEAN) == false)
            {
                sharedTags.add(tag);
            }
            else if (clients.isEmpty() == false)
            {
                sharedTags.addAll(releases.getOSTags(clients.get(0)));
            }
            for (String clientID : releases.listVisibleClients())
            {
                List<String> tags = releases.getTags(clientID);
                referenceClients.add(clientID);
                String label = label(clientID);
                reference.addItem(label + (label.contains(clientID) ? "" : " (" + nameOf(clientID) + ")") + (tags.contains(CLEAN) ? " - clean " + String.join(",", releases.getOSTags(clientID)) : ""));
                if (tags.contains(CLEAN))
                {
                    anyClean = anyClean == null ? clientID : anyClean;
                    if (best == null && tags.stream().anyMatch(sharedTags::contains))
                    {
                        best = clientID;
                    }
                }
            }
        }
        catch (Exception exception)
        {
            notice("Couldn't list the clients: " + exception.getMessage());
        }
        String chosen = previous != null && referenceClients.contains(previous) ? previous : best != null ? best : anyClean != null ? anyClean : clients.isEmpty() ? null : clients.get(0);
        reference.setCurrentIndex(chosen == null ? 0 : Math.max(0, referenceClients.indexOf(chosen)));
    }

    private String referenceClient()
    {
        int index = reference.getCurrentIndex();
        return index >= 0 && index < referenceClients.size() ? referenceClients.get(index) : null;
    }

    /** the ticked clients */
    public List<String> allTicked()
    {
        List<String> all = new ArrayList<String>();
        ticks.forEach((clientID, tick) -> {
            if (tick.isChecked())
            {
                all.add(clientID);
            }
        });
        return all;
    }

    private void notice(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #a94442;");
    }

    private void say(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #3c763d;");
    }

    // ===================================== comparing =====================================

    /** the directories asked for: comma separated */
    private List<String> pathsAsked()
    {
        List<String> asked = new ArrayList<String>();
        for (String each : paths.getText().split(","))
        {
            if (each.isBlank() == false && asked.contains(each.trim()) == false)
            {
                asked.add(each.trim());
            }
        }
        return asked;
    }

    private void runComparison()
    {
        if (busy.isBusy())
        {
            notice("Still comparing - wait for it, or Cancel it.");
            return;
        }
        message.setText("");
        if (keepResults == false)
        {
            results.clearLines();
            reselect = null;
        }
        keepResults = false;
        String referenceID = referenceClient();
        List<String> ticked = allTicked();
        ticked.remove(referenceID);
        if (referenceID == null || ticked.isEmpty())
        {
            notice("Tick at least one client other than the reference.");
            return;
        }
        cancelled = false;
        cancelButton.setText("Cancel");
        cancelButton.setDisabled(false);
        cancelButton.setHidden(false);
        if (what.getCurrentIndex() == 0)
        {
            CompareService.Source chosenSource = List.of(CompareService.Source.live, CompareService.Source.scan, CompareService.Source.baseline).get(source.getCurrentIndex());
            List<CompareService.Side> sides = new ArrayList<CompareService.Side>();
            try
            {
                for (String path : pathsAsked())
                {
                    sides.add(new CompareService.Side(referenceID, chosenSource, path));
                }
                if (sides.isEmpty())
                {
                    throw new IllegalArgumentException("Give a directory (or several, separated by commas)");
                }
            }
            catch (IllegalArgumentException badPath)
            {
                cancelButton.setHidden(true);
                notice(badPath.getMessage());
                return;
            }
            String[] doing = { "" };
            busy.run(compareButton, "Comparing", () -> {
                List<GroupResult> groups = new ArrayList<GroupResult>();
                for (CompareService.Side side : sides)
                {
                    if (cancelled)
                    {
                        throw new java.util.concurrent.CancellationException("Cancelled");
                    }
                    doing[0] = sides.size() == 1 ? "" : side.path + " (" + (groups.size() + 1) + " of " + sides.size() + ")";
                    running = new GroupProgress();
                    groups.add(server().getCompareService().compareGroup(side, ticked, running));
                }
                return groups;
            }, (List<GroupResult> groups) -> {
                comparisonOver();
                showFiles(referenceID, ticked, groups);
            }, this::comparisonFailed, () -> showProgress(doing[0], referenceID, ticked));
        }
        else
        {
            PackageService packages = server().getPackageService();
            busy.run(compareButton, "Reading package lists", () -> {
                Map<String, PackageList> lists = new LinkedHashMap<String, PackageList>();
                Map<String, String> failed = new LinkedHashMap<String, String>();
                for (String clientID : prepend(referenceID, ticked))
                {
                    if (cancelled)
                    {
                        throw new java.util.concurrent.CancellationException("Cancelled");
                    }
                    try
                    {
                        lists.put(clientID, packages.latestOrRead(clientID));
                    }
                    catch (Exception exception)
                    {
                        if (clientID.equals(referenceID))
                        {
                            throw exception;
                        }
                        failed.put(clientID, exception.getMessage() == null ? exception.toString() : exception.getMessage());
                    }
                }
                return new Object[] { lists, failed };
            }, (Object[] read) -> {
                comparisonOver();
                @SuppressWarnings("unchecked")
                Map<String, PackageList> lists = (Map<String, PackageList>) read[0];
                @SuppressWarnings("unchecked")
                Map<String, String> failed = (Map<String, String>) read[1];
                showPackages(referenceID, lists, failed);
            }, this::comparisonFailed, null);
        }
    }

    private List<String> prepend(String first, List<String> rest)
    {
        List<String> all = new ArrayList<String>();
        all.add(first);
        all.addAll(rest);
        return all;
    }

    private void cancelComparison()
    {
        cancelled = true;
        GroupProgress progress = running;
        if (progress != null)
        {
            progress.cancel();
        }
        cancelButton.setText("Cancelling...");
        cancelButton.setDisabled(true);
    }

    private void comparisonOver()
    {
        running = null;
        cancelButton.setHidden(true);
        progressText.setText("");
    }

    private void comparisonFailed(Exception exception)
    {
        comparisonOver();
        notice(exception instanceof java.util.concurrent.CancellationException ? "Cancelled." : "Couldn't compare: " + (exception.getMessage() == null ? exception.toString() : exception.getMessage()));
        if (exception instanceof java.util.concurrent.CancellationException == false)
        {
            CapoApplication.logger.log(Level.WARNING, "A group comparison failed", exception);
        }
    }

    private void showProgress(String doing, String referenceID, List<String> ticked)
    {
        GroupProgress progress = running;
        if (progress == null)
        {
            return;
        }
        StringBuilder text = new StringBuilder(doing.isEmpty() ? "" : doing + "\n");
        text.append(line(label(referenceID) + " (reference)", progress.left));
        for (String clientID : ticked)
        {
            CompareService.SideProgress side = progress.clients.get(clientID);
            text.append("\n").append(side == null ? label(clientID) + ": waiting" : line(label(clientID), side));
        }
        progressText.setText(text.toString());
    }

    private String line(String who, CompareService.SideProgress side)
    {
        String stage = side.stage.isEmpty() ? "waiting" : side.stage;
        return who + ": " + stage + (side.entries > 0 ? String.format(" - %,d paths", side.entries) : "") + (side.size > 0 ? String.format(", %,d of %,d bytes", side.fetched, side.size) : "");
    }

    private void setHosts(String referenceID, List<String> others)
    {
        hosts = prepend(referenceID, others);
        labels.clear();
        hosts.forEach(clientID -> labels.put(clientID, label(clientID)));
    }

    // ===================================== files =====================================

    private void showFiles(String referenceID, List<String> ticked, List<GroupResult> groups)
    {
        comparingFiles = true;
        fileGroups = groups;
        List<String> compared = new ArrayList<String>();
        for (String clientID : ticked)
        {
            if (groups.stream().anyMatch(group -> group.results.containsKey(clientID)))
            {
                compared.add(clientID);
            }
        }
        setHosts(referenceID, compared);
        rows = new TreeMap<String, Row>();
        StringBuilder text = new StringBuilder();
        for (GroupResult group : groups)
        {
            text.append(text.length() == 0 ? "" : "\n").append(group.reference.path).append(" (").append(group.reference.source.label).append(") compared with ").append(labels.get(referenceID)).append(":");
            group.results.forEach((clientID, result) -> text.append(String.format("  %s %,d the same, %,d differ;", labels.get(clientID), result.same, result.differences.size())));
            group.failed.forEach((clientID, why) -> text.append("  " + label(clientID) + " couldn't be read - " + why + ";"));
            for (Map.Entry<String, Map<String, Difference>> differing : group.rows.entrySet())
            {
                String absolute = group.reference.absolute(differing.getKey());
                Row row = new Row(absolute.isEmpty() ? group.reference.path : absolute);
                row.cells.put(referenceID, entryOf(referenceID, row.key) != null ? "there" : NOT_THERE_TEXT);
                for (String clientID : compared)
                {
                    Difference difference = differing.getValue().get(clientID);
                    String cell = group.results.containsKey(clientID) == false ? "(not read)" : difference == null ? "same" : difference.kind == Difference.Kind.onlyLeft ? NOT_THERE_TEXT : difference.kind == Difference.Kind.onlyRight ? ONLY_THERE_TEXT : String.join(", ", difference.attributes);
                    row.cells.put(clientID, cell);
                    if (difference != null)
                    {
                        row.kinds.add(difference.kind == Difference.Kind.onlyLeft ? NOT_THERE_TEXT : difference.kind == Difference.Kind.onlyRight ? ONLY_THERE_TEXT : "different");
                    }
                }
                rows.put(row.key, row);
            }
        }
        summary.setText(text.toString() + String.format("\n%,d paths differ on at least one host.", rows.size()));
        filterLabel.setText("Show paths under ");
        filter.setPlaceholderText("(e.g. /etc/ssh)");
        selected = reselect != null && rows.containsKey(reselect) ? reselect : null;
        reselect = null;
        showRows();
    }

    /** the comparison of the directory a path is in */
    private GroupResult groupFor(String absolute)
    {
        GroupResult best = null;
        for (GroupResult group : fileGroups)
        {
            String root = group.reference.path;
            if (absolute.equals(root) || root.equals("/") || absolute.startsWith(root + "/"))
            {
                if (best == null || root.length() > best.reference.path.length())
                {
                    best = group;
                }
            }
        }
        return best;
    }

    private String relative(GroupResult group, String absolute)
    {
        return group.reference.path.equals("/") ? absolute : absolute.substring(group.reference.path.length());
    }

    /** a host's entry for a path in the last comparison; null when it hasn't it */
    private ScanEntry entryOf(String host, String absolute)
    {
        GroupResult group = groupFor(absolute);
        if (group == null)
        {
            return null;
        }
        if (host.equals(group.reference.clientID))
        {
            Result any = group.results.values().stream().findFirst().orElse(null);
            return any == null ? null : any.leftEntry(relative(group, absolute));
        }
        Result result = group.results.get(host);
        return result == null ? null : result.rightEntry(relative(group, absolute));
    }

    /** a host's text for a path (read from it when first wanted, if it's live); null when there's none */
    private byte[] contentOf(String host, String absolute)
    {
        GroupResult group = groupFor(absolute);
        if (group == null)
        {
            return null;
        }
        if (host.equals(group.reference.clientID))
        {
            Result any = group.results.values().stream().findFirst().orElse(null);
            return any == null ? null : any.leftContent(relative(group, absolute));
        }
        Result result = group.results.get(host);
        return result == null ? null : result.rightContent(relative(group, absolute));
    }

    // ===================================== packages =====================================

    private void showPackages(String referenceID, Map<String, PackageList> lists, Map<String, String> failed)
    {
        comparingFiles = false;
        fileGroups = new ArrayList<GroupResult>();
        packageLists = lists;
        confirmingMatch = null;
        PackageList referenceList = lists.get(referenceID);
        List<PackageList> others = new ArrayList<PackageList>();
        lists.forEach((clientID, list) -> {
            if (clientID.equals(referenceID) == false)
            {
                others.add(list);
            }
        });
        List<String> compared = new ArrayList<String>();
        others.forEach(list -> compared.add(list.clientID));
        setHosts(referenceID, compared);
        TreeMap<String, Map<String, PackageDifference>> differing = server().getPackageService().compareGroup(referenceList, others);
        Map<String, List<InstalledPackage>> referenceByKey = referenceList.byKey();
        rows = new TreeMap<String, Row>();
        for (Map.Entry<String, Map<String, PackageDifference>> each : differing.entrySet())
        {
            Row row = new Row(each.getKey());
            row.cells.put(referenceID, referenceByKey.containsKey(each.getKey()) ? versions(referenceByKey.get(each.getKey())) : NOT_THERE_TEXT);
            for (String clientID : compared)
            {
                PackageDifference difference = each.getValue().get(clientID);
                row.cells.put(clientID, difference == null ? "same" : difference.kind == PackageDifference.Kind.onlyLeft ? NOT_THERE_TEXT : versions(difference.right));
                if (difference != null)
                {
                    row.kinds.add(difference.kind == PackageDifference.Kind.onlyLeft ? NOT_THERE_TEXT : difference.kind == PackageDifference.Kind.onlyRight ? ONLY_THERE_TEXT : "different");
                }
            }
            rows.put(row.key, row);
        }
        long common = referenceByKey.keySet().stream().filter(key -> differing.containsKey(key) == false).count();
        StringBuilder text = new StringBuilder("Installed packages compared with " + labels.get(referenceID) + "'s (" + referenceByKey.size() + "):");
        for (PackageList list : others)
        {
            long differ = differing.values().stream().filter(row -> row.containsKey(list.clientID)).count();
            text.append(String.format("  %s %,d packages, %,d differ;", labels.get(list.clientID), list.packages.size(), differ));
        }
        failed.forEach((clientID, why) -> text.append("  " + label(clientID) + " couldn't be read - " + why + ";"));
        text.append(String.format("\n%,d of the reference's packages are the same on every host; %,d differ somewhere.", common, differing.size()));
        summary.setText(text.toString());
        filterLabel.setText("Show packages containing ");
        filter.setPlaceholderText("(e.g. kernel)");
        selected = reselect != null && rows.containsKey(reselect) ? reselect : null;
        reselect = null;
        showRows();
    }

    private String versions(List<InstalledPackage> packages)
    {
        if (packages == null || packages.isEmpty())
        {
            return NOT_THERE_TEXT;
        }
        List<String> versions = new ArrayList<String>();
        packages.forEach(installed -> versions.add(installed.evr()));
        return String.join(" ", versions);
    }

    // ===================================== the rows =====================================

    private boolean shown(Row row)
    {
        String wanted = filter.getText().trim();
        if (wanted.isEmpty() == false)
        {
            if (comparingFiles)
            {
                String under = wanted.endsWith("/") && wanted.length() > 1 ? wanted.substring(0, wanted.length() - 1) : wanted;
                if (row.key.equals(under) == false && row.key.startsWith(under.endsWith("/") ? under : under + "/") == false)
                {
                    return false;
                }
            }
            else if (row.key.toLowerCase().contains(wanted.toLowerCase()) == false)
            {
                return false;
            }
        }
        return (row.kinds.contains(NOT_THERE_TEXT) && showNotThere.isChecked()) || (row.kinds.contains(ONLY_THERE_TEXT) && showOnlyThere.isChecked()) || (row.kinds.contains("different") && showDifferent.isChecked());
    }

    /** a row's color, as a diff's: all not there, all only there, or changed */
    private String background(Row row)
    {
        if (row.kinds.size() == 1 && row.kinds.contains(NOT_THERE_TEXT))
        {
            return NOT_THERE;
        }
        if (row.kinds.size() == 1 && row.kinds.contains(ONLY_THERE_TEXT))
        {
            return ONLY_THERE;
        }
        return DIFFERENT;
    }

    private void showRows()
    {
        boolean any = rows.isEmpty() == false;
        filters.setHidden(any == false);
        packageActions.setHidden(any == false || comparingFiles);
        matrixBox.setHidden(any == false);
        matrix.clear();
        byDirectory.clear();
        if (any == false)
        {
            detail.clear();
            return;
        }
        List<Row> matching = new ArrayList<Row>();
        Map<String, Integer> directories = new TreeMap<String, Integer>();
        for (Row row : rows.values())
        {
            if (shown(row))
            {
                matching.add(row);
                if (comparingFiles)
                {
                    String[] parts = row.key.split("/");
                    directories.merge(parts.length > 3 ? "/" + parts[1] + "/" + parts[2] : parts.length > 2 ? "/" + parts[1] : "/", 1, Integer::sum);
                }
            }
        }
        if (comparingFiles == false)
        {
            boolean confirming = SHOWN.equals(confirmingMatch);
            matchShown.setText(confirming ? "Really " + planSummary(plans(keysOf(matching))) + "?" : "Make the hosts match the reference for the " + String.format("%,d", matching.size()) + " packages shown");
            if (confirming)
            {
                matchShown.addStyleClass("btn-danger");
            }
            else
            {
                matchShown.removeStyleClass("btn-danger");
            }
        }
        if (comparingFiles && directories.size() > 1)
        {
            byDirectory.addWidget(new WText("By directory: ", TextFormat.Plain));
            directories.entrySet().stream().sorted((first, second) -> second.getValue() - first.getValue()).limit(16).forEach(entry -> {
                WText chip = new WText(entry.getKey() + " " + String.format("%,d", entry.getValue()), TextFormat.Plain);
                chip.setAttributeValue("style", "display: inline-block; border: 1px solid #ccc; border-radius: 10px; padding: 0 8px; margin: 2px; cursor: pointer; color: #0b62a4;");
                chip.clicked().addListener(this, () -> {
                    filter.setText(entry.getKey());
                    showRows();
                });
                byDirectory.addWidget(chip);
            });
        }
        List<String> headers = new ArrayList<String>();
        headers.add(comparingFiles ? "Path" : "Package");
        for (String host : hosts)
        {
            headers.add(labels.get(host) + (host.equals(hosts.get(0)) ? " (reference)" : ""));
        }
        for (int column = 0; column < headers.size(); column++)
        {
            WText header = new WText(headers.get(column), TextFormat.Plain);
            if (column > 0)
            {
                header.setToolTip(hosts.get(column - 1));
            }
            matrix.getElementAt(0, column).addWidget(header);
            matrix.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; white-space: nowrap;");
        }
        if ((selected == null || rows.containsKey(selected) == false) && matching.isEmpty() == false)
        {
            selected = matching.get(0).key;
        }
        int rowIndex = 1;
        for (Row row : matching.subList(0, Math.min(matching.size(), MAXIMUM_ROWS)))
        {
            String background = row.key.equals(selected) ? SELECTED : background(row);
            List<String> cells = new ArrayList<String>();
            cells.add(row.key);
            hosts.forEach(host -> cells.add(row.cells.getOrDefault(host, "")));
            for (int column = 0; column < cells.size(); column++)
            {
                WTableCell cell = matrix.getElementAt(rowIndex, column);
                cell.addWidget(new WText(cells.get(column), TextFormat.Plain));
                String value = cells.get(column);
                String color = column == 0 ? "" : value.equals("same") || value.equals("there") ? " color: #8a949e;" : value.equals(NOT_THERE_TEXT) ? " color: #a94442; font-weight: bold;" : value.equals(ONLY_THERE_TEXT) ? " color: #3c763d; font-weight: bold;" : " color: #8a6d3b;";
                cell.setAttributeValue("style", "padding: 3px 8px; cursor: pointer; border-bottom: 1px solid #fff; background: " + background + ";" + color + (column == 0 ? " white-space: nowrap; font-family: monospace;" : " white-space: nowrap;"));
                cell.clicked().addListener(this, () -> {
                    selected = row.key;
                    leftHost = null;
                    rightHost = null;
                    confirmingCopy = null;
                    confirmingMatch = null;
                    showRows();
                });
            }
            rowIndex++;
        }
        if (matching.size() > MAXIMUM_ROWS)
        {
            WTableCell more = matrix.getElementAt(rowIndex, 0);
            more.setColumnSpan(headers.size());
            more.addWidget(new WText(String.format("... and %,d more - narrow them with the filters", matching.size() - MAXIMUM_ROWS), TextFormat.Plain));
            more.setAttributeValue("style", "padding: 4px 8px;" + MUTED);
        }
        else if (matching.isEmpty())
        {
            WTableCell none = matrix.getElementAt(rowIndex, 0);
            none.setColumnSpan(headers.size());
            none.addWidget(new WText("None shown - the filters leave nothing", TextFormat.Plain));
            none.setAttributeValue("style", "padding: 4px 8px;" + MUTED);
        }
        showDetail();
    }

    // ===================================== the detail =====================================

    private void showDetail()
    {
        detail.clear();
        Row row = selected == null ? null : rows.get(selected);
        if (row == null)
        {
            return;
        }
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "border: 1px solid #ddd; padding: 10px 14px;");
        WText title = new WText(row.key, TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-family: monospace; font-weight: bold; font-size: 15px; word-break: break-all;");
        box.addWidget(title);
        //the two sides: the reference and the first host that differs, at first
        if (leftHost == null || hosts.contains(leftHost) == false)
        {
            leftHost = hosts.get(0);
        }
        if (rightHost == null || hosts.contains(rightHost) == false)
        {
            rightHost = hosts.stream().skip(1).filter(host -> "same".equals(row.cells.get(host)) == false).findFirst().orElse(hosts.size() > 1 ? hosts.get(1) : hosts.get(0));
        }
        if (comparingFiles)
        {
            box.addWidget(actions(row));
        }
        WContainerWidget choose = new WContainerWidget();
        choose.setMargin(10, Side.Top);
        choose.addWidget(new WText(comparingFiles ? "Diff " : "Versions - ", TextFormat.Plain));
        if (comparingFiles)
        {
            choose.addWidget(hostChooser(leftHost, host -> {
                leftHost = host;
                confirmingCopy = null;
                showDetail();
            }));
            choose.addWidget(new WText("  \u21c4  ", TextFormat.Plain));
            choose.addWidget(hostChooser(rightHost, host -> {
                rightHost = host;
                confirmingCopy = null;
                showDetail();
            }));
        }
        box.addWidget(choose);
        if (comparingFiles)
        {
            box.addWidget(new WEntryDiff(labels.get(leftHost), entryOf(leftHost, row.key), contentOf(leftHost, row.key), labels.get(rightHost), entryOf(rightHost, row.key), contentOf(rightHost, row.key)));
        }
        else
        {
            box.addWidget(packageVersions(row));
            boolean differsSomewhere = row.kinds.isEmpty() == false;
            if (differsSomewhere)
            {
                boolean confirming = row.key.equals(confirmingMatch);
                WPushButton matchOne = small("", "Each host that differs gets the reference's version of " + row.key + " (or it's removed where only the host has it)");
                matchOne.setText(confirming ? "Really " + planSummary(plans(List.of(row.key))) + "?" : "Make the hosts match the reference for " + row.key);
                if (confirming)
                {
                    matchOne.addStyleClass("btn-danger");
                }
                matchOne.setMargin(0, Side.Left);
                matchOne.setMargin(8, Side.Top);
                matchOne.clicked().addListener(this, () -> match(row.key, matchOne));
                box.addWidget(matchOne);
            }
        }
        detail.addWidget(box);
    }

    // ===================================== making packages match =====================================

    private List<String> keysOf(List<Row> shownRows)
    {
        List<String> keys = new ArrayList<String>();
        shownRows.forEach(row -> keys.add(row.key));
        return keys;
    }

    /** each host's plan to match the reference for these packages (only those it differs on); empty plans left out */
    private List<PackageService.PackagePlan> plans(java.util.Collection<String> keys)
    {
        List<PackageService.PackagePlan> plans = new ArrayList<PackageService.PackagePlan>();
        PackageList referenceList = packageLists.get(hosts.get(0));
        for (String host : hosts.subList(1, hosts.size()))
        {
            List<String> differing = new ArrayList<String>();
            for (String key : keys)
            {
                Row row = rows.get(key);
                if (row != null && "same".equals(row.cells.get(host)) == false)
                {
                    differing.add(key);
                }
            }
            if (differing.isEmpty() || packageLists.containsKey(host) == false)
            {
                continue;
            }
            PackageService.PackagePlan plan = server().getPackageService().plan(referenceList, packageLists.get(host), differing);
            if (plan.isEmpty() == false)
            {
                plans.add(plan);
            }
        }
        return plans;
    }

    /** "on GPU install 2, upgrade 3, remove 1; on ..." */
    private String planSummary(List<PackageService.PackagePlan> plans)
    {
        if (plans.isEmpty())
        {
            return "change nothing (each host already matches)";
        }
        List<String> parts = new ArrayList<String>();
        for (PackageService.PackagePlan plan : plans)
        {
            List<String> counts = new ArrayList<String>();
            if (plan.install.isEmpty() == false) counts.add("install " + plan.install.size());
            if (plan.upgrade.isEmpty() == false) counts.add("upgrade " + plan.upgrade.size());
            if (plan.downgrade.isEmpty() == false) counts.add("downgrade " + plan.downgrade.size());
            if (plan.remove.isEmpty() == false) counts.add("remove " + plan.remove.size());
            parts.add("on " + label(plan.target) + " " + String.join(", ", counts));
        }
        return String.join("; ", parts);
    }

    /** first click: says what it'll do; second: each host's change runs, at once, followed until all are done */
    private void match(String what, WPushButton button)
    {
        if (busy.isBusy())
        {
            notice("Something's still running - wait for it.");
            return;
        }
        if (what.equals(confirmingMatch) == false)
        {
            confirmingMatch = what;
            showRows();
            return;
        }
        confirmingMatch = null;
        List<Row> shownRows = new ArrayList<Row>();
        rows.values().forEach(row -> {
            if (shown(row))
            {
                shownRows.add(row);
            }
        });
        List<PackageService.PackagePlan> plans = plans(SHOWN.equals(what) ? keysOf(shownRows) : List.of(what));
        if (plans.isEmpty())
        {
            say("Nothing to change - each host already matches.");
            showRows();
            return;
        }
        Map<String, PackageService.PackageJob> jobs = new LinkedHashMap<String, PackageService.PackageJob>();
        List<String> lines = new ArrayList<String>();
        for (PackageService.PackagePlan plan : plans)
        {
            try
            {
                PackageService.PackageJob job = server().getPackageService().apply(plan, false);
                job.questions = questions;
                jobs.put(plan.target, job);
            }
            catch (Exception exception)
            {
                lines.add(label(plan.target) + ": couldn't start - " + exception.getMessage());
            }
        }
        CapoApplication.logger.log(Level.INFO, "Packages made to match " + hosts.get(0) + " from the web pages on " + String.join(", ", jobs.keySet()) + ": " + planSummary(plans));
        busy.run(button, "Changing packages", () -> {
            while (jobs.values().stream().anyMatch(job -> job.running))
            {
                Thread.sleep(1000);
            }
            return jobs;
        }, done -> {
            message.setText("");
            results.clearLines();
            lines.forEach(line -> results.add(false, line.substring(0, line.indexOf(':')), "", line));
            jobs.forEach((host, job) -> results.add(job.failed == false, label(host), job.summary.length() > 80 ? job.summary.substring(0, 80) + "..." : job.summary, job.output.length() > 4000 ? job.output.substring(job.output.length() - 4000) : job.output));
            compareAgain(SHOWN.equals(what) ? null : what);
        }, exception -> notice("Couldn't: " + exception.getMessage()), () -> {
            List<String> progress = new ArrayList<String>(lines);
            jobs.forEach((host, job) -> {
                String[] output = job.output.strip().split("\n");
                progress.add(label(host) + ": " + (job.running ? "changing - " + output[output.length - 1] : (job.failed ? "FAILED - " : "") + job.summary));
            });
            message.setText(String.join("\n", progress));
            message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #31708f;");
        });
    }

    private WComboBox hostChooser(String chosen, java.util.function.Consumer<String> picked)
    {
        WComboBox chooser = new WComboBox();
        hosts.forEach(host -> chooser.addItem(labels.get(host) + (host.equals(hosts.get(0)) ? " (reference)" : "")));
        chooser.setCurrentIndex(Math.max(0, hosts.indexOf(chosen)));
        chooser.changed().addListener(this, () -> picked.accept(hosts.get(chooser.getCurrentIndex())));
        return chooser;
    }

    /** every host's version of a package, the reference's first */
    private WTable packageVersions(Row row)
    {
        WTable table = new WTable();
        table.addStyleClass("capo-keyvalue");
        table.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; margin-top: 8px;");
        int index = 0;
        for (String host : hosts)
        {
            String value = row.cells.get(host);
            if ("same".equals(value))
            {
                value = row.cells.get(hosts.get(0)) + " (as the reference)";
            }
            table.getElementAt(index, 0).addWidget(new WText(labels.get(host) + (index == 0 ? " (reference)" : ""), TextFormat.Plain));
            table.getElementAt(index, 1).addWidget(new WText(value, TextFormat.Plain));
            table.getElementAt(index, 0).setAttributeValue("style", "padding: 2px 12px 2px 0; font-weight: bold; white-space: nowrap;");
            table.getElementAt(index, 1).setAttributeValue("style", "padding: 2px 0; font-family: monospace;");
            index++;
        }
        return table;
    }

    /**
     * what's done with one host's copy of the path: add it to the configuration library (to manage it - on that host, a
     * tag's clients or every client), keep it as that host's client copy, or copy it to the other hosts that differ
     */
    private WContainerWidget actions(Row row)
    {
        WContainerWidget actions = new WContainerWidget();
        actions.setAttributeValue("style", "margin-top: 8px; padding: 8px 10px; background: #f8f9fa; border: 1px solid #e3e6ea;");
        if (actingHost == null || hosts.contains(actingHost) == false)
        {
            actingHost = hosts.get(0);
        }
        String host = actingHost;
        ScanEntry entry = entryOf(host, row.key);
        WContainerWidget bar = new WContainerWidget();
        bar.addWidget(new WText("Take ", TextFormat.Plain));
        bar.addWidget(hostChooser(host, picked -> {
            actingHost = picked;
            confirmingCopy = null;
            showDetail();
        }));
        bar.addWidget(new WText("'s copy: ", TextFormat.Plain));
        actions.addWidget(bar);
        boolean file = entry != null && "file".equals(entry.type);
        if (file == false)
        {
            bar.addWidget(new WText(entry == null ? "it hasn't " + row.key + " - pick a host that has it" : "it's a " + entry.type + " - only files are added, kept or copied", TextFormat.Plain));
            return actions;
        }
        WText feedback = new WText("", TextFormat.Plain);
        feedback.setInline(false);
        WContainerWidget libraryForm = new WContainerWidget();
        WPushButton library = small("Add to library\u2026", "Keep this host's " + row.key + " in the configuration library, with a copy rule for this host, a tag's clients or every client");
        library.clicked().addListener(this, () -> {
            libraryForm.clear();
            libraryForm.addWidget(new WAddToLibraryForm(host, row.key));
        });
        bar.addWidget(library);
        WPushButton keep = small("Keep a client copy", "Keep " + row.key + " in the repository as " + host + "'s, versioned, to push back to it");
        keep.clicked().addListener(this, () -> act(feedback, () -> {
            ResourceDescriptor clientNode = CapoApplication.getDataManager().getResourceDescriptor(null, "repo:/clients/" + host);
            ResourceDescriptor stored = server().getOnDemandService().importFile(host, row.key, clientNode, TIMEOUT);
            return "Kept as " + stored.getResourceURI().getResourceURIString();
        }));
        bar.addWidget(keep);
        //the hosts whose copy isn't the same as this one's
        List<String> targets = new ArrayList<String>();
        for (String other : hosts)
        {
            ScanEntry theirs = entryOf(other, row.key);
            if (other.equals(host) == false && (theirs == null || entry.sha256.isEmpty() || entry.sha256.equals(theirs.sha256) == false || entry.mode.equals(theirs.mode) == false))
            {
                targets.add(other);
            }
        }
        if (targets.isEmpty() == false)
        {
            List<String> names = new ArrayList<String>();
            targets.forEach(target -> names.add(labels.get(target)));
            boolean confirming = row.key.equals(confirmingCopy);
            WPushButton copy = small(confirming ? "Really write it on " + String.join(", ", names) + "?" : "Copy to the " + targets.size() + " that differ", "Write what " + labels.get(host) + " has now at " + row.key + " on " + String.join(", ", names) + " (each keeps its old copy; where its policy allows)");
            if (confirming)
            {
                copy.addStyleClass("btn-danger");
            }
            copy.clicked().addListener(this, () -> {
                if (row.key.equals(confirmingCopy) == false)
                {
                    confirmingCopy = row.key;
                    showDetail();
                    return;
                }
                confirmingCopy = null;
                copyTo(host, row.key, targets, copy);
            });
            bar.addWidget(copy);
        }
        actions.addWidget(feedback);
        actions.addWidget(libraryForm);
        return actions;
    }

    /** writes the host's file on each target, one after another, saying how each went */
    private void copyTo(String host, String path, List<String> targets, WPushButton button)
    {
        CapoApplication.logger.log(Level.INFO, "Copying " + host + ":" + path + " to " + String.join(", ", targets) + " from the web pages");
        busy.run(button, "Copying", () -> {
            List<Object[]> done = new ArrayList<Object[]>();
            for (String target : targets)
            {
                try
                {
                    done.add(new Object[] { true, target, server().getCompareService().copy(host, path, target, TIMEOUT) });
                }
                catch (Exception exception)
                {
                    done.add(new Object[] { false, target, "Couldn't copy it: " + exception.getMessage() });
                }
            }
            return done;
        }, (List<Object[]> done) -> {
            message.setText("");
            results.clearLines();
            done.forEach(each -> results.add((Boolean) each[0], label((String) each[1]), path, (String) each[2]));
            compareAgain(path);
        }, exception -> notice("Couldn't copy: " + exception.getMessage()));
    }

    /** after a change: the same comparison again, the change's results kept and this row opened again */
    private void compareAgain(String key)
    {
        reselect = key;
        keepResults = true;
        runComparison();
    }

    private void act(WText feedback, java.util.concurrent.Callable<String> action)
    {
        try
        {
            String said = action.call();
            logOutcome("", said, null);
            feedback.setText(said);
            feedback.setAttributeValue("style", "color: #3c763d; font-weight: bold; white-space: pre-wrap; margin-top: 4px;");
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Group action failed", exception);
            logOutcome("", null, exception);
            feedback.setText("Couldn't: " + exception.getMessage());
            feedback.setAttributeValue("style", "color: #a94442; font-weight: bold; white-space: pre-wrap; margin-top: 4px;");
        }
    }

    private WPushButton small(String label, String toolTip)
    {
        WPushButton button = new WPushButton(label);
        button.setToolTip(toolTip);
        button.setMargin(6, Side.Left);
        return button;
    }
}
