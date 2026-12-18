package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.compare.CompareService;
import com.delcyon.capo.compare.CompareService.Difference;
import com.delcyon.capo.compare.CompareService.GroupProgress;
import com.delcyon.capo.compare.CompareService.GroupResult;
import com.delcyon.capo.integrity.ScanEntry;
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
 * Several clients at once - a tag's, from the tree's by-tag node: who they are (hostname, tags, release), and each
 * compared with one reference client (a clean copy, by default), files or packages, one column a client.
 */
public class WClientGroupPanel extends WContainerWidget
{
    /** the tag clients are given to make them a reference for the others */
    public static final String CLEAN = "clean";
    /** the most rows a comparison shows (the filter narrows them) */
    private static final int MAXIMUM_ROWS = 400;
    private static final String MUTED = " color: #6c757d;";

    private final WText heading = new WText("", TextFormat.Plain);
    private final WTable members = new WTable();
    private final Map<String, WCheckBox> ticks = new LinkedHashMap<String, WCheckBox>();
    private final WComboBox reference = new WComboBox();
    private final List<String> referenceClients = new ArrayList<String>();
    private final WComboBox what = new WComboBox();
    private final WLineEdit path = new WLineEdit("/etc");
    private final WComboBox source = new WComboBox();
    private final WPushButton compareButton = new WPushButton("Compare the ticked clients");
    private final WPushButton cancelButton = new WPushButton("Cancel");
    private final WText progressText = new WText("", TextFormat.Plain);
    private final WText message = new WText("", TextFormat.Plain);
    private final WText summary = new WText("", TextFormat.Plain);
    private final WContainerWidget filters = new WContainerWidget();
    private final WLineEdit filter = new WLineEdit();
    private final WContainerWidget matrixBox = new WContainerWidget();
    private final WTable matrix = new WTable();
    private final WContainerWidget detail = new WContainerWidget();
    private final BusyButtons busy = new BusyButtons(this::notice);

    private List<String> clients = new ArrayList<String>();
    private String tag;
    private GroupProgress running;
    /** the last comparison's rows: key -> client -> how it differs */
    private TreeMap<String, Map<String, String>> rows = new TreeMap<String, Map<String, String>>();
    /** key -> client -> what it has there (for the detail) */
    private Map<String, Map<String, String>> details = new LinkedHashMap<String, Map<String, String>>();
    private List<String> compared = new ArrayList<String>();
    private String referenceCompared = "";
    private String selected;
    /** what the rows are: Path or Package */
    private String keyHeader = "Path";

