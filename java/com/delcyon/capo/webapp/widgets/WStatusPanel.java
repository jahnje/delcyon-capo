package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.ClientStatusService;
import com.delcyon.capo.server.ClientStatusService.Summary;
import com.delcyon.capo.server.RepositoryChanges.Changes;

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
public class WStatusPanel extends WContainerWidget implements QuietRefresh
{
    private static final String INK = "#191919";
    private static final String MUTED = "#666666";
    private static final String BAR = "#257de0";
    private static final String GOOD = "#0aac23";
    private static final String WARNING = "#fbb315";
    private static final String CRITICAL = "#dc3c3d";
    private static final int BAR_WIDTH = 160;

    private final WText title = new WText("", TextFormat.Plain);
    private final WText introduction = new WText("", TextFormat.Plain);
    private final WText tiles = new WText("", TextFormat.UnsafeXHTML);
    private final WPushButton checkAll = new WPushButton("Check them all now");
    private final WText message = new WText("", TextFormat.Plain);
    private final WTable table = new WTable();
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
        tiles.setInline(false);
        addWidget(tiles);
        WContainerWidget actions = new WContainerWidget();
        actions.setAttributeValue("style", "margin: 12px 0;");
        actions.addWidget(checkAll);
        message.setAttributeValue("style", "margin-left: 10px;");
        actions.addWidget(message);
        addWidget(actions);
        checkAll.setToolTip("Asks each connected client for its updates and checks its configuration files now - only reading, nothing's changed");
        checkAll.clicked().addListener(this, () -> check(standingBy(), checkAll));
        table.addStyleClass("table table-condensed table-striped");
        table.setHeaderCount(1);
        addWidget(table);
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

    /** every client */
    public void showAll()
    {
        show("All clients", "Every client: the updates it's waiting for, the changes since its integrity baseline to approve, and how many of its configuration files are in place.", () -> server().getReleaseService().listClients());
    }

    /** the clients a tag has */
    public void showTag(String tag)
    {
        show("Clients tagged " + tag, "The clients tagged " + tag + ": the updates each is waiting for, the changes since its integrity baseline to approve, and how many of its configuration files are in place.", () -> server().getReleaseService().clientsTagged(tag));
    }

    /** one client */
    public void showClient(String clientID)
    {
        show(clientID, "The updates " + clientID + " is waiting for, the changes since its integrity baseline to approve, and how many of its configuration files are in place.", () -> List.of(clientID));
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
        if (isVisible() && (changes.getClients().isEmpty() == false || changes.touches("/configuration")))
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
        checkAll.setText(summaries.size() == 1 ? "Check it now" : "Check them all now");
        checkAll.setHidden(standingBy(summaries).isEmpty());
    }

    // ===================================== headline figures =====================================

