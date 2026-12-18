package com.delcyon.capo.webapp.widgets;

import java.io.ByteArrayInputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.compare.CompareService;
import com.delcyon.capo.compare.CompareService.Difference;
import com.delcyon.capo.compare.CompareService.Result;
import com.delcyon.capo.compare.CompareService.Source;
import com.delcyon.capo.integrity.IntegrityPolicy;
import com.delcyon.capo.integrity.IntegrityPolicyService;
import com.delcyon.capo.integrity.ScanEntry;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.util.diff.Diff;
import com.delcyon.capo.util.diff.InputStreamTokenizer.TokenList;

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
 * Compare: a file or a directory on two sides - each a client, where its files come from (the machine now, its last
 * scan, its baseline, or the copy kept in the repository) and a path. A file shows both sides' settings next to each
 * other and a diff of their contents; a directory lists what's only on one side and what differs, by directory, each
 * one opening the same way. From there either side can be imported (kept and managed in the repository), baselined
 * (integrity) or pushed to the other side (control).
 */
public class WComparePanel extends WContainerWidget
{
    private static final int MAXIMUM_ROWS = 500;
    private static final long TIMEOUT = 30000;
    private static final String MUTED = "color: #6c757d;";
    private static final String PROBLEM = "color: #a94442;";

    private final SideChooser leftChooser = new SideChooser("Left");
    private final SideChooser rightChooser = new SideChooser("Right");
    private final WText message = new WText("", TextFormat.Plain);
    private final WText heading = new WText("", TextFormat.Plain);
    private final WContainerWidget filters = new WContainerWidget();
    private final WLineEdit filterPath = new WLineEdit();
    private final WCheckBox showOnlyLeft = new WCheckBox("only left");
    private final WCheckBox showOnlyRight = new WCheckBox("only right");
    private final WCheckBox showDifferent = new WCheckBox("different");
    private final WContainerWidget byDirectory = new WContainerWidget();
    private final WContainerWidget listColumn = new WContainerWidget();
    private final WTable list = new WTable();
    private final WContainerWidget detail = new WContainerWidget();
    private Result result;
    private List<Difference> shown = new ArrayList<Difference>();
    private String selected;
    private final BusyButtons busy = new BusyButtons(this::notice);
    private final WPushButton compareButton = new WPushButton("Compare");
    private final WPushButton cancelButton = new WPushButton("Cancel");
    /** how the running comparison's going, one line a side */
    private final WText progressText = new WText("", TextFormat.Plain);
    private com.delcyon.capo.compare.CompareService.Progress running;

    /** one side: client, source, path */
    private class SideChooser extends WContainerWidget
    {
        final WComboBox client = new WComboBox();
        final WComboBox source = new WComboBox();
        final WLineEdit path = new WLineEdit();

        SideChooser(String label)
        {
            setAttributeValue("style", "display: flex; align-items: center; gap: 6px; margin: 3px 0;");
            WText name = new WText(label, TextFormat.Plain);
            name.setAttributeValue("style", "font-weight: bold; width: 40px;");
            addWidget(name);
            addWidget(client);
            for (Source each : Source.values())
            {
                source.addItem(each.label);
            }
            addWidget(source);
            path.setPlaceholderText("/etc");
            path.setAttributeValue("style", "flex: 1 1 auto; max-width: 520px;");
            path.enterPressed().addListener(WComparePanel.this, WComparePanel.this::runComparison);
            addWidget(path);
        }

        void setClients(List<String> clients, String chosen)
        {
            String current = chosen != null ? chosen : client.getCount() == 0 ? null : client.getCurrentText().toString();
            client.clear();
            for (String each : clients)
            {
                client.addItem(each);
            }
            if (current != null && clients.contains(current))
            {
                client.setCurrentIndex(clients.indexOf(current));
            }
        }

        com.delcyon.capo.compare.CompareService.Side side()
        {
            return new com.delcyon.capo.compare.CompareService.Side(client.getCurrentText().toString(), Source.values()[Math.max(0, source.getCurrentIndex())], path.getText().trim());
        }

