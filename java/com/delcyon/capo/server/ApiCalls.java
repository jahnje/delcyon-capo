package com.delcyon.capo.server;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.security.Permission;
import com.delcyon.capo.security.Secured;
import com.delcyon.capo.tasks.TaskService;

/**
 * What /api does: each call is something a page does - the same service method, under the same permission (a node
 * of the permission tree), on the same servers - so an API user's roles mean the same as a person's. The calls are
 * grouped as the permission tree is; GET /api lists them. The node is checked here first, and the services check
 * again as they would for the page.
 */
public class ApiCalls implements Secured
{
    /** does a call: what's returned is sent as JSON */
    public interface Handler
    {
        Object handle(Request request) throws Exception;
    }

    /** a call as it came: its path's values ({client}, {task}...), the query, the body, and who's calling from where */
    public static class Request
    {
        public final Map<String, String> path = new LinkedHashMap<String, String>();
        public final Map<String, String> query = new LinkedHashMap<String, String>();
        public com.google.gson.JsonObject body = new com.google.gson.JsonObject();
        public String user = "";
        public String from = "";

        public String client()
        {
            return path.get("client");
        }

        public String text(String name, String otherwise)
        {
            return body.has(name) && body.get(name).isJsonNull() == false ? body.get(name).getAsString() : query.getOrDefault(name, otherwise);
        }

        public boolean flag(String name, boolean otherwise)
        {
            String text = text(name, null);
            return text == null ? otherwise : Boolean.parseBoolean(text);
        }

        public List<String> list(String name)
        {
            List<String> list = new ArrayList<String>();
            if (body.has(name) && body.get(name).isJsonArray())
            {
                body.getAsJsonArray(name).forEach(element -> list.add(element.getAsString()));
            }
            else if (text(name, null) != null)
            {
                for (String item : text(name, "").split(","))
                {
                    if (item.isBlank() == false)
                    {
                        list.add(item.trim());
                    }
                }
            }
            return list;
        }

        /** what the run records as who did it, as a page's "name (web [address])" */
        public String by()
        {
            return user + " (api [" + from + "])";
        }
    }

    /** one call */
    public static class Call
    {
        public final String method;
        public final String path;
        /** the permission tree's node it takes: a path, TASK (the task's own leaf), ANY_USER, or ADMIN */
        public final String node;
        /** where a person does the same thing */
        public final String page;
        public final String about;
        final Handler handler;
        final Pattern pattern;
        final List<String> names = new ArrayList<String>();

        Call(String method, String path, String node, String page, String about, Handler handler)
        {
            this.method = method;
            this.path = path;
            this.node = node;
            this.page = page;
            this.about = about;
            this.handler = handler;
            Matcher matcher = Pattern.compile("\\{([a-z]+)\\}").matcher(path);
            StringBuilder regex = new StringBuilder();
            int last = 0;
            while (matcher.find())
            {
                regex.append(Pattern.quote(path.substring(last, matcher.start()))).append("([^/]+)");
                names.add(matcher.group(1));
                last = matcher.end();
            }
            regex.append(Pattern.quote(path.substring(last)));
            this.pattern = Pattern.compile(regex.toString());
        }
    }

    /** the node of a call that runs a task: the task's leaf under its kind */
    public static final String TASK = "task";
    /** any user who's logged in (lists the library, their own servers only) */
    public static final String ANY_USER = "";
    public static final String ADMIN = "admin";

    private final CapoServer server;
    private final List<Call> calls = new ArrayList<Call>();

