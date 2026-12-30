package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.ClientStatusService;
import com.delcyon.capo.server.ClientStatusService.Summary;
import com.delcyon.capo.server.RepositoryChanges.Changes;
import com.delcyon.capo.server.SystemFacts;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * How a set of clients is doing - every client, a tag's, or one: the updates waiting, the changes since each
 * integrity baseline to approve, and the configuration files in place. Headline figures first, then a row a client with
 * a bar for its updates and changes (each column on its own scale) and a meter for its files in place. Refreshes
 * itself when what it shows changes.
 */
public class WStatusPanel extends WContainerWidget implements ClientNames, QuietRefresh
{
    private static final String INK = "#191919";
    private static final String MUTED = "#666666";
    private static final String BAR = "#257de0";
    private static final String GOOD = "#0aac23";
    private static final String WARNING = "#fbb315";
    private static final String CRITICAL = "#dc3c3d";
    private static final int BAR_WIDTH = 70;
    /** the table's meters: narrow, so every client's row fits without scrolling */
    private static final int TABLE_METER = 60;

    private final WText title = new WText("", TextFormat.Plain);
    private final WText introduction = new WText("", TextFormat.Plain);
    /** the figures across the top: one client's open its tabs when clicked */
    private final WContainerWidget tiles = new WContainerWidget();
    private final WPushButton checkAll = new WPushButton("Check them all now");
    private final WText message = new WText("", TextFormat.Plain);
    private final WTable table = new WTable();
    /** one client's machine: what it is, its disks and network */
    private final WContainerWidget system = new WContainerWidget();
    private final BusyButtons busy = new BusyButtons(message::setText);
    /** the clients shown, read again at each load (a tag's change as clients are tagged) */
    private Callable<List<String>> clients = List::of;

