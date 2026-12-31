package com.delcyon.capo.tasks;

import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.server.ReleaseService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Tasks: the only way the server runs commands on a client. The library (tasks/&lt;name&gt;.xml, a &lt;task&gt; each)
 * has named, parameterised lists of steps - restart-service, webapp-probe - run on a client now, or on a schedule for
 * every client, tags' or chosen ones. A client's policy allows or denies each by its name (all are allowed unless it
 * says otherwise). Each run is kept as clients/&lt;id&gt;/task-runs/&lt;run&gt;.xml: who ran what, the commands as
 * they were filled in, what they wrote and how they ended.
 * <p>
 * Old-style tasks (capo scripts with server:task) in the same directory carry on as before; only &lt;task&gt; files
 * with steps are this library's.
 */
public class TaskService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    public static final String TASKS = "repo:/tasks";
    public static final String SCHEMA = "defaults/tasks/tasks.xsd";
    public static final String RUNS = "task-runs";
    public static final String DESIRED_POLICY = "policy.xml";
    private static final String[] SHIPPED_TASKS = { "restart-service", "webapp-probe", "reload-postgresql", "reload-postfix", "newaliases", "systemd-reload", "processes", "listening-ports", "enabled-services", "kernel-modules", "aide-install", "aide-init", "aide-check", "aide-update", "aide-store", "aide-schedules", "aide-last-run", "install-server-package", "move-capo-client", "label-capo-client", "set-hostname", "grow-root", "disk-usage", "yum-clean", "named-checkconf", "reload-named", "file-label", "truncate-log", "named-dynamic-zone", "graylog-alerts", "oscap-eval", "file-stat", "audit-loaded", "nft-ruleset", "local-accounts", "ssh-authorized-keys", "mounts", "augenrules-load", "sysctl-load", "authselect-apply", "dconf-update", "reload-service", "reload-nftables", "rpm-verify", "update-crypto-policies", "nft-names", "modules-blocked", "sshd-effective", "network-facts", "network-apply", "grub-password", "ssh-keys", "package-verify" };
    private static final String DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n";
    private static final Pattern PLACEHOLDER = Pattern.compile("@@([A-Z][A-Z0-9_]*)@@");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._\\-]+");
    private static final Pattern DURATION = Pattern.compile("(\\d+)\\s*(ms|s|m|h|d)?");
    private static final long ASK_MILLIS = 60 * 1000L;
    /** how often running runs are followed up and schedules looked at */
    private static final long SWEEP_SECONDS = 20;

    private final OnDemandService onDemandService;
    private final ReleaseService releaseService;
    private final ConfigurationService configurationService;
    private com.delcyon.capo.schema.SchemaModel schema;
    /** runs still going: run id -&gt; client id, followed up until they finish */
    private final Map<String, String> active = new ConcurrentHashMap<String, String>();
    private ScheduledExecutorService sweeper;
    /** runs someone is watching (run id -&gt; when they last looked): followed every second while they do */
    private final Map<String, Long> watched = new ConcurrentHashMap<String, Long>();
    /** the latest of each run being followed, for pages to show without asking the client themselves */
    private final Map<String, Run> latest = new ConcurrentHashMap<String, Run>();
    private static final long WATCH_MILLIS = 15000;
    /** told of each run once it's finished (baselines make records of it) */
    private final List<java.util.function.Consumer<Run>> finishedListeners = new java.util.concurrent.CopyOnWriteArrayList<java.util.function.Consumer<Run>>();
    /** the runs they've been told of (the latest few hundred) */
    private final Set<String> told = new LinkedHashSet<String>();
    /** when each running run was last kept */
    private final Map<String, Long> lastKept = new ConcurrentHashMap<String, Long>();
    private static final long KEEP_MILLIS = 15000;

    public TaskService(OnDemandService onDemandService, ReleaseService releaseService, ConfigurationService configurationService)
    {
        this.onDemandService = onDemandService;
        this.releaseService = releaseService;
        this.configurationService = configurationService;
        this.storedFiles = new StoredFiles(onDemandService);
    }

    /** files tasks keep on the server for clients (&lt;store&gt;, &lt;restore&gt;) */
    private final StoredFiles storedFiles;

    public StoredFiles getStoredFiles()
    {
        return storedFiles;
    }

    // ===================================== the library =====================================

    /** a parameter: @@NAME@@ in its steps */
    public static class Parameter
    {
        public String name;
        public String defaultValue;
        public String description = "";
        /** a regular expression the whole value has to match, or null: a value going into a command can't add one */
        public String pattern;
    }

    public static class Step
    {
        public String title = "";
        public String exec = "";
        public int exit;
        /** seconds; 0 for the client's default */
        public long timeout;
    }

    public static class Schedule
    {
        public long everyMillis;
        public String every = "";
        public boolean all;
        public List<String> tags = new ArrayList<String>();
        public List<String> clients = new ArrayList<String>();

        public boolean appliesTo(String clientID, List<String> clientTags)
        {
            return all || clients.contains(clientID) || clientTags.stream().anyMatch(tags::contains);
        }

        /** "every client", "tags web; capo.client.3", "nobody yet" */
        public String who()
        {
            if (all)
            {
                return "every client";
            }
            List<String> parts = new ArrayList<String>();
            if (tags.isEmpty() == false)
            {
                parts.add((tags.size() == 1 ? "tag " : "tags ") + String.join(", ", tags));
            }
            if (clients.isEmpty() == false)
            {
                parts.add(String.join(", ", clients));
            }
            return parts.isEmpty() ? "nobody yet" : String.join("; ", parts);
        }
    }

    public static class Task
    {
        public String name;
        public String title = "";
        public String description = "";
        public List<Parameter> parameters = new ArrayList<Parameter>();
        public List<Step> steps = new ArrayList<Step>();
        public Schedule schedule;
        /** read-only (it only looks) or functional (it changes things - and a task that doesn't say is taken as one) */
        public String kind = "functional";

        public boolean isReadOnly()
        {
            return kind.equals("read-only");
        }

        /** how its output becomes records (null when it has no &lt;records&gt;) */
        public Records records;
        /** how often a client baselining it runs it again (from &lt;records every&gt;, a day when left out) */
        public long baselineEveryMillis = 24 * 60 * 60 * 1000L;
        /** why it can't be used ("" when it can) */
        public String problem = "";
        /** files put back from what's stored on the server before its first step: each path, and if-different */
        public List<String[]> restores = new ArrayList<String[]>();
        /** files stored on the server once its steps have all ended as they should */
        public List<String> stores = new ArrayList<String>();
    }

    /** makes /tasks, and puts in it each shipped task it's never had (one deleted stays deleted) */
    public void ensureTasksNode() throws Exception
    {
        node(TASKS);
        shipNew(TASKS, "defaults/tasks", SHIPPED_TASKS);
        //a shipped task put in before tasks said their kind: given the kind it ships with (nothing else changed)
        for (String name : SHIPPED_TASKS)
        {
            String uri = TASKS + "/" + name + ".xml";
            try (InputStream inputStream = TaskService.class.getClassLoader().getResourceAsStream("defaults/tasks/" + name + ".xml"))
            {
                if (inputStream == null || exists(uri) == false)
                {
                    continue;
                }
                java.util.regex.Matcher shipped = Pattern.compile("<task\\b[^>]*\\skind=\"([^\"]+)\"").matcher(new String(inputStream.readAllBytes(), StandardCharsets.UTF_8));
                String text = new String(readBytes(uri), StandardCharsets.UTF_8);
                if (shipped.find() && Pattern.compile("<task\\b[^>]*\\skind=").matcher(text).find() == false)
                {
                    writeBytes(uri, withRootAttribute(text, "task", "kind", shipped.group(1)).getBytes(StandardCharsets.UTF_8));
                    CapoApplication.logger.log(Level.INFO, "The task " + name + " is " + shipped.group(1) + ", as shipped");
                }
            }
        }
    }

    public synchronized com.delcyon.capo.schema.SchemaModel getSchema() throws Exception
    {
        if (schema == null)
        {
            try (InputStream inputStream = TaskService.class.getClassLoader().getResourceAsStream(SCHEMA))
            {
                if (inputStream == null)
                {
                    throw new java.io.IOException(SCHEMA + " isn't in this build");
                }
                schema = new com.delcyon.capo.schema.SchemaModel(inputStream.readAllBytes());
            }
        }
        return schema;
    }

    /** the library's tasks, by name: the .xml files in tasks/ that are a &lt;task&gt; with steps */
    public List<String> listTasks() throws Exception
    {
        List<String> names = new ArrayList<String>();
        if (exists(TASKS) == false)
        {
            return names;
        }
        for (String file : childNames(TASKS))
        {
            if (file.endsWith(".xml") == false)
            {
                continue;
            }
            try
            {
                Document document = readDocument(TASKS + "/" + file);
                if (document != null && isLibraryTask(document.getDocumentElement()))
                {
                    names.add(file.substring(0, file.length() - 4));
                }
            }
            catch (Exception exception)
            {
                //not XML, or not one of ours
            }
        }
        Collections.sort(names);
        return names;
    }

    private boolean isLibraryTask(Element root)
    {
        String local = root.getLocalName() == null ? root.getNodeName() : root.getLocalName();
        return local.equals("task") && root.getNamespaceURI() == null;
    }

    public Task getTask(String name) throws Exception
    {
        if (NAME.matcher(name).matches() == false)
        {
            throw new IllegalArgumentException("no task called " + name);
        }
        Document document = readDocument(TASKS + "/" + name + ".xml");
        if (document == null || isLibraryTask(document.getDocumentElement()) == false)
        {
            throw new IllegalArgumentException("there's no task " + name + " in the library");
        }
        Element root = document.getDocumentElement();
        Task task = new Task();
        task.name = name;
        task.title = root.getAttribute("title").isEmpty() ? name : root.getAttribute("title");
        task.kind = root.getAttribute("kind").equals("read-only") ? "read-only" : "functional";
        for (Element child : children(root))
        {
            switch (child.getNodeName())
            {
                case "description":
                    task.description = child.getTextContent().trim();
                    break;
                case "parameter":
                {
                    Parameter parameter = new Parameter();
                    parameter.name = child.getAttribute("name");
                    parameter.defaultValue = child.hasAttribute("default") ? child.getAttribute("default") : null;
                    parameter.description = child.getAttribute("description");
                    parameter.pattern = child.hasAttribute("pattern") ? child.getAttribute("pattern") : null;
                    task.parameters.add(parameter);
                    break;
                }
                case "step":
                {
                    Step step = new Step();
                    step.title = child.getAttribute("title");
                    step.exec = child.getAttribute("exec");
                    try
                    {
                        step.exit = child.getAttribute("exit").isEmpty() ? 0 : Integer.parseInt(child.getAttribute("exit"));
                        step.timeout = child.getAttribute("timeout").isEmpty() ? 0 : Long.parseLong(child.getAttribute("timeout"));
                    }
                    catch (NumberFormatException exception)
                    {
                        task.problem = "a step's exit or timeout isn't a number";
                    }
                    if (step.exec.isBlank())
                    {
                        task.problem = "a step has no command (exec)";
                    }
                    task.steps.add(step);
                    break;
                }
                case "records":
                {
                    try
                    {
                        task.records = new Records(child);
                        if (child.getAttribute("every").isBlank() == false)
                        {
                            task.baselineEveryMillis = duration(child.getAttribute("every"));
                            if (task.baselineEveryMillis < 60000)
                            {
                                task.problem = "its records' every (" + child.getAttribute("every") + ") isn't a time of a minute or more: 30m, 12h, 1d";
                            }
                        }
                    }
                    catch (Exception exception)
                    {
                        task.problem = "its records: " + (exception.getMessage() == null ? exception.toString() : exception.getMessage());
                    }
                    break;
                }
                case "restore":
                    task.restores.add(new String[] { child.getAttribute("path"), child.getAttribute("if-different").isEmpty() ? "restore" : child.getAttribute("if-different") });
                    break;
                case "store":
                    task.stores.add(child.getAttribute("path"));
                    break;
                case "schedule":
                {
                    Schedule schedule = new Schedule();
                    schedule.every = child.getAttribute("every");
                    schedule.everyMillis = duration(schedule.every);
                    schedule.all = child.getAttribute("all").equals("true");
                    schedule.tags = list(child.getAttribute("tags"));
                    schedule.clients = list(child.getAttribute("clients"));
                    if (schedule.everyMillis < 60000)
                    {
                        task.problem = "its schedule's every (" + schedule.every + ") isn't a time of a minute or more: 30m, 12h, 1d";
                    }
                    task.schedule = schedule;
                    break;
                }
                default:
            }
        }
        if (task.steps.isEmpty() && task.problem.isEmpty())
        {
            task.problem = "it has no steps";
        }
        return task;
    }

    /** a new task in the library: a template to fill in */
    public String create(String name) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_TASKS, null);
        if (NAME.matcher(name).matches() == false)
        {
            throw new IllegalArgumentException("a task's name is letters, digits, '.', '-' and '_'");
        }
        String uri = TASKS + "/" + name + ".xml";
        if (exists(uri))
        {
            throw new IllegalArgumentException("there's already a task " + name);
        }
        writeBytes(uri, (DECLARATION + "<task name=\"" + name + "\" kind=\"functional\" title=\"What it does\">\n"
                + "    <description>What it's for, and anything to know before running it.</description>\n"
                + "    <parameter name=\"SERVICE\" default=\"httpd\" description=\"What it works on\"/>\n"
                + "    <step title=\"Restart it\" exec=\"systemctl restart @@SERVICE@@\"/>\n"
                + "    <step title=\"Check it came back\" exec=\"systemctl is-active @@SERVICE@@\"/>\n"
                + "</task>\n").getBytes(StandardCharsets.UTF_8));
        return uri;
    }

    /** a library task's file, as it's kept */
    public String text(String name) throws Exception
    {
        getTask(name);
        return new String(readBytes(TASKS + "/" + name + ".xml"), StandardCharsets.UTF_8);
    }

    /**
     * Saves a library task's whole file as a new version: it has to be a &lt;task&gt; of that name that works (its
     * records too), or the one before stays.
     */
    public void save(String name, String text) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_TASKS, null);
        if (NAME.matcher(name).matches() == false)
        {
            throw new IllegalArgumentException("a task's name is letters, digits, '.', '-' and '_'");
        }
        javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document document;
        try
        {
            document = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        }
        catch (Exception exception)
        {
            throw new IllegalArgumentException("it isn't XML: " + exception.getMessage());
        }
        Element root = document.getDocumentElement();
        if (root.getNodeName().equals("task") == false || root.getAttribute("name").equals(name) == false)
        {
            throw new IllegalArgumentException("it has to be a <task name=\"" + name + "\">");
        }
        //capo's DOM throws for item(0) of an empty list
        if (root.getElementsByTagName("records").getLength() > 0)
        {
            new Records((Element) root.getElementsByTagName("records").item(0));
        }
        String uri = TASKS + "/" + name + ".xml";
        byte[] before = exists(uri) ? readBytes(uri) : null;
        writeBytes(uri, text.getBytes(StandardCharsets.UTF_8));
        Task saved = getTask(name);
        if (saved.problem.isEmpty() == false)
        {
            if (before != null)
            {
                writeBytes(uri, before);
            }
            throw new IllegalArgumentException("not saved: " + saved.problem);
        }
    }

    /** puts a shipped task back as this release ships it (a newer shipped version replaces the library's), as a new version */
    public void putBackAsShipped(String name) throws Exception
    {
        if (java.util.Arrays.asList(SHIPPED_TASKS).contains(name) == false)
        {
            throw new IllegalArgumentException(name + " isn't a task capo ships");
        }
        try (InputStream inputStream = TaskService.class.getClassLoader().getResourceAsStream("defaults/tasks/" + name + ".xml"))
        {
            if (inputStream == null)
            {
                throw new java.io.IOException(name + ".xml isn't in this build");
            }
            save(name, new String(inputStream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /**
     * Puts records (a &lt;records&gt; element, as XML text) in a library task, in place of the ones it has, or after its
     * steps: the rest of the file - its comments and layout - is kept as it is. It has to make a task that works.
     */
    public void saveRecords(String name, String recordsXML) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_TASKS, null);
        getTask(name);
        String uri = TASKS + "/" + name + ".xml";
        String text = new String(readBytes(uri), StandardCharsets.UTF_8);
        java.util.regex.Matcher existing = Pattern.compile("([ \\t]*<!--(?:(?!-->).)*-->\\s*)?[ \\t]*<records\\b(?:[^>]*/>|.*?</records>)[ \\t]*\\r?\\n?", Pattern.DOTALL).matcher(text);
        String indented = "    " + recordsXML.trim().replace("\n", "\n    ") + "\n";
        String changed;
        if (existing.find())
        {
            //a comment just before the records describes them: it's kept
            changed = text.substring(0, existing.start()) + (existing.group(1) == null ? "" : existing.group(1)) + indented + text.substring(existing.end());
        }
        else
        {
            java.util.regex.Matcher before = Pattern.compile("[ \\t]*<schedule\\b|[ \\t]*</task>").matcher(text);
            if (before.find() == false)
            {
                throw new IllegalArgumentException(name + " has no </task>");
            }
            changed = text.substring(0, before.start()) + indented + text.substring(before.start());
        }
        javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document document;
        try
        {
            document = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(changed.getBytes(StandardCharsets.UTF_8)));
        }
        catch (Exception exception)
        {
            throw new IllegalArgumentException("the records aren't XML: " + exception.getMessage());
        }
        Node records = document.getDocumentElement().getElementsByTagName("records").item(0);
        new Records((Element) records);
        writeBytes(uri, changed.getBytes(StandardCharsets.UTF_8));
    }

    // ===================================== values =====================================

    /**
     * A task's parameters' values for a client: given ones (from whoever runs it, or a conformance test), then the
     * client's configuration values (its own, its tags', everyone's), then the parameter's default.
     */
    public Map<String, String> values(Task task, String clientID, Map<String, String> given) throws Exception
    {
        Map<String, String> configured = clientID == null ? Map.of() : configurationService.valuesFor(clientID);
        Map<String, String> values = new LinkedHashMap<String, String>();
        for (Parameter parameter : task.parameters)
        {
            String value = given != null && given.containsKey(parameter.name) ? given.get(parameter.name) : configured.containsKey(parameter.name) ? configured.get(parameter.name) : parameter.defaultValue;
            if (value != null)
            {
                values.put(parameter.name, value);
            }
        }
        //a step may use a configuration value the task doesn't declare (HOSTNAME, say)
        for (Map.Entry<String, String> value : configured.entrySet())
        {
            values.putIfAbsent(value.getKey(), value.getValue());
        }
        if (given != null)
        {
            given.forEach(values::putIfAbsent);
        }
        return values;
    }

    /** the task's steps with their values filled in, as the client gets them; names with no value go in missing */
    public List<Element> steps(Task task, Map<String, String> values, Set<String> missing, Document document)
    {
        List<Element> steps = new ArrayList<Element>();
        for (Step step : task.steps)
        {
            Element element = document.createElement("step");
            if (step.title.isEmpty() == false)
            {
                element.setAttribute("title", fill(step.title, values, missing));
            }
            element.setAttribute("exec", fill(step.exec, values, missing));
            element.setAttribute("exit", step.exit + "");
            if (step.timeout > 0)
            {
                element.setAttribute("timeout", step.timeout + "");
            }
            steps.add(element);
        }
        return steps;
    }

    public String fill(String text, Map<String, String> values, Set<String> missing)
    {
        Matcher matcher = PLACEHOLDER.matcher(text);
        StringBuilder filled = new StringBuilder();
        while (matcher.find())
        {
            String value = values.get(matcher.group(1));
            if (value == null)
            {
                missing.add(matcher.group(1));
                value = matcher.group();
            }
            matcher.appendReplacement(filled, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(filled);
        return filled.toString();
    }

    // ===================================== runs =====================================

    /** a run, as kept */
    public static class Run
    {
        public String id = "";
        public String clientID = "";
        public String task = "";
        public String title = "";
        /** who started it: a person, or "schedule" */
        public String by = "";
        public long started;
        public long finished;
        /** running, done, failed, cancelled, denied (by the client's policy), lost (the client forgot it), couldn't start */
        public String status = "";
        public int exit;
        public int step;
        public String message = "";
        public String output = "";
        /** the commands as they were sent */
        public List<String> commands = new ArrayList<String>();
        /** what each step's command wrote, once it's finished (from a client that says: 0.1.18.35 on) */
        public List<String> stepOutputs = new ArrayList<String>();
        /** the files to store on the server when it's done (its task's &lt;store&gt;, filled in), until they are */
        public List<String> toStore = new ArrayList<String>();

        public boolean isFinished()
        {
            return status.equals("running") == false;
        }

        /**
         * What a step's command wrote (step from 1; 0 for the last step that ran): as the client said, or - from a
         * client too old to say - picked out of the whole output, between the step's "$ command" line and its
         * "(exit n)" line. Null when there's no such step.
         */
        public String stepOutput(int step)
        {
            int index = step <= 0 ? (stepOutputs.isEmpty() ? commands.size() : stepOutputs.size()) - 1 : step - 1;
            if (index < 0)
            {
                return null;
            }
            if (stepOutputs.isEmpty() == false)
            {
                return index < stepOutputs.size() ? stepOutputs.get(index) : null;
            }
            //an older client: its output is "$ command\n", what it wrote, "(exit n)" for each step in turn
            int from = 0;
            for (int each = 0; each <= index && each < commands.size(); each++)
            {
                int at = output.indexOf("$ " + commands.get(each) + "\n", from);
                if (at < 0)
                {
                    return null;
                }
                from = at + commands.get(each).length() + 3;
            }
            if (index >= commands.size())
            {
                return null;
            }
            int exitAt = output.indexOf("(exit ", from);
            return exitAt < 0 ? output.substring(from) : output.substring(from, exitAt);
        }
    }

    /**
     * Starts a task on a client: its values filled in (given ones first), the client's policy asked by the task's name,
     * and the run kept. Returns the run - running, or denied, or why it couldn't start.
     */
    public Run run(String clientID, String taskName, Map<String, String> given, String by) throws Exception
    {
        Task task = getTask(taskName);
        requireTask(taskName, task.isReadOnly(), clientID);
        if (task.problem.isEmpty() == false)
        {
            throw new IllegalArgumentException(taskName + " can't run: " + task.problem);
        }
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Set<String> missing = new LinkedHashSet<String>();
        Map<String, String> values = values(task, clientID, given);
        for (Parameter parameter : task.parameters)
        {
            String value = values.get(parameter.name);
            if (parameter.pattern != null && value != null && value.matches(parameter.pattern) == false)
            {
                throw new IllegalArgumentException(parameter.name + " can't be \"" + value + "\": it has to match " + parameter.pattern);
            }
        }
        List<Element> steps = steps(task, values, missing, document);
        //@@vault:name@@: the value goes in the step's environment, for the client alone
        if (steps.stream().anyMatch(step -> com.delcyon.capo.security.VaultService.USE.matcher(step.getAttribute("exec")).find()) && CapoApplication.getApplication() instanceof com.delcyon.capo.server.CapoServer server)
        {
            server.getVaultService().attach(steps, missing);
        }
        //the paths a task stores and puts back can use its values too
        task.stores.forEach(path -> fill(path, values, missing));
        task.restores.forEach(restore -> fill(restore[0] + " " + restore[1], values, missing));
        if (missing.isEmpty() == false)
        {
            throw new IllegalArgumentException("no value for " + String.join(", ", missing) + " - give it here, or set it for " + clientID + " or a tag of its in configuration.xml's values");
        }
        Run run = new Run();
        run.id = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + "-" + taskName + "-" + Integer.toHexString((int) (Math.random() * 0xffff));
        run.clientID = clientID;
        run.task = taskName;
        run.title = task.title;
        run.by = by == null ? "" : by;
        run.started = System.currentTimeMillis();
        steps.forEach(step -> run.commands.add(step.getAttribute("exec")));
        for (String path : task.stores)
        {
            run.toStore.add(fill(path, values, missing));
        }
        //put back what's stored, as the task says, before anything runs
        List<String> notes = new ArrayList<String>();
        for (String[] restore : task.restores)
        {
            String path = fill(restore[0], values, missing);
            String ifDifferent = fill(restore[1], values, missing).trim();
            //part of the task, which they may run: not a push of their own
            String stopped = asServer(() -> restore(clientID, path, ifDifferent, notes));
            if (stopped != null)
            {
                run.status = "failed";
                run.message = String.join("; ", notes);
                run.finished = System.currentTimeMillis();
                run.toStore.clear();
                keep(run);
                CapoApplication.logger.log(Level.INFO, "Task " + taskName + " on " + clientID + " (" + run.id + ", by " + run.by + "): not run - " + run.message);
                return run;
            }
        }
        run.message = String.join("; ", notes);
        try
        {
            Element answer = onDemandService.ask(clientID, session -> session.runTask("start", run.id, taskName, task.kind, steps), ASK_MILLIS);
            if (answer.hasAttribute("denied"))
            {
                run.status = "denied";
                run.message = answer.getAttribute("denied");
                run.finished = System.currentTimeMillis();
            }
            else
            {
                take(run, answer);
            }
        }
        catch (Exception exception)
        {
            run.status = "couldn't start";
            run.message = exception.getMessage() == null ? exception.toString() : exception.getMessage();
            if (run.message.contains("from before tasks"))
            {
                //which release it runs, and what it should
                Element update = releaseService.getLastUpdate(clientID);
                String running = update == null ? "" : update.getAttribute("running");
                run.message = clientID + (running.isEmpty() ? "'s release" : " runs " + running + ", a release") + run.message.substring(run.message.indexOf(" is from before tasks"));
            }
            run.finished = System.currentTimeMillis();
        }
        keep(run);
        if (run.isFinished() == false)
        {
            active.put(run.id, clientID);
        }
        CapoApplication.logger.log(Level.INFO, "Task " + taskName + " on " + clientID + " (" + run.id + ", by " + run.by + "): " + run.status + (run.message.isEmpty() ? "" : " - " + run.message));
        return run;
    }

    /**
     * A run as last heard, for a page watching it: no asking the client here (a page mustn't wait on that) - while
     * someone keeps looking, it's asked every second in the background.
     */
    public Run latest(String clientID, String runID) throws Exception
    {
        watched.put(runID, System.currentTimeMillis());
        Run run = latest.get(runID);
        return run != null ? run : getRun(clientID, runID);
    }

    private void follow()
    {
        for (Map.Entry<String, Long> watching : new ArrayList<Map.Entry<String, Long>>(watched.entrySet()))
        {
            String clientID = active.get(watching.getKey());
            if (clientID == null || System.currentTimeMillis() - watching.getValue() > WATCH_MILLIS)
            {
                watched.remove(watching.getKey());
                continue;
            }
            try
            {
                status(clientID, watching.getKey());
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.FINE, "Couldn't follow task run " + watching.getKey(), exception);
            }
        }
        //forget finished runs nobody's watching
        latest.entrySet().removeIf(entry -> entry.getValue().isFinished() && watched.containsKey(entry.getKey()) == false);
    }

    /** a run as it is now: asked of the client while it's running (and kept when it's finished) */
    public Run status(String clientID, String runID) throws Exception
    {
        Run run = latest.containsKey(runID) ? latest.get(runID) : getRun(clientID, runID);
        if (run == null || run.isFinished())
        {
            return run;
        }
        Element answer = onDemandService.ask(clientID, session -> session.runTask("status", runID, null, null), ASK_MILLIS);
        take(run, answer);
        latest.put(runID, run);
        //kept when it's done, and now and then while it runs (not every second: each keep is a new version)
        Long kept = lastKept.get(runID);
        if (run.isFinished() || kept == null || System.currentTimeMillis() - kept > KEEP_MILLIS)
        {
            keep(run);
        }
        if (run.isFinished())
        {
            active.remove(runID);
        }
        return run;
    }

    public Run cancel(String clientID, String runID) throws Exception
    {
        Run run = getRun(clientID, runID);
        if (run == null || run.isFinished())
        {
            return run;
        }
        //stopping a task takes what starting it does
        boolean readOnly = false;
        try
        {
            readOnly = getTask(run.task).isReadOnly();
        }
        catch (Exception gone)
        {
            //no longer in the library: as a functional task
        }
        requireTask(run.task, readOnly, clientID);
        Element answer = onDemandService.ask(clientID, session -> session.runTask("cancel", runID, null, null), ASK_MILLIS);
        take(run, answer);
        keep(run);
        return run;
    }

    /** what the client said about a run */
    private void take(Run run, Element answer)
    {
        String status = answer.getAttribute("status");
        run.status = status.equals("unknown") ? "lost" : status;
        if (status.equals("unknown"))
        {
            run.message = "the client doesn't know this run any more (it restarted while it was running?)";
        }
        run.exit = answer.getAttribute("exit").isEmpty() ? run.exit : Integer.parseInt(answer.getAttribute("exit"));
        run.step = answer.getAttribute("step").isEmpty() ? run.step : Integer.parseInt(answer.getAttribute("step"));
        Node content = answer.getElementsByTagName("content").item(0);
        if (content != null && content.getTextContent().isBlank() == false)
        {
            run.output = new String(Base64.getDecoder().decode(content.getTextContent().trim()), StandardCharsets.UTF_8);
        }
        if (answer.hasAttribute("outputs"))
        {
            run.stepOutputs.clear();
            for (String encoded : answer.getAttribute("outputs").split(",", -1))
            {
                run.stepOutputs.add(encoded.isEmpty() ? "" : new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8));
            }
        }
        if (run.isFinished() && run.finished == 0)
        {
            run.finished = System.currentTimeMillis();
        }
        if (run.isFinished() && run.toStore.isEmpty() == false)
        {
            storeAfter(run);
        }
    }

    /**
     * Before a task's first step: the client's copy of path beside what's stored. When they differ - or the client's is
     * gone - ifDifferent says what happens: restore (put the stored copy back, the default), stop (don't run), or
     * client (run with the client's). Notes what it found and did; returns why it stopped, or null to go on.
     */
    String restore(String clientID, String path, String ifDifferent, List<String> notes) throws Exception
    {
        if (List.of("restore", "stop", "client").contains(ifDifferent) == false)
        {
            throw new IllegalArgumentException("if-different is restore, stop or client, not " + ifDifferent);
        }
        StoredFiles.Stored stored = storedFiles.stored(clientID, path);
        if (stored == null)
        {
            if (ifDifferent.equals("client"))
            {
                notes.add("nothing stored here for " + path + " yet: the client's used");
                return null;
            }
            notes.add("nothing is stored here for " + path + " yet - store it first (aide-init or aide-store for AIDE)");
            return notes.get(notes.size() - 1);
        }
        String client = storedFiles.clientSha256(clientID, path);
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(stored.time));
        if (stored.sha256.equals(client))
        {
            notes.add(path + " is the one stored here (" + when + ")");
            return null;
        }
        String differs = client == null ? clientID + " has no " + path : clientID + "'s " + path + " isn't the one stored here (" + when + ")";
        switch (ifDifferent)
        {
            case "stop":
                notes.add(differs + ": not run (if-different stop)");
                return notes.get(notes.size() - 1);
            case "client":
                notes.add(differs + ": the client's used (if-different client)");
                return null;
            default:
                storedFiles.restore(clientID, path);
                notes.add(differs + ": the stored one was put back");
                CapoApplication.logger.log(Level.WARNING, "Stored file differed: " + differs + "; put back");
                return null;
        }
    }

    /** a run that's finished: if it's done, its files stored here; noted in its message either way */
    private void storeAfter(Run run)
    {
        List<String> paths = new ArrayList<String>(run.toStore);
        run.toStore.clear();
        List<String> notes = new ArrayList<String>();
        if (run.message.isEmpty() == false)
        {
            notes.add(run.message);
        }
        for (String path : paths)
        {
            if (run.status.equals("done") == false)
            {
                notes.add(path + " not stored: the run " + run.status);
                continue;
            }
            try
            {
                StoredFiles.Stored stored = storedFiles.store(run.clientID, path, run.id);
                notes.add("stored " + path + " here (" + String.format("%,d", stored.size) + " bytes, sha256 " + stored.sha256.substring(0, 12) + "...)");
            }
            catch (Exception exception)
            {
                notes.add("couldn't store " + path + ": " + (exception.getMessage() == null ? exception.toString() : exception.getMessage()));
                run.status = "failed";
                CapoApplication.logger.log(Level.WARNING, "Couldn't store " + path + " from " + run.clientID + " after " + run.id, exception);
            }
        }
        run.message = String.join("; ", notes);
    }

    private String runsURI(String clientID)
    {
        return "repo:/clients/" + clientName(clientID) + "/" + RUNS;
    }

    private String clientName(String clientID)
    {
        if (NAME.matcher(clientID).matches() == false)
        {
            throw new IllegalArgumentException("no client " + clientID);
        }
        return clientID;
    }

    /** listener is told of each run when it's finished (done, failed, denied...), once */
    public void addFinishedListener(java.util.function.Consumer<Run> listener)
    {
        finishedListeners.add(listener);
    }

    private void tellFinished(Run run)
    {
        synchronized (told)
        {
            if (told.add(run.id) == false)
            {
                return;
            }
            while (told.size() > 500)
            {
                told.remove(told.iterator().next());
            }
        }
        for (java.util.function.Consumer<Run> listener : finishedListeners)
        {
            try
            {
                listener.accept(run);
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't take the finished task run " + run.id, exception);
            }
        }
    }

    private void keep(Run run) throws Exception
    {
        latest.put(run.id, run);
        if (run.isFinished())
        {
            lastKept.remove(run.id);
        }
        else
        {
            lastKept.put(run.id, System.currentTimeMillis());
        }
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element root = document.createElement("run");
        document.appendChild(root);
        root.setAttribute("id", run.id);
        root.setAttribute("client", run.clientID);
        root.setAttribute("task", run.task);
        root.setAttribute("title", run.title);
        root.setAttribute("by", run.by);
        root.setAttribute("started", run.started + "");
        root.setAttribute("finished", run.finished + "");
        root.setAttribute("status", run.status);
        root.setAttribute("exit", run.exit + "");
        root.setAttribute("step", run.step + "");
        root.setAttribute("message", run.message);
        for (String path : run.toStore)
        {
            Element store = document.createElement("toStore");
            store.setAttribute("path", path);
            root.appendChild(store);
        }
        for (String command : run.commands)
        {
            Element step = document.createElement("step");
            step.setAttribute("exec", command);
            root.appendChild(step);
        }
        Element output = document.createElement("output");
        //what a command writes can hold characters XML can't
        output.setTextContent(run.output.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", ""));
        root.appendChild(output);
        for (String stepOutput : run.stepOutputs)
        {
            Element one = document.createElement("stepOutput");
            one.setTextContent(stepOutput.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", ""));
            root.appendChild(one);
        }
        node(runsURI(run.clientID));
        writeDocument(runsURI(run.clientID) + "/" + run.id + ".xml", document);
        if (run.isFinished())
        {
            tellFinished(run);
        }
    }

    public Run getRun(String clientID, String runID) throws Exception
    {
        if (NAME.matcher(runID).matches() == false)
        {
            return null;
        }
        Document document = exists(runsURI(clientID) + "/" + runID + ".xml") ? readDocument(runsURI(clientID) + "/" + runID + ".xml") : null;
        if (document == null)
        {
            return null;
        }
        Element root = document.getDocumentElement();
        Run run = new Run();
        run.id = root.getAttribute("id");
        run.clientID = root.getAttribute("client");
        run.task = root.getAttribute("task");
        run.title = root.getAttribute("title");
        run.by = root.getAttribute("by");
        run.started = number(root.getAttribute("started"));
        run.finished = number(root.getAttribute("finished"));
        run.status = root.getAttribute("status");
        run.exit = (int) number(root.getAttribute("exit"));
        run.step = (int) number(root.getAttribute("step"));
        run.message = root.getAttribute("message");
        for (Element child : children(root))
        {
            if (child.getNodeName().equals("step"))
            {
                run.commands.add(child.getAttribute("exec"));
            }
            else if (child.getNodeName().equals("output"))
            {
                run.output = child.getTextContent();
            }
            else if (child.getNodeName().equals("stepOutput"))
            {
                run.stepOutputs.add(child.getTextContent());
            }
            else if (child.getNodeName().equals("toStore"))
            {
                run.toStore.add(child.getAttribute("path"));
            }
        }
        return run;
    }

    /** a client's runs, newest first (at most limit) */
    public List<Run> listRuns(String clientID, int limit) throws Exception
    {
        List<Run> runs = new ArrayList<Run>();
        if (exists(runsURI(clientID)) == false)
        {
            return runs;
        }
        List<String> names = new ArrayList<String>(childNames(runsURI(clientID)));
        names.removeIf(name -> name.endsWith(".xml") == false);
        Collections.sort(names, Collections.reverseOrder());
        for (String name : names.subList(0, Math.min(limit, names.size())))
        {
            Run run = getRun(clientID, name.substring(0, name.length() - 4));
            if (run != null)
            {
                runs.add(run);
            }
        }
        return runs;
    }

    private long number(String text)
    {
        try
        {
            return text.isEmpty() ? 0 : Long.parseLong(text);
        }
        catch (NumberFormatException exception)
        {
            return 0;
        }
    }

    // ===================================== in the background =====================================

    /**
     * Follows up runs still going (picking up any the server was following when it stopped) and starts scheduled
     * tasks that are due, on clients that are connected.
     */
    public void start() throws Exception
    {
        //runs that were running when the server stopped: follow them again
        if (exists("repo:/clients"))
        {
            for (String clientID : childNames("repo:/clients"))
            {
                if (NAME.matcher(clientID).matches() && exists(runsURI(clientID)))
                {
                    for (Run run : listRuns(clientID, 20))
                    {
                        if (run.isFinished() == false)
                        {
                            active.put(run.id, clientID);
                        }
                    }
                }
            }
        }
        sweeper = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "tasks");
            thread.setDaemon(true);
            return thread;
        });
        sweeper.scheduleWithFixedDelay(this::sweep, SWEEP_SECONDS, SWEEP_SECONDS, TimeUnit.SECONDS);
        ScheduledExecutorService follower = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "task output");
            thread.setDaemon(true);
            return thread;
        });
        follower.scheduleWithFixedDelay(this::follow, 1, 1, TimeUnit.SECONDS);
    }

    private void sweep()
    {
        for (Map.Entry<String, String> running : new ArrayList<Map.Entry<String, String>>(active.entrySet()))
        {
            if (watched.containsKey(running.getKey()) == false && onDemandService.isStandingBy(running.getValue()))
            {
                try
                {
                    status(running.getValue(), running.getKey());
                }
                catch (Exception exception)
                {
                    CapoApplication.logger.log(Level.FINE, "Couldn't follow up task run " + running.getKey(), exception);
                }
            }
        }
        try
        {
            runScheduled();
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't start scheduled tasks", exception);
        }
    }

    /** starts each scheduled task on the connected clients it's for, where it's due (its last scheduled run, kept in health/tasks.xml) */
    private void runScheduled() throws Exception
    {
        List<Task> scheduled = new ArrayList<Task>();
        for (String name : listTasks())
        {
            Task task = getTask(name);
            if (task.schedule != null && task.problem.isEmpty())
            {
                scheduled.add(task);
            }
        }
        if (scheduled.isEmpty())
        {
            return;
        }
        for (String clientID : onDemandService.getStandingByClientIDs())
        {
            List<String> tags = releaseService.getTags(clientID);
            Document lasts = lastScheduled(clientID);
            boolean changed = false;
            for (Task task : scheduled)
            {
                if (task.schedule.appliesTo(clientID, tags) == false)
                {
                    continue;
                }
                Element last = null;
                for (Element child : children(lasts.getDocumentElement()))
                {
                    if (child.getAttribute("name").equals(task.name))
                    {
                        last = child;
                    }
                }
                if (last != null && System.currentTimeMillis() - number(last.getAttribute("time")) < task.schedule.everyMillis)
                {
                    continue;
                }
                if (last == null)
                {
                    last = lasts.createElement("task");
                    last.setAttribute("name", task.name);
                    lasts.getDocumentElement().appendChild(last);
                }
                last.setAttribute("time", System.currentTimeMillis() + "");
                changed = true;
                try
                {
                    Run run = run(clientID, task.name, Map.of(), "schedule");
                    last.setAttribute("run", run.id);
                }
                catch (Exception exception)
                {
                    last.setAttribute("run", "");
                    CapoApplication.logger.log(Level.WARNING, "Couldn't run the scheduled task " + task.name + " on " + clientID + ": " + exception.getMessage());
                }
            }
            if (changed)
            {
                writeDocument("repo:/clients/" + clientName(clientID) + "/health/tasks.xml", lasts);
            }
        }
    }

    private Document lastScheduled(String clientID) throws Exception
    {
        String uri = "repo:/clients/" + clientName(clientID) + "/health/tasks.xml";
        Document document = exists(uri) ? readDocument(uri) : null;
        if (document == null)
        {
            document = CapoApplication.getDocumentBuilder().newDocument();
            document.appendChild(document.createElement("scheduled"));
            node("repo:/clients/" + clientName(clientID) + "/health");
        }
        return document;
    }

    // ===================================== the client's policy =====================================

    /** a client's policy as it has it: where it is, what it says about tasks, and the file */
    public static class ClientPolicyCopy
    {
        public String path = "";
        public String tasks = "";
        public String content = "";
    }

    public ClientPolicyCopy clientPolicy(String clientID) throws Exception
    {
        Element answer = onDemandService.ask(clientID, session -> session.runTask("policy", null, null, null), ASK_MILLIS);
        ClientPolicyCopy copy = new ClientPolicyCopy();
        copy.path = answer.getAttribute("path");
        copy.tasks = answer.getAttribute("tasks");
        Node content = answer.getElementsByTagName("content").item(0);
        copy.content = content == null ? "" : new String(Base64.getDecoder().decode(content.getTextContent().trim()), StandardCharsets.UTF_8);
        return copy;
    }

    /** what allowing a task on a client came to */
    public static class Allowed
    {
        /** written to the client (it reads it at once) */
        public boolean written;
        public String path = "";
        /** what it says now, or why it couldn't be written */
        public String message = "";
    }

    /**
     * Lets a client run a task: its policy (read from it) gets the task's deny taken out and, when it doesn't allow
     * tasks by default, an allow for it. The new policy is kept as clients/&lt;id&gt;/policy.xml - what
     * capo-client policy update fetches - and written to the client where its policy lets the server write it.
     */
    public Allowed allow(String clientID, String taskName) throws Exception
    {
        require(com.delcyon.capo.security.Permission.CLIENT_POLICY, clientID);
        if (NAME.matcher(taskName).matches() == false)
        {
            throw new IllegalArgumentException("no task called " + taskName);
        }
        ClientPolicyCopy copy = clientPolicy(clientID);
        return sendPolicy(clientID, copy.path, allowIn(copy.content, taskName), clientID + " now allows " + taskName, "Allowing task " + taskName, true);
    }

    /**
     * A client's policy as it is on the client now, kept as clients/&lt;id&gt;/policy.xml to edit there (with its
     * schema): saving it sends it to the client. Returns where it's kept.
     */
    public String fetchPolicy(String clientID) throws Exception
    {
        ClientPolicyCopy copy = clientPolicy(clientID);
        if (copy.content.isBlank())
        {
            throw new IllegalStateException(clientID + " didn't send its policy" + (copy.path.isEmpty() ? "" : " (" + copy.path + ")"));
        }
        String uri = "repo:/clients/" + clientName(clientID) + "/" + DESIRED_POLICY;
        writeBytes(uri, copy.content.getBytes(StandardCharsets.UTF_8));
        return uri;
    }

    /**
     * An edited policy sent to its client, at the path the client reads it from; keep: written to
     * clients/&lt;id&gt;/policy.xml too (false when that's where it was just saved)
     */
    public Allowed sendPolicy(String clientID, String policyXML, boolean keep) throws Exception
    {
        require(com.delcyon.capo.security.Permission.CLIENT_POLICY, clientID);
        return sendPolicy(clientID, clientPolicy(clientID).path, policyXML, clientID + " has the policy as saved", "Sending its edited policy", keep);
    }

    /**
     * A new policy for a client: kept as clients/&lt;id&gt;/policy.xml - what capo-client policy update fetches - and
     * written to the client where its policy lets the server write it (it reads it at once).
     */
    private Allowed sendPolicy(String clientID, String path, String policyXML, String done, String doing, boolean keep) throws Exception
    {
        if (keep)
        {
                writeBytes("repo:/clients/" + clientName(clientID) + "/" + DESIRED_POLICY, policyXML.getBytes(StandardCharsets.UTF_8));
        }
        Allowed allowed = new Allowed();
        allowed.path = path;
        try
        {
            onDemandService.write(clientID, path, policyXML.getBytes(StandardCharsets.UTF_8), ASK_MILLIS);
            allowed.written = true;
            allowed.message = done + " (written to " + path + "; it reads it at once).";
        }
        catch (Exception exception)
        {
            allowed.message = (exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        CapoApplication.logger.log(Level.INFO, doing + " on " + clientID + ": " + (allowed.written ? "written" : "kept for capo-client policy update - " + allowed.message));
        return allowed;
    }

    /**
     * A policy file with a task allowed: deny rules naming it exactly are taken out; one denying it by a regular
     * expression can't be, so that's an error to fix by hand; then, unless tasks are allowed by default, an
     * &lt;allow name&gt; is added. Comments and the rest are kept as they were.
     */
    public String allowIn(String policyXML, String taskName) throws Exception
    {
        javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        Document document = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(policyXML.getBytes(StandardCharsets.UTF_8)));
        Element root = document.getDocumentElement();
        Element tasks = (Element) root.getElementsByTagName("tasks").item(0);
        if (tasks == null)
        {
            //no tasks element: every task is allowed already
            return policyXML;
        }
        boolean byDefault = tasks.hasAttribute("default") ? tasks.getAttribute("default").equals("deny") == false : tasks.hasAttribute("enabled") == false || Boolean.parseBoolean(tasks.getAttribute("enabled"));
        boolean allowed = false;
        for (Element rule : children(tasks))
        {
            String match = rule.getAttribute("match");
            boolean matches = rule.getAttribute("name").equals(taskName) || (match.isEmpty() == false && taskName.matches(match));
            if (matches && rule.getNodeName().equals("deny"))
            {
                if (rule.getAttribute("name").equals(taskName) == false)
                {
                    throw new IllegalArgumentException("the client's policy denies " + taskName + " by <deny match=\"" + match + "\"/>, which denies others too - change that rule by hand");
                }
                tasks.removeChild(rule);
            }
            else if (matches && rule.getNodeName().equals("allow"))
            {
                allowed = true;
            }
        }
        if (byDefault == false && allowed == false)
        {
            Element allow = document.createElement("allow");
            allow.setAttribute("name", taskName);
            //a line of its own, indented under <tasks>, before the whitespace that closes it
            Node last = tasks.getLastChild();
            if (last != null && last.getNodeType() == Node.TEXT_NODE && last.getTextContent().isBlank())
            {
                tasks.insertBefore(document.createTextNode("\n        "), last);
                tasks.insertBefore(allow, last);
            }
            else
            {
                tasks.appendChild(document.createTextNode("\n        "));
                tasks.appendChild(allow);
                tasks.appendChild(document.createTextNode("\n    "));
            }
        }
        //an old policy's on/off switch, put the way tasks are allowed now
        if (tasks.hasAttribute("enabled") && tasks.hasAttribute("default") == false)
        {
            tasks.setAttribute("default", byDefault ? "allow" : "deny");
            tasks.removeAttribute("enabled");
            //and the comment shipped above the old switch says what it is now
            Node before = tasks.getPreviousSibling();
            while (before != null && before.getNodeType() == Node.TEXT_NODE && before.getTextContent().isBlank())
            {
                before = before.getPreviousSibling();
            }
            if (before != null && before.getNodeType() == Node.COMMENT_NODE && before.getTextContent().trim().equals("scheduled tasks sent by the server"))
            {
                before.setTextContent(" the tasks the server may run here, by name: default=\"deny\" runs only the ones allowed; a deny always wins ");
            }
        }
        Transformer transformer = TransformerFactory.newInstance().newTransformer();
        transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        StringWriter writer = new StringWriter();
        transformer.transform(new DOMSource(document), new StreamResult(writer));
        return writer.toString();
    }

    /** the policy kept for a client (what capo-client policy update fetches), or null */
    public byte[] desiredPolicy(String clientID) throws Exception
    {
        String uri = "repo:/clients/" + clientName(clientID) + "/" + DESIRED_POLICY;
        return exists(uri) ? readBytes(uri) : null;
    }

    // ===================================== little things =====================================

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

    private List<String> list(String commaSeparated)
    {
        List<String> list = new ArrayList<String>();
        for (String part : commaSeparated.split(","))
        {
            if (part.trim().isEmpty() == false)
            {
                list.add(part.trim());
            }
        }
        return list;
    }

    /** 30m, 12h, 1d, 90s, or milliseconds; 0 when it isn't one */
    public long duration(String text)
    {
        Matcher matcher = DURATION.matcher(text.trim());
        if (matcher.matches() == false)
        {
            return 0;
        }
        long count = Long.parseLong(matcher.group(1));
        String unit = matcher.group(2) == null ? "ms" : matcher.group(2);
        return switch (unit)
        {
            case "s" -> count * 1000L;
            case "m" -> count * 60000L;
            case "h" -> count * 3600000L;
            case "d" -> count * 86400000L;
            default -> count;
        };
    }
}
