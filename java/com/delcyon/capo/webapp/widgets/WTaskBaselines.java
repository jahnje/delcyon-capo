package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.tasks.Records.Change;
import com.delcyon.capo.tasks.TaskBaselineService;
import com.delcyon.capo.tasks.TaskBaselineService.Approval;
import com.delcyon.capo.tasks.TaskBaselineService.Baseline;
import com.delcyon.capo.tasks.TaskService.Task;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * A client's task baselines (in its Integrity tab): each task baselined there, its baseline and last run, and what's
 * changed since - a record added, gone, or different - to approve (checked, or all) into the baseline; approvals can
 * be undone. Baseline a task adds one (a task with &lt;records&gt;: make them in the task's Workbench).
 */
public class WTaskBaselines extends WContainerWidget
{
    private static final String MUTED = "#666666";
    private static final String PASS = "#006c10";
    private static final String WARN = "#8a5d00";
    private static final String FAIL = "#dc3c3d";
    private static final int SHOWN = 200;

    private final WText message = new WText("", TextFormat.UnsafeXHTML);
    private final WContainerWidget body = new WContainerWidget();
    private final BusyButtons busy = new BusyButtons(text -> message.setText(escape(text)));
    private String clientID;
    /** the tasks whose changes or approvals are open */
    private final Set<String> open = new LinkedHashSet<String>();
    private final Set<String> approvalsOpen = new LinkedHashSet<String>();
    /** the tasks whose baselined records are showing */
    private final Set<String> contentsOpen = new LinkedHashSet<String>();
    /** what each showing task's records are filtered by, kept across reloads */
    private final java.util.Map<String, String> contentsFilter = new java.util.HashMap<String, String>();
    private java.util.function.Consumer<String> openPath;

    public WTaskBaselines()
    {
        setAttributeValue("style", "margin-top: 24px; border-top: 1px solid #ddd; padding-top: 10px;");
        WText heading = new WText("Task baselines", TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-size: 1.15em; font-weight: 600;");
        addWidget(heading);
        WText introduction = new WText("A task's results, baselined: the task is run here every so often and its output made into records (by the task's <records> - see its Workbench); a record added, gone or different since the baseline waits here to be approved into it.", TextFormat.Plain);
        introduction.setInline(false);
        introduction.setAttributeValue("style", "color: " + MUTED + "; margin: 2px 0 8px 0; max-width: 80em;");
        addWidget(introduction);
        message.setInline(false);
        message.setAttributeValue("style", "margin: 4px 0;");
        addWidget(message);
        addWidget(body);
    }

    public void setOpenPath(java.util.function.Consumer<String> openPath)
    {
        this.openPath = openPath;
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
    }

    private TaskBaselineService service()
    {
        return server().getTaskBaselineService();
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID) == false)
        {
            message.setText("");
            open.clear();
            approvalsOpen.clear();
            contentsOpen.clear();
            contentsFilter.clear();
        }
        this.clientID = clientID;
    }

    public void load()
    {
        if (busy.isBusy())
        {
            return;
        }
        body.clear();
        if (clientID == null)
        {
            return;
        }
        try
        {
            List<Baseline> baselines = service().baselines(clientID);
            if (baselines.isEmpty() == false)
            {
                WTable table = new WTable();
                table.addStyleClass("table table-condensed table-striped");
                table.setHeaderCount(1);
                table.setAttributeValue("style", "max-width: 90em;");
                String[] headers = { "Task", "Baseline", "Last run", "Changes", "" };
                for (int column = 0; column < headers.length; column++)
                {
                    table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
                }
                int row = 1;
                for (Baseline baseline : baselines)
                {
                    showRow(table, row++, baseline);
                }
                body.addWidget(table);
                for (Baseline baseline : baselines)
                {
                    if (contentsOpen.contains(baseline.task))
                    {
                        showContents(baseline);
                    }
                    if (open.contains(baseline.task) && baseline.changes.isEmpty() == false)
                    {
                        showChanges(baseline);
                    }
                    if (approvalsOpen.contains(baseline.task))
                    {
                        showApprovals(baseline);
                    }
                }
            }
            showAdd(baselines);
        }
        catch (Exception exception)
        {
            message.setText(escape("Couldn't read its task baselines: " + exception.getMessage()));
        }
    }

    private void showRow(WTable table, int row, Baseline baseline)
    {
        String task = baseline.task;
        WText name = link(task + (baseline.title.equals(task) ? "" : " - " + baseline.title), "Show what's baselined: its records", () -> {
            if (contentsOpen.remove(task) == false)
            {
                contentsOpen.add(task);
            }
            load();
        });
        table.getElementAt(row, 0).addWidget(name);
        table.getElementAt(row, 1).addWidget(html(baseline.baselineTime == 0 ? muted(baseline.running.isEmpty() ? "none yet" : "being taken...") : escape(baseline.baselineCount + " records") + muted(", " + when(baseline.baselineTime))));
        String last = baseline.latestTime == 0 ? muted("not yet") : escape(baseline.latestCount + " records") + muted(", " + when(baseline.latestTime));
        if (baseline.running.isEmpty() == false)
        {
            last += muted(" - running now");
        }
        if (baseline.problem.isEmpty() == false && baseline.problem.contains(" denied: ") == false)
        {
            last += "<div style='color: " + FAIL + ";'>" + escape(baseline.problem) + "</div>";
        }
        table.getElementAt(row, 2).addWidget(html(last));
        //its policy refused the task: what it said, a link to the policy
        if (baseline.problem.contains(" denied: "))
        {
            table.getElementAt(row, 2).addWidget(new WTaskDenied(clientID, baseline.problem, message::setText, openPath));
        }
        if (baseline.changes.isEmpty())
        {
            table.getElementAt(row, 3).addWidget(html(baseline.baselineTime == 0 ? "" : "<span style='color: " + PASS + ";'>\u2713 none</span>"));
        }
        else
        {
            String color = baseline.high() > 0 ? FAIL : WARN;
            WText changes = link(baseline.changes.size() + (baseline.changes.size() == 1 ? " change" : " changes") + (baseline.high() > 0 ? " (high)" : ""), "Show them, to approve", () -> {
                if (open.remove(task) == false)
                {
                    open.add(task);
                }
                load();
            });
            changes.setAttributeValue("style", changes.getAttributeValue("style") + " color: " + color + "; font-weight: 600;");
            table.getElementAt(row, 3).addWidget(changes);
        }
        WContainerWidget actions = new WContainerWidget();
        WPushButton runNow = small("Run now", "Runs " + task + " on " + clientID + " now, and compares");
        //not disabled while it's between check-ins: the run waits for it, or says it isn't connected
        runNow.setDisabled(baseline.running.isEmpty() == false);
        runNow.clicked().addListener(this, () -> busy.run(runNow, "Running " + task, () -> service().runNow(clientID, task), (Object run) -> {
            message.setText("<span style='color: " + PASS + ";'>" + escape("Running " + task + " on " + clientID + ": it's compared when it's done.") + "</span>");
            load();
        }, exception -> message.setText(escape("Couldn't run it: " + exception.getMessage()))));
        actions.addWidget(runNow);
        WPushButton approvals = small("Approvals", "What's been approved into its baseline, to undo");
        approvals.clicked().addListener(this, () -> {
            if (approvalsOpen.remove(task) == false)
            {
                approvalsOpen.add(task);
            }
            load();
        });
        actions.addWidget(approvals);
        WPushButton stop = small("Stop", "Stops baselining " + task + " here: its baseline, last result and approvals are removed");
        stop.clicked().addListener(this, () -> {
            if ("yes".equals(stop.getAttributeValue("data-sure")) == false)
            {
                stop.setText("Sure? Its baseline goes");
                stop.setAttributeValue("data-sure", "yes");
                return;
            }
            busy.run(stop, "Stopping", () -> {
                service().stop(clientID, task);
                return task;
            }, (String stopped) -> {
                message.setText(escape("Stopped baselining " + stopped + "."));
                load();
            }, exception -> message.setText(escape("Couldn't stop it: " + exception.getMessage())));
        });
        actions.addWidget(stop);
        table.getElementAt(row, 4).addWidget(actions);
    }

    /**
     * What's baselined for a task here: its baseline's records (or, before there is one, the last run's), a row each,
     * a column for each field, with a filter - and the way to the task's Workbench, to change what it records.
     */
    private void showContents(Baseline baseline) throws Exception
    {
        String task = baseline.task;
        boolean fromBaseline = baseline.baselineTime != 0;
        java.util.Map<String, com.delcyon.capo.tasks.Records.Record> records = service().records(clientID, task, fromBaseline);
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "margin: 6px 0 14px 0;");
        WContainerWidget heading = new WContainerWidget();
        heading.setAttributeValue("style", "display: flex; align-items: baseline; gap: 12px; margin-bottom: 4px;");
        String what = records == null ? "nothing recorded yet" : records.size() + (records.size() == 1 ? " record" : " records") + (fromBaseline ? " in its baseline, " + when(baseline.baselineTime) : " from its last run, " + when(baseline.latestTime) + " (no baseline yet)");
        heading.addWidget(html("<span style='font-weight: 600;'>" + escape(task) + "</span> " + muted(what)));
        heading.addWidget(link("Workbench", "Open the task's Workbench: how it runs and what it records", () -> {
            if (openPath != null)
            {
                openPath.accept("/tasks/" + task + ".xml");
            }
        }));
        WText close = link("close", "Hide these records", () -> {
            contentsOpen.remove(task);
            load();
        });
        heading.addWidget(close);
        box.addWidget(heading);
        if (records == null || records.isEmpty())
        {
            body.addWidget(box);
            return;
        }
        List<String> fields = new ArrayList<String>();
        records.values().forEach(record -> record.fields.keySet().stream().filter(field -> fields.contains(field) == false).forEach(fields::add));
        eu.webtoolkit.jwt.WLineEdit filter = new eu.webtoolkit.jwt.WLineEdit();
        filter.setPlaceholderText("filter");
        filter.setText(contentsFilter.getOrDefault(task, ""));
        filter.setAttributeValue("style", "width: 20em; margin-bottom: 4px;");
        box.addWidget(filter);
        WContainerWidget tableBox = new WContainerWidget();
        box.addWidget(tableBox);
        Runnable show = () -> {
            tableBox.clear();
            contentsFilter.put(task, filter.getText());
            String needle = filter.getText().trim().toLowerCase();
            WTable table = new WTable();
            table.addStyleClass("table table-condensed table-striped");
            table.setHeaderCount(1);
            table.setAttributeValue("style", "font-size: 12px; max-width: 90em;");
            table.getElementAt(0, 0).addWidget(new WText("Record", TextFormat.Plain));
            for (int column = 0; column < fields.size(); column++)
            {
                table.getElementAt(0, column + 1).addWidget(new WText(fields.get(column), TextFormat.Plain));
            }
            int row = 1;
            int matching = 0;
            for (com.delcyon.capo.tasks.Records.Record record : records.values())
            {
                if (needle.isEmpty() == false && (record.key + " " + String.join(" ", record.fields.values())).toLowerCase().contains(needle) == false)
                {
                    continue;
                }
                matching++;
                if (row > SHOWN)
                {
                    continue;
                }
                table.getElementAt(row, 0).addWidget(new WText(record.key + (record.count > 1 ? " (x" + record.count + ")" : ""), TextFormat.Plain));
                for (int column = 0; column < fields.size(); column++)
                {
                    String value = record.fields.getOrDefault(fields.get(column), "");
                    WText cell = new WText(value.length() > 160 ? value.substring(0, 160) + "..." : value, TextFormat.Plain);
                    if (value.length() > 160)
                    {
                        cell.setToolTip(value);
                    }
                    table.getElementAt(row, column + 1).addWidget(cell);
                }
                row++;
            }
            tableBox.addWidget(table);
            if (matching > SHOWN)
            {
                tableBox.addWidget(html(muted("The first " + SHOWN + " of " + matching + " shown; filter to see others.")));
            }
            else if (needle.isEmpty() == false)
            {
                tableBox.addWidget(html(muted(matching + " of " + records.size() + " match.")));
            }
        };
        filter.textInput().addListener(this, show::run);
        show.run();
        body.addWidget(box);
    }

    private void showChanges(Baseline baseline)
    {
        String task = baseline.task;
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "margin: 6px 0 14px 0;");
        box.addWidget(html("<div style='font-weight: 600; margin-bottom: 4px;'>" + escape(task + ": changes since its baseline") + "</div>"));
        List<WCheckBox> boxes = new ArrayList<WCheckBox>();
        WTable table = new WTable();
        table.addStyleClass("table table-condensed table-striped");
        table.setHeaderCount(1);
        table.setAttributeValue("style", "font-size: 12px; max-width: 90em;");
        String[] headers = { "", "Change", "Record", "What" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        int row = 1;
        for (Change change : baseline.changes)
        {
            if (row > SHOWN)
            {
                break;
            }
            WCheckBox check = new WCheckBox();
            check.setObjectName(change.key);
            boxes.add(check);
            table.getElementAt(row, 0).addWidget(check);
            String color = change.kind.equals("added") ? WARN : change.kind.equals("removed") ? FAIL : "#337ab7";
            table.getElementAt(row, 1).addWidget(html("<span style='color: " + color + "; font-weight: 600;'>" + escape(change.kind) + "</span>"));
            table.getElementAt(row, 2).addWidget(new WText(change.key, TextFormat.Plain));
            String what;
            if (change.kind.equals("changed"))
            {
                what = String.join("; ", change.differences);
            }
            else
            {
                List<String> fields = new ArrayList<String>();
                (change.after != null ? change.after : change.before).fields.forEach((field, value) -> fields.add(field + "=" + value));
                what = String.join("  ", fields);
            }
            WText whatText = new WText(what.length() > 220 ? what.substring(0, 220) + "..." : what, TextFormat.Plain);
            whatText.setToolTip(what);
            table.getElementAt(row, 3).addWidget(whatText);
            row++;
        }
        WContainerWidget buttons = new WContainerWidget();
        buttons.setAttributeValue("style", "margin-bottom: 4px;");
        WPushButton approveChecked = new WPushButton("Approve checked");
        approveChecked.addStyleClass("btn-primary");
        approveChecked.clicked().addListener(this, () -> {
            List<String> keys = new ArrayList<String>();
            boxes.stream().filter(WCheckBox::isChecked).forEach(check -> keys.add(check.getObjectName()));
            if (keys.isEmpty())
            {
                message.setText(escape("Tick the changes to approve first."));
                return;
            }
            approve(approveChecked, task, keys);
        });
        buttons.addWidget(approveChecked);
        WPushButton approveAll = new WPushButton("Approve all " + baseline.changes.size());
        approveAll.setAttributeValue("style", "margin-left: 6px;");
        approveAll.clicked().addListener(this, () -> approve(approveAll, task, null));
        buttons.addWidget(approveAll);
        box.addWidget(buttons);
        box.addWidget(table);
        if (baseline.changes.size() > SHOWN)
        {
            box.addWidget(html(muted("The first " + SHOWN + " shown; Approve all takes every one.")));
        }
        body.addWidget(box);
    }

    private void approve(WPushButton button, String task, List<String> keys)
    {
        String by = ((com.delcyon.capo.webapp.servlets.CapoWebApplication) WApplication.getInstance()).actor("web");
        busy.run(button, "Approving", () -> service().approve(clientID, task, keys, by), (String id) -> {
            message.setText("<span style='color: " + PASS + ";'>\u2713 " + escape("Approved into " + task + "'s baseline (" + id + "). Undo it under Approvals.") + "</span>");
            load();
        }, exception -> message.setText(escape("Couldn't approve them: " + exception.getMessage())));
    }

    private void showApprovals(Baseline baseline) throws Exception
    {
        String task = baseline.task;
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "margin: 6px 0 14px 0;");
        box.addWidget(html("<div style='font-weight: 600; margin-bottom: 4px;'>" + escape(task + ": approvals") + "</div>"));
        List<Approval> approvals = service().approvals(clientID, task);
        if (approvals.isEmpty())
        {
            box.addWidget(html(muted("None yet.")));
        }
        for (Approval approval : approvals)
        {
            WContainerWidget line = new WContainerWidget();
            line.setAttributeValue("style", "margin: 3px 0;");
            String keys = String.join(", ", approval.keys);
            line.addWidget(html(escape(when(approval.time) + " by " + approval.by + ": " + approval.keys.size() + " - ") + muted(keys.length() > 200 ? keys.substring(0, 200) + "..." : keys) + (approval.undone ? " <b style='color: " + WARN + ";'>undone</b>" : "")));
            if (approval.undone == false)
            {
                WPushButton undo = small("Undo", "Puts those records in the baseline back as they were, so they're changes again");
                String id = approval.id;
                String by = ((com.delcyon.capo.webapp.servlets.CapoWebApplication) WApplication.getInstance()).actor("web");
                undo.clicked().addListener(this, () -> busy.run(undo, "Undoing", () -> {
                    service().undo(clientID, task, id, by);
                    return id;
                }, (String undone) -> {
                    message.setText(escape("Undid " + undone + "."));
                    load();
                }, exception -> message.setText(escape("Couldn't undo it: " + exception.getMessage()))));
                line.addWidget(undo);
            }
            box.addWidget(line);
        }
        body.addWidget(box);
    }

    /** baseline another task here: the library's tasks that have records */
    private void showAdd(List<Baseline> baselines) throws Exception
    {
        WContainerWidget line = new WContainerWidget();
        line.setAttributeValue("style", "margin: 6px 0;");
        WComboBox tasks = new WComboBox();
        tasks.setAttributeValue("style", "display: inline-block; width: auto; min-width: 16em; margin: 0 6px;");
        List<String> already = new ArrayList<String>();
        baselines.forEach(baseline -> already.add(baseline.task));
        for (String name : server().getTaskService().listTasks())
        {
            Task task = server().getTaskService().getTask(name);
            if (task.records != null && task.problem.isEmpty() && already.contains(name) == false)
            {
                tasks.addItem(name);
            }
        }
        if (tasks.getCount() == 0)
        {
            line.addWidget(html(muted("No more tasks to baseline: a task needs <records> (make them in its Workbench).")));
            body.addWidget(line);
            return;
        }
        line.addWidget(new WText("Baseline a task here:", TextFormat.Plain));
        line.addWidget(tasks);
        WPushButton start = new WPushButton("Baseline it");
        start.setToolTip("Runs it on " + clientID + " now; its records become the baseline");
        String by = ((com.delcyon.capo.webapp.servlets.CapoWebApplication) WApplication.getInstance()).actor("web");
        start.clicked().addListener(this, () -> {
            String task = tasks.getCurrentText().toString();
            busy.run(start, "Baselining " + task, () -> {
                service().start(clientID, task, by);
                return task;
            }, (String started) -> {
                message.setText("<span style='color: " + PASS + ";'>" + escape("Baselining " + started + ": running it on " + clientID + " now.") + "</span>");
                load();
            }, exception -> message.setText(escape("Couldn't baseline it: " + exception.getMessage())));
        });
        line.addWidget(start);
        body.addWidget(line);
    }

    // ===================================== little things =====================================

    private WPushButton small(String label, String tip)
    {
        WPushButton button = new WPushButton(label);
        button.addStyleClass("btn-xs");
        button.setToolTip(tip);
        button.setAttributeValue("style", "margin-right: 4px;");
        return button;
    }

    private WText link(String label, String tip, Runnable action)
    {
        WText link = new WText(label, TextFormat.Plain);
        link.setAttributeValue("style", "color: #337ab7; cursor: pointer; text-decoration: underline;");
        link.setToolTip(tip);
        link.clicked().addListener(this, action::run);
        return link;
    }

    private String when(long time)
    {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(time));
    }

    private WText html(String html)
    {
        return new WText(html, TextFormat.UnsafeXHTML);
    }

    private String muted(String text)
    {
        return "<span style='color: " + MUTED + ";'>" + escape(text) + "</span>";
    }

    private String escape(String text)
    {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }
}
