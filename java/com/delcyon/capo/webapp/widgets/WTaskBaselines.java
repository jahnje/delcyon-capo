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
 * A client's task baselines (its Integrity tab's Changes to task output): each task baselined there, its baseline and
 * last run; then what's changed since - a record added, gone, or different - laid out as the files' changes are: the
 * Changes tab lists them (filtered right above the list) to approve, checked or all; selecting one fills Details (the
 * record beside its baseline) and Content / diff (the task's output in the baseline's run beside its last run).
 * Approvals can be undone. Baseline a task adds one (a task with &lt;records&gt;: make them in the task's Workbench).
 */
public class WTaskBaselines extends WContainerWidget implements ClientNames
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
    /** the tasks whose approvals are open */
    private final Set<String> approvalsOpen = new LinkedHashSet<String>();
    /** the tasks whose baselined records are showing */
    private final Set<String> contentsOpen = new LinkedHashSet<String>();
    /** what each showing task's records are filtered by, kept across reloads */
    private final java.util.Map<String, String> contentsFilter = new java.util.HashMap<String, String>();
    private java.util.function.Consumer<String> openPath;
    //the changes, as the files' are: a list, then the selected one's details and content
    private static final String[] KINDS = { "added", "removed", "changed" };
    private final Set<String> kindsShown = new LinkedHashSet<String>(List.of(KINDS));
    /** the task the list is narrowed to ("": every task) and the text it's filtered by */
    private String taskShown = "";
    private String needle = "";
    /** the changes ticked, as task + "\n" + record key */
    private final Set<String> checkedChanges = new LinkedHashSet<String>();
    private String selectedTask;
    private String selectedKey;
    private int currentTab = 0;
    private eu.webtoolkit.jwt.WTabWidget changeTabs;
    private WContainerWidget detailsTab;
    private WContainerWidget contentTab;
    private final java.util.Map<String, eu.webtoolkit.jwt.WTableRow> rows = new java.util.HashMap<String, eu.webtoolkit.jwt.WTableRow>();

    public WTaskBaselines()
    {
        setAttributeValue("style", "padding-top: 6px;");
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
            approvalsOpen.clear();
            checkedChanges.clear();
            selectedTask = null;
            selectedKey = null;
            taskShown = "";
            currentTab = 0;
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
            }
            showAdd(baselines);
            for (Baseline baseline : baselines)
            {
                if (contentsOpen.contains(baseline.task))
                {
                    showContents(baseline);
                }
                if (approvalsOpen.contains(baseline.task))
                {
                    showApprovals(baseline);
                }
            }
            if (baselines.isEmpty() == false)
            {
                showChangeTabs(baselines);
            }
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
            WText changes = link(baseline.changes.size() + (baseline.changes.size() == 1 ? " change" : " changes") + (baseline.high() > 0 ? " (high)" : ""), "List just this task's changes, below", () -> {
                taskShown = task;
                currentTab = 0;
                load();
                if (changeTabs != null)
                {
                    changeTabs.doJavaScript(changeTabs.getJsRef() + ".scrollIntoView({behavior: 'smooth', block: 'start'});");
                }
            });
            changes.setAttributeValue("style", changes.getAttributeValue("style") + " color: " + color + "; font-weight: 600;");
            table.getElementAt(row, 3).addWidget(changes);
        }
        WContainerWidget actions = new WContainerWidget();
        WPushButton runNow = small("Run now", "Runs " + task + " on " + nameOf(clientID) + " now, and compares");
        //not disabled while it's between check-ins: the run waits for it, or says it isn't connected
        runNow.setDisabled(baseline.running.isEmpty() == false);
        runNow.clicked().addListener(this, () -> busy.run(runNow, "Running " + task, () -> service().runNow(clientID, task), (Object run) -> {
            message.setText("<span style='color: " + PASS + ";'>" + escape("Running " + task + " on " + nameOf(clientID) + ": it's compared when it's done.") + "</span>");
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

    /** a waiting change and the task it's from */
    private static class TaskChange
    {
        final Baseline baseline;
        final Change change;

        TaskChange(Baseline baseline, Change change)
        {
            this.baseline = baseline;
            this.change = change;
        }

        String id()
        {
            return baseline.task + "\n" + change.key;
        }
    }

    /**
     * The changes in tabs, as the files' are: Changes (approve, filter, the list), then - once one's selected -
     * Details (the record beside its baseline) and Content / diff (the task's output, the baseline's run beside the
     * last). Selecting one fills them; it doesn't leave the list.
     */
    private void showChangeTabs(List<Baseline> baselines)
    {
        List<TaskChange> all = new ArrayList<TaskChange>();
        for (Baseline baseline : baselines)
        {
            for (Change change : baseline.changes)
            {
                all.add(new TaskChange(baseline, change));
            }
        }
        Set<String> ids = new LinkedHashSet<String>();
        all.forEach(each -> ids.add(each.id()));
        checkedChanges.retainAll(ids);
        if (taskShown.isEmpty() == false && baselines.stream().noneMatch(baseline -> baseline.task.equals(taskShown)))
        {
            taskShown = "";
        }
        changeTabs = new eu.webtoolkit.jwt.WTabWidget();
        changeTabs.addStyleClass("capo-subtabs");
        changeTabs.setAttributeValue("style", "margin-top: 12px;");
        WContainerWidget listTab = new WContainerWidget();
        detailsTab = new WContainerWidget();
        detailsTab.setAttributeValue("style", "padding: 10px 4px;");
        contentTab = new WContainerWidget();
        contentTab.setAttributeValue("style", "padding: 10px 4px; overflow-x: auto;");
        changeTabs.addTab(listTab, "Changes", eu.webtoolkit.jwt.ContentLoading.Eager);
        changeTabs.addTab(detailsTab, "Details", eu.webtoolkit.jwt.ContentLoading.Eager);
        changeTabs.addTab(contentTab, "Content / diff", eu.webtoolkit.jwt.ContentLoading.Eager);
        changeTabs.currentChanged().addListener(this, (Integer index) -> currentTab = index);
        body.addWidget(changeTabs);

        WText heading = html("<div style='font-weight: 600; margin: 4px 0 6px 0;'>" + escape(all.isEmpty() ? "No changes to task output waiting since their baselines." : String.format("%,d", all.size()) + (all.size() == 1 ? " change" : " changes") + " to task output waiting since their baselines:") + "</div>");
        listTab.addWidget(heading);
        //what acts on them
        WContainerWidget buttons = new WContainerWidget();
        buttons.setAttributeValue("style", "display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-bottom: 6px;");
        WPushButton approveChecked = new WPushButton("Approve checked (" + checkedChanges.size() + ")");
        approveChecked.addStyleClass("btn-primary");
        approveChecked.setDisabled(checkedChanges.isEmpty());
        WPushButton approveShown = new WPushButton("Approve all shown");
        buttons.addWidget(approveChecked);
        buttons.addWidget(approveShown);
        listTab.addWidget(buttons);
        //then what narrows the list, right on top of it
        WContainerWidget filterBar = new WContainerWidget();
        filterBar.setAttributeValue("style", "display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 6px;");
        filterBar.addWidget(new WText("Show", TextFormat.Plain));
        List<WCheckBox> kindBoxes = new ArrayList<WCheckBox>();
        for (String kind : KINDS)
        {
            WCheckBox box = new WCheckBox(kind + " (" + all.stream().filter(each -> each.change.kind.equals(kind)).count() + ")");
            box.setChecked(kindsShown.contains(kind));
            kindBoxes.add(box);
            filterBar.addWidget(box);
        }
        filterBar.addWidget(new WText("task", TextFormat.Plain));
        WComboBox taskBox = new WComboBox();
        taskBox.addItem("every task");
        for (Baseline baseline : baselines)
        {
            taskBox.addItem(baseline.task);
            if (baseline.task.equals(taskShown))
            {
                taskBox.setCurrentIndex(taskBox.getCount() - 1);
            }
        }
        taskBox.setAttributeValue("style", "display: inline-block; width: auto;");
        filterBar.addWidget(taskBox);
        filterBar.addWidget(new WText("filter", TextFormat.Plain));
        eu.webtoolkit.jwt.WLineEdit filter = new eu.webtoolkit.jwt.WLineEdit(needle);
        filter.setPlaceholderText("part of a record or what changed");
        filter.setAttributeValue("style", "width: 22em; display: inline-block;");
        filterBar.addWidget(filter);
        listTab.addWidget(filterBar);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: 640px; overflow: auto; border: 1px solid #ddd;");
        listTab.addWidget(tableBox);
        List<TaskChange> shown = new ArrayList<TaskChange>();

        Runnable showList = () -> {
            tableBox.clear();
            rows.clear();
            shown.clear();
            String find = needle.trim().toLowerCase();
            for (TaskChange each : all)
            {
                if (kindsShown.contains(each.change.kind) && (taskShown.isEmpty() || each.baseline.task.equals(taskShown)) && (find.isEmpty() || (each.change.key + " " + what(each.change)).toLowerCase().contains(find)))
                {
                    shown.add(each);
                }
            }
            approveShown.setText("Approve all shown (" + shown.size() + ")");
            approveShown.setDisabled(shown.isEmpty());
            if (shown.isEmpty())
            {
                tableBox.addWidget(html("<div style='padding: 6px;'>" + muted(all.isEmpty() ? "Nothing waiting." : "None shown - the filters leave nothing.") + "</div>"));
                return;
            }
            WTable table = new WTable();
            table.addStyleClass("table table-condensed table-striped");
            table.setHeaderCount(1);
            table.setAttributeValue("style", "font-size: 12px; margin-bottom: 0;");
            String[] headers = { "", "Task", "Change", "Record", "What" };
            for (int column = 0; column < headers.length; column++)
            {
                table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            }
            WCheckBox every = new WCheckBox();
            every.setToolTip("Tick every change shown");
            every.setChecked(shown.stream().allMatch(each -> checkedChanges.contains(each.id())));
            table.getElementAt(0, 0).addWidget(every);
            List<WCheckBox> boxes = new ArrayList<WCheckBox>();
            int row = 1;
            for (TaskChange each : shown)
            {
                if (row > SHOWN)
                {
                    break;
                }
                WCheckBox check = new WCheckBox();
                check.setChecked(checkedChanges.contains(each.id()));
                eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                    if (check.isChecked())
                    {
                        checkedChanges.add(each.id());
                    }
                    else
                    {
                        checkedChanges.remove(each.id());
                    }
                    approveChecked.setText("Approve checked (" + checkedChanges.size() + ")");
                    approveChecked.setDisabled(checkedChanges.isEmpty());
                };
                check.checked().addListener(this, toggled);
                check.unChecked().addListener(this, toggled);
                boxes.add(check);
                table.getElementAt(row, 0).addWidget(check);
                String color = each.change.kind.equals("added") ? WARN : each.change.kind.equals("removed") ? FAIL : "#337ab7";
                table.getElementAt(row, 1).addWidget(new WText(each.baseline.task, TextFormat.Plain));
                table.getElementAt(row, 2).addWidget(html("<span style='color: " + color + "; font-weight: 600;'>" + escape(each.change.kind) + "</span>"));
                table.getElementAt(row, 3).addWidget(new WText(each.change.key, TextFormat.Plain));
                String what = what(each.change);
                WText whatText = new WText(what.length() > 220 ? what.substring(0, 220) + "..." : what, TextFormat.Plain);
                whatText.setToolTip(what);
                table.getElementAt(row, 4).addWidget(whatText);
                for (int column = 1; column <= 4; column++)
                {
                    table.getElementAt(row, column).setAttributeValue("style", "cursor: pointer;");
                    //selecting one fills its tabs; the list stays
                    table.getElementAt(row, column).clicked().addListener(this, () -> select(each));
                }
                rows.put(each.id(), table.getRowAt(row));
                row++;
            }
            eu.webtoolkit.jwt.Signal.Listener everyToggled = () -> {
                for (TaskChange each : shown)
                {
                    if (every.isChecked())
                    {
                        checkedChanges.add(each.id());
                    }
                    else
                    {
                        checkedChanges.remove(each.id());
                    }
                }
                boxes.forEach(box -> box.setChecked(every.isChecked()));
                approveChecked.setText("Approve checked (" + checkedChanges.size() + ")");
                approveChecked.setDisabled(checkedChanges.isEmpty());
            };
            every.checked().addListener(this, everyToggled);
            every.unChecked().addListener(this, everyToggled);
            tableBox.addWidget(table);
            if (shown.size() > SHOWN)
            {
                tableBox.addWidget(html("<div style='padding: 4px 6px;'>" + muted("The first " + SHOWN + " of " + shown.size() + " shown; Approve all shown takes every one.") + "</div>"));
            }
            markSelected();
        };
        for (int index = 0; index < KINDS.length; index++)
        {
            String kind = KINDS[index];
            WCheckBox box = kindBoxes.get(index);
            box.checked().addListener(this, () -> {
                kindsShown.add(kind);
                showList.run();
            });
            box.unChecked().addListener(this, () -> {
                kindsShown.remove(kind);
                showList.run();
            });
        }
        taskBox.changed().addListener(this, () -> {
            taskShown = taskBox.getCurrentIndex() <= 0 ? "" : taskBox.getCurrentText().toString();
            showList.run();
        });
        filter.textInput().addListener(this, () -> {
            needle = filter.getText();
            showList.run();
        });
        approveChecked.clicked().addListener(this, () -> approveChanges(approveChecked, all.stream().filter(each -> checkedChanges.contains(each.id())).collect(java.util.stream.Collectors.toList())));
        approveShown.clicked().addListener(this, () -> approveChanges(approveShown, new ArrayList<TaskChange>(shown)));
        showList.run();

        //the one selected (still waiting), or the first shown
        TaskChange selected = all.stream().filter(each -> each.baseline.task.equals(selectedTask) && each.change.key.equals(selectedKey)).findFirst().orElse(shown.isEmpty() ? null : shown.get(0));
        if (selected == null)
        {
            selectedTask = null;
            selectedKey = null;
            changeTabs.setTabHidden(1, true);
            changeTabs.setTabHidden(2, true);
            currentTab = 0;
        }
        else
        {
            select(selected);
        }
        changeTabs.setCurrentIndex(currentTab);
    }

    /** what a change is, in a line: what differs, or what the record has */
    private String what(Change change)
    {
        if (change.kind.equals("changed"))
        {
            return String.join("; ", change.differences);
        }
        List<String> fields = new ArrayList<String>();
        (change.after != null ? change.after : change.before).fields.forEach((field, value) -> fields.add(field + "=" + value));
        return String.join("  ", fields);
    }

    private void markSelected()
    {
        rows.forEach((id, row) -> row.setStyleClass(id.equals(selectedTask + "\n" + selectedKey) ? "info" : ""));
    }

    /** a change selected: its Details and Content / diff tabs filled in - the list stays showing */
    private void select(TaskChange selected)
    {
        selectedTask = selected.baseline.task;
        selectedKey = selected.change.key;
        markSelected();
        changeTabs.setTabHidden(1, false);
        changeTabs.setTabHidden(2, false);
        String name = selected.change.key.length() > 40 ? selected.change.key.substring(0, 40) + "..." : selected.change.key;
        changeTabs.setTabText(1, "Details: " + name);
        showDetails(selected);
        showOutput(selected);
    }

    /** what the change is, approving it, and the record's fields: its baseline beside now */
    private void showDetails(TaskChange selected)
    {
        detailsTab.clear();
        Change change = selected.change;
        Baseline baseline = selected.baseline;
        WText title = new WText(change.key, TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-family: monospace; font-weight: bold; font-size: 15px; word-break: break-all;");
        detailsTab.addWidget(title);
        detailsTab.addWidget(html("<div style='margin: 2px 0;'>" + muted(change.kind + " record - task " + baseline.task + (baseline.title.equals(baseline.task) ? "" : " (" + baseline.title + ")") + ", severity " + baseline.severity + " - baseline " + (baseline.baselineTime == 0 ? "none yet" : when(baseline.baselineTime)) + ", last run " + (baseline.latestTime == 0 ? "not yet" : when(baseline.latestTime))) + "</div>"));
        WContainerWidget actions = new WContainerWidget();
        actions.setAttributeValue("style", "display: flex; align-items: center; gap: 8px; margin: 8px 0;");
        WPushButton approve = new WPushButton("Approve - make this the baseline");
        approve.addStyleClass("btn-primary");
        approve.setToolTip(change.kind.equals("removed") ? "Take it out of " + baseline.task + "'s baseline" : "Put the record as it is now into " + baseline.task + "'s baseline");
        approve.clicked().addListener(this, () -> approveChanges(approve, List.of(selected)));
        actions.addWidget(approve);
        actions.addWidget(link("Workbench", "Open the task's Workbench: how it runs and what it records", () -> {
            if (openPath != null)
            {
                openPath.accept("/tasks/" + baseline.task + ".xml");
            }
        }));
        actions.addWidget(link("Approvals", "What's been approved into its baseline, to undo", () -> {
            approvalsOpen.add(baseline.task);
            load();
        }));
        detailsTab.addWidget(actions);
        detailsTab.addWidget(html("<div style='font-weight: 600; margin-top: 10px; border-bottom: 1px solid #ddd;'>Fields</div>"));
        List<String> fields = new ArrayList<String>();
        for (com.delcyon.capo.tasks.Records.Record record : new com.delcyon.capo.tasks.Records.Record[] { change.before, change.after })
        {
            if (record != null)
            {
                record.fields.keySet().stream().filter(field -> fields.contains(field) == false).forEach(fields::add);
            }
        }
        WTable table = new WTable();
        table.addStyleClass("table table-condensed");
        table.setHeaderCount(1);
        table.setAttributeValue("style", "font-size: 13px; margin-top: 4px;");
        String[] headers = { "", "Baseline", "Now" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        int row = 1;
        if (change.before != null && change.before.count > 1 || change.after != null && change.after.count > 1)
        {
            fields.add(0, "(times seen)");
        }
        for (String field : fields)
        {
            String before = change.before == null ? null : field.equals("(times seen)") ? change.before.count + "" : change.before.fields.get(field);
            String after = change.after == null ? null : field.equals("(times seen)") ? change.after.count + "" : change.after.fields.get(field);
            boolean differs = java.util.Objects.equals(before, after) == false;
            table.getElementAt(row, 0).addWidget(new WText(field, TextFormat.Plain));
            table.getElementAt(row, 1).addWidget(html(before == null ? muted(change.before == null ? "(not in the baseline)" : "(none)") : "<span style='white-space: pre-wrap; word-break: break-all;'>" + escape(before) + "</span>"));
            table.getElementAt(row, 2).addWidget(html(after == null ? muted(change.after == null ? "(gone)" : "(none)") : "<span style='white-space: pre-wrap; word-break: break-all;'>" + escape(after) + "</span>"));
            table.getElementAt(row, 0).setAttributeValue("style", "font-weight: bold; white-space: nowrap;");
            if (differs)
            {
                table.getRowAt(row).setStyleClass("warning");
            }
            row++;
        }
        detailsTab.addWidget(table);
    }

    /** the task's output - the step its records come from - in the baseline's run beside the last run, diffed */
    private void showOutput(TaskChange selected)
    {
        contentTab.clear();
        Baseline baseline = selected.baseline;
        WText title = new WText(baseline.task + " - " + selected.change.key, TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-family: monospace; font-weight: bold; font-size: 15px; word-break: break-all;");
        contentTab.addWidget(title);
        try
        {
            String before = service().output(clientID, baseline.task, baseline.baselineRun);
            String after = service().output(clientID, baseline.task, baseline.latestRun);
            contentTab.addWidget(html("<div style='margin: 2px 0 8px 0;'>" + muted("What " + baseline.task + " wrote in the step its records are made from: the run its baseline was taken from (approvals since change the baseline's records, not this) beside its last run. The record is " + selected.change.key + ".") + "</div>"));
            if (before != null && after != null && baseline.baselineRun.equals(baseline.latestRun) == false)
            {
                com.delcyon.capo.util.diff.Diff diff = new com.delcyon.capo.util.diff.Diff(new java.io.ByteArrayInputStream(before.getBytes(java.nio.charset.StandardCharsets.UTF_8)), new java.io.ByteArrayInputStream(after.getBytes(java.nio.charset.StandardCharsets.UTF_8)), com.delcyon.capo.util.diff.InputStreamTokenizer.TokenList.NEW_LINE);
                WDiffWidget diffWidget = new WDiffWidget();
                diffWidget.setHeaders("Baseline's run", "Last run, " + when(baseline.latestTime));
                diffWidget.setDiff(diff.getDifferences(), WDiffWidget.DiffFormat.CAPO);
                contentTab.addWidget(diffWidget);
            }
            else if (after != null || before != null)
            {
                contentTab.addWidget(html("<div>" + muted(after != null ? (before == null ? "Last run (the baseline's run isn't kept any more):" : "Last run (the baseline was taken from it):") : "The baseline's run (the last run isn't kept any more):") + "</div>"));
                WText text = new WText(after != null ? after : before, TextFormat.Plain);
                text.setInline(false);
                text.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; max-height: 640px; border: 1px solid #ddd; background: #fff; padding: 6px;");
                contentTab.addWidget(text);
            }
            else
            {
                contentTab.addWidget(html(muted("Neither run's output is kept any more.")));
            }
        }
        catch (Exception exception)
        {
            contentTab.addWidget(html("<span style='color: " + FAIL + ";'>" + escape("Couldn't read its output: " + exception.getMessage()) + "</span>"));
        }
    }

    /** approves changes, each into its own task's baseline */
    private void approveChanges(WPushButton button, List<TaskChange> changes)
    {
        if (changes.isEmpty())
        {
            message.setText(escape("Tick the changes to approve first."));
            return;
        }
        java.util.Map<String, List<String>> byTask = new java.util.LinkedHashMap<String, List<String>>();
        changes.forEach(each -> byTask.computeIfAbsent(each.baseline.task, task -> new ArrayList<String>()).add(each.change.key));
        String by = ((com.delcyon.capo.webapp.servlets.CapoWebApplication) WApplication.getInstance()).actor("web");
        busy.run(button, "Approving", () -> {
            List<String> done = new ArrayList<String>();
            for (java.util.Map.Entry<String, List<String>> entry : byTask.entrySet())
            {
                done.add(entry.getValue().size() + " into " + entry.getKey() + "'s baseline (" + service().approve(clientID, entry.getKey(), entry.getValue(), by) + ")");
            }
            return String.join(", ", done);
        }, (String done) -> {
            changes.forEach(each -> checkedChanges.remove(each.id()));
            message.setText("<span style='color: " + PASS + ";'>\u2713 " + escape("Approved " + done + ". Undo it under the task's Approvals.") + "</span>");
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
        start.setToolTip("Runs it on " + nameOf(clientID) + " now; its records become the baseline");
        String by = ((com.delcyon.capo.webapp.servlets.CapoWebApplication) WApplication.getInstance()).actor("web");
        start.clicked().addListener(this, () -> {
            String task = tasks.getCurrentText().toString();
            busy.run(start, "Baselining " + task, () -> {
                service().start(clientID, task, by);
                return task;
            }, (String started) -> {
                message.setText("<span style='color: " + PASS + ";'>" + escape("Baselining " + started + ": running it on " + nameOf(clientID) + " now.") + "</span>");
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
