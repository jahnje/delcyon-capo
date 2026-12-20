package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.RepositoryChanges.Changes;
import com.delcyon.capo.tasks.TaskService;
import com.delcyon.capo.tasks.TaskService.Parameter;
import com.delcyon.capo.tasks.TaskService.Run;
import com.delcyon.capo.tasks.TaskService.Task;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WAnchor;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WLink;
import eu.webtoolkit.jwt.WMemoryResource;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;
import eu.webtoolkit.jwt.WTimer;

/**
 * Tasks: on /tasks, the library - each task's steps, parameters and schedule, and New task; on a client, running one
 * there: pick it, see its commands with this client's values filled in (any can be changed), Run, and watch what it
 * writes. A task the client's policy denies says so, with "Allow it on this client" - which changes the client's
 * policy, or, where the server can't write it, says what to run on the machine. Its recent runs are listed under it.
 */
public class WTasksPanel extends WContainerWidget implements QuietRefresh
{
    private static final String MUTED = "#666666";
    private static final String PASS = "#006c10";
    private static final String WARN = "#8a5d00";
    private static final String FAIL = "#dc3c3d";
    private static final String LINK = "color: #337ab7; cursor: pointer; text-decoration: underline;";

    private final WText title = new WText("", TextFormat.Plain);
    private final WText introduction = new WText("", TextFormat.Plain);
    private final WText message = new WText("", TextFormat.Plain);
    private final WContainerWidget body = new WContainerWidget();
    private final BusyButtons busy = new BusyButtons(message::setText);
    /** the client shown, or null for the library */
    private String clientID;
    private Consumer<String> openPath;
    //a client's: the task chosen, its values, the run being watched
    //made again on each load (clearing the body destroys them): the task picked is kept across loads by name
    private WComboBox chooser = new WComboBox();
    private String chosen = "";
    private WContainerWidget form = new WContainerWidget();
    private final Map<String, WLineEdit> valueEdits = new LinkedHashMap<String, WLineEdit>();
    private WContainerWidget runBox = new WContainerWidget();
    private WContainerWidget runsBox = new WContainerWidget();
    private final WTimer runTimer = new WTimer();
    private String watching;
    private WText runState;
    private WText runOutput;
    private WMemoryResource runLog;
    private WAnchor runSave;
    private WPushButton cancel;
    private WContainerWidget allowBox;

    public WTasksPanel()
    {
        setMargin(14);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 1.3em; font-weight: 600; margin-bottom: 4px;");
        addWidget(title);
        introduction.setInline(false);
        introduction.setAttributeValue("style", "color: " + MUTED + "; margin-bottom: 10px; max-width: 70em;");
        addWidget(introduction);
        message.setInline(false);
        message.setAttributeValue("style", "margin: 6px 0;");
        addWidget(message);
        addWidget(body);
        runTimer.setInterval(java.time.Duration.ofMillis(1000));
        runTimer.timeout().addListener(this, this::showRun);
    }

    /** opens a repository path in the tree: a task's file */
    public void setOpenPath(Consumer<String> openPath)
    {
        this.openPath = openPath;
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
    }

    private TaskService service()
    {
        return server().getTaskService();
    }

    /** what it shows when it's next loaded: a client's tasks, or with null the library */
    public void setClient(String clientID)
    {
        if (java.util.Objects.equals(this.clientID, clientID) == false)
        {
            message.setText("");
            watching = null;
            runTimer.stop();
            chosen = "";
        }
        this.clientID = clientID;
    }

    @Override
    public void changed(Changes changes)
    {
        if (isVisible() == false || busy.isBusy())
        {
            return;
        }
        if (clientID == null && changes.touches("/tasks"))
        {
            load();
        }
        else if (clientID != null && changes.touchesClient(clientID))
        {
            //only the list of runs: the form may be being filled in
            showRuns();
        }
        else if (clientID != null && changes.touches("/tasks"))
        {
            message.setText("The task library changed - pick the task again to see it as it is now.");
        }
    }

    public void load()
    {
        body.clear();
        try
        {
            if (clientID == null)
            {
                loadLibrary();
            }
            else
            {
                loadClient();
            }
        }
        catch (Exception exception)
        {
            message.setText("Couldn't read the tasks: " + exception.getMessage());
        }
    }

