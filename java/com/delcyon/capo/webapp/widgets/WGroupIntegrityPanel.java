package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.integrity.IntegrityService;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WTableCell;
import eu.webtoolkit.jwt.WText;

/**
 * The integrity of several clients (the Group page's ticked ones): each host's tracking, baseline, last scan and
 * changes waiting; Scan them all now; and their waiting changes together - a path a row, a host a column, colored as
 * a diff (added, removed, changed) - so a change several hosts share is seen once, diffed against its baseline and
 * approved on all of them.
 */
public class WGroupIntegrityPanel extends WContainerWidget implements HeadedTables
{
    private static final String MUTED = " color: #6c757d;";
    private final Supplier<List<String>> ticked;
    private final Function<String, String> label;
    private final BusyButtons busy = new BusyButtons(this::notice);
    private final WPushButton refresh = new WPushButton("Show the ticked clients' integrity");
    private final WPushButton scan = new WPushButton("Scan them now");
    private final WCheckBox showAdded = new WCheckBox("added");
    private final WCheckBox showRemoved = new WCheckBox("removed");
    private final WCheckBox showChanged = new WCheckBox("changed");
    private final WText message = new WText("", TextFormat.Plain);
    /** what the last approval did, a line a host */
    private final WResultLines results = new WResultLines();
    private final WTable hostsTable = headed();
    private final WText changesTitle = new WText("", TextFormat.Plain);
    private final WContainerWidget filters = new WContainerWidget();
    private final WTable matrix = headed();
    private final WContainerWidget detail = new WContainerWidget();

    private List<String> hosts = new ArrayList<String>();
    /** path -> host -> its waiting change there */
    private TreeMap<String, Map<String, Element>> changes = new TreeMap<String, Map<String, Element>>();
    private String selected;
    private String detailHost;
    private String confirmingRow;