    private void showTiles(List<Summary> summaries)
    {
        int updates = 0, updatesKnown = 0, changes = 0, tracked = 0, inPlace = 0, checked = 0, rules = 0, standingBy = 0;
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
            lastChecked = Math.max(lastChecked, summary.updatesChecked);
        }
        int count = summaries.size();
        StringBuilder html = new StringBuilder("<div style='display: flex; flex-wrap: wrap; gap: 12px;'>");
        tile(html, "Updates waiting", updatesKnown == 0 ? "\u2014" : String.format("%,d", updates), updatesKnown == 0 ? "not checked yet" : "on " + updatesKnown + " of " + plural(count, "client") + " checked" + (lastChecked > 0 ? ", last " + ago(lastChecked) : ""), null);
        tile(html, "Changes to approve", tracked == 0 ? "\u2014" : String.format("%,d", changes), tracked == 0 ? "none tracked for integrity" : "since the baselines of " + tracked + " of " + plural(count, "client"), null);
        int percent = checked == 0 ? -1 : (int) Math.floor(inPlace * 100.0 / checked);
        tile(html, "Configuration in place", percent < 0 ? "\u2014" : percent + "%", rules == 0 ? "no configuration files" : checked == 0 ? plural(rules, "file") + ", not checked yet" : inPlace + " of " + plural(checked, "file") + " checked" + (checked < rules ? " (" + (rules - checked) + " not yet)" : ""), percent < 0 ? null : meter(percent, 200));
        tile(html, "Connected", standingBy + " of " + count, standingBy == count ? "every one connected" : (count - standingBy) + " not connected now", null);
        html.append("</div>");
        tiles.setText(html.toString());
    }

    private void tile(StringBuilder html, String label, String value, String note, String figure)
    {
        html.append("<div style='border: 1px solid rgba(11,11,11,0.10); border-radius: 6px; padding: 10px 14px; min-width: 200px; background: #ffffff;'>");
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
        String[] headers = { "Client", "Connected", "Updates waiting", "Changes to approve", "Configuration in place", "" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        int maximumUpdates = 1, maximumChanges = 1;
        for (Summary summary : summaries)
        {
            maximumUpdates = Math.max(maximumUpdates, summary.updates);
            maximumChanges = Math.max(maximumChanges, summary.changes);
        }
        int row = 1;
        for (Summary summary : summaries)
        {
            WText name = new WText(summary.hostname.isEmpty() || summary.hostname.equals(summary.clientID) ? summary.clientID : summary.clientID + " \u2014 " + summary.hostname, TextFormat.Plain);
            name.setToolTip(summary.describe());
            if (openClient != null && summaries.size() > 1)
            {
                name.setAttributeValue("style", "color: #337ab7; cursor: pointer; text-decoration: underline;");
                name.setToolTip("Open " + summary.clientID + "\n" + summary.describe());
                String clientID = summary.clientID;
                name.clicked().addListener(this, () -> openClient.accept(clientID));
            }
            table.getElementAt(row, 0).addWidget(name);
            table.getElementAt(row, 1).addWidget(html(summary.standingBy ? dot(GOOD) + " connected" : dot("#c2c2c2") + " <span style='color: " + MUTED + ";'>not connected</span>"));
            table.getElementAt(row, 2).addWidget(html(summary.updates < 0
                    ? muted(summary.updatesProblem.isEmpty() ? "not checked" : "couldn't check", summary.updatesProblem)
                    : bar(summary.updates, maximumUpdates, plural(summary.updates, "update") + " waiting, checked " + ago(summary.updatesChecked)) + " " + muted(ago(summary.updatesChecked), "")));
            table.getElementAt(row, 3).addWidget(html(summary.tracked == false
                    ? muted("not tracked", "")
                    : bar(summary.changes, maximumChanges, plural(summary.changes, "change") + " since the baseline to approve" + (summary.lastScan > 0 ? ", last scanned " + ago(summary.lastScan) : "")) + (summary.lastScan > 0 ? " " + muted("scanned " + ago(summary.lastScan), "") : "")));
            int percent = summary.conformance();
            table.getElementAt(row, 4).addWidget(html(summary.rules == 0 ? muted("no files", "") : percent < 0 ? muted(plural(summary.rules, "file") + ", not checked", "") : meter(percent, 120) + " <span title='" + escape(summary.inPlace + " of " + summary.checked + " checked files in place") + "'>" + mark(percent) + " " + percent + "%</span> " + muted(summary.inPlace + "/" + summary.checked, "")));
            if (summary.standingBy)
            {
                WPushButton check = new WPushButton("Check now");
                check.setToolTip("Asks " + summary.clientID + " for its updates and checks its configuration files now - only reading");
                check.clicked().addListener(this, () -> check(List.of(summary.clientID), check));
                table.getElementAt(row, 5).addWidget(check);
            }
            row++;
        }
    }

    // ===================================== checking =====================================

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

    private void check(List<String> ids, WPushButton button)
    {
        if (ids.isEmpty())
        {
            message.setText("No client here is connected to check.");
            return;
        }
        busy.run(button, "Checking " + (ids.size() == 1 ? ids.get(0) : plural(ids.size(), "client")), () -> {
            return service().checkNow(ids);
        }, (List<Summary> checked) -> {
            message.setText("Checked " + (checked.size() == 1 ? checked.get(0).clientID : plural(checked.size(), "client")) + ".");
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

    /** the meter's state as a mark, so it isn't color alone */
    private String mark(int percent)
    {
        return "<span style='color: " + (percent >= 100 ? "#006c10" : percent >= 80 ? "#8a5d00" : CRITICAL) + "; font-weight: 600;'>" + (percent >= 100 ? "\u2713" : percent >= 80 ? "!" : "\u2717") + "</span>";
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