    // ===================================== the library =====================================

    private void loadLibrary() throws Exception
    {
        title.setText("Tasks");
        introduction.setText("Tasks are the only way the server runs commands on a client: each is a named list of steps (commands, run by /bin/sh on the client in order; one that doesn't end as it should stops the rest), with parameters (@@NAME@@ - given when it's run, else the client's or its tags' value in configuration.xml, else the default). A client's policy allows or denies tasks by name - all of them unless it says otherwise. Run one from a client's Tasks tab; a task with a schedule also runs by itself on the clients it's for. Conformance tests use tasks for their functional checks.");
        WTable table = table("Task", "Kind", "Steps", "Parameters", "Schedule");
        int row = 1;
        for (String name : service().listTasks())
        {
            Task task = service().getTask(name);
            String uri = TaskService.TASKS + "/" + name + ".xml";
            WText link = link(name + (task.title.equals(name) ? "" : " - " + task.title), "Edit the task " + name, () -> open(uri));
            if (task.description.isEmpty() == false)
            {
                link.setToolTip(task.description + "\n\nClick to edit it.");
            }
            table.getElementAt(row, 0).addWidget(link);
            table.getElementAt(row, 1).addWidget(html(kind(task)));
            List<String> commands = new ArrayList<String>();
            task.steps.forEach(step -> commands.add(step.exec));
            table.getElementAt(row, 2).addWidget(task.problem.isEmpty() ? html("<span style='font-family: monospace; font-size: 12px;'>" + escape(String.join("\n", commands)).replace("\n", "<br/>") + "</span>") : html("<span style='color: " + FAIL + ";'>" + escape(task.problem) + "</span>"));
            List<String> parameters = new ArrayList<String>();
            task.parameters.forEach(parameter -> parameters.add(parameter.name + (parameter.defaultValue == null ? " (no default)" : "=" + parameter.defaultValue)));
            table.getElementAt(row, 3).addWidget(text(String.join(", ", parameters)));
            table.getElementAt(row, 4).addWidget(html(task.schedule == null ? muted("when run") : escape("every " + task.schedule.every + ": " + task.schedule.who())));
            row++;
        }
        if (row == 1)
        {
            table.getElementAt(1, 0).addWidget(html(muted("No tasks yet.")));
        }
        WContainerWidget line = new WContainerWidget();
        line.setAttributeValue("style", "margin: 4px 0 16px 0;");
        WLineEdit name = new WLineEdit();
        name.setPlaceholderText("new-task-name");
        name.setAttributeValue("style", "width: 16em; display: inline-block; margin-right: 6px;");
        WPushButton create = new WPushButton("New task");
        create.setToolTip("Makes a task in the library from a start, and opens it to edit");
        create.clicked().addListener(this, () -> {
            try
            {
                open(service().create(name.getText().trim()));
            }
            catch (Exception exception)
            {
                message.setText("Couldn't make it: " + exception.getMessage());
            }
        });
        line.addWidget(name);
        line.addWidget(create);
        body.addWidget(line);
    }

    // ===================================== a client =====================================