    public ApiCalls(CapoServer server)
    {
        this.server = server;
        //---- anyone with a token
        add("GET", "/api/me", ANY_USER, "User menu", "Who the token is for, and their roles", request -> {
            Map<String, Object> me = new LinkedHashMap<String, Object>();
            com.delcyon.capo.security.SecurityService.User user = security().getUser(request.user);
            me.put("name", user.name);
            me.put("fullName", user.fullName);
            me.put("roles", user.roles);
            me.put("admin", security().isAdmin(user.name));
            return me;
        });
        add("GET", "/api/tasks", ANY_USER, "Tasks", "The task library: each task's kind and parameters", request -> {
            List<Object> tasks = new ArrayList<Object>();
            for (String name : server.getTaskService().listTasks())
            {
                tasks.add(task(server.getTaskService().getTask(name)));
            }
            return tasks;
        });
        add("GET", "/api/releases", ANY_USER, "Releases", "The releases, and which is the default", request -> Map.of("releases", server.getReleaseService().listReleases(), "default", String.valueOf(server.getReleaseService().getDefaultRelease()), "tags", server.getReleaseService().getTagReleases()));

        //---- servers/view
        add("GET", "/api/clients", ANY_USER, "Clients (status)", "The servers you may view, each with its status", request -> server.getClientStatusService().summaries(server.getReleaseService().listVisibleClients()));
        add("GET", "/api/clients/{client}", Permission.VIEW.getPath(), "a client's Status tab", "Its status: updates, integrity changes, configuration in place, policy tests, facts", request -> server.getClientStatusService().summary(request.client()));
        add("POST", "/api/clients/{client}/check", Permission.VIEW.getPath(), "Status > Check now", "Checks it now (updates, configuration, policy tests) and returns its status", request -> server.getClientStatusService().checkNow(request.client()));
        add("GET", "/api/clients/{client}/runs", Permission.VIEW.getPath(), "a client's Tasks tab", "Its task runs, newest first (limit, default 20)", request -> server.getTaskService().listRuns(request.client(), Integer.parseInt(request.text("limit", "20"))));
        add("GET", "/api/clients/{client}/runs/{run}", Permission.VIEW.getPath(), "Tasks > a run", "One run: how it's going, and what it's written", request -> server.getTaskService().latest(request.client(), request.path.get("run")));
        add("GET", "/api/clients/{client}/integrity", Permission.VIEW.getPath(), "a client's Integrity tab", "Whether it's tracked, the scan's progress, and the changes waiting for approval", request -> {
            Map<String, Object> integrity = new LinkedHashMap<String, Object>();
            integrity.put("tracked", server.getIntegrityService().isTracked(request.client()));
            integrity.put("progress", server.getIntegrityService().getProgress(request.client()));
            List<Object> changes = new ArrayList<Object>();
            for (Element change : server.getIntegrityService().getPendingChanges(request.client()))
            {
                changes.add(element(change));
            }
            integrity.put("changes", changes);
            return integrity;
        });
        add("POST", "/api/clients/{client}/integrity/scan", Permission.VIEW.getPath(), "Integrity > Scan now", "Scans it now; follow it with GET .../integrity", request -> {
            server.getIntegrityService().scanNow(request.client());
            return "scanning";
        });
        add("GET", "/api/clients/{client}/compliance", Permission.VIEW.getPath(), "a client's Compliance tab", "Its policy tests' last results", request -> server.getConformanceService().getResults(request.client()));
        add("POST", "/api/clients/{client}/compliance/check", Permission.VIEW.getPath(), "Compliance > Check now", "Runs its policy tests now and returns the results", request -> server.getConformanceService().check(request.client()));
        add("GET", "/api/clients/{client}/packages", Permission.VIEW.getPath(), "a client's Packages tab", "Its installed packages (the last list read)", request -> server.getPackageService().latestOrRead(request.client()));
        add("GET", "/api/clients/{client}/packages/updates", Permission.VIEW.getPath(), "Packages > Check for updates", "The updates available to it", request -> server.getPackageService().updates(request.client()));
        add("GET", "/api/clients/{client}/packages/job", Permission.VIEW.getPath(), "Packages > a change's output", "The package change running or last run on it", request -> server.getPackageService().getJob(request.client()));
        add("GET", "/api/clients/{client}/configuration", Permission.VIEW.getPath(), "a client's Configuration tab", "Each file managed on it (a copy rule, or imported for it alone), whether it's in place, which side changed it, its update mode and any hold", request -> {
            List<Object> rules = new ArrayList<Object>();
            for (ConfigurationService.Rule rule : server.getConfigurationService().rulesFor(request.client()))
            {
                ConfigurationService.Status status = server.getConfigurationService().status(request.client(), rule);
                Map<String, Object> shown = new LinkedHashMap<String, Object>();
                shown.put("rule", rule.name);
                shown.put("file", rule.isImported() ? "" : rule.file);
                shown.put("imported", rule.isImported());
                shown.put("path", rule.path);
                shown.put("state", status.state.name());
                shown.put("changed", status.side.name());
                shown.put("update", status.update.value);
                shown.put("held", status.hold == null ? "" : status.hold.describe());
                shown.put("differences", status.differences);
                shown.put("problem", status.problem);
                rules.add(shown);
            }
            return rules;
        });

        //---- servers/tasks
        add("POST", "/api/clients/{client}/tasks/{task}", TASK, "Tasks > Run", "Runs the task on it, with its parameters' values in the body ({\"values\": {...}}); follow it with GET .../runs/{run}", request -> {
            Map<String, String> values = new LinkedHashMap<String, String>();
            if (request.body.has("values") && request.body.get("values").isJsonObject())
            {
                request.body.getAsJsonObject("values").entrySet().forEach(entry -> values.put(entry.getKey(), entry.getValue().getAsString()));
            }
            return server.getTaskService().run(request.client(), request.path.get("task"), values, request.by());
        });
        add("POST", "/api/clients/{client}/runs/{run}/cancel", TASK, "Tasks > Cancel", "Stops a run", request -> server.getTaskService().cancel(request.client(), request.path.get("run")));

        //---- servers/integrity
        add("POST", "/api/clients/{client}/integrity/approve", Permission.INTEGRITY_APPROVE.getPath(), "Integrity > Approve", "Approves changes: paths, and directories (everything under each)", request -> server.getIntegrityService().approve(request.client(), request.list("paths"), request.list("directories"), "approved by " + request.by()));
        add("POST", "/api/clients/{client}/integrity/unapprove", Permission.INTEGRITY_APPROVE.getPath(), "Integrity > Approvals > Unapprove", "Unapproves an approval (batch), or some of its paths", request -> server.getIntegrityService().unapprove(request.client(), request.text("batch", ""), request.list("paths")));
        add("POST", "/api/clients/{client}/integrity/track", Permission.INTEGRITY_TRACK.getPath(), "Integrity > Start tracking", "Starts tracking it (a baseline scan)", request -> {
            server.getIntegrityService().startTracking(request.client());
            return "tracking";
        });
        add("POST", "/api/clients/{client}/integrity/untrack", Permission.INTEGRITY_TRACK.getPath(), "Integrity > Stop tracking", "Stops tracking it", request -> {
            server.getIntegrityService().stopTracking(request.client());
            return "not tracking";
        });

        //---- servers/packages
        add("POST", "/api/clients/{client}/packages/update", Permission.PACKAGES_CHANGE.getPath(), "Packages > Run updates", "Updates the packages named (packages), or all of them; follow it with GET .../packages/job", request -> server.getPackageService().apply(server.getPackageService().planUpdates(request.client(), request.list("packages")), request.flag("preview", false)));
        add("POST", "/api/clients/{client}/packages/change", Permission.PACKAGES_CHANGE.getPath(), "Packages > Install / Remove", "Installs (install) and removes (remove) packages; follow it with GET .../packages/job", request -> server.getPackageService().apply(server.getPackageService().planFor(request.client(), request.list("install"), request.list("remove")), request.flag("preview", false)));
        add("POST", "/api/clients/{client}/reboot", Permission.PACKAGES_REBOOT.getPath(), "Packages > Reboot", "Reboots it, and waits for it to come back: what still needs a reboot after", request -> server.getPackageService().rebootAndWait(request.client()));

        //---- servers/configuration
        add("POST", "/api/clients/{client}/configuration/{rule}/push", Permission.CONFIGURATION_PUSH.getPath(), "Configuration > Push", "Writes the rule's file to it", request -> {
            ConfigurationService.Rule rule = server.getConfigurationService().getRule(request.client(), request.path.get("rule"));
            return server.getConfigurationService().push(request.client(), rule);
        });
        add("POST", "/api/clients/{client}/configuration/push", Permission.CONFIGURATION_PUSH.getPath(), "Configuration > Push", "Writes the file managed at path on it (a copy rule's or its own imported copy)", request -> {
            ConfigurationService.Rule rule = server.getConfigurationService().ruleForPath(request.client(), request.text("path", ""));
            if (rule == null)
            {
                throw new IllegalArgumentException("Nothing manages " + request.text("path", "") + " on " + request.client());
            }
            return server.getConfigurationService().push(request.client(), rule);
        });
        add("POST", "/api/clients/{client}/configuration/hold", Permission.CONFIGURATION_PUSH.getPath(), "Configuration > Hold", "Holds the file at path on it - auto-update leaves it alone (until: a day, yyyy-mm-dd; note); hold=false lifts it", request -> {
            String path = request.text("path", "");
            if (request.flag("hold", true))
            {
                String until = request.text("until", "");
                server.getConfigurationService().hold(request.client(), path, until.isBlank() ? null : java.time.LocalDate.parse(until.trim()), request.text("note", ""));
                return "Held " + path + " on " + request.client() + (until.isBlank() ? "" : " until " + until.trim());
            }
            server.getConfigurationService().release(request.client(), path);
            return "Lifted the hold on " + path + " on " + request.client();
        });
        add("POST", "/api/clients/{client}/configuration/import", Permission.CONFIGURATION_RULES.getPath(), "Files > Import", "Imports the file at path from it: kept for it alone and managed there from then on", request -> {
            String path = request.text("path", "");
            return "Imported " + path + " from " + request.client() + " to " + server.getConfigurationService().importForClient(request.client(), path).getResourceURI().getResourceURIString();
        });

        //---- servers/compliance
        add("POST", "/api/clients/{client}/compliance/policies/{policy}", Permission.COMPLIANCE_ASSIGN.getPath(), "Compliance > Assign a policy", "Gives it the policy (assign=false takes it away)", request -> server.getConformanceService().assign(request.path.get("policy"), request.client(), request.flag("assign", true)));
        add("POST", "/api/clients/{client}/compliance/tests/{test}", Permission.COMPLIANCE_ASSIGN.getPath(), "Compliance > Add a test", "Gives it the test (add=false takes it away)", request -> server.getConformanceService().chooseTest(request.client(), request.path.get("test"), request.flag("add", true)));
        add("POST", "/api/clients/{client}/compliance/tests/{test}/ignore", Permission.COMPLIANCE_IGNORE.getPath(), "Compliance > Ignore", "Ignores the test on it (ignore=false stops ignoring it)", request -> server.getConformanceService().skip(request.client(), request.path.get("test"), request.flag("ignore", true)));

        //---- servers/capo-client
        add("POST", "/api/clients/{client}/policy/allow/{task}", Permission.CLIENT_POLICY.getPath(), "Tasks > Allow it in the client's policy", "Allows the task in the capo client's policy, and sends the policy", request -> server.getTaskService().allow(request.client(), request.path.get("task")));
        add("POST", "/api/clients/{client}/update", Permission.CLIENT_RELEASE.getPath(), "Releases > Update now", "Restarts the capo client into the release it should run", request -> server.getReleaseService().updateNow(request.client(), server.getOnDemandService()));

        //---- public files
        add("GET", "/api/public", ANY_USER, "the tree's public (and /public itself)", "The public files in a folder (folder, default the top): name, size, date, MD5", request -> server.getPublicFiles().list(request.text("folder", "")));
        add("POST", "/api/public", Permission.LIBRARY_PUBLIC.getPath(), "the tree's public > upload", "Puts a file in the public files: path (folders made as needed) and content, base64", request -> {
            String path = request.text("path", "");
            server.getPublicFiles().save(path, new java.io.ByteArrayInputStream(java.util.Base64.getDecoder().decode(request.text("content", ""))));
            return "saved public/" + path;
        });

        //---- library
        add("POST", "/api/tasks/{task}", Permission.LIBRARY_TASKS.getPath(), "Tasks > Workbench > New task", "Makes a new task in the library", request -> server.getTaskService().create(request.path.get("task")));

        //---- releases
        add("POST", "/api/releases/{release}/publish", Permission.RELEASES_PUBLISH.getPath(), "Releases > Publish", "Publishes this server's build as the release", request -> {
            server.getReleaseService().publish(request.path.get("release"));
            return "published " + request.path.get("release");
        });
        add("POST", "/api/releases/{release}/default", Permission.RELEASES_ASSIGN.getPath(), "Releases > Set as default", "Makes it the default release", request -> {
            server.getReleaseService().setAssignments(request.path.get("release"), server.getReleaseService().getTagReleases());
            return "the default is " + request.path.get("release");
        });
    }