    public WClientGroupPanel()
    {
        setMargin(10);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; font-size: 15px;");
        addWidget(heading);
        members.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; margin-top: 6px;");
        addWidget(members);
        //what's done with the ticked clients: compared with a reference, or updated and controlled together
        eu.webtoolkit.jwt.WTabWidget tabs = new eu.webtoolkit.jwt.WTabWidget();
        tabs.setMargin(10, Side.Top);
        WContainerWidget compareTab = new WContainerWidget();
        compareTab.setMargin(6, Side.Top);
        tabs.addTab(compareTab, "Compare", eu.webtoolkit.jwt.ContentLoading.Eager);
        tabs.addTab(new WGroupUpdatesPanel(this::allTicked), "Updates and control", eu.webtoolkit.jwt.ContentLoading.Eager);
        addWidget(tabs);

        WContainerWidget compareRow = new WContainerWidget();
        compareRow.setMargin(12, Side.Top);
        compareRow.addWidget(new WText("Compare with ", TextFormat.Plain));
        compareRow.addWidget(reference);
        what.addItem("files at");
        what.addItem("installed packages");
        what.setMargin(8, Side.Left);
        what.changed().addListener(this, () -> {
            path.setHidden(what.getCurrentIndex() != 0);
            source.setHidden(what.getCurrentIndex() != 0);
        });
        compareRow.addWidget(what);
        path.setMargin(6, Side.Left);
        path.setAttributeValue("style", "width: 220px; display: inline-block;");
        path.enterPressed().addListener(this, this::runComparison);
        compareRow.addWidget(path);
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
        summary.setInline(false);
        summary.setAttributeValue("style", "margin-top: 8px; white-space: pre-wrap;");
        compareTab.addWidget(summary);
        filters.setMargin(6, Side.Top);
        filters.addWidget(new WText("Show only rows containing ", TextFormat.Plain));
        filter.setAttributeValue("style", "width: 240px; display: inline-block;");
        filter.enterPressed().addListener(this, this::showRows);
        filter.keyWentUp().addListener(this, () -> showRows());
        filters.addWidget(filter);
        filters.setHidden(true);
        compareTab.addWidget(filters);
        matrixBox.setAttributeValue("style", "max-height: 560px; overflow: auto; border: 1px solid #ddd; margin-top: 6px;");
        matrix.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; width: 100%;");
        matrixBox.addWidget(matrix);
        matrixBox.setHidden(true);
        compareTab.addWidget(matrixBox);
        detail.setMargin(8, Side.Top);
        compareTab.addWidget(detail);
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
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

    /** any clients: heading says who they are */
    public void setClients(List<String> clients, String title)
    {
        if (busy.isBusy() == false)
        {
            this.clients = new ArrayList<String>(clients);
            rows.clear();
            details.clear();
            compared.clear();
            message.setText("");
            summary.setText("");
            filters.setHidden(true);
            matrixBox.setHidden(true);
            detail.clear();
        }
        heading.setText(title + " (" + clients.size() + ")");
        showMembers();
        chooseReference();
    }

    private void showMembers()
    {
        ReleaseService releases = server().getReleaseService();
        members.clear();
        ticks.clear();
        String[] headers = { "", "Client", "Hostname", "Tags", "Running", "Last update" };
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
            String hostname = releases.getHostname(clientID);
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
            String[] cells = { "", clientID, hostname, tags, runs, updated };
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
                    if (column == 3 && (", " + cells[column] + ",").contains(", " + CLEAN + ","))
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
     * every client can be the reference; the first choice is a clean copy sharing the group's tag (or, for any clients,
     * an OS tag of the first of them), else a clean one, else the first client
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
            for (String clientID : releases.listClients())
            {
                List<String> tags = releases.getTags(clientID);
                referenceClients.add(clientID);
                String hostname = releases.getHostname(clientID);
                reference.addItem(clientID + (hostname.isEmpty() ? "" : " (" + hostname + ")") + (tags.contains(CLEAN) ? " - clean" + (tags.isEmpty() ? "" : " " + String.join(",", releases.getOSTags(clientID))) : ""));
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
        reference.setCurrentIndex(chosen == null ? 0 : referenceClients.indexOf(chosen));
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

    /** the ticked clients, less the reference */
    private List<String> tickedClients(String referenceID)
    {
        List<String> ticked = new ArrayList<String>();
        ticks.forEach((clientID, tick) -> {
            if (tick.isChecked() && clientID.equals(referenceID) == false)
            {
                ticked.add(clientID);
            }
        });
        return ticked;
    }

    private void notice(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #a94442;");
    }

    private void runComparison()
    {
        if (busy.isBusy())
        {
            notice("Still comparing - wait for it, or Cancel it.");
            return;
        }
        message.setText("");
        String referenceID = referenceClient();
        List<String> ticked = tickedClients(referenceID);
        if (referenceID == null || ticked.isEmpty())
        {
            notice("Tick at least one client other than the reference.");
            return;
        }
        GroupProgress progress = new GroupProgress();
        running = progress;
        cancelButton.setText("Cancel");
        cancelButton.setDisabled(false);
        cancelButton.setHidden(false);
        if (what.getCurrentIndex() == 0)
        {
            CompareService.Side side;
            try
            {
                side = new CompareService.Side(referenceID, List.of(CompareService.Source.live, CompareService.Source.scan, CompareService.Source.baseline).get(source.getCurrentIndex()), path.getText().trim());
            }
            catch (IllegalArgumentException badPath)
            {
                cancelButton.setHidden(true);
                notice(badPath.getMessage());
                return;
            }
            busy.run(compareButton, "Comparing", () -> server().getCompareService().compareGroup(side, ticked, progress), (GroupResult group) -> {
                comparisonOver();
                showFiles(group);
            }, this::comparisonFailed, () -> showProgress(referenceID, ticked, progress));
        }
        else
        {
            PackageService packages = server().getPackageService();
            busy.run(compareButton, "Reading package lists", () -> {
                PackageList referenceList = packages.latestOrRead(referenceID);
                List<PackageList> lists = new ArrayList<PackageList>();
                Map<String, String> failed = new LinkedHashMap<String, String>();
                for (String clientID : ticked)
                {
                    if (progress.isCancelled())
                    {
                        throw new java.util.concurrent.CancellationException("Cancelled");
                    }
                    try
                    {
                        lists.add(packages.latestOrRead(clientID));
                    }
                    catch (Exception exception)
                    {
                        failed.put(clientID, exception.getMessage() == null ? exception.toString() : exception.getMessage());
                    }
                }
                return new Object[] { referenceList, lists, failed };
            }, (Object[] read) -> {
                comparisonOver();
                @SuppressWarnings("unchecked")
                List<PackageList> lists = (List<PackageList>) read[1];
                @SuppressWarnings("unchecked")
                Map<String, String> failed = (Map<String, String>) read[2];
                showPackages((PackageList) read[0], lists, failed);
            }, this::comparisonFailed, null);
        }
    }

    private void cancelComparison()
    {
        if (running != null)
        {
            running.cancel();
            cancelButton.setText("Cancelling...");
            cancelButton.setDisabled(true);
        }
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

    private void showProgress(String referenceID, List<String> ticked, GroupProgress progress)
    {
        StringBuilder text = new StringBuilder(line(referenceID + " (reference)", progress.left));
        for (String clientID : ticked)
        {
            CompareService.SideProgress side = progress.clients.get(clientID);
            text.append("\n").append(side == null ? clientID + ": waiting" : line(clientID, side));
        }
        progressText.setText(text.toString());
    }

    private String line(String who, CompareService.SideProgress side)
    {
        String stage = side.stage.isEmpty() ? "waiting" : side.stage;
        return who + ": " + stage + (side.entries > 0 ? String.format(" - %,d paths", side.entries) : "") + (side.size > 0 ? String.format(", %,d of %,d bytes", side.fetched, side.size) : "");
    }

    // ===================================== files =====================================

    private void showFiles(GroupResult group)
    {
        referenceCompared = group.reference.clientID;
        keyHeader = "Path";
        compared = new ArrayList<String>(group.results.keySet());
        rows = new TreeMap<String, Map<String, String>>();
        details = new LinkedHashMap<String, Map<String, String>>();
        StringBuilder text = new StringBuilder(group.reference.path + " (" + group.reference.source.label + ") on each, compared with " + group.reference.clientID + ":");
        group.results.forEach((clientID, result) -> text.append(String.format("\n  %s: %,d the same, %,d differ", clientID, result.same, result.differences.size())));
        group.failed.forEach((clientID, why) -> text.append("\n  " + clientID + ": couldn't be read - " + why));
        int common = (int) group.rows.values().stream().filter(row -> row.size() == group.results.size()).count();
        text.append(String.format("\n%,d paths differ on at least one client; %,d of them on every one.", group.rows.size(), common));
        summary.setText(text.toString());
        for (Map.Entry<String, Map<String, Difference>> row : group.rows.entrySet())
        {
            Map<String, String> cells = new LinkedHashMap<String, String>();
            Map<String, String> has = new LinkedHashMap<String, String>();
            for (Map.Entry<String, Difference> client : row.getValue().entrySet())
            {
                Difference difference = client.getValue();
                cells.put(client.getKey(), difference.kind == Difference.Kind.onlyLeft ? "missing" : difference.kind == Difference.Kind.onlyRight ? "extra" : String.join(", ", difference.attributes));
                if (has.isEmpty() && difference.left != null)
                {
                    has.put(referenceCompared + " (reference)", entry(difference.left));
                }
                has.put(client.getKey(), difference.right == null ? "(not there)" : entry(difference.right));
            }
            rows.put(row.getKey().isEmpty() ? "(the path itself)" : row.getKey(), cells);
            details.put(row.getKey().isEmpty() ? "(the path itself)" : row.getKey(), has);
        }
        selected = null;
        showRows();
    }

    private String entry(ScanEntry entry)
    {
        return entry.type + " " + entry.mode + " " + entry.owner + ":" + entry.group + (entry.type.equals("file") ? " " + String.format("%,d", entry.size) + " bytes" + (entry.sha256.isEmpty() ? "" : " sha256 " + entry.sha256.substring(0, Math.min(12, entry.sha256.length()))) : "") + (entry.target.isEmpty() ? "" : " -> " + entry.target);
    }

    // ===================================== packages =====================================

    private void showPackages(PackageList referenceList, List<PackageList> lists, Map<String, String> failed)
    {
        referenceCompared = referenceList.clientID;
        keyHeader = "Package";
        compared = new ArrayList<String>();
        lists.forEach(list -> compared.add(list.clientID));
        TreeMap<String, Map<String, PackageDifference>> differing = server().getPackageService().compareGroup(referenceList, lists);
        rows = new TreeMap<String, Map<String, String>>();
        details = new LinkedHashMap<String, Map<String, String>>();
        Map<String, List<InstalledPackage>> referenceByKey = referenceList.byKey();
        for (Map.Entry<String, Map<String, PackageDifference>> row : differing.entrySet())
        {
            Map<String, String> cells = new LinkedHashMap<String, String>();
            Map<String, String> has = new LinkedHashMap<String, String>();
            List<InstalledPackage> mine = referenceByKey.get(row.getKey());
            has.put(referenceCompared + " (reference)", versions(mine));
            for (Map.Entry<String, PackageDifference> client : row.getValue().entrySet())
            {
                PackageDifference difference = client.getValue();
                cells.put(client.getKey(), difference.kind == PackageDifference.Kind.onlyLeft ? "missing" : difference.kind == PackageDifference.Kind.onlyRight ? "extra " + versions(difference.right) : versions(difference.right));
                has.put(client.getKey(), versions(difference.right));
            }
            rows.put(row.getKey(), cells);
            details.put(row.getKey(), has);
        }
        long common = referenceByKey.keySet().stream().filter(key -> differing.containsKey(key) == false).count();
        StringBuilder text = new StringBuilder("Installed packages compared with " + referenceCompared + "'s (" + referenceByKey.size() + "):");
        for (PackageList list : lists)
        {
            long differ = differing.values().stream().filter(row -> row.containsKey(list.clientID)).count();
            text.append(String.format("\n  %s: %,d packages, %,d differ", list.clientID, list.packages.size(), differ));
        }
        failed.forEach((clientID, why) -> text.append("\n  " + clientID + ": couldn't be read - " + why));
        text.append(String.format("\n%,d of the reference's packages are the same on every client; %,d differ somewhere.", common, differing.size()));
        summary.setText(text.toString());
        selected = null;
        showRows();
    }

    private String versions(List<InstalledPackage> packages)
    {
        if (packages == null || packages.isEmpty())
        {
            return "(not installed)";
        }
        List<String> versions = new ArrayList<String>();
        packages.forEach(installed -> versions.add(installed.evr()));
        return String.join(" ", versions);
    }

    // ===================================== the matrix =====================================

    private void showRows()
    {
        boolean any = rows.isEmpty() == false;
        filters.setHidden(any == false);
        matrixBox.setHidden(any == false);
        matrix.clear();
        if (any == false)
        {
            detail.clear();
            return;
        }
        List<String> headers = new ArrayList<String>();
        headers.add(keyHeader);
        headers.add("on");
        headers.addAll(compared);
        for (int column = 0; column < headers.size(); column++)
        {
            matrix.getElementAt(0, column).addWidget(new WText(headers.get(column), TextFormat.Plain));
            matrix.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; white-space: nowrap;");
        }
        String contains = filter.getText().trim().toLowerCase();
        int row = 1;
        int matching = 0;
        for (Map.Entry<String, Map<String, String>> each : rows.entrySet())
        {
            if (contains.isEmpty() == false && (each.getKey() + " " + String.join(" ", each.getValue().values())).toLowerCase().contains(contains) == false)
            {
                continue;
            }
            matching++;
            if (row > MAXIMUM_ROWS)
            {
                continue;
            }
            String key = each.getKey();
            String background = key.equals(selected) ? "#d9edf7" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            List<String> cells = new ArrayList<String>();
            cells.add(key);
            cells.add(each.getValue().size() == compared.size() ? "all" : each.getValue().size() + " of " + compared.size());
            for (String clientID : compared)
            {
                cells.add(each.getValue().getOrDefault(clientID, "same"));
            }
            for (int column = 0; column < cells.size(); column++)
            {
                WTableCell cell = matrix.getElementAt(row, column);
                cell.addWidget(new WText(cells.get(column), TextFormat.Plain));
                String color = column < 2 ? "" : cells.get(column).equals("same") ? " color: #9aa5b1;" : cells.get(column).equals("missing") ? " color: #a94442;" : cells.get(column).startsWith("extra") ? " color: #8a6d3b;" : " color: #31708f;";
                cell.setAttributeValue("style", "padding: 3px 8px; cursor: pointer; border-bottom: 1px solid #eee; background: " + background + ";" + color + (column == 0 ? " word-break: break-all;" : " white-space: nowrap;"));
                cell.clicked().addListener(this, () -> {
                    selected = key;
                    showRows();
                });
            }
            row++;
        }
        if (matching > MAXIMUM_ROWS)
        {
            WTableCell more = matrix.getElementAt(row, 0);
            more.setColumnSpan(headers.size());
            more.addWidget(new WText(String.format("... and %,d more - type above to narrow them", matching - MAXIMUM_ROWS), TextFormat.Plain));
            more.setAttributeValue("style", "padding: 4px 8px;" + MUTED);
        }
        showDetail();
    }

    private void showDetail()
    {
        detail.clear();
        if (selected == null || details.containsKey(selected) == false)
        {
            return;
        }
        WText title = new WText(selected, TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-weight: bold;");
        detail.addWidget(title);
        WTable table = new WTable();
        table.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; margin-top: 4px;");
        int row = 0;
        Map<String, String> has = details.get(selected);
        for (Map.Entry<String, String> each : has.entrySet())
        {
            table.getElementAt(row, 0).addWidget(new WText(each.getKey(), TextFormat.Plain));
            table.getElementAt(row, 1).addWidget(new WText(each.getValue(), TextFormat.Plain));
            table.getElementAt(row, 0).setAttributeValue("style", "padding: 2px 10px 2px 0; font-weight: bold; white-space: nowrap;");
            table.getElementAt(row, 1).setAttributeValue("style", "padding: 2px 0; font-family: monospace;");
            row++;
        }
        for (String clientID : compared)
        {
            if (has.containsKey(clientID) == false)
            {
                table.getElementAt(row, 0).addWidget(new WText(clientID, TextFormat.Plain));
                table.getElementAt(row, 1).addWidget(new WText("the same as the reference", TextFormat.Plain));
                table.getElementAt(row, 0).setAttributeValue("style", "padding: 2px 10px 2px 0; font-weight: bold; white-space: nowrap;");
                table.getElementAt(row, 1).setAttributeValue("style", "padding: 2px 0;" + MUTED);
                row++;
            }
        }
        detail.addWidget(table);
    }
}