    private void loadClient() throws Exception
    {
        String hostname = server().getReleaseService().getHostname(clientID);
        title.setText("Tasks on " + (hostname.isEmpty() || hostname.equals(clientID) ? clientID : hostname + " (" + clientID + ")"));
        introduction.setText("Run a task from the library here: pick it, check its commands (filled in with " + clientID + "'s values - change any), and Run. " + clientID + "'s policy decides by the task's name whether it may run.");
        chooser = new WComboBox();
        form = new WContainerWidget();
        runBox = new WContainerWidget();
        runsBox = new WContainerWidget();
        runState = null;
        List<String> names = service().listTasks();
        for (String name : names)
        {
            chooser.addItem(name);
        }
        chooser.setCurrentIndex(Math.max(0, names.indexOf(chosen)));
        chooser.changed().addListener(this, () -> {
            chosen = chooser.getCurrentText().toString();
            showForm();
        });
        WContainerWidget pick = new WContainerWidget();
        pick.setAttributeValue("style", "margin: 4px 0 8px 0;");
        WText label = new WText("Task: ", TextFormat.Plain);
        pick.addWidget(label);
        chooser.setAttributeValue("style", "display: inline-block; width: auto; min-width: 16em;");
        pick.addWidget(chooser);
        WPushButton policy = new WPushButton("What its policy allows");
        policy.setAttributeValue("style", "margin-left: 12px;");
        policy.setToolTip("Asks " + clientID + " which tasks its policy lets run");
        policy.clicked().addListener(this, () -> busy.run(policy, "Asking", () -> service().clientPolicy(clientID),
                (TaskService.ClientPolicyCopy copy) -> message.setText(clientID + "'s policy (" + copy.path + "): tasks " + copy.tasks + "."),
                exception -> message.setText("Couldn't ask: " + exception.getMessage())));
        pick.addWidget(policy);
        body.addWidget(pick);
        body.addWidget(form);
        body.addWidget(runBox);
        body.addWidget(runsBox);
        if (names.isEmpty())
        {
            form.clear();
            form.addWidget(html(muted("The task library is empty - add tasks under Tasks at the top of the tree.")));
        }
        else
        {
            showForm();
        }
        showRuns();
        if (watching != null)
        {
            showRun();
            runTimer.start();
        }
    }

    /** the chosen task: what it's for, its values, its commands as they'll run, and Run */
    private void showForm()
    {
        form.clear();
        valueEdits.clear();
        if (chooser.getCurrentIndex() < 0)
        {
            return;
        }
        String name = chooser.getCurrentText().toString();
        try
        {
            Task task = service().getTask(name);
            if (task.description.isEmpty() == false)
            {
                WText description = text(task.description);
                description.setInline(false);
                description.setAttributeValue("style", "color: " + MUTED + "; margin-bottom: 6px; max-width: 70em;");
                form.addWidget(description);
            }
            form.addWidget(html("<div style='margin-bottom: 6px;'>" + kind(task) + "</div>"));
            if (task.problem.isEmpty() == false)
            {
                form.addWidget(html("<div style='color: " + FAIL + ";'>" + escape(name + " can't run: " + task.problem) + "</div>"));
                return;
            }
            Map<String, String> values = service().values(task, clientID, Map.of());
            for (Parameter parameter : task.parameters)
            {
                WContainerWidget line = new WContainerWidget();
                line.setAttributeValue("style", "margin: 4px 0;");
                WText parameterName = text(parameter.name);
                parameterName.setAttributeValue("style", "display: inline-block; min-width: 10em; font-family: monospace;");
                parameterName.setToolTip(parameter.description);
                line.addWidget(parameterName);
                WLineEdit edit = new WLineEdit(values.getOrDefault(parameter.name, ""));
                edit.setPlaceholderText(parameter.description.isEmpty() ? "no value yet" : parameter.description);
                edit.setAttributeValue("style", "display: inline-block; width: 28em; margin-right: 8px;");
                edit.textInput().addListener(this, this::showCommands);
                valueEdits.put(parameter.name, edit);
                line.addWidget(edit);
                line.addWidget(html(muted(parameter.description)));
                form.addWidget(line);
            }
            WContainerWidget commands = new WContainerWidget();
            commands.setObjectName("commands");
            form.addWidget(commands);
            WPushButton run = new WPushButton("Run " + name + " on " + clientID);
            run.addStyleClass("btn-primary");
            run.setAttributeValue("style", "margin-top: 6px;");
            //not disabled between its check-ins: the run waits for it, or says it isn't connected
            if (server().getOnDemandService().isConnected(clientID) == false)
            {
                run.setToolTip(clientID + " isn't connected now: the run waits a little for it");
            }
            run.clicked().addListener(this, () -> run(name, run));
            form.addWidget(run);
            showCommands();
        }
        catch (Exception exception)
        {
            form.addWidget(html("<div style='color: " + FAIL + ";'>" + escape("Couldn't read " + name + ": " + exception.getMessage()) + "</div>"));
        }
    }