    private void add(String method, String path, String node, String page, String about, Handler handler)
    {
        calls.add(new Call(method, path, node, page, about, handler));
    }

    public List<Call> getCalls()
    {
        return calls;
    }

    /** the calls that take this node of the permission tree, or one under it */
    public List<Call> callsUnder(String node)
    {
        List<Call> under = new ArrayList<Call>();
        for (Call call : calls)
        {
            String callNode = call.node.equals(TASK) ? Permission.TASKS : call.node;
            if (callNode.equals(node) || callNode.startsWith(node + "/") || node.startsWith(Permission.TASKS) && call.node.equals(TASK))
            {
                under.add(call);
            }
        }
        return under;
    }

    /** the call for a method and path, with the path's values put in the request; null if there's none */
    public Call find(String method, String path, Request request)
    {
        for (Call call : calls)
        {
            Matcher matcher = call.pattern.matcher(path);
            if (call.method.equals(method) && matcher.matches())
            {
                for (int index = 0; index < call.names.size(); index++)
                {
                    request.path.put(call.names.get(index), java.net.URLDecoder.decode(matcher.group(index + 1), java.nio.charset.StandardCharsets.UTF_8));
                }
                return call;
            }
        }
        return null;
    }

    /** checks the call's node for whoever's acting, then does it */
    public Object call(Call call, Request request) throws Exception
    {
        if (call.node.equals(ADMIN))
        {
            requireAdmin("do that");
        }
        else if (call.node.equals(TASK))
        {
            TaskService.Task task = server.getTaskService().getTask(request.path.containsKey("task") ? request.path.get("task") : server.getTaskService().getRun(request.client(), request.path.get("run")).task);
            requireTask(task.name, task.isReadOnly(), request.client());
        }
        else if (call.node.equals(ANY_USER) == false)
        {
            for (Permission permission : Permission.values())
            {
                if (permission.getPath().equals(call.node))
                {
                    require(permission, request.client());
                }
            }
        }
        return call.handler.handle(request);
    }

