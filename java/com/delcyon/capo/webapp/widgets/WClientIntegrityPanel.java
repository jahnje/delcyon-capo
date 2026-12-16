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
    private final WContainerWidget changeDetail = new WContainerWidget();
    private final WPushButton approveAll = new WPushButton("Approve all");
    /** the changes listed, in order, and the one selected */
    private List<Element> listedChanges = new java.util.ArrayList<Element>();
    /** every pending change, for counting what's under a directory */
    private List<Element> allChanges = new java.util.ArrayList<Element>();
    private final eu.webtoolkit.jwt.WLineEdit approveUnderPath = new eu.webtoolkit.jwt.WLineEdit();
    private String selectedPath;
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
        WContainerWidget changesBar = new WContainerWidget();
        changesBar.setMargin(4, Side.Bottom);
        approveAll.clicked().addListener(this, this::approveAll);
        changesBar.addWidget(approveAll);
        //a directory and everything under it into the baseline
        changesBar.addWidget(new WText(" or everything under ", TextFormat.Plain));
        approveUnderPath.setPlaceholderText("/home/jeremiah");
        approveUnderPath.setAttributeValue("style", "width: 320px; display: inline-block;");
        approveUnderPath.enterPressed().addListener(this, () -> approveUnder(approveUnderPath.getText().trim()));
        changesBar.addWidget(approveUnderPath);
        WPushButton approveUnderButton = new WPushButton("Approve");
        approveUnderButton.setMargin(4, Side.Left);
        approveUnderButton.clicked().addListener(this, () -> approveUnder(approveUnderPath.getText().trim()));
        changesBar.addWidget(approveUnderButton);
        addWidget(changesBar);
        //the list beside the selected change, as the file explorer has them
        WContainerWidget changesRow = new WContainerWidget();
        changesRow.setAttributeValue("style", "display: flex; gap: 12px; align-items: flex-start;");
        WContainerWidget listColumn = new WContainerWidget();
        listColumn.setAttributeValue("style", "flex: 1 1 55%; min-width: 0; max-height: 620px; overflow: auto; border: 1px solid #ddd;");
        changesTable.setHeaderCount(1);
        changesTable.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        listColumn.addWidget(changesTable);
        changesRow.addWidget(listColumn);
        changeDetail.setAttributeValue("style", "flex: 1 1 45%; min-width: 0; max-height: 620px; overflow: auto; border: 1px solid #ddd; padding: 10px 14px;");
        changesRow.addWidget(changeDetail);
        addWidget(changesRow);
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

    /** the pending changes, most severe first, beside the selected one */
    private void loadChanges()
    {
        try
        {
            List<Element> changes = service().getPendingChanges(clientID);
            changes.sort(Comparator.comparingInt((Element change) -> Integer.parseInt(change.getAttribute("severity"))).reversed().thenComparing(change -> change.getAttribute("path")));
            allChanges = changes;
            listedChanges = changes.subList(0, Math.min(changes.size(), MAXIMUM_ROWS));
            changesTable.clear();
            changesHeading.setText(changes.isEmpty() ? "No changes waiting since the baseline." : changes.size() + " changes waiting since the baseline" + (changes.size() > MAXIMUM_ROWS ? " (the " + MAXIMUM_ROWS + " most severe shown)" : "") + ":");
            approveAll.setHidden(changes.isEmpty());
            approveAll.setText("Approve all " + changes.size());
            approveAll.removeStyleClass("btn-danger");
            if (changes.isEmpty())
            {
                changeDetail.clear();
                changeDetail.addWidget(new WText("Nothing to look at.", TextFormat.Plain));
                return;
            }
            String[] headers = { "Severity", "Change", "Path", "What changed", "First seen" };
            for (int column = 0; column < headers.length; column++)
            {
                WText header = new WText(headers[column], TextFormat.Plain);
                changesTable.getElementAt(0, column).addWidget(header);
                changesTable.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left;");
            }
            int row = 1;
            boolean selectedListed = false;
            for (Element change : listedChanges)
            {
                String path = change.getAttribute("path");
                String[] cells = { change.getAttribute("severity"), change.getAttribute("kind") + ("directory".equals(change.getAttribute("type")) ? " directory" : ""), path, describe(change), firstSeen(change.getAttribute("firstSeen")) };
                for (int column = 0; column < cells.length; column++)
                {
                    eu.webtoolkit.jwt.WTableCell cell = changesTable.getElementAt(row, column);
                    cell.addWidget(new WText(cells[column], TextFormat.Plain));
                    cell.clicked().addListener(this, () -> selectChange(path));
                }
                selectedListed |= path.equals(selectedPath);
                row++;
            }
            if (selectedListed == false)
            {
                selectedPath = listedChanges.get(0).getAttribute("path");
            }
            styleRows();
            showChange();
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load " + clientID + "'s changes", exception);
            changesHeading.setText("Couldn't load the changes: " + exception.getMessage());
        }
    }

    /** alternate rows shaded, the selected one highlighted */
    private void styleRows()
    {
        for (int row = 1; row <= listedChanges.size(); row++)
        {
            boolean selected = listedChanges.get(row - 1).getAttribute("path").equals(selectedPath);
            String background = selected ? "#d9edf7" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            for (int column = 0; column < 5; column++)
            {
                changesTable.getElementAt(row, column).setAttributeValue("style", "padding: 4px 8px; cursor: pointer; border-bottom: 1px solid #eee; background: " + background + ";" + (column == 2 ? " word-break: break-all;" : "") + (column == 0 ? " text-align: right;" : ""));
            }
        }
    }

    private void selectChange(String path)
    {
        selectedPath = path;
        styleRows();
        showChange();
    }

    private Element selectedChange()
    {
        for (Element change : listedChanges)
        {
            if (change.getAttribute("path").equals(selectedPath))
            {
                return change;
            }
        }
        return null;
    }

    // ===================================== the selected change =====================================

    private void showChange()
    {
        changeDetail.clear();
        Element change = selectedChange();
        if (change == null)
        {
            return;
        }
        String path = change.getAttribute("path");
        WText heading = new WText(path, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-family: monospace; font-weight: bold; font-size: 15px; word-break: break-all;");
        changeDetail.addWidget(heading);
        changeDetail.addWidget(line(change.getAttribute("kind") + ("directory".equals(change.getAttribute("type")) ? " directory" : "") + " - severity " + change.getAttribute("severity") + ", compared as " + change.getAttribute("criteria") + " - first seen "
                + firstSeen(change.getAttribute("firstSeen")), "color: #6c757d;"));

        //what to do about it
        WText feedback = new WText("", TextFormat.Plain);
        feedback.setInline(false);
        WContainerWidget approveBar = new WContainerWidget();
        approveBar.setMargin(8, Side.Top);
        WPushButton approve = new WPushButton("Approve - make this the baseline");
        approve.addStyleClass("btn-primary");
        approve.setToolTip("This change goes into the baseline, as the last scan found it, and stops being reported");
        approve.clicked().addListener(this, () -> act(feedback, () -> service().approve(clientID, List.of(path))));
        approveBar.addWidget(approve);
        changeDetail.addWidget(approveBar);
        changeDetail.addWidget(approveUnderBar(path, feedback));
        changeDetail.addWidget(policyActions(path, feedback));
        changeDetail.addWidget(feedback);

        try
        {
            IntegrityService.ChangeDetail detail = service().getChangeDetail(clientID, path);
            changeDetail.addWidget(section("Properties"));
            changeDetail.addWidget(properties(detail));
            changeDetail.addWidget(section("Contents"));
            changeDetail.addWidget(contents(path, detail));
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load " + path + " of " + clientID, exception);
            changeDetail.addWidget(line("Couldn't load its details: " + exception.getMessage(), "color: #a94442;"));
        }
    }

    /** approve a directory and everything under it: a button for each directory around this change, with how many wait there */
    private WContainerWidget approveUnderBar(String path, WText feedback)
    {
        WContainerWidget bar = new WContainerWidget();
        bar.setMargin(6, Side.Top);
        List<String> directories = new java.util.ArrayList<String>();
        Element change = selectedChange();
        if (change != null && "directory".equals(change.getAttribute("type")))
        {
            directories.add(path);
        }
        for (String directory = parentOf(path); directory.equals("/") == false; directory = parentOf(directory))
        {
            directories.add(directory);
        }
        boolean any = false;
        for (String directory : directories)
        {
            long count = allChanges.stream().filter(pending -> isAtOrUnder(pending.getAttribute("path"), directory)).count();
            if (count < 2 && directory.equals(path) == false)
            {
                continue;
            }
            if (any == false)
            {
                bar.addWidget(new WText("Approve everything under: ", TextFormat.Plain));
                any = true;
            }
            WPushButton button = small(directory + " (" + String.format("%,d", count) + ")", "Every change waiting at or under " + directory + " goes into the baseline");
            button.clicked().addListener(this, () -> act(feedback, () -> service().approveUnder(clientID, directory)));
            bar.addWidget(button);
        }
        return bar;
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
        target.addItem("this client (" + clientID + ")");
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

    /** runs an action that returns a summary, says how it went, and shows the changes as they are now */
    private void act(WText feedback, java.util.concurrent.Callable<String> action)
    {
        try
        {
            String result = action.call();
            //the next change takes the place of one that's gone
            int index = -1;
            for (int position = 0; position < listedChanges.size(); position++)
            {
                if (listedChanges.get(position).getAttribute("path").equals(selectedPath))
                {
                    index = position;
                }
            }
            loadChanges();
            boolean stillThere = selectedChange() != null && selectedChange().getAttribute("path").equals(selectedPath) && listedChanges.stream().anyMatch(change -> change.getAttribute("path").equals(selectedPath));
            if (stillThere == false && listedChanges.isEmpty() == false)
            {
                selectChange(listedChanges.get(Math.max(0, Math.min(index, listedChanges.size() - 1))).getAttribute("path"));
            }
            message.setText(result);
            refreshStatus();
        }
        catch (Exception exception)
        {
            if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false)
            {
                CapoApplication.logger.log(Level.WARNING, "Integrity action on " + clientID + " failed", exception);
            }
            feedback.setText("Couldn't: " + exception.getMessage());
            message.setText("Couldn't: " + exception.getMessage());
            feedback.setAttributeValue("style", "color: #a94442; font-weight: bold; margin-top: 6px; white-space: pre-wrap;");
        }
    }

    private void approveAll()
    {
        if (approveAll.getText().toString().startsWith("Approve all"))
        {
            approveAll.setText("Really approve all " + listedChanges.size() + "?");
            approveAll.addStyleClass("btn-danger");
            return;
        }
        List<String> paths = new java.util.ArrayList<String>();
        for (Element change : listedChanges)
        {
            paths.add(change.getAttribute("path"));
        }
        act(new WText(), () -> service().approve(clientID, paths));
    }

    /** the path as the baseline has it beside how the last scan found it, the differences marked */
    private WTable properties(IntegrityService.ChangeDetail detail)
    {
        WTable table = new WTable();
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px; margin-top: 4px;");
        String[] headers = { "", "Baseline", "Now" };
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
            String[] cells = { attribute + (compared.contains(attribute) ? "" : " (not compared)"), detail.before == null ? "(not in the baseline)" : before, detail.after == null ? "(gone)" : after };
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
                diffWidget.setHeaders("Baseline", "Now");
                diffWidget.setDiff(diff.getDifferences(), WDiffWidget.DiffFormat.CAPO);
                contents.addWidget(diffWidget);
            }
            catch (Exception exception)
            {
                contents.addWidget(line("Couldn't compare them: " + exception.getMessage(), "color: #a94442;"));
            }
        }
        else if (detail.afterContent != null || detail.beforeContent != null)
        {
            contents.addWidget(line(detail.afterContent != null ? "As the last scan found it:" : "As the baseline has it:", "color: #6c757d;"));
            contents.addWidget(text(new String(detail.afterContent != null ? detail.afterContent : detail.beforeContent, java.nio.charset.StandardCharsets.UTF_8)));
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
                    live.addWidget(line("On " + clientID + " now (" + content.length + " bytes):", "color: #6c757d;"));
                    live.addWidget(onDemand.isText(content) ? text(new String(content, java.nio.charset.StandardCharsets.UTF_8)) : line("It isn't text.", "color: #6c757d;"));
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

    private WText text(String content)
    {
        WText text = new WText(content, TextFormat.Plain);
        text.setInline(false);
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