    public WStatusPanel()
    {
        setMargin(14);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 1.3em; font-weight: 600; margin-bottom: 4px;");
        addWidget(title);
        introduction.setInline(false);
        introduction.setAttributeValue("style", "color: " + MUTED + "; margin-bottom: 12px;");
        addWidget(introduction);
        tiles.setAttributeValue("style", "display: flex; flex-wrap: wrap; gap: 12px;");
        addWidget(tiles);
        WContainerWidget actions = new WContainerWidget();
        actions.setAttributeValue("style", "margin: 12px 0;");
        actions.addWidget(checkAll);
        message.setAttributeValue("style", "margin-left: 10px;");
        actions.addWidget(message);
        addWidget(actions);
        checkAll.setToolTip("Asks each connected client for its updates and checks its configuration files, runs its policy tests and lists its services now - only reading, nothing's changed");
        checkAll.clicked().addListener(this, () -> check(standingBy(), checkAll, notConnected()));
        table.addStyleClass("table table-condensed table-striped");
        table.setHeaderCount(1);
        //only the table scrolls sideways (Check now may go off the edge), the client column staying put
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "overflow-x: auto;");
        tableBox.addWidget(table);
        addWidget(tableBox);
        addWidget(system);
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
    }

    private ClientStatusService service()
    {
        return server().getClientStatusService();
    }

    /** opens a client (its node in the tree), when its name's clicked; null leaves names as text */
    private java.util.function.Consumer<String> openClient;

    public void setOpenClient(java.util.function.Consumer<String> openClient)
    {
        this.openClient = openClient;
    }

    /** opens a client on one of its tabs (Integrity, Configuration, Compliance), when its figure there's clicked */
    private java.util.function.BiConsumer<String, String> openClientTab;

    public void setOpenClientTab(java.util.function.BiConsumer<String, String> openClientTab)
    {
        this.openClientTab = openClientTab;
    }

    /** a cell's figure, clickable to open the client on the tab it comes from */
    private eu.webtoolkit.jwt.WWidget toTab(String html, String clientID, String tab)
    {
        WText figure = html(html);
        if (openClientTab != null)
        {
            figure.setAttributeValue("style", "cursor: pointer;");
            figure.setToolTip("Open " + nameOf(clientID) + "'s " + tab + " tab");
            figure.clicked().addListener(this, () -> openClientTab.accept(clientID, tab));
        }
        return figure;
    }

    /** every client */
    public void showAll()
    {
        show("All clients", "Every client: the updates it's waiting for, the changes since its integrity baseline to approve, how many of its configuration files are in place, how many of its policies' tests pass, and how many of its services are as they should be.", () -> server().getReleaseService().listClients());
    }

    /** the clients a tag has */
    public void showTag(String tag)
    {
        show("Clients tagged " + tag, "The clients tagged " + tag + ": the updates each is waiting for, the changes since its integrity baseline to approve, how many of its configuration files are in place, how many of its policies' tests pass, and how many of its services are as they should be.", () -> server().getReleaseService().clientsTagged(tag));
    }

    /** one client */
    public void showClient(String clientID)
    {
        String hostname = server().getReleaseService().getHostname(clientID);
        show(nameOf(clientID), "The updates " + nameOf(clientID) + " is waiting for, the changes since its integrity baseline to approve, how many of its configuration files are in place, how many of its policies' tests pass, and how many of its services are as they should be.", () -> List.of(clientID));
    }

    private void show(String titleText, String introductionText, Callable<List<String>> clients)
    {
        this.clients = clients;
        title.setText(titleText);
        introduction.setText(introductionText);
        message.setText("");
        load();
    }

    @Override
    public void changed(Changes changes)
    {
        if (isVisible() && (changes.getClients().isEmpty() == false || changes.touches("/configuration", "/compliance")))
        {
            load();
        }
    }

    public void load()
    {
        List<Summary> summaries;
        try
        {
            summaries = service().summaries(clients.call());
        }
        catch (Exception exception)
        {
            message.setText("Couldn't read the clients: " + exception.getMessage());
            return;
        }
        showTiles(summaries);
        showTable(summaries);
        showSystem(summaries.size() == 1 ? summaries.get(0) : null);
        checkAll.setText(summaries.size() == 1 ? "Check it now" : "Check them all now");
        checkAll.setHidden(standingBy(summaries).isEmpty());
    }

    // ===================================== headline figures =====================================

    private void showTiles(List<Summary> summaries)
    {
        int updates = 0, updatesKnown = 0, changes = 0, tracked = 0, inPlace = 0, checked = 0, rules = 0, standingBy = 0, passed = 0, failed = 0, errors = 0, testsChecked = 0;
        long lastChecked = 0;
        for (Summary summary : summaries)
        {
            if (summary.updates >= 0)
            {
                updates += summary.updates;
                updatesKnown++;
            }
            if (summary.tracked)
            {
                changes += summary.changes;
                tracked++;
            }
            inPlace += summary.inPlace;
            checked += summary.checked;
            rules += summary.rules;
            standingBy += summary.standingBy ? 1 : 0;
            passed += summary.testsPassed;
            failed += summary.testsFailed;
            errors += summary.testsErrors;
            testsChecked += summary.testsChecked > 0 ? 1 : 0;
            lastChecked = Math.max(lastChecked, summary.updatesChecked);
        }
        int count = summaries.size();
        //one client's figures open its tabs
        String client = count == 1 ? summaries.get(0).clientID : null;
        tiles.clear();
        tileWidget("Packages: updates waiting", updatesKnown == 0 ? "\u2014" : String.format("%,d", updates), (updatesKnown == 0 ? "not checked yet" : "on " + updatesKnown + " of " + plural(count, "client") + " checked" + (lastChecked > 0 ? ", last " + ago(lastChecked) : "")) + (service().getCheckHours() <= 0 ? " - AUTOMATIC CHECKS ARE OFF (STATUS_CHECK_HOURS is 0)" : ""), null, client, "Packages");
        tileWidget("Integrity: changes to approve", tracked == 0 ? "\u2014" : String.format("%,d", changes), tracked == 0 ? "none tracked for integrity" : "since the baselines of " + tracked + " of " + plural(count, "client"), null, client, "Integrity");
        int percent = checked == 0 ? -1 : (int) Math.floor(inPlace * 100.0 / checked);
        tileWidget("Configuration: files in place", percent < 0 ? "\u2014" : percent + "%", rules == 0 ? "no configuration files" : checked == 0 ? plural(rules, "file") + ", not checked yet" : inPlace + " of " + plural(checked, "file") + " checked" + (checked < rules ? " (" + (rules - checked) + " not yet)" : ""), percent < 0 ? null : meter(percent, 200), client, "Configuration");
        int testsPercent = passed + failed == 0 ? -1 : (int) Math.floor(passed * 100.0 / (passed + failed));
        tileWidget("Compliance: policy tests passing", testsPercent < 0 ? "\u2014" : testsPercent + "%", testsChecked == 0 ? "not checked yet" : passed + failed + errors == 0 ? "no policies apply" : passed + " of " + plural(passed + failed, "test") + " passed" + (errors > 0 ? ", " + errors + " couldn't be checked" : ""), testsPercent < 0 ? null : meter(testsPercent, 200), client, "Compliance");
        servicesTile(summaries, client);
        denialsTile(summaries, client);
        tileWidget("Connected", standingBy + " of " + count, standingBy == count ? "every one connected" : (count - standingBy) + " not connected now", null, null, null);
    }

    /** services as they should be (as their policies say, and not failed), with those that failed: as the configuration and compliance tiles */
    private void servicesTile(List<Summary> summaries, String client)
    {
        int listed = 0, failed = 0, counted = 0, ok = 0, held = 0;
        List<String> names = new ArrayList<String>();
        for (Summary summary : summaries)
        {
            if (summary.servicesListed == 0)
            {
                continue;
            }
            listed++;
            held += summary.servicesHeld.size();
            failed += summary.servicesFailed.size();
            counted += summary.servicesCounted;
            ok += summary.servicesOk;
            if (summary.servicesFailed.isEmpty() == false)
            {
                names.add(summaries.size() == 1 ? String.join(", ", summary.servicesFailed) : summary.name());
            }
        }
        int percent = counted == 0 ? -1 : (int) Math.floor(ok * 100.0 / counted);
        //one client: which failed; several: on how many (each row says)
        String which = names.isEmpty() ? "" : summaries.size() == 1 ? ": " + String.join(", ", names) : " on " + plural(names.size(), "client");
        String note = listed == 0 ? "not listed yet" : counted == 0 ? "none named by a policy, none failed" : ok + " of " + plural(counted, "service") + " as they should be; " + failed + " failed" + which;
        if (held > 0)
        {
            note += "; " + held + " held (changed by hand" + (summaries.size() == 1 ? ": " + String.join(", ", summaries.get(0).servicesHeld) : "") + " - Apply policy puts them back)";
        }
        tileWidget("Services: as they should be", percent < 0 ? "\u2014" : percent + "%", note, percent < 0 ? null : meter(percent, 200), client, "Services");
    }

    /** SELinux denials since each one's count before: added up over the clients with SELinux, the most denied domains named */
    private void denialsTile(List<Summary> summaries, String client)
    {
        int on = 0, counted = 0, total = 0, permissive = 0, off = 0;
        Map<String, Integer> byDomain = new java.util.HashMap<String, Integer>();
        for (Summary summary : summaries)
        {
            com.delcyon.capo.resources.SelinuxService.DenialCount count = summary.denials;
            if (count == null)
            {
                continue;
            }
            if (count.selinux == false)
            {
                off++;
                continue;
            }
            on++;
            if (count.problem.isEmpty() == false)
            {
                continue;
            }
            counted++;
            total += count.total;
            permissive += count.permissive;
            count.byDomain.keySet().forEach(domain -> byDomain.merge(domain, count.count(domain), Integer::sum));
        }
        List<String> top = byDomain.entrySet().stream().sorted((one, other) -> Integer.compare(other.getValue(), one.getValue())).limit(3).map(entry -> entry.getKey() + " " + entry.getValue()).toList();
        String note = counted == 0 ? (on == 0 && off > 0 ? "SELinux isn't on" + (summaries.size() == 1 ? "" : " on any of them") : "not counted yet") : (summaries.size() == 1 ? "since its count before" : "since each one's count before, on " + counted + " of " + plural(on, "client") + " with SELinux") + (permissive > 0 ? "; " + (permissive == total ? "all" : permissive + "") + " only logged" : "") + (top.isEmpty() ? "" : "; most: " + String.join(", ", top));
        tileWidget("SELinux: denials", counted == 0 ? "\u2014" : String.format("%,d", total), note, null, client, "SELinux");
    }

    /** a figure across the top; given a client and a tab, clicking it opens the client on that tab */
    private void tileWidget(String label, String value, String note, String figure, String clientID, String tab)
    {
        StringBuilder html = new StringBuilder();
        tile(html, label, value, note, figure, "max-width: 320px; ");
        WText tile = new WText(html.toString(), TextFormat.UnsafeXHTML);
        tile.setInline(false);
        if (clientID != null && tab != null && openClientTab != null)
        {
            tile.setAttributeValue("style", "cursor: pointer;");
            tile.setToolTip("Open " + nameOf(clientID) + "'s " + tab + " tab");
            tile.clicked().addListener(this, () -> openClientTab.accept(clientID, tab));
        }
        tiles.addWidget(tile);
    }

    private void tile(StringBuilder html, String label, String value, String note, String figure)
    {
        tile(html, label, value, note, figure, "");
    }

    /** maxWidth: "" or a style (max-width: 320px;) - the headline tiles' notes wrap, so each stays a tile's width */
    private void tile(StringBuilder html, String label, String value, String note, String figure, String maxWidth)
    {
        html.append("<div style='border: 1px solid rgba(11,11,11,0.10); border-radius: 6px; padding: 10px 14px; min-width: 200px; ").append(maxWidth).append("background: #ffffff;'>");
        html.append("<div style='color: ").append(MUTED).append("; font-size: 0.9em;'>").append(escape(label)).append("</div>");
        html.append("<div style='color: ").append(INK).append("; font-size: 1.8em; font-weight: 600; line-height: 1.3;'>").append(escape(value)).append("</div>");
        if (figure != null)
        {
            html.append("<div style='margin: 2px 0 4px 0;'>").append(figure).append("</div>");
        }
        html.append("<div style='color: ").append(MUTED).append("; font-size: 0.85em;'>").append(escape(note)).append("</div>");
        html.append("</div>");
    }

    // ===================================== a row a client =====================================

    private void showTable(List<Summary> summaries)
    {
        table.clear();
        String[] headers = { "Client", "Address", "Up", "Load", "Memory", "Disk", "Updates", "Integrity", "Config", "Compliance", "Services", "SELinux", "" };
        String[] tips = { "", "", "", "", "", "Its fullest disk", "Packages: updates waiting", "Integrity: changes to approve", "Configuration: files in place", "Compliance: policy tests passing", "Services: as they should be (as their policies say, and not failed)", "SELinux: denials in its audit log since the count before (counted with its configuration, at least daily); by domain in its tip", "" };
        for (int column = 0; column < headers.length; column++)
        {
            WText header = new WText(headers[column], TextFormat.Plain);
            if (tips[column].isEmpty() == false)
            {
                header.setToolTip(tips[column]);
            }
            table.getElementAt(0, column).addWidget(header);
        }
        table.getElementAt(0, 0).setAttributeValue("style", frozen(0));
        int maximumUpdates = 1, maximumChanges = 1;
        for (Summary summary : summaries)
        {
            maximumUpdates = Math.max(maximumUpdates, summary.updates);
            maximumChanges = Math.max(maximumChanges, summary.changes);
        }
        int row = 1;
        for (Summary summary : summaries)
        {
            //the hostname first, its id after; a dot for connected or not
            String tip = summary.clientID + (summary.standingBy ? ", connected" : ", not connected") + addressesTip(summary.facts) + "\n" + summary.describe();
            table.getElementAt(row, 0).setAttributeValue("style", frozen(row));
            table.getElementAt(row, 0).addWidget(html("<span title='" + escape(summary.standingBy ? "connected" : "not connected") + "'>" + (summary.standingBy ? dot(GOOD) : dot("#c2c2c2")) + "</span> "));
            WText name = new WText(summary.name(), TextFormat.Plain);
            name.setToolTip(tip);
            if (openClient != null && summaries.size() > 1)
            {
                name.setAttributeValue("style", "color: #337ab7; cursor: pointer; text-decoration: underline; font-weight: 600;");
                name.setToolTip("Open " + summary.name() + "\n" + tip);
                String clientID = summary.clientID;
                name.clicked().addListener(this, () -> openClient.accept(clientID));
            }
            else
            {
                name.setAttributeValue("style", "font-weight: 600;");
            }
            table.getElementAt(row, 0).addWidget(name);
            if (summary.name().equals(summary.clientID) == false && (showsClientIds() || server().getReleaseService().sharesHostname(summary.clientID)))
            {
                table.getElementAt(row, 0).addWidget(html(" " + muted(summary.clientID, "")));
            }
            SystemFacts facts = summary.facts;
            String factsAge = facts == null ? "" : "as of " + ago(facts.time);
            table.getElementAt(row, 1).addWidget(oneLine(facts == null || facts.primaryAddress().isEmpty() ? muted("\u2014", "not reported yet - its release reports this from 0.1.18.30") : "<span title='" + escape(addressesTip(facts).trim()) + "'>" + escape(facts.primaryAddress()) + "</span>"));
            table.getElementAt(row, 2).addWidget(oneLine(facts == null || facts.uptime < 0 ? muted("\u2014", "") : "<span title='" + escape("up " + duration(facts.uptime) + ", " + factsAge) + "'>" + escape(duration(facts.uptime)) + "</span>"));
            table.getElementAt(row, 3).addWidget(oneLine(facts == null || facts.load1 < 0 ? muted("\u2014", "") : load(facts, factsAge)));
            int memory = facts == null ? -1 : facts.memoryPercent();
            table.getElementAt(row, 4).addWidget(oneLine(memory < 0 ? muted("\u2014", "") : usage(memory, 50, bytes(facts.memoryTotal - facts.memoryAvailable) + " of " + bytes(facts.memoryTotal) + " in use" + (facts.swapTotal > 0 ? ", swap " + bytes(facts.swapTotal - facts.swapFree) + " of " + bytes(facts.swapTotal) : "") + ", " + factsAge)));
            SystemFacts.Disk fullest = facts == null ? null : facts.fullestDisk();
            table.getElementAt(row, 5).addWidget(oneLine(fullest == null ? muted("\u2014", "") : usage(fullest.percent(), 50, fullest.mount + " (" + fullest.device + "): " + bytes(fullest.used) + " of " + bytes(fullest.used + fullest.available) + " used, " + bytes(fullest.available) + " free, " + factsAge) + " " + muted(fullest.mount, "")));
            table.getElementAt(row, 6).addWidget(toTab(summary.updates < 0
                    ? muted(summary.updatesProblem.isEmpty() ? "not checked" : "couldn't check", summary.updatesProblem)
                    : bar(summary.updates, maximumUpdates, plural(summary.updates, "update") + " waiting, checked " + ago(summary.updatesChecked)) + overdue(summary.updatesChecked), summary.clientID, "Packages"));
            table.getElementAt(row, 7).addWidget(toTab(summary.tracked == false
                    ? muted("not tracked", "")
                    : bar(summary.changes, maximumChanges, plural(summary.changes, "change") + " since the baseline to approve" + (summary.taskChanges > 0 ? " (" + summary.taskChanges + " in task results)" : "") + (summary.lastScan > 0 ? ", last scanned " + ago(summary.lastScan) : "")) + (summary.lastScan > 0 ? " " + muted("scanned " + ago(summary.lastScan), "") : "")
                    + (summary.taskHigh > 0 ? " <span style='color: #dc3c3d; font-weight: 600;' title='" + escape(summary.taskHigh + " high-severity changes in task results") + "'>" + summary.taskHigh + " high</span>" : ""), summary.clientID, "Integrity"));
            int percent = summary.checked == 0 ? -1 : (int) Math.floor(summary.inPlace * 100.0 / summary.checked);
            table.getElementAt(row, 8).addWidget(toTab(summary.rules == 0 ? muted("no files", "") : percent < 0 ? muted(plural(summary.rules, "file") + ", not checked", "") : meter(percent, TABLE_METER) + " <span title='" + escape(summary.inPlace + " of " + summary.checked + " checked files in place") + "'>" + percent + "%</span> " + muted(summary.inPlace + "/" + summary.checked, ""), summary.clientID, "Configuration"));
            int tests = summary.testsPassed + summary.testsFailed + summary.testsErrors;
            int testsPercent = summary.testsConformance();
            String testsNote = summary.testsPassed + " of " + plural(tests, "test") + " passed" + (summary.testsFailed > 0 ? ", " + summary.testsFailed + " failed" : "") + (summary.testsErrors > 0 ? ", " + summary.testsErrors + " couldn't be checked" : "") + ", checked " + ago(summary.testsChecked);
            table.getElementAt(row, 9).addWidget(toTab(summary.policies == 0 && tests == 0 ? muted("no policy", "No compliance policy applies to it") : summary.testsChecked == 0 ? muted("not checked", "")
                    : tests == 0 ? muted(summary.testsProblem.isEmpty() ? "no policy" : "couldn't check", summary.testsProblem)
                    : testsPercent < 0 ? muted("couldn't check", testsNote)
                    : meter(testsPercent, TABLE_METER) + " <span title='" + escape(testsNote) + "'>" + testsPercent + "%</span> " + muted(summary.testsPassed + "/" + (summary.testsPassed + summary.testsFailed) + (summary.testsErrors > 0 ? " +" + summary.testsErrors + "?" : ""), testsNote), summary.clientID, "Compliance"));
            table.getElementAt(row, 10).addWidget(toTab(services(summary), summary.clientID, "Services"));
            table.getElementAt(row, 11).addWidget(denials(summary));
            if (summary.standingBy)
            {
                WPushButton check = new WPushButton("Check now");
                check.setToolTip("Asks " + nameOf(summary.clientID) + " for its updates, checks its configuration files, runs its policies' tests and lists its services now - only reading");
                check.clicked().addListener(this, () -> check(List.of(summary.clientID), check, List.of()));
                table.getElementAt(row, 12).addWidget(check);
            }
            row++;
        }
    }

    /** when updates were last checked, in red - only when the daily check is overdue (it's checked automatically, so otherwise it's recent) */
    private String overdue(long checked)
    {
        int hours = service().getCheckHours();
        if (hours <= 0 || System.currentTimeMillis() - checked < hours * 60 * 60000L)
        {
            return "";
        }
        return "<br/><span style='color: " + CRITICAL + "; font-weight: 600;' title='" + escape("Updates are checked every " + hours + " hours; this was last checked " + ago(checked)) + "'>checked " + escape(ago(checked)) + "</span>";
    }

    /** the client column stays put as the table scrolls sideways: its cells keep their row's background */
    private static final String FROZEN = "position: sticky; left: 0; z-index: 5; box-shadow: 1px 0 0 rgba(11,11,11,0.10); background: ";

    /** a frozen cell's own solid background (the table's colours are its cells', so it can't inherit one): the header's, or its stripe's */
    private String frozen(int row)
    {
        return FROZEN + (row == 0 ? "#e3eaf1;" : row % 2 == 1 ? "#f9f9f9;" : "#f5f7f9;");
    }

    /** a client's SELinux denials since the count before: a link to them on its SELinux tab, the most denied domain under it; "-" without SELinux */
    private eu.webtoolkit.jwt.WWidget denials(Summary summary)
    {
        com.delcyon.capo.resources.SelinuxService.DenialCount count = summary.denials;
        if (count == null)
        {
            return html(muted("not counted", "Its SELinux denials are counted with its configuration checks, at least daily - or Check now"));
        }
        if (count.selinux == false)
        {
            return html(muted("-", "SELinux isn't on" + (count.mode.isEmpty() ? "" : " (" + count.mode + ")") + ", as of " + ago(count.checked)));
        }
        if (count.problem.isEmpty() == false)
        {
            return html(muted("couldn't count", count.problem + " (" + ago(count.checked) + ")"));
        }
        String tip = denialsSaid(count);
        //to its denials, looking back far enough to show those counted
        String since = selinux().sinceKeyword(count.from, System.currentTimeMillis());
        eu.webtoolkit.jwt.WAnchor link = new eu.webtoolkit.jwt.WAnchor(new eu.webtoolkit.jwt.WLink("/clients/" + summary.clientID + "?tab=SELinux&view=Denials&item=" + since), String.format("%,d", count.total));
        link.setToolTip(tip + "\nOpens its SELinux denials");
        String color = count.total == 0 ? MUTED : count.total > count.permissive ? CRITICAL : "#8a6d3b";
        link.setAttributeValue("style", "font-weight: 600; color: " + color + ";");
        WContainerWidget cell = new WContainerWidget();
        cell.addWidget(link);
        if (count.byDomain.isEmpty() == false)
        {
            String top = count.byDomain.keySet().iterator().next();
            cell.addWidget(html(" " + muted(top + " " + count.count(top) + (count.byDomain.size() > 1 ? " +" + (count.byDomain.size() - 1) : ""), tip)));
        }
        return cell;
    }

    /** "12 denials since 2026-12-29 14:00 (counted 3 h ago, enforcing), 2 only logged:" and a line a domain */
    private String denialsSaid(com.delcyon.capo.resources.SelinuxService.DenialCount count)
    {
        StringBuilder said = new StringBuilder(plural(count.total, "denial") + " since " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(count.from)) + " (counted " + ago(count.checked) + (count.mode.isEmpty() ? "" : ", " + count.mode) + ")");
        if (count.permissive > 0)
        {
            said.append(count.permissive == count.total ? ", all only logged" : ", " + count.permissive + " only logged");
        }
        count.byDomain.forEach((domain, classes) -> {
            List<String> each = new ArrayList<String>();
            classes.forEach((kind, number) -> each.add(kind + " " + number));
            said.append("\n").append(domain).append(": ").append(count.count(domain)).append(" - ").append(String.join(", ", each));
        });
        return said.toString();
    }

    private com.delcyon.capo.resources.SelinuxService selinux()
    {
        return ((com.delcyon.capo.server.CapoServer) com.delcyon.capo.CapoApplication.getApplication()).getSelinuxService();
    }

    /** a client's services as they should be, as the configuration column; those that failed under it, named in its tip */
    private String services(Summary summary)
    {
        if (summary.servicesListed == 0)
        {
            return muted("not listed", "Its services haven't been listed yet: Check now, or its Services tab");
        }
        int percent = summary.servicesConformance();
        String note = summary.servicesOk + " of " + plural(summary.servicesCounted, "service") + " as they should be (" + summary.servicesAsPolicy + " of " + summary.servicesWanted + " as its configuration policies say, " + summary.servicesFailed.size() + " failed), listed " + ago(summary.servicesListed);
        String shown = percent < 0 ? muted("none to check", note) : meter(percent, TABLE_METER) + " <span title='" + escape(note) + "'>" + percent + "%</span> " + muted(summary.servicesOk + "/" + summary.servicesCounted, note);
        if (summary.servicesFailed.isEmpty() == false)
        {
            shown += "<br/><span style='color: " + CRITICAL + "; font-weight: 600;' title='" + escape("failed: " + String.join(", ", summary.servicesFailed)) + "'>" + summary.servicesFailed.size() + " failed</span>";
        }
        if (summary.servicesHeld.isEmpty() == false)
        {
            shown += "<br/><span style='color: #8a6d3b;' title='" + escape("held - changed by hand, not as its policy says (Apply policy on its Services tab puts them back): " + String.join(", ", summary.servicesHeld)) + "'>\u23f8 " + summary.servicesHeld.size() + " held</span>";
        }
        return shown;
    }

    // ===================================== one machine =====================================

    /** one client's SELinux denials since its count before, by domain, and in each by class */
    private void showDenials(Summary summary)
    {
        com.delcyon.capo.resources.SelinuxService.DenialCount count = summary.denials;
        if (count == null || count.selinux == false || count.problem.isEmpty() == false || count.total == 0)
        {
            return;
        }
        WText heading = new WText("SELinux denials", TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-size: 1.1em; font-weight: 600; margin: 16px 0 6px 0;");
        system.addWidget(heading);
        WText said = new WText(denialsSaid(count).split("\n")[0] + ", by the domain denied:", TextFormat.Plain);
        said.setInline(false);
        said.setAttributeValue("style", "color: " + MUTED + "; margin-bottom: 4px;");
        system.addWidget(said);
        WTable domains = new WTable();
        domains.addStyleClass("table table-condensed table-striped");
        domains.setHeaderCount(1);
        String[] headers = { "Domain", "Denials", "By class" };
        for (int column = 0; column < headers.length; column++)
        {
            domains.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        int row = 1;
        for (Map.Entry<String, Map<String, Integer>> domain : count.byDomain.entrySet())
        {
            List<String> each = new ArrayList<String>();
            domain.getValue().forEach((kind, number) -> each.add(kind + " " + number));
            domains.getElementAt(row, 0).addWidget(new WText(domain.getKey(), TextFormat.Plain));
            domains.getElementAt(row, 1).addWidget(new WText(String.format("%,d", count.count(domain.getKey())), TextFormat.Plain));
            domains.getElementAt(row, 2).addWidget(new WText(String.join(", ", each), TextFormat.Plain));
            row++;
        }
        //only the table scrolls
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "max-height: 260px; overflow: auto; max-width: 900px;");
        box.addWidget(domains);
        system.addWidget(box);
        eu.webtoolkit.jwt.WAnchor link = new eu.webtoolkit.jwt.WAnchor(new eu.webtoolkit.jwt.WLink("/clients/" + summary.clientID + "?tab=SELinux&view=Denials&item=" + selinux().sinceKeyword(count.from, System.currentTimeMillis())), "See them on its SELinux tab");
        system.addWidget(link);
    }

    /** a client's machine, when one's shown: what it is, its disks and its network */
    /** how often its configuration, policy tests and integrity scans run, and which policy says so */
    private void showSchedules(String clientID)
    {
        WText heading = new WText("Schedules", TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-size: 1.1em; font-weight: 600; margin: 16px 0 6px 0;");
        system.addWidget(heading);
        try
        {
            StringBuilder html = new StringBuilder("<table class='capo-keyvalue' style='border-collapse: collapse; font-size: 13px;'>");
            for (com.delcyon.capo.server.Schedule schedule : server().getClientStatusService().schedulesFor(clientID))
            {
                String label = schedule.kind.equals("configuration") ? "Configuration" : schedule.kind.equals("compliance") ? "Policy tests" : schedule.kind.equals("denials") ? "SELinux denials counted" : "Integrity scan";
                html.append("<tr><td>").append(label).append("</td><td>").append(escape(schedule.describe())).append("</td><td>")
                        .append(schedule.notes.isEmpty() ? "" : muted(String.join("; ", schedule.notes), "")).append("</td></tr>");
            }
            html.append("</table>");
            system.addWidget(html(html.toString()));
            system.addWidget(html(muted("Set by a policy's Check every (configuration: its Configuration tab > Policies; policy tests: a compliance policy's every; integrity: a base policy's, a tag's or its own modification's every) - its own beats one naming it, which beats a tag's, which beats every client's, then the higher priority.", "")));
        }
        catch (Exception exception)
        {
            system.addWidget(html(muted("Couldn't work out its schedules: " + exception.getMessage(), "")));
        }
    }

    private void showSystem(Summary summary)
    {
        system.clear();
        if (summary == null)
        {
            return;
        }
        showSchedules(summary.clientID);
        showDenials(summary);
        SystemFacts facts = summary.facts;
        WText heading = new WText("System", TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-size: 1.1em; font-weight: 600; margin: 16px 0 6px 0;");
        system.addWidget(heading);
        if (facts == null)
        {
            system.addWidget(html(muted(nameOf(summary.clientID) + " hasn't reported its system yet: clients report it from release 0.1.18.30, every " + "10 minutes while connected (and on Check now).", "")));
            return;
        }
        StringBuilder html = new StringBuilder("<div style='display: flex; flex-wrap: wrap; gap: 12px; margin-bottom: 10px;'>");
        tile(html, "Up", facts.uptime < 0 ? "\u2014" : duration(facts.uptime), facts.uptime < 0 ? "" : "since " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(facts.time - facts.uptime * 1000)), null);
        tile(html, "Load", facts.load1 < 0 ? "\u2014" : String.format("%.2f", facts.load1), facts.load1 < 0 ? "" : String.format("%.2f, %.2f over 5 and 15 min; ", facts.load5, facts.load15) + plural(facts.cpus, "CPU"), facts.load1 < 0 || facts.cpus <= 0 ? null : usageMeter((int) Math.min(100, Math.round(facts.load1 * 100 / facts.cpus)), 200));
        int memory = facts.memoryPercent();
        tile(html, "Memory in use", memory < 0 ? "\u2014" : memory + "%", memory < 0 ? "" : bytes(facts.memoryTotal - facts.memoryAvailable) + " of " + bytes(facts.memoryTotal) + (facts.swapTotal > 0 ? "; swap " + bytes(facts.swapTotal - facts.swapFree) + " of " + bytes(facts.swapTotal) : "; no swap"), memory < 0 ? null : usageMeter(memory, 200));
        tile(html, "Machine", facts.os.isEmpty() ? "\u2014" : facts.os, "kernel " + facts.kernel + " " + facts.arch, null);
        html.append("</div>");
        system.addWidget(html(html.toString()));
        system.addWidget(html(muted("As " + summary.name() + " reported it " + ago(facts.time) + "; asked for every 10 minutes while it's connected.", "")));

        WTable disks = new WTable();
        disks.addStyleClass("table table-condensed table-striped");
        disks.setHeaderCount(1);
        String[] diskHeaders = { "Disk", "Device", "Type", "Size", "Used", "Free", "" };
        for (int column = 0; column < diskHeaders.length; column++)
        {
            disks.getElementAt(0, column).addWidget(new WText(diskHeaders[column], TextFormat.Plain));
        }
        int row = 1;
        for (SystemFacts.Disk disk : facts.disks)
        {
            disks.getElementAt(row, 0).addWidget(new WText(disk.mount, TextFormat.Plain));
            disks.getElementAt(row, 1).addWidget(new WText(disk.device, TextFormat.Plain));
            disks.getElementAt(row, 2).addWidget(new WText(disk.type, TextFormat.Plain));
            disks.getElementAt(row, 3).addWidget(new WText(bytes(disk.size), TextFormat.Plain));
            disks.getElementAt(row, 4).addWidget(new WText(bytes(disk.used), TextFormat.Plain));
            disks.getElementAt(row, 5).addWidget(new WText(bytes(disk.available), TextFormat.Plain));
            disks.getElementAt(row, 6).addWidget(html(usage(disk.percent(), 120, bytes(disk.used) + " of " + bytes(disk.used + disk.available) + " used")));
            row++;
        }
        system.addWidget(disks);

        WTable network = new WTable();
        network.addStyleClass("table table-condensed table-striped");
        network.setHeaderCount(1);
        String[] networkHeaders = { "Interface", "MAC", "Addresses", "" };
        for (int column = 0; column < networkHeaders.length; column++)
        {
            network.getElementAt(0, column).addWidget(new WText(networkHeaders[column], TextFormat.Plain));
        }
        row = 1;
        for (SystemFacts.NetworkInterface networkInterface : facts.interfaces)
        {
            network.getElementAt(row, 0).addWidget(new WText(networkInterface.name, TextFormat.Plain));
            network.getElementAt(row, 1).addWidget(new WText(networkInterface.mac.isEmpty() ? "\u2014" : networkInterface.mac, TextFormat.Plain));
            network.getElementAt(row, 2).addWidget(new WText(String.join(", ", networkInterface.addresses), TextFormat.Plain));
            network.getElementAt(row, 3).addWidget(html(networkInterface.up ? dot(GOOD) + " up" : dot("#c2c2c2") + " " + muted("down", "")));
            row++;
        }
        system.addWidget(network);
    }

    /** every interface's addresses and MAC, for a tooltip: a new line each */
    private String addressesTip(SystemFacts facts)
    {
        if (facts == null)
        {
            return "";
        }
        StringBuilder tip = new StringBuilder();
        for (SystemFacts.NetworkInterface networkInterface : facts.interfaces)
        {
            tip.append("\n").append(networkInterface.name).append(networkInterface.mac.isEmpty() ? "" : " " + networkInterface.mac).append(networkInterface.addresses.isEmpty() ? "" : ": " + String.join(", ", networkInterface.addresses)).append(networkInterface.up ? "" : " (down)");
        }
        return tip.toString();
    }

    /** the 1-minute load, with a meter of it against the CPUs */
    private String load(SystemFacts facts, String age)
    {
        String tip = String.format("load %.2f, %.2f, %.2f over 1, 5 and 15 minutes on %s, %s", facts.load1, facts.load5, facts.load15, plural(facts.cpus, "CPU"), age);
        if (facts.cpus <= 0)
        {
            return "<span title='" + escape(tip) + "'>" + String.format("%.2f", facts.load1) + "</span>";
        }
        return usageMeter((int) Math.min(100, Math.round(facts.load1 * 100 / facts.cpus)), 60) + " <span title='" + escape(tip) + "' style='font-variant-numeric: tabular-nums;'>" + String.format("%.2f", facts.load1) + "</span>";
    }

    /** a cell kept on one line */
    private WText oneLine(String html)
    {
        return html(oneLineHtml(html));
    }

    private String oneLineHtml(String html)
    {
        return "<span style='white-space: nowrap;'>" + html + "</span>";
    }

    /** a use meter with its percentage */
    private String usage(int percent, int width, String tip)
    {
        return usageMeter(percent, width) + " <span title='" + escape(tip) + "' style='font-variant-numeric: tabular-nums;'>" + (percent >= 90 ? "<span style='color: " + CRITICAL + "; font-weight: 600;'>! </span>" : "") + percent + "%</span>";
    }

    /**
     * How full something is: one color: green under 50%, then yellow-green (50%), yellow (60%), orange (75%) and red
     * (90% and over, where the ! is). The track is a pale grey.
     */
    private String usageMeter(int percent, int width)
    {
        int clamped = Math.max(0, Math.min(100, percent));
        int filled = (int) Math.round(clamped * width / 100.0);
        String color = usageColor(clamped);
        return "<svg width='" + width + "' height='8' style='vertical-align: middle;' role='img' aria-label='" + percent + "% used'><title>" + percent + "% used</title>"
                + "<rect x='0' y='0' width='" + width + "' height='8' rx='4' fill='#e3e5e8'/>"
                + (filled > 0 ? "<rect x='0' y='0' width='" + filled + "' height='8' rx='4' fill='" + color + "'/>" : "") + "</svg>";
    }

    /** the steps: green, yellow-green, yellow, orange, red, and the percentage each starts at */
    private static final String[] USAGE_STEPS = {"#2e9e44", "#8cbf26", "#e8cf1a", "#ee8a1c", CRITICAL};
    private static final int[] USAGE_STARTS = {0, 50, 60, 75, 90};

    private String usageColor(int percent)
    {
        int step = 0;
        while (step + 1 < USAGE_STARTS.length && percent >= USAGE_STARTS[step + 1])
        {
            step++;
        }
        return USAGE_STEPS[step];
    }

    /** 1.5 GiB, 932 MiB, 2.1 TiB */
    private String bytes(long bytes)
    {
        String[] units = { "B", "KiB", "MiB", "GiB", "TiB", "PiB" };
        double value = Math.max(0, bytes);
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1)
        {
            value /= 1024;
            unit++;
        }
        return (value >= 100 || unit == 0 ? String.format("%.0f", value) : String.format("%.1f", value)) + " " + units[unit];
    }

    /** 3 d 4 h, 5 h 12 min, 7 min */
    private String duration(long seconds)
    {
        long minutes = seconds / 60, hours = minutes / 60, days = hours / 24;
        return days > 0 ? days + " d " + (hours % 24) + " h" : hours > 0 ? hours + " h " + (minutes % 60) + " min" : minutes + " min";
    }

    // ===================================== checking =====================================

    /** the clients here that aren't connected: a check can't ask them, so the page says they weren't checked */
    private List<String> notConnected()
    {
        try
        {
            List<String> those = new java.util.ArrayList<String>();
            for (Summary summary : service().summaries(clients.call()))
            {
                if (summary.standingBy == false)
                {
                    those.add(nameOf(summary.clientID));
                }
            }
            return those;
        }
        catch (Exception exception)
        {
            return List.of();
        }
    }

    private List<String> standingBy()
    {
        try
        {
            return standingBy(service().summaries(clients.call()));
        }
        catch (Exception exception)
        {
            return List.of();
        }
    }

    private List<String> standingBy(List<Summary> summaries)
    {
        List<String> ids = new ArrayList<String>();
        for (Summary summary : summaries)
        {
            if (summary.standingBy)
            {
                ids.add(summary.clientID);
            }
        }
        return ids;
    }

    /** checks ids now; skipped: the clients that couldn't be asked (not connected), named in what it says */
    private void check(List<String> ids, WPushButton button, List<String> skipped)
    {
        String notChecked = skipped.isEmpty() ? "" : " Not checked - not connected, so what's shown for them is as last checked: " + String.join(", ", skipped) + ".";
        if (ids.isEmpty())
        {
            message.setText("No client here is connected to check." + notChecked);
            return;
        }
        busy.run(button, "Checking " + (ids.size() == 1 ? nameOf(ids.get(0)) : plural(ids.size(), "client")), () -> {
            return service().checkNow(ids);
        }, (List<Summary> checked) -> {
            message.setText("Checked " + (checked.size() == 1 ? nameOf(checked.get(0).clientID) : plural(checked.size(), "client")) + "." + notChecked);
            load();
        }, exception -> message.setText("Couldn't check: " + exception.getMessage()));
    }

    // ===================================== drawing =====================================

    private WText html(String html)
    {
        return new WText(html, TextFormat.UnsafeXHTML);
    }

    /** a magnitude bar on its column's scale: 4px rounded data end, anchored at the left; nothing drawn at zero */
    private String bar(int value, int maximum, String title)
    {
        int width = value <= 0 ? 0 : Math.max(4, (int) Math.round(value * (double) BAR_WIDTH / maximum));
        StringBuilder svg = new StringBuilder("<svg width='" + BAR_WIDTH + "' height='10' style='vertical-align: middle;' role='img' aria-label='" + escape(title) + "'><title>" + escape(title) + "</title>");
        svg.append("<line x1='0.5' y1='0' x2='0.5' y2='10' stroke='#c2c2c2' stroke-width='1'/>");
        if (width > 0)
        {
            svg.append("<path d='M0,1 H").append(width - 4).append(" Q").append(width).append(",1 ").append(width).append(",5 Q").append(width).append(",9 ").append(width - 4).append(",9 H0 Z' fill='").append(BAR).append("'/>");
        }
        svg.append("</svg>");
        return svg + " <span style='display: inline-block; min-width: 3em; color: " + INK + "; font-variant-numeric: tabular-nums;'>" + String.format("%,d", value) + "</span>";
    }

    /** a meter: the fill carries the state (in place, some off, many off), on a lighter track of the same color */
    private String meter(int percent, int width)
    {
        String color = color(percent);
        int filled = (int) Math.round(percent * width / 100.0);
        return "<svg width='" + width + "' height='8' style='vertical-align: middle;' role='img' aria-label='" + percent + "% in place'><title>" + percent + "% in place</title>"
                + "<rect x='0' y='0' width='" + width + "' height='8' rx='4' fill='" + color + "' fill-opacity='0.22'/>"
                + (filled > 0 ? "<rect x='0' y='0' width='" + filled + "' height='8' rx='4' fill='" + color + "'/>" : "") + "</svg>";
    }

    private String color(int percent)
    {
        return percent >= 100 ? GOOD : percent >= 80 ? WARNING : CRITICAL;
    }

    private String dot(String color)
    {
        return "<svg width='10' height='10' style='vertical-align: middle;' aria-hidden='true'><circle cx='5' cy='5' r='4' fill='" + color + "'/></svg>";
    }

    private String muted(String text, String title)
    {
        return "<span style='color: " + MUTED + ";'" + (title.isEmpty() ? "" : " title='" + escape(title) + "'") + ">" + escape(text) + "</span>";
    }

    private String plural(int count, String noun)
    {
        return String.format("%,d", count) + " " + noun + (count == 1 ? "" : "s");
    }

    /** how long ago, roughly: 5 min ago, 3 h ago, 2 days ago */
    private String ago(long time)
    {
        if (time <= 0)
        {
            return "never";
        }
        long minutes = Math.max(0, (System.currentTimeMillis() - time) / 60000);
        return minutes < 1 ? "just now" : minutes < 60 ? minutes + " min ago" : minutes < 48 * 60 ? (minutes / 60) + " h ago" : (minutes / 1440) + " days ago";
    }

    private String escape(String text)
    {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }
}