    public WGroupIntegrityPanel(Supplier<List<String>> ticked, Function<String, String> label)
    {
        this.ticked = ticked;
        this.label = label;
        setMargin(6, Side.Top);
        WContainerWidget bar = new WContainerWidget();
        refresh.addStyleClass("btn-primary");
        refresh.clicked().addListener(this, this::showIntegrity);
        bar.addWidget(refresh);
        scan.setMargin(6, Side.Left);
        scan.setToolTip("Scan each ticked client that's tracked now, against its baseline (it only reads)");
        scan.clicked().addListener(this, this::scanThem);
        bar.addWidget(scan);
        addWidget(bar);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        addWidget(message);
        addWidget(results);
        hostsTable.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; margin-top: 6px;");
        addWidget(hostsTable);
        changesTitle.setInline(false);
        changesTitle.setAttributeValue("style", "font-weight: bold; margin-top: 12px;");
        addWidget(changesTitle);
        filters.addWidget(new WText("Show ", TextFormat.Plain));
        for (WCheckBox show : List.of(showAdded, showRemoved, showChanged))
        {
            show.setChecked(true);
            show.setMargin(10, Side.Left);
            show.checked().addListener(this, this::showChanges);
            show.unChecked().addListener(this, this::showChanges);
            filters.addWidget(show);
        }
        filters.setHidden(true);
        addWidget(filters);
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "max-height: 460px; overflow: auto; margin-top: 6px;");
        matrix.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; width: 100%;");
        box.addWidget(matrix);
        addWidget(box);
        detail.setMargin(10, Side.Top);
        addWidget(detail);
    }

    private IntegrityService integrity()
    {
        return ((CapoServer) CapoApplication.getApplication()).getIntegrityService();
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

    /** each host's tracking and waiting changes, as kept (nothing's read from the machines) */
    private void showIntegrity()
    {
        hosts = ticked.get();
        if (hosts.isEmpty())
        {
            notice("Tick at least one client.");
            return;
        }
        changes = new TreeMap<String, Map<String, Element>>();
        hostsTable.clear();
        String[] headers = { "Host", "Tracked", "Baseline", "Last scan", "Waiting", "Now" };
        for (int column = 0; column < headers.length; column++)
        {
            hostsTable.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            hostsTable.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 4px 10px; border-bottom: 2px solid #bbb; background: #f5f5f5; text-align: left;");
        }
        int row = 1;
        for (String host : hosts)
        {
            String[] cells;
            try
            {
                Element tracking = integrity().getTracking(host);
                List<Element> waiting = integrity().getPendingChanges(host);
                waiting.forEach(change -> changes.computeIfAbsent(change.getAttribute("path"), path -> new LinkedHashMap<String, Element>()).put(host, change));
                IntegrityService.Progress progress = integrity().getProgress(host);
                cells = new String[] { label.apply(host), "true".equals(tracking.getAttribute("tracked")) ? "yes" : "no", tracking.getAttribute("baseline").isEmpty() ? "none yet" : when(tracking.getAttribute("baselineTime")),
                        tracking.getAttribute("lastScan").isEmpty() ? "none yet" : when(tracking.getAttribute("lastScanTime")) + " - " + tracking.getAttribute("lastResult"), String.format("%,d", waiting.size()), progress != null && progress.running ? progress.describe() : "" };
            }
            catch (Exception exception)
            {
                cells = new String[] { label.apply(host), "", "", "couldn't read: " + exception.getMessage(), "", "" };
            }
            for (int column = 0; column < cells.length; column++)
            {
                hostsTable.getElementAt(row, column).addWidget(new WText(cells[column], TextFormat.Plain));
                hostsTable.getElementAt(row, column).setAttributeValue("style", "padding: 3px 10px; border-bottom: 1px solid #eee; background: " + (row % 2 == 0 ? "#f4f6f8" : "#ffffff") + ";" + (column == 0 ? " font-weight: bold;" : ""));
            }
            row++;
        }
        selected = null;
        showChanges();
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

    /** scans each tracked host now, all at once, and shows them again when they're done */
    private void scanThem()
    {
        List<String> clients = ticked.get();
        if (clients.isEmpty())
        {
            notice("Tick at least one client.");
            return;
        }
        List<String> started = new ArrayList<String>();
        List<String> refused = new ArrayList<String>();
        for (String host : clients)
        {
            try
            {
                if (integrity().isTracked(host) == false)
                {
                    refused.add(label.apply(host) + " isn't tracked (start it on its Integrity tab)");
                    continue;
                }
                integrity().scanNow(host);
                started.add(host);
            }
            catch (Exception exception)
            {
                refused.add(label.apply(host) + ": " + exception.getMessage());
            }
        }
        if (started.isEmpty())
        {
            notice(String.join("\n", refused));
            return;
        }
        say("Scanning " + String.join(", ", started.stream().map(label).toList()) + (refused.isEmpty() ? "" : "\n" + String.join("\n", refused)));
        showIntegrity();
        busy.run(scan, "Scanning", () -> {
            while (started.stream().anyMatch(host -> integrity().getProgress(host) != null && integrity().getProgress(host).running))
            {
                Thread.sleep(2000);
            }
            return started;
        }, result -> {
            showIntegrity();
            say("Scanned " + String.join(", ", started.stream().map(label).toList()) + ".");
        }, exception -> notice("Couldn't scan: " + exception.getMessage()), this::showIntegrity);
    }

    private String kindOf(Map<String, Element> byHost)
    {
        java.util.Set<String> kinds = new java.util.TreeSet<String>();
        byHost.values().forEach(change -> kinds.add(change.getAttribute("kind")));
        return kinds.size() == 1 ? kinds.iterator().next() : "mixed";
    }

    private boolean shown(Map<String, Element> byHost)
    {
        return byHost.values().stream().anyMatch(change -> ("added".equals(change.getAttribute("kind")) && showAdded.isChecked()) || ("removed".equals(change.getAttribute("kind")) && showRemoved.isChecked()) || ("changed".equals(change.getAttribute("kind")) && showChanged.isChecked()));
    }

    private void showChanges()
    {
        matrix.clear();
        filters.setHidden(changes.isEmpty());
        long shared = changes.values().stream().filter(byHost -> byHost.size() > 1).count();
        changesTitle.setText(hosts.isEmpty() ? "" : changes.isEmpty() ? "No changes waiting on any of them." : String.format("%,d paths have changes waiting, %,d of them on more than one host", changes.size(), shared));
        if (changes.isEmpty())
        {
            detail.clear();
            return;
        }
        List<String> headers = new ArrayList<String>(List.of("Path"));
        hosts.forEach(host -> headers.add(label.apply(host)));
        for (int column = 0; column < headers.size(); column++)
        {
            matrix.getElementAt(0, column).addWidget(new WText(headers.get(column), TextFormat.Plain));
            matrix.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; white-space: nowrap;");
        }
        int row = 1;
        for (Map.Entry<String, Map<String, Element>> each : changes.entrySet())
        {
            if (shown(each.getValue()) == false)
            {
                continue;
            }
            if (row > 400)
            {
                break;
            }
            if (selected == null)
            {
                selected = each.getKey();
            }
            String kind = kindOf(each.getValue());
            String background = each.getKey().equals(selected) ? "#d9edf7" : kind.equals("added") ? "#dff0d8" : kind.equals("removed") ? "#f2dede" : "#fcf8e3";
            List<String> cells = new ArrayList<String>(List.of(each.getKey()));
            for (String host : hosts)
            {
                Element change = each.getValue().get(host);
                cells.add(change == null ? "-" : change.getAttribute("kind") + ("changed".equals(change.getAttribute("kind")) ? ": " + change.getAttribute("attributes").trim().replace(" ", ", ") : ""));
            }
            for (int column = 0; column < cells.size(); column++)
            {
                String host = column == 0 ? null : hosts.get(column - 1);
                String value = cells.get(column);
                WTableCell cell = matrix.getElementAt(row, column);
                cell.addWidget(new WText(value, TextFormat.Plain));
                String color = column == 0 ? " font-family: monospace;" : value.equals("-") ? " color: #9aa5b1;" : value.startsWith("added") ? " color: #3c763d; font-weight: bold;" : value.startsWith("removed") ? " color: #a94442; font-weight: bold;" : " color: #8a6d3b;";
                cell.setAttributeValue("style", "padding: 3px 8px; cursor: pointer; border-bottom: 1px solid #fff; background: " + background + ";" + color + (column == 0 ? " word-break: break-all;" : " white-space: nowrap;"));
                cell.clicked().addListener(this, () -> {
                    selected = each.getKey();
                    detailHost = host != null && each.getValue().containsKey(host) ? host : null;
                    confirmingRow = null;
                    showChanges();
                });
            }
            row++;
        }
        showDetail();
    }

    private void showDetail()
    {
        detail.clear();
        Map<String, Element> byHost = selected == null ? null : changes.get(selected);
        if (byHost == null || byHost.isEmpty())
        {
            return;
        }
        List<String> withChange = new ArrayList<String>(byHost.keySet());
        if (detailHost == null || withChange.contains(detailHost) == false)
        {
            detailHost = withChange.get(0);
        }
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "border: 1px solid #ddd; padding: 10px 14px;");
        WText title = new WText(selected, TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-family: monospace; font-weight: bold; font-size: 15px; word-break: break-all;");
        box.addWidget(title);
        WContainerWidget bar = new WContainerWidget();
        bar.setMargin(6, Side.Top);
        bar.addWidget(new WText("Baseline \u21c4 now on ", TextFormat.Plain));
        WComboBox chooser = new WComboBox();
        withChange.forEach(host -> chooser.addItem(label.apply(host) + " - " + byHost.get(host).getAttribute("kind")));
        chooser.setCurrentIndex(withChange.indexOf(detailHost));
        chooser.changed().addListener(this, () -> {
            detailHost = withChange.get(chooser.getCurrentIndex());
            showDetail();
        });
        bar.addWidget(chooser);
        boolean confirming = selected.equals(confirmingRow);
        List<String> names = new ArrayList<String>();
        withChange.forEach(host -> names.add(label.apply(host)));
        WPushButton approve = new WPushButton(confirming ? "Really approve it on " + String.join(", ", names) + "?" : "Approve it on the " + withChange.size() + " host" + (withChange.size() == 1 ? "" : "s") + " with it");
        approve.setMargin(10, Side.Left);
        approve.setToolTip("Take it as it is now into each one's baseline");
        if (confirming)
        {
            approve.addStyleClass("btn-danger");
        }
        approve.clicked().addListener(this, () -> {
            if (selected.equals(confirmingRow) == false)
            {
                confirmingRow = selected;
                showDetail();
                return;
            }
            confirmingRow = null;
            approve(selected, withChange);
        });
        bar.addWidget(approve);
        box.addWidget(bar);
        try
        {
            IntegrityService.ChangeDetail change = integrity().getChangeDetail(detailHost, selected);
            box.addWidget(new WEntryDiff("baseline", change.before, change.beforeContent, "now (last scan)", change.after, change.afterContent));
        }
        catch (Exception exception)
        {
            WText problem = new WText("Couldn't read its baseline and scan: " + exception.getMessage(), TextFormat.Plain);
            problem.setInline(false);
            problem.setAttributeValue("style", "color: #a94442;");
            box.addWidget(problem);
        }
        detail.addWidget(box);
    }

    private void approve(String path, List<String> onHosts)
    {
        results.clearLines();
        for (String host : onHosts)
        {
            try
            {
                results.add(true, label.apply(host), path + " approved", integrity().approve(host, List.of(path)));
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't approve " + path + " on " + host, exception);
                results.add(false, label.apply(host), path, "Couldn't approve it: " + exception.getMessage());
            }
        }
        showIntegrity();
    }
}
