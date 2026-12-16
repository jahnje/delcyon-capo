package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.time.Duration;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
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
public class WClientIntegrityPanel extends WContainerWidget
{
    /** the most changes listed */
    private static final int MAXIMUM_ROWS = 500;

    private String clientID;
    private final WText message = new WText("", TextFormat.Plain);
    private final WTable statusTable = new WTable();
    private final WPushButton startTracking = new WPushButton("Start tracking");
    private final WPushButton scanNow = new WPushButton("Scan now");
    private final WPushButton stopTracking = new WPushButton("Stop tracking");
    private final WText changesHeading = new WText("", TextFormat.Plain);
    private final WTable changesTable = new WTable();
    private final WTimer timer = new WTimer();
    private final eu.webtoolkit.jwt.WProgressBar progressBar = new eu.webtoolkit.jwt.WProgressBar();
    private final WText progressText = new WText("", TextFormat.Plain);

    public WClientIntegrityPanel()
    {
        setMargin(10);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-bottom: 10px;");
        addWidget(message);
        statusTable.addStyleClass("table table-condensed");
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
        addWidget(buttons);
        changesHeading.setInline(false);
        changesHeading.setMargin(15, Side.Top);
        changesHeading.setAttributeValue("style", "font-weight: bold;");
        addWidget(changesHeading);
        changesTable.addStyleClass("table table-condensed");
        changesTable.setHeaderCount(1);
        addWidget(changesTable);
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
        this.clientID = clientID;
    }

    private IntegrityService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getIntegrityService();
    }

    public void load()
    {
        refreshStatus();
        loadChanges();
    }

    private void act(String action)
    {
        try
        {
            switch (action)
            {
                case "start":
                    service().startTracking(clientID);
                    message.setText("Bringing " + clientID + " in: scanning it now; that scan becomes its baseline, and it's scanned every day after.");
                    break;
                case "scan":
                    service().scanNow(clientID);
                    message.setText("Scanning " + clientID + ".");
                    break;
                case "stop":
                    service().stopTracking(clientID);
                    message.setText(clientID + " isn't scanned on a schedule any more; its baseline and changes stay.");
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
            if (running)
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

    /** the pending changes, most severe first */
    private void loadChanges()
    {
        try
        {
            List<Element> changes = service().getPendingChanges(clientID);
            changes.sort(Comparator.comparingInt((Element change) -> Integer.parseInt(change.getAttribute("severity"))).reversed().thenComparing(change -> change.getAttribute("path")));
            changesTable.clear();
            changesHeading.setText(changes.isEmpty() ? "No changes waiting since the baseline." : changes.size() + " changes waiting since the baseline" + (changes.size() > MAXIMUM_ROWS ? " (the " + MAXIMUM_ROWS + " most severe shown)" : "") + ":");
            if (changes.isEmpty())
            {
                return;
            }
            String[] headers = { "Severity", "Change", "Path", "What changed", "First seen" };
            for (int column = 0; column < headers.length; column++)
            {
                changesTable.getElementAt(0, column).addWidget(new WText(headers[column]));
            }
            int row = 1;
            for (Element change : changes.subList(0, Math.min(changes.size(), MAXIMUM_ROWS)))
            {
                changesTable.getElementAt(row, 0).addWidget(new WText(change.getAttribute("severity"), TextFormat.Plain));
                changesTable.getElementAt(row, 1).addWidget(new WText(change.getAttribute("kind") + ("directory".equals(change.getAttribute("type")) ? " directory" : ""), TextFormat.Plain));
                changesTable.getElementAt(row, 2).addWidget(new WText(change.getAttribute("path"), TextFormat.Plain));
                changesTable.getElementAt(row, 3).addWidget(new WText(describe(change), TextFormat.Plain));
                changesTable.getElementAt(row, 4).addWidget(new WText(change.getAttribute("firstSeen"), TextFormat.Plain));
                row++;
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load " + clientID + "'s changes", exception);
            changesHeading.setText("Couldn't load the changes: " + exception.getMessage());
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