        void set(String clientID, Source chosenSource, String chosenPath)
        {
            List<String> clients = new ArrayList<String>();
            for (int index = 0; index < client.getCount(); index++)
            {
                clients.add(client.getItemText(index).toString());
            }
            if (clients.contains(clientID))
            {
                client.setCurrentIndex(clients.indexOf(clientID));
            }
            source.setCurrentIndex(chosenSource.ordinal());
            path.setText(chosenPath);
        }
    }

    public WComparePanel()
    {
        setMargin(10);
        addWidget(new WText("Compare a file or a directory on two sides: a client, where its files come from (the machine now, its last scan, its baseline, or the copy kept in the repository) and a path.", TextFormat.Plain));
        WContainerWidget sides = new WContainerWidget();
        sides.setMargin(8, Side.Top);
        sides.addWidget(leftChooser);
        sides.addWidget(rightChooser);
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(4, Side.Top);
        WPushButton compare = compareButton;
        compare.addStyleClass("btn-primary");
        compare.clicked().addListener(this, this::runComparison);
        cancelButton.setMargin(6, Side.Left);
        cancelButton.setHidden(true);
        cancelButton.clicked().addListener(this, this::cancelComparison);
        WPushButton swap = new WPushButton("\u21c4 Swap sides");
        swap.setMargin(6, Side.Left);
        swap.clicked().addListener(this, this::swap);
        buttons.addWidget(compare);
        buttons.addWidget(cancelButton);
        buttons.addWidget(swap);
        progressText.setInline(false);
        progressText.setAttributeValue("style", "margin-top: 6px; white-space: pre-wrap; font-family: monospace; font-size: 12px;" + MUTED);
        buttons.addWidget(progressText);
        sides.addWidget(buttons);
        addWidget(sides);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        addWidget(message);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 8px;");
        addWidget(heading);

        filters.setMargin(6, Side.Top);
        filters.addWidget(new WText("Show paths under ", TextFormat.Plain));
        filterPath.setPlaceholderText("(relative, e.g. /ssh)");
        filterPath.setAttributeValue("style", "width: 240px; display: inline-block;");
        filterPath.enterPressed().addListener(this, this::showResult);
        filters.addWidget(filterPath);
        for (WCheckBox show : List.of(showOnlyLeft, showOnlyRight, showDifferent))
        {
            show.setChecked(true);
            show.setMargin(10, Side.Left);
            show.checked().addListener(this, this::showResult);
            show.unChecked().addListener(this, this::showResult);
            filters.addWidget(show);
        }
        byDirectory.setMargin(4, Side.Top);
        byDirectory.setAttributeValue("style", "font-size: 12px;");
        filters.addWidget(byDirectory);
        filters.setHidden(true);
        addWidget(filters);

        WContainerWidget row = new WContainerWidget();
        row.setAttributeValue("style", "display: flex; gap: 12px; align-items: flex-start; margin-top: 8px;");
        listColumn.setAttributeValue("style", "flex: 1 1 45%; min-width: 0; max-height: 640px; overflow: auto; border: 1px solid #ddd;");
        list.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        listColumn.addWidget(list);
        listColumn.setHidden(true);
        row.addWidget(listColumn);
        detail.setAttributeValue("style", "flex: 1 1 55%; min-width: 0; max-height: 640px; overflow: auto;");
        row.addWidget(detail);
        addWidget(row);
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
    }

    /** fills the client lists; this client on the left */
    public void setClient(String clientID)
    {
        try
        {
            List<String> clients = server().getReleaseService().listClients();
            leftChooser.setClients(clients, leftChooser.client.getCount() == 0 ? clientID : null);
            String other = likelyOther(clientID, clients);
            rightChooser.setClients(clients, rightChooser.client.getCount() == 0 ? other : null);
        }
        catch (Exception exception)
        {
            message.setText("Couldn't list the clients: " + exception.getMessage());
        }
    }

    /** the other client to compare with when nothing's chosen */
    private String likelyOther(String clientID, List<String> clients)
    {
        return server().getLikelyOtherClient(clientID);
    }

