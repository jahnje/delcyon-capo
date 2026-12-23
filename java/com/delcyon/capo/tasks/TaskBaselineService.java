package com.delcyon.capo.tasks;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.regex.Pattern;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.server.RepositoryDocuments;
import com.delcyon.capo.tasks.Records.Change;
import com.delcyon.capo.tasks.Records.Record;
import com.delcyon.capo.tasks.TaskService.Run;
import com.delcyon.capo.tasks.TaskService.Task;

/**
 * Baselines of tasks' results: for a client, a task with &lt;records&gt; is run, its output made into records, and the
 * first records kept as its baseline. It's run again every so often (the records' every, a day by default); a record
 * added, gone or changed in a compared field (or its count) since the baseline is a change, for a person to approve -
 * which takes it into the baseline - or leave. Each approval is kept, so it can be undone.
 * <pre>
 * clients/&lt;id&gt;/task-baselines/tracking.xml          the tasks baselined for it
 * clients/&lt;id&gt;/task-baselines/&lt;task&gt;.baseline.xml   the records approved
 * clients/&lt;id&gt;/task-baselines/&lt;task&gt;.latest.xml     the records of its last run (or why there aren't any)
 * clients/&lt;id&gt;/task-baselines/&lt;task&gt;.approvals.xml  each approval: the records before and after
 * </pre>
 */