    private Map<String, Object> task(TaskService.Task task)
    {
        Map<String, Object> shown = new LinkedHashMap<String, Object>();
        shown.put("name", task.name);
        shown.put("title", task.title);
        shown.put("description", task.description);
        shown.put("kind", task.isReadOnly() ? "read-only" : "functional");
        List<Object> parameters = new ArrayList<Object>();
        for (TaskService.Parameter parameter : task.parameters)
        {
            Map<String, Object> shownParameter = new LinkedHashMap<String, Object>();
            shownParameter.put("name", parameter.name);
            shownParameter.put("default", parameter.defaultValue);
            shownParameter.put("description", parameter.description);
            parameters.add(shownParameter);
        }
        shown.put("parameters", parameters);
        return shown;
    }

    /** an XML element as JSON: its attributes, its text, and its children by name */
    private Map<String, Object> element(Element element)
    {
        Map<String, Object> shown = new LinkedHashMap<String, Object>();
        NamedNodeMap attributes = element.getAttributes();
        for (int index = 0; index < attributes.getLength(); index++)
        {
            shown.put(attributes.item(index).getNodeName(), attributes.item(index).getNodeValue());
        }
        List<Object> children = new ArrayList<Object>();
        StringBuilder text = new StringBuilder();
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling())
        {
            if (child instanceof Element childElement)
            {
                Map<String, Object> shownChild = element(childElement);
                shownChild.put("element", childElement.getTagName());
                children.add(shownChild);
            }
            else if (child.getNodeType() == Node.TEXT_NODE)
            {
                text.append(child.getNodeValue());
            }
        }
        if (text.toString().isBlank() == false)
        {
            shown.put("text", text.toString().trim());
        }
        if (children.isEmpty() == false)
        {
            shown.put("children", children);
        }
        return shown;
    }
}