    /** from the file browser: this client's path now, against the same path on another client now, compared at once */
    public void compareFrom(String clientID, String path)
    {
        setClient(clientID);
        leftChooser.set(clientID, Source.live, path);
        String right = rightChooser.client.getCurrentText().toString();
        if (right.equals(clientID))
        {
            List<String> clients = new ArrayList<String>();
            for (int index = 0; index < rightChooser.client.getCount(); index++)
            {
                clients.add(rightChooser.client.getItemText(index).toString());
            }
            right = likelyOther(clientID, clients);
        }
        rightChooser.set(right, Source.live, path);
        runComparison();
    }

    private void swap()
    {
        int leftClient = leftChooser.client.getCurrentIndex();
        int leftSource = leftChooser.source.getCurrentIndex();
        String leftPath = leftChooser.path.getText();
        leftChooser.client.setCurrentIndex(rightChooser.client.getCurrentIndex());
        leftChooser.source.setCurrentIndex(rightChooser.source.getCurrentIndex());
        leftChooser.path.setText(rightChooser.path.getText());
        rightChooser.client.setCurrentIndex(leftClient);
        rightChooser.source.setCurrentIndex(leftSource);
        rightChooser.path.setText(leftPath);
        if (result != null)
        {
            runComparison();
        }
    }

    private void notice(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
    }