    /** the commands as they'll run, with the values as they're typed */
    private void showCommands()
    {
        WContainerWidget commands = (WContainerWidget) form.find("commands");
        if (commands == null || chooser.getCurrentIndex() < 0)
        {
            return;
        }
        commands.clear();
        try
        {
            Task task = service().getTask(chooser.getCurrentText().toString());
            Set<String> missing = new LinkedHashSet<String>();
            List<org.w3c.dom.Element> steps = service().steps(task, service().values(task, clientID, given()), missing, CapoApplication.getDocumentBuilder().newDocument());
            StringBuilder text = new StringBuilder();
            for (org.w3c.dom.Element step : steps)
            {
                text.append(step.hasAttribute("title") ? "# " + step.getAttribute("title") + "\n" : "").append("$ ").append(step.getAttribute("exec")).append('\n');
            }
            WText shown = new WText(text.toString().trim(), TextFormat.Plain);
            shown.setInline(false);
            shown.setAttributeValue("style", "white-space: pre-wrap; font-family: monospace; font-size: 12px; border: 1px solid #ddd; background: #f8f8f8; padding: 6px; max-width: 70em;");
            commands.addWidget(shown);
            if (missing.isEmpty() == false)
            {
                commands.addWidget(html("<div style='color: " + WARN + "; margin-top: 4px;'>" + escape("No value for " + String.join(", ", missing) + " yet.") + "</div>"));
            }
        }
        catch (Exception exception)
        {
            commands.addWidget(text("Couldn't fill it in: " + exception.getMessage()));
        }
    }

    private Map<String, String> given()
    {
        Map<String, String> given = new LinkedHashMap<String, String>();
        valueEdits.forEach((name, edit) -> {
            if (edit.getText().isEmpty() == false)
            {
                given.put(name, edit.getText());
            }
        });
        return given;
    }

    private void run(String name, WPushButton button)
    {
        Map<String, String> given = given();
        String by = "web " + WApplication.getInstance().getEnvironment().getClientAddress();
        busy.run(button, "Starting " + name, () -> service().run(clientID, name, given, by), (Run run) -> {
            watching = run.id;
            showRun();
            if (run.isFinished() == false)
            {
                runTimer.start();
            }
            showRuns();
        }, exception -> message.setText("Couldn't run it: " + exception.getMessage()));
    }

    /** the run being watched: how it's going and what it's written, kept up to date every second while it runs */
    private void showRun()
    {
        if (watching == null || isVisible() == false)
        {
            runTimer.stop();
            return;
        }
        Run run;
        try
        {
            run = service().latest(clientID, watching);
        }
        catch (Exception exception)
        {
            message.setText("Couldn't follow it: " + exception.getMessage());
            runTimer.stop();
            return;
        }
        if (run == null)
        {
            runTimer.stop();
            return;
        }
        if (runState == null || runBox.find("run-" + run.id) == null)
        {
            runBox.clear();
            WContainerWidget box = new WContainerWidget();
            box.setObjectName("run-" + run.id);
            box.setAttributeValue("style", "margin-top: 12px;");
            runState = new WText("", TextFormat.UnsafeXHTML);
            runState.setInline(false);
            box.addWidget(runState);
            runOutput = new WText("", TextFormat.Plain);
            runOutput.setInline(false);
            runOutput.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; max-height: 420px; border: 1px solid #ddd; background: #fff; padding: 6px; margin-top: 4px;");
            box.addWidget(runOutput);
            runOutput.doJavaScript("var e = " + runOutput.getJsRef() + "; e.onscroll = function() { e.dataset.follow = (e.scrollHeight - e.scrollTop - e.clientHeight < 40) ? 'yes' : 'no'; };");
            WContainerWidget buttons = new WContainerWidget();
            buttons.setAttributeValue("style", "margin-top: 6px;");
            runLog = new WMemoryResource("text/plain; charset=UTF-8");
            runLog.suggestFileName(clientID + "-" + run.id + ".log");
            runSave = new WAnchor(new WLink(runLog), "Save output");
            runSave.addStyleClass("btn btn-default");
            runSave.setToolTip("Download what it wrote, as a text file");
            buttons.addWidget(runSave);
            cancel = new WPushButton("Cancel");
            cancel.setAttributeValue("style", "margin-left: 6px;");
            cancel.setToolTip("Stops the step running now; no more start");
            String id = run.id;
            cancel.clicked().addListener(this, () -> busy.run(cancel, "Cancelling", () -> service().cancel(clientID, id), (Run cancelled) -> showRun(), exception -> message.setText("Couldn't cancel it: " + exception.getMessage())));
            buttons.addWidget(cancel);
            box.addWidget(buttons);
            allowBox = new WContainerWidget();
            box.addWidget(allowBox);
            runBox.addWidget(box);
        }
        runState.setText(state(run));
        if (run.output.equals(runOutput.getText().toString()) == false)
        {
            runOutput.setText(run.output);
            runOutput.doJavaScript("var e = " + runOutput.getJsRef() + "; if (e.dataset.follow !== 'no') { e.scrollTop = e.scrollHeight; }");
        }
        runOutput.setHidden(run.output.isEmpty());
        String started = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date(run.started));
        runLog.setData(("Task " + run.task + " on " + clientID + ", started " + started + " by " + run.by + "\n" + run.status + (run.isFinished() ? ", exit " + run.exit : " (still running when saved)") + "\n\n" + String.join("\n", run.commands) + "\n\n" + run.output).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        runSave.setHidden(run.output.isEmpty());
        cancel.setHidden(run.isFinished());
        if (run.status.equals("denied") && allowBox.getCount() == 0)
        {
            showAllow(run.task);
        }
        if (run.isFinished())
        {
            runTimer.stop();
        }
    }