public class TaskBaselineService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    public static final String BASELINES = "task-baselines";
    private static final String TRACKING = "tracking.xml";
    /** what a run started by a baseline says it was started by */
    public static final String BY = "baseline";
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._\\-]+");
    private static final long SWEEP_SECONDS = 60;

    private final TaskService taskService;
    private final OnDemandService onDemandService;
    private ScheduledExecutorService sweeper;

    public TaskBaselineService(TaskService taskService, OnDemandService onDemandService)
    {
        this.taskService = taskService;
        this.onDemandService = onDemandService;
    }

    /** a task baselined for a client: how it stands */
    public static class Baseline
    {
        public String task = "";
        public String title = "";
        public long since;
        public String by = "";
        public long everyMillis;
        /** when its baseline was taken, or last changed by an approval (0: none yet) */
        public long baselineTime;
        public int baselineCount;
        /** the run its baseline was first taken from ("" if none) - approvals since change its records, not this */
        public String baselineRun = "";
        /** when it was last run, and that run */
        public long latestTime;
        public String latestRun = "";
        public int latestCount;
        /** a run of it now (its id), or "" */
        public String running = "";
        /** why the last run gave no records, or why it can't be compared ("" when it's fine) */
        public String problem = "";
        public int severity;
        public final List<Change> changes = new ArrayList<Change>();

        public int high()
        {
            return severity >= 7000 ? changes.size() : 0;
        }
    }

    /** an approval: when, by whom, and what it took into the baseline */
    public static class Approval
    {
        public String id = "";
        public long time;
        public String by = "";
        public boolean undone;
        public final List<String> keys = new ArrayList<String>();
    }

    // ===================================== starting and stopping =====================================

    /** baselines a task for a client: runs it now; its records become the baseline */
    public synchronized void start(String clientID, String taskName, String by) throws Exception
    {
        require(com.delcyon.capo.security.Permission.INTEGRITY_TRACK, clientID);
        Task task = taskService.getTask(taskName);
        if (task.problem.isEmpty() == false)
        {
            throw new IllegalArgumentException(taskName + " can't run: " + task.problem);
        }
        if (task.records == null)
        {
            throw new IllegalArgumentException(taskName + " has no <records>: there's nothing of its output to baseline - add them in its Workbench");
        }
        Document tracking = tracking(clientID);
        Element entry = entry(tracking, taskName);
        if (entry == null)
        {
            entry = tracking.createElement("task");
            entry.setAttribute("name", taskName);
            entry.setAttribute("since", System.currentTimeMillis() + "");
            entry.setAttribute("by", by == null ? "" : by);
            tracking.getDocumentElement().appendChild(entry);
            writeDocument(uri(clientID, TRACKING), tracking);
        }
        runNow(clientID, taskName);
    }

    /** runs a baselined task now (its result is compared with the baseline when it's done) */
    public synchronized Run runNow(String clientID, String taskName) throws Exception
    {
        Document tracking = tracking(clientID);
        Element entry = entry(tracking, taskName);
        if (entry == null)
        {
            throw new IllegalArgumentException(taskName + " isn't baselined for " + clientID);
        }
        Run run;
        try
        {
            run = taskService.run(clientID, taskName, Map.of(), BY);
        }
        catch (IllegalArgumentException exception)
        {
            //no value for a parameter, say: it's the latest result's problem
            Document latest = records(clientID, taskName, "latest", List.of());
            latest.getDocumentElement().setAttribute("problem", exception.getMessage());
            writeDocument(uri(clientID, taskName + ".latest.xml"), latest);
            throw exception;
        }
        entry.setAttribute("lastRun", System.currentTimeMillis() + "");
        entry.setAttribute("running", run.isFinished() ? "" : run.id);
        writeDocument(uri(clientID, TRACKING), tracking);
        return run;
    }

    /** stops baselining a task for a client: its baseline, last result and approvals go */
    public synchronized void stop(String clientID, String taskName) throws Exception
    {
        require(com.delcyon.capo.security.Permission.INTEGRITY_TRACK, clientID);
        Document tracking = tracking(clientID);
        Element entry = entry(tracking, taskName);
        if (entry != null)
        {
            entry.getParentNode().removeChild(entry);
            writeDocument(uri(clientID, TRACKING), tracking);
        }
        for (String suffix : new String[] { ".baseline.xml", ".latest.xml", ".approvals.xml" })
        {
            if (exists(uri(clientID, taskName + suffix)))
            {
                delete(uri(clientID, taskName + suffix));
            }
        }
    }

    // ===================================== a run finished =====================================

    /** a finished run of a task this client baselines: its records are the latest, and the baseline if there's none */
    public synchronized void finished(Run run)
    {
        try
        {
            if (NAME.matcher(run.clientID).matches() == false || exists(uri(run.clientID, TRACKING)) == false)
            {
                return;
            }
            Document tracking = tracking(run.clientID);
            Element entry = entry(tracking, run.task);
            if (entry == null)
            {
                return;
            }
            if (entry.getAttribute("running").equals(run.id))
            {
                entry.setAttribute("running", "");
                writeDocument(uri(run.clientID, TRACKING), tracking);
            }
            Task task = taskService.getTask(run.task);
            List<Record> records = List.of();
            String problem = "";
            if (task.records == null)
            {
                problem = run.task + " has no <records> any more";
            }
            else if (run.status.equals("done") == false)
            {
                problem = "its run " + run.id + " " + run.status + (run.message.isEmpty() ? "" : ": " + run.message) + (run.status.equals("failed") ? " (exit " + run.exit + ")" : "");
            }
            else
            {
                String output = run.stepOutput(task.records.step);
                if (output == null)
                {
                    problem = "its run has no step " + task.records.step;
                }
                else
                {
                    try
                    {
                        records = new ArrayList<Record>(task.records.byKey(task.records.records(output)).values());
                    }
                    catch (Exception exception)
                    {
                        problem = "its output couldn't be made into records: " + (exception.getMessage() == null ? exception.toString() : exception.getMessage());
                    }
                }
            }
            Document latest = records(run.clientID, run.task, "latest", records);
            latest.getDocumentElement().setAttribute("run", run.id);
            latest.getDocumentElement().setAttribute("time", (run.finished == 0 ? System.currentTimeMillis() : run.finished) + "");
            if (problem.isEmpty() == false)
            {
                //the records it had stay; the problem says why they're not new
                Document previous = read(run.clientID, run.task + ".latest.xml");
                if (previous != null)
                {
                    latest = previous;
                    latest.getDocumentElement().setAttribute("time", (run.finished == 0 ? System.currentTimeMillis() : run.finished) + "");
                }
                latest.getDocumentElement().setAttribute("problem", problem);
            }
            writeDocument(uri(run.clientID, run.task + ".latest.xml"), latest);
            if (problem.isEmpty() && exists(uri(run.clientID, run.task + ".baseline.xml")) == false)
            {
                Document baseline = records(run.clientID, run.task, "baseline", records);
                baseline.getDocumentElement().setAttribute("run", run.id);
                baseline.getDocumentElement().setAttribute("time", System.currentTimeMillis() + "");
                writeDocument(uri(run.clientID, run.task + ".baseline.xml"), baseline);
                CapoApplication.logger.log(Level.INFO, "Baselined " + run.task + " for " + run.clientID + ": " + records.size() + " records");
            }
            else if (problem.isEmpty())
            {
                Baseline state = state(run.clientID, entry, task);
                CapoApplication.logger.log(Level.INFO, "Task baseline " + run.task + " for " + run.clientID + ": " + records.size() + " records, " + state.changes.size() + " changes since the baseline");
            }
            else
            {
                CapoApplication.logger.log(Level.INFO, "Task baseline " + run.task + " for " + run.clientID + ": " + problem);
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't take " + run.task + "'s run " + run.id + " for " + run.clientID + "'s baseline", exception);
        }
    }

    // ===================================== how they stand =====================================

    /** the tasks baselined for a client, each with its changes since its baseline */
    public synchronized List<Baseline> baselines(String clientID) throws Exception
    {
        List<Baseline> baselines = new ArrayList<Baseline>();
        if (exists(uri(clientID, TRACKING)) == false)
        {
            return baselines;
        }
        for (Element entry : children(tracking(clientID).getDocumentElement()))
        {
            Task task;
            try
            {
                task = taskService.getTask(entry.getAttribute("name"));
            }
            catch (IllegalArgumentException exception)
            {
                Baseline gone = new Baseline();
                gone.task = entry.getAttribute("name");
                gone.title = gone.task;
                gone.problem = exception.getMessage();
                baselines.add(gone);
                continue;
            }
            baselines.add(state(clientID, entry, task));
        }
        return baselines;
    }

    /** how many changes wait for approval on a client, and how many of them are high */
    public int[] pending(String clientID) throws Exception
    {
        int changes = 0;
        int high = 0;
        for (Baseline baseline : baselines(clientID))
        {
            changes += baseline.changes.size();
            high += baseline.high();
        }
        return new int[] { changes, high };
    }

    private Baseline state(String clientID, Element entry, Task task) throws Exception
    {
        Baseline state = new Baseline();
        state.task = task.name;
        state.title = task.title;
        state.since = number(entry.getAttribute("since"));
        state.by = entry.getAttribute("by");
        state.everyMillis = task.baselineEveryMillis;
        state.running = entry.getAttribute("running");
        state.severity = task.records == null ? 0 : task.records.severity;
        Document baseline = read(clientID, task.name + ".baseline.xml");
        Document latest = read(clientID, task.name + ".latest.xml");
        if (baseline != null)
        {
            state.baselineRun = baseline.getDocumentElement().getAttribute("run");
        }
        if (latest != null)
        {
            state.latestTime = number(latest.getDocumentElement().getAttribute("time"));
            state.latestRun = latest.getDocumentElement().getAttribute("run");
            state.problem = latest.getDocumentElement().getAttribute("problem");
            state.latestCount = children(latest.getDocumentElement()).size();
        }
        if (task.problem.isEmpty() == false)
        {
            state.problem = task.name + " can't run: " + task.problem;
        }
        else if (task.records == null)
        {
            state.problem = task.name + " has no <records> any more";
        }
        if (baseline != null)
        {
            state.baselineTime = number(baseline.getDocumentElement().getAttribute("time"));
            state.baselineCount = children(baseline.getDocumentElement()).size();
            if (latest != null && task.records != null)
            {
                state.changes.addAll(task.records.compare(records(baseline), records(latest)));
            }
        }
        else if (state.problem.isEmpty() && state.running.isEmpty())
        {
            state.problem = "no baseline yet: its first run gave none";
        }
        return state;
    }

    // ===================================== approving =====================================

    /**
     * Takes changes into the baseline: the latest records for these keys (all the changes when keys is null) - an
     * added or changed record as it is now, a gone one taken out. Returns the approval's id, for undoing it.
     */
    public synchronized String approve(String clientID, String taskName, Collection<String> keys, String by) throws Exception
    {
        require(com.delcyon.capo.security.Permission.INTEGRITY_APPROVE, clientID);
        Task task = taskService.getTask(taskName);
        Document baselineDocument = read(clientID, taskName + ".baseline.xml");
        Document latestDocument = read(clientID, taskName + ".latest.xml");
        if (baselineDocument == null || latestDocument == null || task.records == null)
        {
            throw new IllegalStateException("there's nothing to approve for " + taskName + " on " + clientID);
        }
        Map<String, Record> baseline = records(baselineDocument);
        Map<String, Record> latest = records(latestDocument);
        Document approvals = read(clientID, taskName + ".approvals.xml");
        if (approvals == null)
        {
            approvals = CapoApplication.getDocumentBuilder().newDocument();
            approvals.appendChild(approvals.createElement("approvals"));
        }
        Element approval = approvals.createElement("approval");
        String id = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + "-" + Integer.toHexString((int) (Math.random() * 0xffff));
        approval.setAttribute("id", id);
        approval.setAttribute("time", System.currentTimeMillis() + "");
        approval.setAttribute("by", by == null ? "" : by);
        int taken = 0;
        for (Change change : task.records.compare(baseline, latest))
        {
            if (keys != null && keys.contains(change.key) == false)
            {
                continue;
            }
            Element one = approvals.createElement("change");
            one.setAttribute("kind", change.kind);
            one.setAttribute("key", change.key);
            if (change.before != null)
            {
                Element before = approvals.createElement("before");
                before.appendChild(record(approvals, change.before));
                one.appendChild(before);
            }
            if (change.after != null)
            {
                Element after = approvals.createElement("after");
                after.appendChild(record(approvals, change.after));
                one.appendChild(after);
                baseline.put(change.key, change.after);
            }
            else
            {
                baseline.remove(change.key);
            }
            approval.appendChild(one);
            taken++;
        }
        if (taken == 0)
        {
            throw new IllegalStateException("none of those are changes now");
        }
        approvals.getDocumentElement().appendChild(approval);
        writeBaseline(clientID, taskName, baselineDocument, baseline.values());
        writeDocument(uri(clientID, taskName + ".approvals.xml"), approvals);
        CapoApplication.logger.log(Level.INFO, "Approved " + taken + " changes to " + taskName + "'s baseline for " + clientID + " (" + id + ", by " + by + ")");
        return id;
    }

    /** a task's approvals for a client, newest first */
    public synchronized List<Approval> approvals(String clientID, String taskName) throws Exception
    {
        List<Approval> list = new ArrayList<Approval>();
        Document approvals = read(clientID, taskName + ".approvals.xml");
        if (approvals == null)
        {
            return list;
        }
        for (Element element : children(approvals.getDocumentElement()))
        {
            Approval approval = new Approval();
            approval.id = element.getAttribute("id");
            approval.time = number(element.getAttribute("time"));
            approval.by = element.getAttribute("by");
            approval.undone = element.hasAttribute("undone");
            for (Element change : children(element))
            {
                approval.keys.add(change.getAttribute("kind") + " " + change.getAttribute("key"));
            }
            list.add(0, approval);
        }
        return list;
    }

    /** undoes an approval: the records it took into the baseline go back to what they were (so they're changes again) */
    public synchronized void undo(String clientID, String taskName, String approvalID, String by) throws Exception
    {
        require(com.delcyon.capo.security.Permission.INTEGRITY_APPROVE, clientID);
        Document approvals = read(clientID, taskName + ".approvals.xml");
        Document baselineDocument = read(clientID, taskName + ".baseline.xml");
        if (approvals == null || baselineDocument == null)
        {
            throw new IllegalStateException("there's no approval " + approvalID + " of " + taskName + " on " + clientID);
        }
        Element approval = null;
        for (Element element : children(approvals.getDocumentElement()))
        {
            approval = element.getAttribute("id").equals(approvalID) ? element : approval;
        }
        if (approval == null || approval.hasAttribute("undone"))
        {
            throw new IllegalStateException(approval == null ? "there's no approval " + approvalID : "it's already undone");
        }
        Map<String, Record> baseline = records(baselineDocument);
        for (Element change : children(approval))
        {
            Element before = first(change, "before");
            if (before == null)
            {
                baseline.remove(change.getAttribute("key"));
            }
            else
            {
                Record record = record(first(before, "record"));
                baseline.put(record.key, record);
            }
        }
        approval.setAttribute("undone", System.currentTimeMillis() + "");
        approval.setAttribute("undoneBy", by == null ? "" : by);
        writeBaseline(clientID, taskName, baselineDocument, baseline.values());
        writeDocument(uri(clientID, taskName + ".approvals.xml"), approvals);
    }

    // ===================================== running them =====================================

    public void start()
    {
        taskService.addFinishedListener(this::finished);
        sweeper = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "task baselines");
            thread.setDaemon(true);
            return thread;
        });
        sweeper.scheduleWithFixedDelay(this::sweep, SWEEP_SECONDS, SWEEP_SECONDS, TimeUnit.SECONDS);
    }

    /** runs each baselined task again once its every has passed, on clients that are connected */
    private void sweep()
    {
        try
        {
            if (exists("repo:/clients") == false)
            {
                return;
            }
            for (String clientID : childNames("repo:/clients"))
            {
                if (NAME.matcher(clientID).matches() == false || exists(uri(clientID, TRACKING)) == false || onDemandService.isStandingBy(clientID) == false)
                {
                    continue;
                }
                for (Element entry : children(tracking(clientID).getDocumentElement()))
                {
                    String taskName = entry.getAttribute("name");
                    try
                    {
                        if (entry.getAttribute("running").isEmpty() == false)
                        {
                            Run running = taskService.getRun(clientID, entry.getAttribute("running"));
                            if (running != null && running.isFinished() == false && System.currentTimeMillis() - running.started < 6 * 60 * 60 * 1000L)
                            {
                                continue;
                            }
                        }
                        Task task = taskService.getTask(taskName);
                        if (task.problem.isEmpty() && System.currentTimeMillis() - number(entry.getAttribute("lastRun")) >= task.baselineEveryMillis)
                        {
                            runNow(clientID, taskName);
                        }
                    }
                    catch (Exception exception)
                    {
                        CapoApplication.logger.log(Level.FINE, "Couldn't run " + taskName + " for " + clientID + "'s baseline", exception);
                    }
                }
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't go over the task baselines", exception);
        }
    }

    // ===================================== records in the repository =====================================

    private Document records(String clientID, String taskName, String rootName, Collection<Record> records) throws Exception
    {
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element root = document.createElement(rootName);
        root.setAttribute("task", taskName);
        root.setAttribute("client", clientID);
        document.appendChild(root);
        for (Record record : records)
        {
            root.appendChild(record(document, record));
        }
        return document;
    }

    private void writeBaseline(String clientID, String taskName, Document old, Collection<Record> records) throws Exception
    {
        Document baseline = records(clientID, taskName, "baseline", records);
        baseline.getDocumentElement().setAttribute("run", old.getDocumentElement().getAttribute("run"));
        baseline.getDocumentElement().setAttribute("time", System.currentTimeMillis() + "");
        writeDocument(uri(clientID, taskName + ".baseline.xml"), baseline);
    }

    private Element record(Document document, Record record)
    {
        Element element = document.createElement("record");
        element.setAttribute("key", record.key);
        element.setAttribute("count", record.count + "");
        for (Map.Entry<String, String> field : record.fields.entrySet())
        {
            Element one = document.createElement("field");
            one.setAttribute("name", field.getKey());
            one.setAttribute("value", field.getValue().replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", ""));
            element.appendChild(one);
        }
        return element;
    }

    private Record record(Element element)
    {
        Record record = new Record();
        record.key = element.getAttribute("key");
        record.count = (int) number(element.getAttribute("count"));
        for (Element field : children(element))
        {
            record.fields.put(field.getAttribute("name"), field.getAttribute("value"));
        }
        return record;
    }

    /** a baseline or latest document's records, by key */
    private Map<String, Record> records(Document document)
    {
        Map<String, Record> records = new LinkedHashMap<String, Record>();
        for (Element element : children(document.getDocumentElement()))
        {
            Record record = record(element);
            records.put(record.key, record);
        }
        return records;
    }

    /**
     * What a run of a task wrote in the step its records are made from - the output the records came from, for the
     * pages to show and diff. Null when the run isn't kept any more, or wrote nothing there.
     */
    public String output(String clientID, String taskName, String runID) throws Exception
    {
        if (runID == null || runID.isEmpty())
        {
            return null;
        }
        TaskService.Run run = taskService.getRun(clientID, runID);
        TaskService.Task task = taskService.getTask(taskName);
        if (run == null || task == null || task.records == null)
        {
            return null;
        }
        return run.stepOutput(task.records.step);
    }

    /** a client's latest or baseline records of a task, for the pages (null when there aren't any) */
    public synchronized Map<String, Record> records(String clientID, String taskName, boolean baseline) throws Exception
    {
        Document document = read(clientID, taskName + (baseline ? ".baseline.xml" : ".latest.xml"));
        return document == null ? null : records(document);
    }

    private Document tracking(String clientID) throws Exception
    {
        Document tracking = exists(uri(clientID, TRACKING)) ? readDocument(uri(clientID, TRACKING)) : null;
        if (tracking == null)
        {
            node("repo:/clients/" + name(clientID) + "/" + BASELINES);
            tracking = CapoApplication.getDocumentBuilder().newDocument();
            tracking.appendChild(tracking.createElement("baselines"));
        }
        return tracking;
    }

    private Element entry(Document tracking, String taskName)
    {
        for (Element entry : children(tracking.getDocumentElement()))
        {
            if (entry.getAttribute("name").equals(taskName))
            {
                return entry;
            }
        }
        return null;
    }

    private Document read(String clientID, String file) throws Exception
    {
        return exists(uri(clientID, file)) ? readDocument(uri(clientID, file)) : null;
    }

    private String uri(String clientID, String file)
    {
        if (NAME.matcher(file.replace(".xml", "x")).matches() == false)
        {
            throw new IllegalArgumentException("no task " + file);
        }
        return "repo:/clients/" + name(clientID) + "/" + BASELINES + "/" + file;
    }

    private String name(String clientID)
    {
        if (NAME.matcher(clientID).matches() == false)
        {
            throw new IllegalArgumentException("no client " + clientID);
        }
        return clientID;
    }

    private Element first(Element parent, String name)
    {
        for (Element child : children(parent))
        {
            if (child.getNodeName().equals(name))
            {
                return child;
            }
        }
        return null;
    }

    private List<Element> children(Element parent)
    {
        List<Element> children = new ArrayList<Element>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof Element element)
            {
                children.add(element);
            }
        }
        return children;
    }

    private long number(String text)
    {
        try
        {
            return text.isBlank() ? 0 : Long.parseLong(text.trim());
        }
        catch (NumberFormatException exception)
        {
            return 0;
        }
    }
}