    /** compares in the background - both sides at once - showing how each side's going, until it's done or cancelled */
    private void runComparison()
    {
        if (busy.isBusy())
        {
            notice("Still comparing - wait for it, or Cancel it.");
            return;
        }
        message.setText("");
        com.delcyon.capo.compare.CompareService.Side left;
        com.delcyon.capo.compare.CompareService.Side right;
        try
        {
            if (rightChooser.path.getText().isBlank())
            {
                rightChooser.path.setText(leftChooser.path.getText());
            }
            left = leftChooser.side();
            right = rightChooser.side();
        }
        catch (IllegalArgumentException illegalArgumentException)
        {
            comparisonFailed(illegalArgumentException);
            return;
        }
        com.delcyon.capo.compare.CompareService compareService = server().getCompareService();
        com.delcyon.capo.compare.CompareService.Progress progress = new com.delcyon.capo.compare.CompareService.Progress();
        running = progress;
        cancelButton.setText("Cancel");
        cancelButton.setDisabled(false);
        cancelButton.setHidden(false);
        showProgress(left, right, progress);
        busy.run(compareButton, "Comparing", () -> compareService.compare(left, right, progress), (Result compared) -> {
            comparisonOver();
            result = compared;
            selected = null;
            filterPath.setText("");
            showResult();
        }, this::comparisonFailed, () -> showProgress(left, right, progress));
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

    /** "capo.client.3 / (now): reading - 41,200 paths, at /usr/lib64/..." for each side */
    private void showProgress(com.delcyon.capo.compare.CompareService.Side left, com.delcyon.capo.compare.CompareService.Side right, com.delcyon.capo.compare.CompareService.Progress progress)
    {
        progressText.setText(sideProgress(left, progress.left) + "\n" + sideProgress(right, progress.right));
    }

    private String sideProgress(com.delcyon.capo.compare.CompareService.Side side, com.delcyon.capo.compare.CompareService.SideProgress progress)
    {
        String stage = progress.stage.isEmpty() ? "starting" : progress.stage;
        String text = side + ": " + stage;
        if (stage.equals("reading"))
        {
            text += " - " + String.format("%,d", progress.entries) + " paths" + (progress.path.isEmpty() ? "" : ", at " + progress.path);
        }
        else if (stage.equals("fetching"))
        {
            text += String.format(" %,d paths - %.1f of %.1f MB", progress.entries, progress.fetched / 1048576.0, progress.size / 1048576.0);
        }
        else if (stage.equals("done") || stage.equals("comparing"))
        {
            text += progress.entries > 0 ? String.format(" - %,d paths", progress.entries) : "";
        }
        return text;
    }

    private void comparisonFailed(Exception exception)
    {
        comparisonOver();
        if (exception instanceof java.util.concurrent.CancellationException)
        {
            notice("Cancelled; nothing was compared.");
            return;
        }
        if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false && exception instanceof java.util.concurrent.TimeoutException == false)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't compare", exception);
        }
        message.setText("Couldn't compare: " + exception.getMessage());
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;" + PROBLEM);
        result = null;
        heading.setText("");
        filters.setHidden(true);
        listColumn.setHidden(true);
        detail.clear();
    }

    // ===================================== the result =====================================

    private void showResult()
    {
        if (result == null)
        {
            return;
        }
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        if (result.isFile())
        {
            //a file: just the file
            filters.setHidden(true);
            listColumn.setHidden(true);
            heading.setText(result.left + "  \u21c4  " + result.right + (result.differences.isEmpty() ? ": the same" : ""));
            selected = "";
            showDetail();
            return;
        }
        int onlyLeft = 0;
        int onlyRight = 0;
        int different = 0;
        for (Difference difference : result.differences)
        {
            if (difference.kind == Difference.Kind.onlyLeft)
            {
                onlyLeft++;
            }
            else if (difference.kind == Difference.Kind.onlyRight)
            {
                onlyRight++;
            }
            else
            {
                different++;
            }
        }
        heading.setText(result.left + "  \u21c4  " + result.right + ": " + String.format("%,d the same, %,d only left, %,d only right, %,d different", result.same, onlyLeft, onlyRight, different));
        filters.setHidden(result.differences.isEmpty());
        listColumn.setHidden(result.differences.isEmpty());
        String prefix = filterPath.getText().trim();
        shown = new ArrayList<Difference>();
        Map<String, Integer> directories = new TreeMap<String, Integer>();
        for (Difference difference : result.differences)
        {
            if (prefix.isEmpty() == false && (difference.relative.equals(prefix) || difference.relative.startsWith(prefix.endsWith("/") ? prefix : prefix + "/")) == false)
            {
                continue;
            }
            if ((difference.kind == Difference.Kind.onlyLeft && showOnlyLeft.isChecked() == false) || (difference.kind == Difference.Kind.onlyRight && showOnlyRight.isChecked() == false)
                    || (difference.kind == Difference.Kind.different && showDifferent.isChecked() == false))
            {
                continue;
            }
            shown.add(difference);
            String[] parts = difference.relative.split("/");
            directories.merge(parts.length > 2 ? "/" + parts[1] : "(here)", 1, Integer::sum);
        }
        byDirectory.clear();
        byDirectory.addWidget(new WText("By directory: ", TextFormat.Plain));
        directories.entrySet().stream().sorted((first, second) -> second.getValue() - first.getValue()).limit(16).forEach(entry -> {
            WText chip = new WText(entry.getKey() + " " + String.format("%,d", entry.getValue()), TextFormat.Plain);
            chip.setAttributeValue("style", "display: inline-block; border: 1px solid #ccc; border-radius: 10px; padding: 0 8px; margin: 2px; cursor: pointer; color: #0b62a4;");
            chip.clicked().addListener(this, () -> {
                filterPath.setText(entry.getKey().equals("(here)") ? "" : entry.getKey());
                showResult();
            });
            byDirectory.addWidget(chip);
        });
        list.clear();
        String[] headers = { "Path", "", "What differs" };
        for (int column = 0; column < headers.length; column++)
        {
            list.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            list.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left;");
        }
        if ((selected == null || selected.isEmpty()) && shown.isEmpty() == false)
        {
            selected = shown.get(0).relative;
        }
        int row = 1;
        for (Difference difference : shown.subList(0, Math.min(shown.size(), MAXIMUM_ROWS)))
        {
            String kind = difference.kind == Difference.Kind.onlyLeft ? "only left" : difference.kind == Difference.Kind.onlyRight ? "only right" : "different";
            String[] cells = { difference.relative.isEmpty() ? "(the path itself)" : difference.relative, kind, describe(difference) };
            String background = difference.relative.equals(selected) ? "#d9edf7" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            for (int column = 0; column < cells.length; column++)
            {
                WTableCell cell = list.getElementAt(row, column);
                cell.addWidget(new WText(cells[column], TextFormat.Plain));
                cell.setAttributeValue("style", "padding: 4px 8px; cursor: pointer; border-bottom: 1px solid #eee; background: " + background + ";" + (column == 0 ? " word-break: break-all;" : " white-space: nowrap;"));
                cell.clicked().addListener(this, () -> {
                    selected = difference.relative;
                    showResult();
                });
            }
            row++;
        }
        showDetail();
    }

    /** "mode 0644 / 0600, sha256" */
    private String describe(Difference difference)
    {
        List<String> parts = new ArrayList<String>();
        for (String attribute : difference.attributes)
        {
            String left = difference.left.value(attribute);
            String right = difference.right.value(attribute);
            parts.add(attribute.equals("sha256") || left.length() + right.length() > 40 ? attribute : attribute + " " + left + " / " + right);
        }
        return String.join(", ", parts);
    }

    // ===================================== one path =====================================

    /** the selected path: both sides' settings, their contents as a diff, and what to do with either side */
    private void showDetail()
    {
        detail.clear();
        if (result == null || selected == null)
        {
            return;
        }
        String relative = selected;
        ScanEntry left = result.leftEntry(relative);
        ScanEntry right = result.rightEntry(relative);
        String leftPath = result.left.path.equals("/") ? relative : result.left.path + relative;
        String rightPath = result.right.path.equals("/") ? relative : result.right.path + relative;
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "border: 1px solid #ddd; padding: 10px 14px;");
        WText title = new WText(leftPath.equals(rightPath) ? leftPath : leftPath + "  \u21c4  " + rightPath, TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-family: monospace; font-weight: bold; font-size: 15px; word-break: break-all;");
        box.addWidget(title);
        WText feedback = new WText("", TextFormat.Plain);
        feedback.setInline(false);
        box.addWidget(actions(result.left, leftPath, left, result.leftContent(relative), result.right, rightPath, right, feedback));
        box.addWidget(feedback);
        box.addWidget(section("Settings"));
        box.addWidget(settings(left, right));
        box.addWidget(section("Contents"));
        box.addWidget(contents(left, right, result.leftContent(relative), result.rightContent(relative)));
        detail.addWidget(box);
    }

    /** what can be done with either side: import it, baseline it, push it to the other side */
    private WContainerWidget actions(com.delcyon.capo.compare.CompareService.Side leftSide, String leftPath, ScanEntry left, byte[] leftContent, com.delcyon.capo.compare.CompareService.Side rightSide, String rightPath, ScanEntry right, WText feedback)
    {
        WContainerWidget actions = new WContainerWidget();
        actions.setAttributeValue("style", "margin: 8px 0; display: grid; grid-template-columns: auto auto; gap: 4px 16px; font-size: 13px;");
        for (int index = 0; index < 2; index++)
        {
            com.delcyon.capo.compare.CompareService.Side side = index == 0 ? leftSide : rightSide;
            com.delcyon.capo.compare.CompareService.Side other = index == 0 ? rightSide : leftSide;
            String path = index == 0 ? leftPath : rightPath;
            String otherPath = index == 0 ? rightPath : leftPath;
            ScanEntry entry = index == 0 ? left : right;
            WContainerWidget column = new WContainerWidget();
            WText sideName = new WText((index == 0 ? "Left: " : "Right: ") + side.clientID + " (" + side.source.label + ")", TextFormat.Plain);
            sideName.setAttributeValue("style", "font-weight: bold;");
            column.addWidget(sideName);
            WContainerWidget buttons = new WContainerWidget();
            boolean file = entry != null && "file".equals(entry.type);
            if (side.source == Source.live && file)
            {
                WPushButton importButton = small("Import", "Keep " + path + " in the repository for " + side.clientID + ", to manage it (versioned)");
                importButton.clicked().addListener(this, () -> act(feedback, () -> importFile(side.clientID, path)));
                buttons.addWidget(importButton);
            }
            if (side.source == Source.live || side.source == Source.scan)
            {
                WPushButton baseline = small("Baseline", "Watch " + path + " on " + side.clientID + " and take it as it is as its baseline");
                baseline.clicked().addListener(this, () -> act(feedback, () -> baseline(side.clientID, path, entry)));
                buttons.addWidget(baseline);
            }
            if (file)
            {
                WPushButton push = small(index == 0 ? "Push \u2192" : "\u2190 Push", "Write this side's " + path + " to " + other.clientID + ":" + otherPath + " (where its policy allows)");
                push.clicked().addListener(this, () -> act(feedback, () -> push(side, path, other.clientID, otherPath)));
                buttons.addWidget(push);
            }
            column.addWidget(buttons);
            actions.addWidget(column);
        }
        return actions;
    }

    private String importFile(String clientID, String path) throws Exception
    {
        ResourceDescriptor clientNode = CapoApplication.getDataManager().getResourceDescriptor(null, "repo:/clients/" + clientID);
        ResourceDescriptor stored = server().getOnDemandService().importFile(clientID, path, clientNode, TIMEOUT);
        return "Imported " + clientID + ":" + path + " to " + stored.getResourceURI().getResourceURIString() + " - it's in the repository tree, with a Client copy tab to push it back";
    }

    /** watches the path and takes it as it is as the baseline (a rule for it if needed, then a scan) */
    private String baseline(String clientID, String path, ScanEntry entry) throws Exception
    {
        IntegrityPolicy.Decision decision = server().getIntegrityPolicyService().getEffectivePolicy(clientID).decide(path, entry != null && "directory".equals(entry.type));
        return server().getIntegrityService().watchAndBaseline(clientID, path, decision.watched ? decision.criteria.name : "Content", IntegrityPolicyService.Target.client, clientID);
    }

    /** writes one side's file to the other side: its content now (or as kept), where the other side's policy allows */
    private String push(com.delcyon.capo.compare.CompareService.Side from, String fromPath, String toClient, String toPath) throws Exception
    {
        OnDemandService onDemand = server().getOnDemandService();
        byte[] content;
        if (from.source == Source.repository)
        {
            ResourceDescriptor file = CapoApplication.getDataManager().getResourceDescriptor(null, "repo:/clients/" + from.clientID + "/resources" + fromPath);
            content = file.readBlock(null);
            file.close(null);
        }
        else
        {
            //what's on the machine now: a scan's or baseline's copy may be old, or not kept
            content = onDemand.read(from.clientID, fromPath, OnDemandService.MAXIMUM_PUSH_BYTES, TIMEOUT);
        }
        org.w3c.dom.Element answer = onDemand.write(toClient, toPath, content, TIMEOUT);
        ScanEntry written = new ScanEntry(answer.getAttribute("entry"));
        String baselined = server().getIntegrityService().recordPush(toClient, written, content);
        return "Written to " + toClient + ":" + toPath + " (" + content.length + " bytes)" + (answer.getAttribute("backup").isEmpty() ? "" : "; the old copy is at " + answer.getAttribute("backup")) + (baselined.isEmpty() ? "" : "; " + baselined);
    }

    private void act(WText feedback, java.util.concurrent.Callable<String> action)
    {
        try
        {
            feedback.setText(action.call());
            feedback.setAttributeValue("style", "color: #3c763d; font-weight: bold; white-space: pre-wrap;");
        }
        catch (Exception exception)
        {
            if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false && exception instanceof SecurityException == false)
            {
                CapoApplication.logger.log(Level.WARNING, "Compare action failed", exception);
            }
            feedback.setText((exception instanceof SecurityException ? "Refused: " : "Couldn't: ") + exception.getMessage());
            feedback.setAttributeValue("style", "font-weight: bold; white-space: pre-wrap;" + PROBLEM);
        }
    }

    /** both sides' settings next to each other, differences marked; times and inodes shown but not compared */
    private WTable settings(ScanEntry left, ScanEntry right)
    {
        WTable table = new WTable();
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px; margin-top: 4px;");
        String[] headers = { "", "Left (" + result.left.clientID + ")", "Right (" + result.right.clientID + ")" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 3px 6px; border-bottom: 2px solid #bbb; text-align: left;");
        }
        int row = 1;
        for (String attribute : IntegrityPolicy.ATTRIBUTES)
        {
            boolean compared = CompareService.COMPARED.contains(attribute) && left != null && right != null && left.attributes.contains(attribute) && right.attributes.contains(attribute);
            String leftValue = left == null ? "(not there)" : display(attribute, left.value(attribute), left.attributes.contains(attribute));
            String rightValue = right == null ? "(not there)" : display(attribute, right.value(attribute), right.attributes.contains(attribute));
            boolean differs = compared && leftValue.equals(rightValue) == false && (attribute.equals("sha256") == false || (left.sha256.isEmpty() == false && right.sha256.isEmpty() == false));
            String background = differs ? "#fcf8e3" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            String[] cells = { attribute, leftValue, rightValue };
            for (int column = 0; column < cells.length; column++)
            {
                table.getElementAt(row, column).addWidget(new WText(cells[column], TextFormat.Plain));
                table.getElementAt(row, column).setAttributeValue("style", "padding: 3px 6px; border-bottom: 1px solid #eee; background: " + background + "; word-break: break-all;" + (column == 0 ? " white-space: nowrap; font-weight: bold;" + (CompareService.COMPARED.contains(attribute) ? "" : " color: #999; font-weight: normal;") : ""));
            }
            row++;
        }
        return table;
    }

    private String display(String attribute, String value, boolean known)
    {
        if (known == false && value.isEmpty() || (known == false && (attribute.equals("mode") || attribute.equals("owner") || attribute.equals("group"))))
        {
            return "-";
        }
        if (attribute.equals("mtime") || attribute.equals("ctime"))
        {
            return value.equals("0") ? "-" : new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(Long.parseLong(value)));
        }
        if (attribute.equals("size"))
        {
            return String.format("%,d", Long.parseLong(value));
        }
        return value;
    }

    /** the two sides' text as a diff, or what there is */
    private WContainerWidget contents(ScanEntry left, ScanEntry right, byte[] leftContent, byte[] rightContent)
    {
        WContainerWidget contents = new WContainerWidget();
        boolean secret = (left != null && left.secret) || (right != null && right.secret);
        if (secret)
        {
            contents.addWidget(line("It's a secret on a side: never read, so there's no content to show.", MUTED));
            return contents;
        }
        if (leftContent != null && rightContent != null)
        {
            if (java.util.Arrays.equals(leftContent, rightContent))
            {
                contents.addWidget(line("The same on both sides.", MUTED));
                contents.addWidget(text(new String(leftContent, java.nio.charset.StandardCharsets.UTF_8)));
                return contents;
            }
            try
            {
                WDiffWidget diff = new WDiffWidget();
                diff.setHeaders("Left (" + result.left.clientID + ")", "Right (" + result.right.clientID + ")");
                diff.setDiff(new Diff(new ByteArrayInputStream(leftContent), new ByteArrayInputStream(rightContent), TokenList.NEW_LINE).getDifferences(), WDiffWidget.DiffFormat.CAPO);
                contents.addWidget(diff);
            }
            catch (Exception exception)
            {
                contents.addWidget(line("Couldn't compare them: " + exception.getMessage(), PROBLEM));
            }
        }
        else if (leftContent != null || rightContent != null)
        {
            contents.addWidget(line("Only the " + (leftContent != null ? "left" : "right") + " side's text was kept:", MUTED));
            contents.addWidget(text(new String(leftContent != null ? leftContent : rightContent, java.nio.charset.StandardCharsets.UTF_8)));
        }
        else if ((left != null && "file".equals(left.type)) || (right != null && "file".equals(right.type)))
        {
            contents.addWidget(line("No text to show (not text, over 256 KB, or not kept by this source).", MUTED));
        }
        return contents;
    }

    private WText text(String content)
    {
        WText text = new WText(content, TextFormat.Plain);
        text.setInline(false);
        text.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; max-height: 400px; border: 1px solid #ddd; padding: 5px; margin-top: 4px;");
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
}