    private String state(Run run)
    {
        long seconds = ((run.isFinished() ? run.finished : System.currentTimeMillis()) - run.started) / 1000;
        String what = escape(run.task + (run.title.equals(run.task) ? "" : " - " + run.title));
        switch (run.status)
        {
            case "running":
                return "<b>" + what + "</b>: running step " + (run.step + 1) + " of " + run.commands.size() + " - " + seconds + " s";
            case "done":
                return "<b style='color: " + PASS + ";'>\u2713 " + what + " - done</b> in " + seconds + " s";
            case "denied":
                return "<b style='color: " + FAIL + ";'>\u2717 " + what + " - denied by " + escape(clientID) + "'s policy</b><div style='color: " + MUTED + ";'>" + escape(run.message) + "</div>";
            case "cancelled":
                return "<b style='color: " + WARN + ";'>" + what + " - cancelled</b> after " + seconds + " s";
            case "failed":
                return "<b style='color: " + FAIL + ";'>\u2717 " + what + " - failed</b> at step " + (run.step + 1) + " (exit " + run.exit + ")";
            default:
                return "<b style='color: " + WARN + ";'>" + what + " - " + escape(run.status) + "</b><div style='color: " + MUTED + ";'>" + escape(run.message) + "</div>";
        }
    }

    /** a denied task: allow it on this client - written to it, or what to run on the machine when it can't be */
    private void showAllow(String task)
    {
        allowBox.clear();
        allowBox.setAttributeValue("style", "margin-top: 8px;");
        WPushButton allow = new WPushButton("Allow " + task + " on " + clientID);
        allow.setToolTip("Changes " + clientID + "'s policy so it may run " + task + ": its deny for it taken out, or an allow added - written to it where the server may write there, otherwise kept for capo-client.sh policy update");
        allow.clicked().addListener(this, () -> busy.run(allow, "Changing its policy", () -> service().allow(clientID, task), (TaskService.Allowed allowed) -> {
            allowBox.clear();
            if (allowed.written)
            {
                allowBox.addWidget(html("<div style='color: " + PASS + ";'>\u2713 " + escape(allowed.message) + " Run it again.</div>"));
                return;
            }
            String webURL = WApplication.getInstance().getEnvironment().getUrlScheme() + "://" + WApplication.getInstance().getEnvironment().getHostName().replaceFirst(":443$", "");
            String directory = allowed.path.replaceFirst("/config/policy\\.xml$", "");
            allowBox.addWidget(html("<div style='margin-bottom: 4px;'>" + escape("The server can't write " + clientID + "'s policy (" + allowed.message + "). The new one is kept here; on " + clientID + ", as root, take it with:") + "</div>"));
            command(directory + "/bin/capo-client.sh policy update");
            allowBox.addWidget(html("<div style='margin: 4px 0;'>" + muted("or, on a client installed before capo-client.sh had it:") + "</div>"));
            command("curl -sk " + webURL + "/install/capo-client-policy.sh | sh -s -- update --dir " + directory);
            allowBox.addWidget(html("<div style='margin-top: 4px;'>" + muted("It shows what changes and asks first (-y doesn't), keeps the old one as policy.xml.before-update, and the client reads it at once.") + "</div>"));
        }, exception -> message.setText("Couldn't change its policy: " + exception.getMessage())));
        allowBox.addWidget(allow);
    }

    private void command(String text)
    {
        WText command = new WText(text, TextFormat.Plain);
        command.setInline(false);
        command.setAttributeValue("style", "font-family: monospace; font-size: 12px; background: #f8f8f8; border: 1px solid #ddd; padding: 6px; user-select: all; max-width: 70em;");
        allowBox.addWidget(command);
    }

    /** the client's recent runs: what, when, by whom, how it went; one opens to watch again */
    private void showRuns()
    {
        runsBox.clear();
        try
        {
            List<Run> runs = service().listRuns(clientID, 15);
            if (runs.isEmpty())
            {
                return;
            }
            WText heading = new WText("Recent runs", TextFormat.Plain);
            heading.setInline(false);
            heading.setAttributeValue("style", "font-size: 1.1em; font-weight: 600; margin: 16px 0 4px 0;");
            runsBox.addWidget(heading);
            WTable table = new WTable();
            table.addStyleClass("table table-condensed table-striped");
            table.setHeaderCount(1);
            String[] headers = { "Started", "Task", "By", "How it went" };
            for (int column = 0; column < headers.length; column++)
            {
                table.getElementAt(0, column).addWidget(text(headers[column]));
            }
            int row = 1;
            for (Run run : runs)
            {
                String id = run.id;
                table.getElementAt(row, 0).addWidget(link(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date(run.started)), "Show this run", () -> {
                    watching = id;
                    showRun();
                    runTimer.start();
                }));
                table.getElementAt(row, 1).addWidget(text(run.task));
                table.getElementAt(row, 2).addWidget(text(run.by));
                String how = switch (run.status)
                {
                    case "done" -> "<span style='color: " + PASS + ";'>\u2713 done</span>";
                    case "failed", "denied" -> "<span style='color: " + FAIL + ";'>\u2717 " + run.status + (run.status.equals("failed") ? " (exit " + run.exit + ")" : "") + "</span>";
                    default -> "<span style='color: " + WARN + ";'>" + escape(run.status) + "</span>";
                };
                table.getElementAt(row, 3).addWidget(html(how));
                row++;
            }
            runsBox.addWidget(table);
        }
        catch (Exception exception)
        {
            runsBox.addWidget(text("Couldn't list its runs: " + exception.getMessage()));
        }
    }

    // ===================================== little things =====================================

    private void open(String uri)
    {
        if (openPath != null)
        {
            openPath.accept(uri.replaceFirst("^repo:", ""));
        }
    }

    private WTable table(String... headers)
    {
        WTable table = new WTable();
        table.addStyleClass("table table-condensed table-striped");
        table.setHeaderCount(1);
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        body.addWidget(table);
        return table;
    }

    private WText link(String label, String tip, Runnable action)
    {
        WText link = new WText(label, TextFormat.Plain);
        link.setAttributeValue("style", LINK);
        link.setToolTip(tip);
        link.clicked().addListener(this, action::run);
        return link;
    }

    private WText text(String text)
    {
        return new WText(text, TextFormat.Plain);
    }

    /** read-only or functional, so it's not color alone */
    private String kind(Task task)
    {
        return task.isReadOnly() ? "<span style='color: " + PASS + ";' title='It only looks: conformance tests may use it'>read-only</span>"
                : "<span style='color: " + WARN + ";' title='It changes things (or doesn&#39;t say it only looks)'>functional</span>";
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
