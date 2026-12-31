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

        /** a body object of name: text, in its order (an empty object, or none, is none) */
        public Map<String, String> map(String name)
        {
            Map<String, String> map = new LinkedHashMap<String, String>();
            if (body.has(name) && body.get(name).isJsonObject())
            {
                body.getAsJsonObject(name).entrySet().forEach(entry -> map.put(entry.getKey(), entry.getValue().isJsonNull() ? "" : entry.getValue().getAsString()));
            }
            return map;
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
        add("POST", "/api/clients/{client}/tags", ANY_USER, "a client's Release tab > Tags", "Sets the tags given to it (tags: a list, replacing them; add or remove: a list changed in them) - its OS tags stay; its pinned release is kept. Changing tags needs an admin", request -> {
            com.delcyon.capo.server.ReleaseService releases = server.getReleaseService();
            java.util.LinkedHashSet<String> tags = new java.util.LinkedHashSet<String>(request.body.has("tags") ? request.list("tags") : releases.getGivenTags(request.client()));
            tags.addAll(request.list("add"));
            tags.removeAll(request.list("remove"));
            releases.setClientRelease(request.client(), new ArrayList<String>(tags), releases.getPinnedRelease(request.client()));
            return Map.of("given", releases.getGivenTags(request.client()), "tags", releases.getTags(request.client()));
        });
        add("GET", "/api/releases", ANY_USER, "Releases", "The releases, and which is the default", request -> Map.of("releases", server.getReleaseService().listReleases(), "default", String.valueOf(server.getReleaseService().getDefaultRelease()), "tags", server.getReleaseService().getTagReleases()));

        //---- servers/view
        add("GET", "/api/clients", ANY_USER, "Clients (status)", "The servers you may view, each with its status", request -> server.getClientStatusService().summaries(server.getReleaseService().listVisibleClients()));
        add("GET", "/api/clients/{client}", Permission.VIEW.getPath(), "a client's Status tab", "Its status: updates, integrity changes, configuration in place, policy tests, facts", request -> server.getClientStatusService().summary(request.client()));
        add("GET", "/api/clients/{client}/schedules", Permission.VIEW.getPath(), "Status > Schedules", "How often its configuration, policy tests and integrity scans run (minutes; 0 not scheduled), which policy says so, and what it beat or ties with", request -> {
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (Schedule schedule : server.getClientStatusService().schedulesFor(request.client()))
            {
                Map<String, Object> one = new java.util.LinkedHashMap<String, Object>();
                one.put("kind", schedule.kind);
                one.put("minutes", schedule.minutes);
                one.put("from", schedule.from);
                one.put("notes", schedule.notes);
                shown.add(one);
            }
            return shown;
        });
        add("POST", "/api/clients/{client}/check", Permission.VIEW.getPath(), "Status > Check now", "Checks it now (updates, configuration, policy tests) and returns its status", request -> server.getClientStatusService().checkNow(request.client()));
        add("GET", "/api/clients/{client}/runs", Permission.VIEW.getPath(), "a client's Run tab", "Its task runs, newest first (limit, default 20)", request -> server.getTaskService().listRuns(request.client(), Integer.parseInt(request.text("limit", "20"))));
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
        add("GET", "/api/clients/{client}/packages/files", Permission.VIEW.getPath(), "Packages > its package files", "The copy of its package database's files the server keeps (rpm only): fingerprint, packages, files, fetched and checked (ms; fetched 0: read back after a restart) - fetched first if there's none or what's installed has changed (asked at most every ten minutes). path (comma separated) looks paths up: each one's lines (path, package, header digest, algorithm, digest, mode, user, group, config, link target, verify flags, ghost). null for a client that can't send them", request -> {
            com.delcyon.capo.integrity.PackageDatabase.Database database = server.getIntegrityService().getPackageDatabase().get(request.client());
            if (database == null)
            {
                return null;
            }
            Map<String, Object> shown = new LinkedHashMap<String, Object>();
            shown.put("fingerprint", database.fingerprint);
            shown.put("packages", database.packages());
            shown.put("files", database.files());
            shown.put("fetched", database.fetched);
            shown.put("checked", database.checked());
            Map<String, Object> looked = new LinkedHashMap<String, Object>();
            for (String path : request.text("path", "").split(","))
            {
                if (path.isBlank() == false)
                {
                    looked.put(path.trim(), database.lines(path.trim()).stream().map(java.util.Arrays::asList).toList());
                }
            }
            if (looked.isEmpty() == false)
            {
                shown.put("lines", looked);
            }
            return shown;
        });
        add("GET", "/api/clients/{client}/packages/updates", Permission.VIEW.getPath(), "Packages > Check for updates", "The updates available to it", request -> server.getPackageService().updates(request.client()));
        add("GET", "/api/clients/{client}/services", Permission.VIEW.getPath(), "a client's Services tab", "Its services: each one's name, enabled (enabled, disabled, static...), active, sub, since (ms) and description - listed now when it's connected, else as last listed", request -> server.getServicesService().latestOrList(request.client()));
        add("GET", "/api/clients/{client}/services/{service}", Permission.VIEW.getPath(), "Services > a service's status", "What systemctl status (or its init script's status) says about it", request -> server.getServicesService().status(request.client(), request.path.get("service")));
        add("GET", "/api/clients/{client}/services/{service}/journal", Permission.VIEW.getPath(), "Services > a service's status > Journal", "Its journal (journalctl -u, systemd only; read-only): since and until (journalctl's forms: 3 hours ago, 2026-12-29 05:00), lines (the last; default 200, at most 5000), grep (only entries matching)", request -> server.getServicesService().journal(request.client(), request.path.get("service"), request.text("since", ""), request.text("until", ""), Integer.parseInt(request.text("lines", "200")), request.text("grep", "")));
        add("GET", "/api/clients/{client}/services/{service}/jvm", Permission.VIEW.getPath(), "Services > a service's status > Java", "Its Java processes, read-only: heap and GC flags, memory and threads (/proc), and jcmd GC.heap_info, jstat -gcutil and its threads' stacks (jcmd Thread.print) where a JDK has them", request -> server.getServicesService().jvm(request.client(), request.path.get("service")));
        add("GET", "/api/clients/{client}/around", Permission.VIEW.getPath(), "Files > What happened around a time", "Around a time (yyyy-mm-dd hh:mm, the server's zone) +/- minutes (default 15), read-only: the whole journal's warnings and worse (priority, default warning) then, and the files under directory (default /var/log, 4 levels) written then or since (a log still written counts), newest first (when, size, path)", request -> {
            java.time.LocalDateTime time = java.time.LocalDateTime.parse(request.text("time", "").trim().replace(' ', 'T'));
            long minutes = Math.max(1, Math.min(24 * 60, Long.parseLong(request.text("minutes", "15"))));
            long from = time.minusMinutes(minutes).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            long to = time.plusMinutes(minutes).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            Map<String, Object> shown = new LinkedHashMap<String, Object>();
            shown.put("from", time.minusMinutes(minutes).toString());
            shown.put("to", time.plusMinutes(minutes).toString());
            try
            {
                shown.put("journal", server.getServicesService().journal(request.client(), "*", "@" + from / 1000, "@" + to / 1000, Integer.parseInt(request.text("lines", "1000")), request.text("grep", ""), request.text("priority", "warning")).output);
            }
            catch (Exception exception)
            {
                shown.put("journal", "couldn't: " + exception.getMessage());
            }
            com.delcyon.capo.controller.elements.FileSearch.Found changed = server.getOnDemandService().changed(request.client(), request.text("directory", "/var/log"), from, to, 4, 500, 120000);
            List<Object> files = new ArrayList<Object>();
            for (String line : changed.text.toString().split("\n"))
            {
                String[] fields = line.split("\t", 3);
                if (fields.length == 3)
                {
                    files.add(Map.of("modified", fields[0], "size", fields[1], "path", fields[2]));
                }
            }
            shown.put("files", files);
            shown.put("filesTruncated", changed.truncated);
            shown.put("skipped", changed.skipped);
            return shown;
        });
        add("GET", "/api/clients/{client}/files", Permission.VIEW.getPath(), "Files (browse)", "A path on it, live: its details, and an entry per child for a directory (name, type, size, modified, readable) - its policy decides what can be seen", request -> {
            org.w3c.dom.Element listing = server.getOnDemandService().list(request.client(), request.text("path", "/"), 20000);
            Map<String, Object> shown = new LinkedHashMap<String, Object>();
            for (int index = 0; index < listing.getAttributes().getLength(); index++)
            {
                shown.put(listing.getAttributes().item(index).getNodeName(), listing.getAttributes().item(index).getNodeValue());
            }
            List<Object> entries = new ArrayList<Object>();
            org.w3c.dom.NodeList children = listing.getElementsByTagName(com.delcyon.capo.controller.elements.ListElement.ENTRY);
            for (int index = 0; index < children.getLength(); index++)
            {
                org.w3c.dom.Element child = (org.w3c.dom.Element) children.item(index);
                Map<String, Object> entry = new LinkedHashMap<String, Object>();
                for (int attribute = 0; attribute < child.getAttributes().getLength(); attribute++)
                {
                    entry.put(child.getAttributes().item(attribute).getNodeName(), child.getAttributes().item(attribute).getNodeValue());
                }
                //a kernel file (/proc, /sys) says 0 and has content when it's read
                String listed = request.text("path", "/");
                if ("0".equals(entry.get("size")) && "file".equals(entry.get("type")) && (listed.equals("/proc") || listed.startsWith("/proc/") || listed.equals("/sys") || listed.startsWith("/sys/")))
                {
                    entry.put("size", "");
                    entry.put("sizeUnknown", true);
                }
                entries.add(entry);
            }
            shown.put("entries", entries);
            return shown;
        });
        add("GET", "/api/clients/{client}/files/read", Permission.VIEW.getPath(), "Files > a file", "A file on it, live and read-only: whole (up to 1 MB), or of any size its tail (bytes, from a line's start) or length bytes from offset (at most 1 MB): text, size, offset, truncated", request -> {
            String path = request.text("path", "");
            long tail = Long.parseLong(request.text("tail", "0"));
            String offset = request.text("offset", "");
            com.delcyon.capo.controller.elements.FileSearch.Found found;
            if (tail > 0)
            {
                found = server.getOnDemandService().tail(request.client(), path, Math.min(tail, 1024 * 1024), 60000);
            }
            else if (offset.isBlank() == false)
            {
                found = server.getOnDemandService().part(request.client(), path, Long.parseLong(offset), Math.min(Long.parseLong(request.text("length", "65536")), 1024 * 1024), 60000);
            }
            else
            {
                byte[] content = server.getOnDemandService().read(request.client(), path, 1024 * 1024, 20000);
                found = new com.delcyon.capo.controller.elements.FileSearch.Found();
                found.size = content.length;
                found.text.append(new String(content, java.nio.charset.StandardCharsets.UTF_8));
            }
            Map<String, Object> shown = new LinkedHashMap<String, Object>();
            shown.put("path", path);
            shown.put("size", found.size);
            shown.put("offset", found.offset);
            shown.put("truncated", found.truncated);
            shown.put("text", found.text.toString());
            return shown;
        });
        add("POST", "/api/clients/{client}/files/usage", Permission.VIEW.getPath(), "Files > Sizes", "Sizes a directory (path, default /) and everything under it on its filesystem in the background - the read-only task disk-usage: du -x, df, and deleted files still held open; one at a time per client. Follow it with GET .../files/usage", request -> server.getDiskUsageService().start(request.client(), request.text("path", "/"), request.user));
        add("GET", "/api/clients/{client}/files/usage", Permission.VIEW.getPath(), "Files > Sizes (the sizes in the list)", "A directory's (path) subdirectories with what each holds, largest first, from the newest sizing of it or a directory above it (those under 1 MB left out), its filesystem's size, used and free, and the deleted files still held open there; running: the sizing under way", request -> {
            com.delcyon.capo.resources.DiskUsageService usage = server.getDiskUsageService();
            String path = request.text("path", "/");
            Map<String, Object> shown = new LinkedHashMap<String, Object>();
            com.delcyon.capo.resources.DiskUsageService.Sizing running = usage.running(request.client());
            shown.put("running", running == null ? null : Map.of("path", running.path, "started", running.started, "by", running.by));
            com.delcyon.capo.resources.DiskUsageService.Sizing sizing = usage.covering(request.client(), path);
            if (sizing != null)
            {
                String directory = path.length() > 1 ? path.replaceAll("/+$", "") : path;
                shown.put("sized", sizing.path);
                shown.put("finished", sizing.finished);
                shown.put("status", sizing.status);
                shown.put("problem", sizing.problem);
                shown.put("filesystem", Map.of("device", sizing.device, "mount", sizing.mount, "size", sizing.size, "used", sizing.used, "available", sizing.available));
                shown.put("total", sizing.sizeOf(directory));
                List<Map<String, Object>> children = new ArrayList<Map<String, Object>>();
                sizing.directories.entrySet().stream().filter(entry -> entry.getKey().equals(directory) == false && entry.getKey().startsWith(directory.equals("/") ? "/" : directory + "/") && entry.getKey().substring(directory.equals("/") ? 1 : directory.length() + 1).contains("/") == false).sorted((one, other) -> Long.compare(other.getValue(), one.getValue())).forEach(entry -> children.add(Map.of("path", entry.getKey(), "bytes", entry.getValue())));
                shown.put("directories", children);
                shown.put("held", sizing.held);
            }
            return shown;
        });
        add("GET", "/api/clients/{client}/files/search", Permission.VIEW.getPath(), "Files > Search", "The lines matching pattern (a regular expression; ignoreCase) in a file on it, or in a directory's files matching files (a glob, e.g. server.log*; newest first, .gz read through), as grep -n -C: context lines (default 2), at most max matches (default 500) or 1 MB - matches, searched, truncated, skipped, text", request -> {
            com.delcyon.capo.controller.elements.FileSearch.Found found = server.getOnDemandService().search(request.client(), request.text("path", ""), request.text("files", ""), request.text("pattern", ""), request.flag("ignoreCase", false), Integer.parseInt(request.text("context", "2")), Integer.parseInt(request.text("max", "500")), 1024 * 1024, 120000);
            Map<String, Object> shown = new LinkedHashMap<String, Object>();
            shown.put("matches", found.matches);
            shown.put("searched", found.filesSearched);
            shown.put("truncated", found.truncated);
            shown.put("skipped", found.skipped);
            shown.put("text", found.text.toString());
            return shown;
        });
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
                shown.put("after", rule.after);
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
        add("GET", "/api/clients/{client}/integrity/decide", Permission.VIEW.getPath(), "Files > a path's Integrity line", "Whether its integrity policy watches a path (path; directory=true for a directory): watched, why (the rule, stop point...), criteria, severity, auto-approved, a secret", request -> {
            com.delcyon.capo.integrity.IntegrityPolicy.Decision decision = server.getIntegrityPolicyService().getEffectivePolicy(request.client()).decide(request.text("path", "/"), request.flag("directory", true));
            Map<String, Object> shown = new LinkedHashMap<String, Object>();
            shown.put("watched", decision.watched);
            shown.put("reason", decision.reason);
            shown.put("criteria", decision.criteria == null ? null : decision.criteria.name);
            shown.put("severity", decision.severity);
            shown.put("autoApprove", decision.autoApprove);
            shown.put("secret", decision.secret);
            return shown;
        });
        add("POST", "/api/clients/{client}/integrity/watch", Permission.INTEGRITY_TRACK.getPath(), "Files > Watch & baseline", "Watches a path (path) from now on and takes it as it is now as its baseline: a rule (criteria: ReadOnly, Content, Dynamic, Growing, Existence; default Content) in its own modification, or tag's when tag is given, unless it's watched so already; then a scan", request -> {
            String tag = request.text("tag", "");
            com.delcyon.capo.integrity.IntegrityPolicyService.Target target = tag.isEmpty() ? com.delcyon.capo.integrity.IntegrityPolicyService.Target.client : com.delcyon.capo.integrity.IntegrityPolicyService.Target.tag;
            return server.getIntegrityService().watchAndBaseline(request.client(), request.text("path", ""), request.text("criteria", "Content"), target, tag.isEmpty() ? request.client() : tag);
        });
        add("POST", "/api/clients/{client}/integrity/ignore", Permission.INTEGRITY_TRACK.getPath(), "Files > Ignore", "A stop point: a path (path) and everything under it isn't watched - in its own modification, or tag's when tag is given", request -> {
            String tag = request.text("tag", "");
            server.getIntegrityPolicyService().addToModification(tag.isEmpty() ? com.delcyon.capo.integrity.IntegrityPolicyService.Target.client : com.delcyon.capo.integrity.IntegrityPolicyService.Target.tag, tag.isEmpty() ? request.client() : tag, "stop", Map.of("path", request.text("path", "")));
            return "Ignored " + request.text("path", "") + "; " + server.getIntegrityService().reconsider(request.client());
        });
        add("GET", "/api/clients/{client}/integrity/filesystems", Permission.VIEW.getPath(), "Integrity > Filesystems", "What's mounted on it now (the read-only mounts task: findmnt), each beside its integrity policy: path, type, source, network (on another machine: NFS, CIFS...), watched (whether a rule above it walks into it - a network one isn't unless said, a local one is), said (true, false, or null: left to its kind) and from (whose say), reached (a rule gets there at all) and rulesInside (rules starting inside it: watched whatever's said, unless said false). Scans and Compare's look at the machine now both go by this", request -> {
            List<Object> shown = new ArrayList<Object>();
            for (com.delcyon.capo.integrity.IntegrityService.Filesystem filesystem : server.getIntegrityService().filesystems(request.client(), request.by()))
            {
                Map<String, Object> one = new LinkedHashMap<String, Object>();
                one.put("path", filesystem.path());
                one.put("type", filesystem.type());
                one.put("source", filesystem.source());
                one.put("network", filesystem.network());
                one.put("watched", filesystem.watched());
                one.put("said", filesystem.said());
                one.put("from", filesystem.from());
                one.put("reached", filesystem.reached());
                one.put("rulesInside", filesystem.rulesInside());
                shown.add(one);
            }
            return shown;
        });
        add("POST", "/api/clients/{client}/integrity/filesystems", Permission.INTEGRITY_TRACK.getPath(), "Integrity > Filesystems > Watched", "Says whether a mounted filesystem (path: its mount point) is walked into from a rule above it: watch true (all of it, even a network one), false (none of it, even a local one, nor rules inside it), or default (left to its kind) - in its own modification, or tag's when tag is given", request -> {
            String tag = request.text("tag", "");
            String path = request.text("path", "");
            String watch = request.text("watch", "default");
            if (watch.matches("true|false|default") == false)
            {
                throw new IllegalArgumentException("watch is true, false or default, not " + watch);
            }
            server.getIntegrityPolicyService().setFilesystem(tag.isEmpty() ? com.delcyon.capo.integrity.IntegrityPolicyService.Target.client : com.delcyon.capo.integrity.IntegrityPolicyService.Target.tag, tag.isEmpty() ? request.client() : tag, path, watch.equals("default") ? null : Boolean.valueOf(watch));
            return (watch.equals("default") ? path + " left to its kind" : path + (watch.equals("true") ? " watched" : " not watched")) + (tag.isEmpty() ? " on " + request.client() : " for tag " + tag) + "; " + server.getIntegrityService().reconsider(request.client());
        });
        add("POST", "/api/clients/{client}/integrity/secret", Permission.INTEGRITY_TRACK.getPath(), "Integrity > a policy's secrets", "A secret (path, or a glob starting with **): listed, but never read or hashed - its size, owner and times are compared - in its own modification, or tag's when tag is given", request -> {
            String tag = request.text("tag", "");
            server.getIntegrityPolicyService().addToModification(tag.isEmpty() ? com.delcyon.capo.integrity.IntegrityPolicyService.Target.client : com.delcyon.capo.integrity.IntegrityPolicyService.Target.tag, tag.isEmpty() ? request.client() : tag, "secret", Map.of("path", request.text("path", "")));
            return "A secret now: " + request.text("path", "");
        });
        add("POST", "/api/clients/{client}/integrity/untrack", Permission.INTEGRITY_TRACK.getPath(), "Integrity > Stop tracking", "Stops tracking it", request -> {
            server.getIntegrityService().stopTracking(request.client());
            return "not tracking";
        });

        //---- servers/packages
        add("POST", "/api/clients/{client}/packages/update", Permission.PACKAGES_CHANGE.getPath(), "Packages > Run updates", "Updates the packages named (packages), or all of them; follow it with GET .../packages/job", request -> server.getPackageService().apply(server.getPackageService().planUpdates(request.client(), request.list("packages")), request.flag("preview", false)));
        add("POST", "/api/clients/{client}/packages/change", Permission.PACKAGES_CHANGE.getPath(), "Packages > Install / Remove", "Installs (install) and removes (remove) packages; follow it with GET .../packages/job", request -> server.getPackageService().apply(server.getPackageService().planFor(request.client(), request.list("install"), request.list("remove")), request.flag("preview", false)));
        //---- servers/services
        add("POST", "/api/clients/{client}/services/{service}/{action}", Permission.SERVICES_CONTROL.getPath(), "Services > Start / Stop / Restart / Reload / Enable / Disable", "start, stop, restart, reload, enable or disable a service on the machine only (no policy changes): its exit, output, and its enabled and active states after; held is what that did to its hold (one left not as its policy says is held until Apply policy)", request -> {
            String action = request.path.get("action");
            if (java.util.List.of("start", "stop", "restart", "reload", "enable", "disable").contains(action) == false)
            {
                throw new IllegalArgumentException("A service is started, stopped, restarted, reloaded, enabled or disabled here");
            }
            com.delcyon.capo.resources.ServicesService.Result result = server.getServicesService().change(request.client(), request.path.get("service"), action);
            java.util.Map<String, Object> answer = new java.util.LinkedHashMap<String, Object>();
            answer.put("result", result);
            if (result.exit == 0 && java.util.List.of("start", "stop", "enable", "disable").contains(action))
            {
                server.getServicesService().list(request.client());
                answer.put("held", server.getConfigurationService().heldAfterHandChange(request.client(), request.path.get("service"), action));
            }
            return answer;
        });
        add("POST", "/api/clients/{client}/configuration/services/put", ANY_USER, "Services > Put in a policy", "Says in the policy for exactly these clients - this client alone (for=client, the default), tags=el6,el9, or for=every - whether the services named (services=a,b) are enabled (enabled=true|false|now, default now) and running (running=true|false|now|unsaid, default now); the policy's made if there's none. preview=true says only what it would mean on this client. Nothing on the machine changes", request -> {
            String audience = request.text("for", "client");
            boolean all = audience.equals("every");
            java.util.Set<String> tags = new java.util.LinkedHashSet<String>(request.list("tags"));
            java.util.Set<String> clients = all || tags.isEmpty() == false ? new java.util.LinkedHashSet<String>() : new java.util.LinkedHashSet<String>(java.util.List.of(request.client()));
            com.delcyon.capo.resources.ServicesService.ServiceList list = server.getServicesService().latestOrList(request.client());
            java.util.Map<String, com.delcyon.capo.resources.ServicesService.ServiceState> byName = list.byName();
            java.util.List<com.delcyon.capo.configuration.ConfigurationService.ServiceWanted> wanted = new java.util.ArrayList<com.delcyon.capo.configuration.ConfigurationService.ServiceWanted>();
            for (String name : request.list("services"))
            {
                com.delcyon.capo.resources.ServicesService.ServiceState state = byName.get(name);
                String enabled = request.text("enabled", "now");
                String running = request.text("running", "now");
                boolean enabledSaid = enabled.equals("now") ? state != null && state.isEnabled() : Boolean.parseBoolean(enabled);
                Boolean runningSaid = running.equals("unsaid") ? null : running.equals("now") ? Boolean.valueOf(state != null && state.isRunning()) : Boolean.valueOf(Boolean.parseBoolean(running));
                wanted.add(new com.delcyon.capo.configuration.ConfigurationService.ServiceWanted(name, enabledSaid, runningSaid));
            }
            if (wanted.isEmpty())
            {
                throw new IllegalArgumentException("Name the services: services=a,b");
            }
            java.util.List<String> plan = server.getConfigurationService().putServicesPlan(request.client(), all, tags, clients, wanted);
            if (request.flag("preview", false))
            {
                return java.util.Map.of("plan", plan);
            }
            return java.util.Map.of("policy", server.getConfigurationService().putServices(all, tags, clients, wanted), "plan", plan);
        });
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
        add("POST", "/api/clients/{client}/configuration/hold", Permission.CONFIGURATION_PUSH.getPath(), "Configuration > Hold", "Holds the file at path on it - auto-update leaves it alone (until: a day, yyyy-mm-dd; note); hold=false lifts it. A service: path=service:<name>", request -> {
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
        add("GET", "/api/clients/{client}/configuration/file", Permission.VIEW.getPath(), "Configuration > a kept file", "The server's kept (imported) copy of the file at path for it: text", request -> {
            byte[] content = server.getConfigurationService().getImportedFile(request.client(), request.text("path", ""));
            if (content == null)
            {
                throw new IllegalArgumentException(request.text("path", "") + " isn't imported for " + request.client());
            }
            return Map.of("path", request.text("path", ""), "text", new String(content, java.nio.charset.StandardCharsets.UTF_8));
        });
        add("GET", "/api/clients/{client}/configuration/compare", Permission.VIEW.getPath(), "Configuration > a file > Compare with", "The file managed at path on it (its imported copy, or the winning rule's library file) beside another rule for that path it overrides or ties with (with: the rule's name; the first, if left out), both filled in for it: text, withText, same, and the placeholders with no value", request -> {
            String path = request.text("path", "");
            String with = request.text("with", "");
            for (ConfigurationService.Applied applied : server.getConfigurationService().appliedFor(request.client()))
            {
                if (applied.rule.path.equals(path) == false)
                {
                    continue;
                }
                List<ConfigurationService.Rule> others = new ArrayList<ConfigurationService.Rule>(applied.overridden);
                others.addAll(applied.tied);
                for (ConfigurationService.Rule other : others)
                {
                    if (with.isEmpty() || other.name.equals(with))
                    {
                        byte[] mine = server.getConfigurationService().fill(applied.rule, request.client()).content;
                        ConfigurationService.Filled theirs = server.getConfigurationService().fill(other, request.client());
                        Map<String, Object> shown = new LinkedHashMap<String, Object>();
                        shown.put("path", path);
                        shown.put("rule", applied.rule.isImported() ? "imported" : applied.rule.name);
                        shown.put("with", other.name);
                        shown.put("file", other.file);
                        shown.put("same", java.util.Arrays.equals(mine, theirs.content));
                        shown.put("missing", new ArrayList<String>(theirs.missing));
                        shown.put("text", new String(mine, java.nio.charset.StandardCharsets.UTF_8));
                        shown.put("withText", new String(theirs.content, java.nio.charset.StandardCharsets.UTF_8));
                        return shown;
                    }
                }
                throw new IllegalArgumentException(with.isEmpty() ? "Nothing else puts " + path + " on " + request.client() : with + " doesn't put " + path + " on " + request.client());
            }
            throw new IllegalArgumentException("Nothing manages " + path + " on " + request.client());
        });
        add("GET", "/api/compare/policies", ANY_USER, "Compare > Policies", "The compare policies (what's been decided about moving one machine's setup to another) on clients you can see: name, left, right, paths, source, rollUp, and how many decisions of each mark", request -> {
            List<Object> shown = new ArrayList<Object>();
            for (com.delcyon.capo.compare.ComparePolicy policy : server.getCompareService().policies())
            {
                Map<String, Object> one = comparePolicyMap(policy);
                one.remove("decisions");
                one.remove("directories");
                Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
                policy.decisions.forEach(decision -> counts.merge(decision.mark().word(), 1, Integer::sum));
                one.put("marks", counts);
                shown.add(one);
            }
            return shown;
        });
        add("GET", "/api/compare/policies/{policy}", ANY_USER, "Compare > Policies > a policy", "A compare policy: left, right, paths, source, rollUp, its decisions (mark: leaveOut, import, copy; path or glob; only: the attributes a leave-out is limited to; note, by, when) and the directories said to roll up or not", request -> {
            com.delcyon.capo.compare.ComparePolicy policy = server.getCompareService().policy(request.path.get("policy"));
            if (policy == null)
            {
                throw new IllegalArgumentException("There's no compare policy " + request.path.get("policy"));
            }
            return comparePolicyMap(policy);
        });
        add("POST", "/api/compare/policies/{policy}", ANY_USER, "Compare > Policies > Save", "Makes a compare policy or changes what it compares: left, right, paths (comma separated), source (now, last scan, baseline, repository copy), rollUp (a directory only on one side as one row). Needs View on both clients; its decisions are kept", request -> {
            com.delcyon.capo.compare.CompareService compare = server.getCompareService();
            com.delcyon.capo.compare.ComparePolicy policy = compare.policy(request.path.get("policy"));
            if (policy == null)
            {
                policy = new com.delcyon.capo.compare.ComparePolicy(request.path.get("policy"));
            }
            policy.left = request.text("left", policy.left);
            policy.right = request.text("right", policy.right);
            policy.paths = request.text("paths", policy.paths);
            String sourceText = request.text("source", policy.source);
            for (com.delcyon.capo.compare.CompareService.Source each : com.delcyon.capo.compare.CompareService.Source.values())
            {
                if (each.name().equalsIgnoreCase(sourceText) || each.label.equalsIgnoreCase(sourceText))
                {
                    policy.source = each.name();
                }
            }
            policy.rollUp = request.flag("rollUp", policy.rollUp);
            if (policy.left.isEmpty() || policy.right.isEmpty())
            {
                throw new IllegalArgumentException("Give left and right");
            }
            compare.savePolicy(policy);
            return comparePolicyMap(policy);
        });
        add("POST", "/api/compare/policies/{policy}/delete", ANY_USER, "Compare > Policies > Delete", "Deletes a compare policy, with its decisions", request -> {
            server.getCompareService().deletePolicy(request.path.get("policy"));
            return "deleted " + request.path.get("policy");
        });
        add("POST", "/api/compare/policies/{policy}/decide", ANY_USER, "Compare > a path > Leave out / Import / Copy", "Decides about a path - it and everything under it - or a glob (/mnt/web/**/._*, **/.DS_Store): mark leaveOut, import or copy, or none to take back what was decided for exactly it; only (leaveOut: the attributes, space or comma separated - mode owner group... - it's limited to: a path differing in just those), note. The most specific decision for a path wins. Only a list: nothing on either machine changes", request -> {
            com.delcyon.capo.compare.CompareService compare = server.getCompareService();
            com.delcyon.capo.compare.ComparePolicy policy = compare.policy(request.path.get("policy"));
            if (policy == null)
            {
                throw new IllegalArgumentException("There's no compare policy " + request.path.get("policy"));
            }
            String markText = request.text("mark", "");
            com.delcyon.capo.compare.ComparePolicy.Mark mark = markText.equalsIgnoreCase("none") ? null : policy.mark(markText);
            policy.decide(mark, request.text("path", ""), new java.util.LinkedHashSet<String>(request.list("only").stream().flatMap(each -> java.util.Arrays.stream(each.split("\\s+"))).filter(each -> each.isBlank() == false).toList()), request.text("note", ""), request.by());
            compare.savePolicy(policy);
            return comparePolicyMap(policy);
        });
        add("POST", "/api/compare/policies/{policy}/rollUp", ANY_USER, "Compare > a directory > Open / Roll up", "Says whether a directory only on one side is shown as one row (rollUp true), with what's under it listed (false), or as the policy says (default)", request -> {
            com.delcyon.capo.compare.CompareService compare = server.getCompareService();
            com.delcyon.capo.compare.ComparePolicy policy = compare.policy(request.path.get("policy"));
            if (policy == null)
            {
                throw new IllegalArgumentException("There's no compare policy " + request.path.get("policy"));
            }
            String rolled = request.text("rollUp", "default");
            policy.setRollUp(request.text("path", ""), rolled.equals("default") ? null : Boolean.valueOf(rolled));
            compare.savePolicy(policy);
            return comparePolicyMap(policy);
        });
        add("POST", "/api/compare", ANY_USER, "Compare > Files and directories", "Compares paths (comma separated, the same on both sides) on two clients as they are now (left, right; source: now, last scan, baseline or repository copy, for both): the paths only on one, or different, with what differs. origins=true (needs View on both) also says where each of the left's came from - installed (just as its package installed it: judged against the package database the server keeps, by sha256 or EL6's md5; what can't be told that way by rpm -V / dpkg --verify, the read-only package-verify task, which the left's policy then has to allow), changed (with why), unpackaged, unknown - and what it's for (group: a service of the left's whose name is in its path, its package, or where it is), and lists the left's services and changed packages the right lacks, and where its services live outside the paths compared (elsewhere: its init script or unit links there); installed=false then leaves out those just as installed, generated=false what a tool made from other files (alternatives' links, SELinux's compiled policy). onlyRight=false leaves out what's only on the right. policy (a compare policy's name) fills in left, right, paths and source when they aren't given and applies its decisions: each path's decision (mark: leaveOut, import, copy; decidedBy: the decision's path or glob), those left out set aside (leftOutByPolicy) and not walked where a whole directory is, and a directory only on one side as one row (rolledUp, under: how many paths under it, underByOrigin) unless it's said otherwise for it; rollUp=true does that without a policy. Only reads", request -> {
            com.delcyon.capo.compare.CompareService compare = server.getCompareService();
            String policyName = request.text("policy", "");
            com.delcyon.capo.compare.ComparePolicy policy = policyName.isEmpty() ? null : compare.policy(policyName);
            if (policyName.isEmpty() == false && policy == null)
            {
                throw new IllegalArgumentException("There's no compare policy " + policyName);
            }
            if (policy == null)
            {
                policy = new com.delcyon.capo.compare.ComparePolicy("unsaved");
                policy.rollUp = request.flag("rollUp", false);
            }
            String left = request.text("left", policy.left);
            String right = request.text("right", policy.right);
            compare.require(Permission.VIEW, left);
            compare.require(Permission.VIEW, right);
            com.delcyon.capo.compare.CompareService.Source source = com.delcyon.capo.compare.CompareService.Source.live;
            for (com.delcyon.capo.compare.CompareService.Source each : com.delcyon.capo.compare.CompareService.Source.values())
            {
                if (each.name().equalsIgnoreCase(request.text("source", policy.source)) || each.label.equalsIgnoreCase(request.text("source", policy.source)))
                {
                    source = each;
                }
            }
            List<com.delcyon.capo.compare.CompareService.Side> lefts = new ArrayList<com.delcyon.capo.compare.CompareService.Side>();
            List<com.delcyon.capo.compare.CompareService.Side> rights = new ArrayList<com.delcyon.capo.compare.CompareService.Side>();
            for (String path : request.text("paths", policyName.isEmpty() ? "" : policy.paths).split(","))
            {
                if (path.isBlank() == false)
                {
                    com.delcyon.capo.compare.CompareService.Side leftSide = new com.delcyon.capo.compare.CompareService.Side(left, source, path.trim());
                    com.delcyon.capo.compare.CompareService.Side rightSide = new com.delcyon.capo.compare.CompareService.Side(right, source, path.trim());
                    leftSide.stops.addAll(policy.stopsUnder(leftSide.path));
                    rightSide.stops.addAll(policy.stopsUnder(rightSide.path));
                    lefts.add(leftSide);
                    rights.add(rightSide);
                }
            }
            if (lefts.isEmpty())
            {
                throw new IllegalArgumentException("Give paths (comma separated)");
            }
            com.delcyon.capo.compare.CompareService.Result result = compare.compareAll(lefts, rights, new com.delcyon.capo.compare.CompareService.Progress());
            boolean wantOrigins = request.flag("origins", false);
            com.delcyon.capo.compare.CompareService.Origins origins = wantOrigins ? compare.origins(result, request.by(), new com.delcyon.capo.integrity.PackageFiles.Progress()) : null;
            boolean installed = request.flag("installed", true);
            boolean onlyRight = request.flag("onlyRight", true);
            boolean generated = request.flag("generated", true);
            List<Object> differences = new ArrayList<Object>();
            int skipped = 0;
            com.delcyon.capo.compare.ComparePolicy.View view = policy.apply(result, origins, difference -> {
                com.delcyon.capo.compare.CompareService.Origin origin = origins == null ? null : origins.of(result, difference);
                return origin == null || ((installed == false && origin.kind().equals("installed")) || (generated == false && origin.group().startsWith(com.delcyon.capo.compare.CompareService.GENERATED))) == false;
            });
            skipped += view.hidden;
            for (com.delcyon.capo.compare.ComparePolicy.Row row : view.rows)
            {
                com.delcyon.capo.compare.CompareService.Difference difference = row.difference();
                String path = row.path();
                com.delcyon.capo.compare.CompareService.Origin origin = origins == null ? null : origins.of(result, difference);
                if ((onlyRight == false && difference.kind == com.delcyon.capo.compare.CompareService.Difference.Kind.onlyRight) || (installed == false && origin != null && origin.kind().equals("installed")) || (generated == false && origin != null && origin.group().startsWith(com.delcyon.capo.compare.CompareService.GENERATED)))
                {
                    skipped++;
                    continue;
                }
                Map<String, Object> shown = new LinkedHashMap<String, Object>();
                shown.put("path", path);
                shown.put("kind", difference.kind.name());
                shown.put("differs", difference.attributes);
                shown.put("type", difference.left != null ? difference.left.type : difference.right.type);
                com.delcyon.capo.integrity.ScanEntry entry = difference.left != null ? difference.left : difference.right;
                if (entry.target != null && entry.target.isEmpty() == false)
                {
                    shown.put("target", entry.target);
                }
                if (origin != null)
                {
                    shown.put("origin", origin.kind());
                    shown.put("packages", origin.packages());
                    shown.put("why", origin.why());
                    shown.put("config", origin.config());
                    shown.put("group", origin.group());
                }
                if (row.decision() != null)
                {
                    shown.put("mark", row.decision().mark().word());
                    shown.put("decidedBy", row.decision().path());
                }
                if (row.rolledUp())
                {
                    shown.put("rolledUp", true);
                    shown.put("under", row.under());
                    shown.put("underByOrigin", row.underByOrigin());
                }
                differences.add(shown);
            }
            Map<String, Object> shown = new LinkedHashMap<String, Object>();
            shown.put("left", left);
            shown.put("right", right);
            shown.put("paths", lefts.stream().map(side -> side.path).toList());
            shown.put("same", result.same);
            shown.put("leftOut", skipped);
            if (policyName.isEmpty() == false)
            {
                shown.put("policy", policy.getName());
                shown.put("leftOutByPolicy", view.leftOut.size());
                List<Object> decided = new ArrayList<Object>();
                for (int index = 0; index < policy.decisions.size(); index++)
                {
                    Map<String, Object> one = comparePolicyDecision(policy.decisions.get(index));
                    one.put("marked", view.marked.getOrDefault(index, 0));
                    decided.add(one);
                }
                shown.put("decisions", decided);
                shown.put("notWalked", lefts.stream().flatMap(side -> side.stops.stream()).distinct().toList());
            }
            if (origins != null)
            {
                shown.put("servicesNotOnRight", origins.servicesNotOnRight);
                shown.put("packagesNotOnRight", origins.packagesNotOnRight);
                shown.put("elsewhere", origins.elsewhere);
            }
            shown.put("differences", differences);
            return shown;
        });
        add("POST", "/api/clients/{client}/configuration/file", Permission.CONFIGURATION_RULES.getPath(), "Configuration > a kept file > Edit", "Saves the kept (imported) copy of the file at path as a new version (its History keeps each): content (all of it), or old and new (old there exactly once, replaced by new). Nothing on the client changes until it's pushed", request -> {
            com.delcyon.capo.configuration.ConfigurationService configuration = server.getConfigurationService();
            String path = request.text("path", "");
            String content = request.text("content", null);
            if (content == null)
            {
                byte[] now = configuration.getImportedFile(request.client(), path);
                if (now == null)
                {
                    throw new IllegalArgumentException(path + " isn't imported for " + request.client() + ": import it first");
                }
                content = configuration.replaceOnce(new String(now, java.nio.charset.StandardCharsets.UTF_8), request.text("old", ""), request.text("new", ""));
            }
            configuration.saveImportedFile(request.client(), path, content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "Saved " + path + " for " + request.client() + " (" + content.length() + " characters) as a new version - push it to put it on the client";
        });
        add("GET", "/api/configuration/library/versions", ANY_USER, "Configuration > Library > a file > History", "A library file's versions, oldest first: each one's version (pass it to configuration/library/file as version=), when, size, md5, and whether it's the current one: name (e.g. selinux/wazuh_control.te)", request -> server.getConfigurationService().libraryVersions(request.text("name", "")));
        add("GET", "/api/configuration/library/file", ANY_USER, "Configuration > Library > a file", "A library file's text: name (e.g. etc/postfix/main.cf@el6); version= (from configuration/library/versions) for an earlier one", request -> {
            String version = request.text("version", "");
            byte[] content = version.isBlank() ? server.getConfigurationService().getLibraryFile(request.text("name", "")) : server.getConfigurationService().getLibraryFileVersion(request.text("name", ""), version);
            if (content == null)
            {
                throw new IllegalArgumentException("No library file " + request.text("name", "") + (version.isBlank() ? "" : " version " + version));
            }
            return Map.of("name", request.text("name", ""), "text", new String(content, java.nio.charset.StandardCharsets.UTF_8));
        });
        add("POST", "/api/configuration/library/file", ANY_USER, "Configuration > Library > a file > Edit", "Saves a library file as a new version (needs the library permission): name, and content (all of it) or old and new (old there exactly once). Clients get it when their copy rules push it", request -> {
            com.delcyon.capo.configuration.ConfigurationService configuration = server.getConfigurationService();
            String name = request.text("name", "");
            String content = request.text("content", null);
            if (content == null)
            {
                byte[] now = configuration.getLibraryFile(name);
                if (now == null)
                {
                    throw new IllegalArgumentException("No library file " + name + ": give its content to make it");
                }
                content = configuration.replaceOnce(new String(now, java.nio.charset.StandardCharsets.UTF_8), request.text("old", ""), request.text("new", ""));
            }
            configuration.saveLibraryFile(name, content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "Saved library file " + name + " (" + content.length() + " characters) as a new version";
        });
        add("POST", "/api/configuration/library/file/delete", ANY_USER, "Configuration > Library > a file > Delete", "Deletes a library file and its versions (needs the library permission): name. Refused while a copy rule uses it", request -> {
            String name = request.text("name", "");
            if (server.getConfigurationService().getLibraryFile(name) == null)
            {
                throw new IllegalArgumentException("No library file " + name);
            }
            server.getConfigurationService().deleteLibraryFile(name);
            return "Deleted library file " + name;
        });
        //---- the vault: secrets set, never read back
        add("GET", "/api/vault", ANY_USER, "Admin > Vault", "The vault's entries: name, kind (grub-password, ssh-keys, secret), account (ssh-keys), who set it and when, and a fingerprint - never a value. Tasks use one as @@vault:name@@", request -> {
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (com.delcyon.capo.security.VaultService.Entry entry : server.getVaultService().list())
            {
                Map<String, Object> one = new java.util.LinkedHashMap<String, Object>();
                one.put("name", entry.name());
                one.put("kind", entry.kind());
                one.put("account", entry.account());
                one.put("by", entry.by());
                one.put("at", entry.at());
                one.put("fingerprint", entry.fingerprint());
                one.put("description", entry.description());
                shown.add(one);
            }
            return shown;
        });
        add("POST", "/api/vault/{entry}", ANY_USER, "Admin > Vault > Set", "Sets or replaces an entry (needs Library > Vault): kind (grub-password: value is the password, kept only as GRUB's hash; ssh-keys: value is authorized_keys lines, for account; secret), value, account, description. Nothing gives the value back", request -> {
            com.delcyon.capo.security.VaultService.Entry entry = server.getVaultService().set(request.path.get("entry"), request.text("kind", "secret"), request.text("account", ""), request.text("value", ""), request.text("description", ""), request.by());
            return "Set " + entry.name() + " (" + entry.kind() + (entry.account().isEmpty() ? "" : " for " + entry.account()) + "), fingerprint " + entry.fingerprint();
        });
        add("POST", "/api/vault/{entry}/delete", ANY_USER, "Admin > Vault > Take out", "Takes an entry out of the vault (needs Library > Vault)", request -> {
            server.getVaultService().remove(request.path.get("entry"), request.by());
            return "Took " + request.path.get("entry") + " out of the vault";
        });

        //---- values: what @@NAME@@ placeholders are filled in with
        add("GET", "/api/clients/{client}/settings", Permission.VIEW.getPath(), "a client's Settings tab", "Every value its placeholders are filled in with, in the order they apply: name, value, from (the machine, everyone, tag <name>, the client) and overridden (a later one replaces it)", request -> {
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (com.delcyon.capo.configuration.ConfigurationService.ValueSource source : server.getConfigurationService().valueSources(request.client()))
            {
                shown.add(Map.of("name", source.name(), "value", source.value(), "from", source.from(), "overridden", source.overridden()));
            }
            return shown;
        });
        add("POST", "/api/clients/{client}/settings", ANY_USER, "Settings > Save", "Sets its own values (needs Copy rules on it): values, an object of name: value; an empty value takes one out", request -> {
            List<String> done = new java.util.ArrayList<String>();
            for (Map.Entry<String, String> entry : request.map("values").entrySet())
            {
                server.getConfigurationService().setValue("client", request.client(), entry.getKey(), entry.getValue());
                done.add(entry.getKey() + (entry.getValue().isEmpty() ? " taken out" : " = " + entry.getValue()));
            }
            return "Set for " + request.client() + ": " + String.join(", ", done);
        });
        add("GET", "/api/configuration/values", ANY_USER, "Configuration > Values", "The values set for everyone (scope=all, the default) or a tag (scope=tag&name=gal-net)", request -> server.getConfigurationService().valuesOf(request.text("scope", "all"), request.text("name", "")));
        add("POST", "/api/configuration/values", ANY_USER, "Configuration > Values > Save", "Sets values for everyone (scope=all) or a tag (scope=tag, name) - needs Library > Configuration: values, an object of name: value; an empty value takes one out", request -> {
            String scope = request.text("scope", "all");
            if (scope.equals("client"))
            {
                throw new IllegalArgumentException("A client's values are set at /api/clients/<client>/settings");
            }
            for (Map.Entry<String, String> entry : request.map("values").entrySet())
            {
                server.getConfigurationService().setValue(scope, request.text("name", ""), entry.getKey(), entry.getValue());
            }
            return server.getConfigurationService().valuesOf(scope, request.text("name", ""));
        });
        add("POST", "/api/clients/{client}/configuration/import", Permission.CONFIGURATION_RULES.getPath(), "Files > Import", "Imports the file at path from it: kept for it alone and managed there from then on", request -> {
            String path = request.text("path", "");
            return "Imported " + path + " from " + request.client() + " to " + server.getConfigurationService().importForClient(request.client(), path).getResourceURI().getResourceURIString();
        });

        //---- configuration policies: files and packages for the clients each applies to
        add("GET", "/api/configuration/policies", ANY_USER, "Configuration > Policies", "Every configuration policy: whom it applies to, its priority, schedule (every, minutes) and update mode, its files (rules) and packages", request -> {
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (com.delcyon.capo.configuration.ConfigurationService.Policy policy : server.getConfigurationService().getPolicies())
            {
                shown.add(policyMap(policy));
            }
            return shown;
        });
        add("GET", "/api/configuration/policies/{policy}", ANY_USER, "Configuration > Policies > a policy", "One configuration policy, with its files and packages", request -> policyMap(server.getConfigurationService().getPolicy(request.path.get("policy"))));
        add("POST", "/api/configuration/policies/{policy}", ANY_USER, "Configuration > Policies > Save", "Makes or changes a policy (needs Copy rules on each client it applies to, before and after; Library > Configuration for one that applies to none): all (true/false), tags, clients (comma-separated), priority, every (minutes between its clients' configuration checks; empty for none of its own), update (manual, keep-client-changes, server-wins; empty for the default), description. What isn't given is kept", request -> {
            com.delcyon.capo.configuration.ConfigurationService configuration = server.getConfigurationService();
            com.delcyon.capo.configuration.ConfigurationService.Policy policy;
            try
            {
                policy = configuration.getPolicy(request.path.get("policy"));
            }
            catch (IllegalArgumentException none)
            {
                policy = new com.delcyon.capo.configuration.ConfigurationService.Policy();
                policy.name = request.path.get("policy");
            }
            policy.all = request.flag("all", policy.all);
            if (request.text("tags", null) != null)
            {
                policy.tags.clear();
                policy.tags.addAll(request.list("tags"));
            }
            if (request.text("clients", null) != null)
            {
                policy.clients.clear();
                policy.clients.addAll(request.list("clients"));
            }
            String priority = request.text("priority", "");
            if (priority.isBlank() == false)
            {
                policy.priority = Integer.parseInt(priority.trim());
            }
            String every = request.text("every", null);
            if (every != null)
            {
                policy.every = every.isBlank() ? null : Integer.valueOf(every.trim());
            }
            policy.update = request.text("update", policy.update).trim();
            policy.description = request.text("description", policy.description);
            configuration.savePolicy(policy);
            return policyMap(configuration.getPolicy(policy.name));
        });
        add("POST", "/api/configuration/policies/{policy}/delete", ANY_USER, "Configuration > Policies > Delete", "Deletes a policy with its rules and packages (needs Copy rules on each client it applies to) (library files stay; nothing on any client changes)", request -> {
            server.getConfigurationService().deletePolicy(request.path.get("policy"));
            return "deleted policy " + request.path.get("policy");
        });
        add("POST", "/api/configuration/policies/{policy}/rules/{rule}", ANY_USER, "Configuration > Policies > a file (copy rule)", "Puts a copy rule in the policy, for its clients (needs Copy rules on each): file (the library file, already saved), path (where it goes on them), owner, group, mode, update (its own mode; empty for the policy's), after (a task run after each push of it). A client's own policy, client-<id>, is made if need be. remove=true takes the rule out (the file on the clients stays). Nothing is pushed", request -> {
            com.delcyon.capo.configuration.ConfigurationService configuration = server.getConfigurationService();
            if (request.flag("remove", false))
            {
                configuration.deleteRule(request.path.get("rule"));
                return "took rule " + request.path.get("rule") + " out";
            }
            String policyName = request.path.get("policy");
            com.delcyon.capo.configuration.ConfigurationService.Policy policy;
            try
            {
                policy = configuration.getPolicy(policyName);
            }
            catch (IllegalArgumentException none)
            {
                policy = null;
            }
            com.delcyon.capo.configuration.ConfigurationService.Rule rule = new com.delcyon.capo.configuration.ConfigurationService.Rule();
            rule.name = request.path.get("rule");
            rule.policy = policyName;
            if (policy != null)
            {
                rule.all = policy.all;
                rule.tags.addAll(policy.tags);
                rule.clients.addAll(policy.clients);
            }
            else if (policyName.startsWith("client-"))
            {
                rule.clients.add(policyName.substring("client-".length()));
            }
            else
            {
                throw new IllegalArgumentException("There's no configuration policy " + policyName);
            }
            rule.file = request.text("file", "");
            rule.path = request.text("path", "");
            rule.owner = request.text("owner", "");
            rule.group = request.text("group", "");
            rule.mode = request.text("mode", "");
            rule.update = request.text("update", "");
            rule.after = request.text("after", "");
            configuration.saveRule(rule);
            return policyMap(configuration.getPolicy(policyName));
        });
        add("POST", "/api/configuration/policies/{policy}/selinux", ANY_USER, "Configuration > Policies > SELinux", "Says in the policy what SELinux should be (needs Copy rules on each client it applies to): kind (selinux, boolean or module), name (the boolean or module), value (enforcing/permissive/disabled, on/off, installed/removed), update (its own mode; empty for the policy's). A client's own policy, client-<id>, is made if need be. remove=true takes it out. Nothing on any client changes", request -> {
            com.delcyon.capo.configuration.ConfigurationService configuration = server.getConfigurationService();
            String kind = request.text("kind", "");
            if (request.flag("remove", false))
            {
                configuration.removeSelinux(request.path.get("policy"), kind, request.text("name", ""));
                return "took " + kind + " " + request.text("name", "") + " out of " + request.path.get("policy");
            }
            com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted wanted = new com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted(kind, request.text("name", ""), request.text("value", ""));
            wanted.update = request.text("update", "");
            configuration.saveSelinux(request.path.get("policy"), List.of(wanted));
            return "put " + kind + " " + wanted.name + " " + wanted.value + " in " + request.path.get("policy");
        });
        add("POST", "/api/configuration/policies/{policy}/packages/{package}", ANY_USER, "Configuration > Policies > a package", "Puts a package in the policy (needs Copy rules on each client it applies to): state (installed or absent, default installed), version (empty for any), update (its own mode; empty for the policy's). A client's own policy, client-<id>, is made if need be. remove=true takes it out", request -> {
            com.delcyon.capo.configuration.ConfigurationService configuration = server.getConfigurationService();
            if (request.flag("remove", false))
            {
                configuration.removePackage(request.path.get("policy"), request.path.get("package"));
                return "took " + request.path.get("package") + " out of " + request.path.get("policy");
            }
            com.delcyon.capo.configuration.ConfigurationService.PackageWanted wanted = new com.delcyon.capo.configuration.ConfigurationService.PackageWanted();
            wanted.name = request.path.get("package");
            wanted.state = request.text("state", com.delcyon.capo.configuration.ConfigurationService.PackageWanted.INSTALLED).trim();
            wanted.version = request.text("version", "").trim();
            wanted.update = request.text("update", "").trim();
            configuration.savePackage(request.path.get("policy"), wanted);
            return policyMap(configuration.getPolicy(request.path.get("policy")));
        });
        add("POST", "/api/configuration/policies/{policy}/services/{service}", ANY_USER, "Configuration > Policies > a service", "Says in the policy whether a service is enabled (needs Copy rules on each client it applies to): enabled (true or false, default true), running (true or false; left out: not said), update (its own mode; empty for the policy's). A client's own policy, client-<id>, is made if need be. remove=true takes it out", request -> {
            com.delcyon.capo.configuration.ConfigurationService configuration = server.getConfigurationService();
            if (request.flag("remove", false))
            {
                configuration.removeService(request.path.get("policy"), request.path.get("service"));
                return "took " + request.path.get("service") + " out of " + request.path.get("policy");
            }
            com.delcyon.capo.configuration.ConfigurationService.ServiceWanted wanted = new com.delcyon.capo.configuration.ConfigurationService.ServiceWanted(request.path.get("service"), request.flag("enabled", true));
            wanted.running = request.text("running", "").isBlank() ? null : Boolean.valueOf(request.flag("running", true));
            wanted.update = request.text("update", "").trim();
            configuration.saveServices(request.path.get("policy"), java.util.List.of(wanted));
            return policyMap(configuration.getPolicy(request.path.get("policy")));
        });
        add("GET", "/api/clients/{client}/selinux/interfaces", Permission.VIEW.getPath(), "a client's SELinux tab > Trace > Find a macro", "The reference policy's interfaces (macros) on it (selinux-policy-devel) whose name or summary has every word asked (words=bind ports): each one's name, summary and params; with name=, that one as it's written (definition)", request -> request.text("name", "").isBlank() ? server.getSelinuxService().searchInterfaces(request.client(), request.text("words", "")) : Map.of("definition", server.getSelinuxService().interfaceDefinition(request.client(), request.text("name", ""))));
        add("GET", "/api/clients/{client}/selinux/trace", Permission.VIEW.getPath(), "a client's SELinux tab > Trace", "How a service (unit=wazuh-agent) or the processes in a domain (domain=wazuh_control_t) got the domain they run in, from systemd on: steps (each process, its domain, how it got there, its denials, what's wrong), the commands its domains' denials show, problems, permissive domains, and the modules said to be for them. since: started (the service's last start, the default), installed (its domain's module), today or boot; the trace's since says which it is, earlierKinds how many kinds before it aren't shown", request -> server.getSelinuxService().trace(request.client(), request.text("unit", ""), request.text("domain", ""), request.text("since", "started")));
        add("GET", "/api/clients/{client}/selinux/vocabulary", Permission.VIEW.getPath(), "Library > a module > Read the machine's policy", "The words its loaded policy has for writing a module (setools on it; read once, again after a change through capo or with fresh=true): types, attributes (each with how many types it covers), classes (each with every permission, its common's included), booleans (on/off) and roles; with find=words, only the types and attributes with every word (attributes first), at most limit (default 50)", request -> {
            com.delcyon.capo.resources.PolicyVocabulary vocabulary = server.getSelinuxService().vocabulary(request.client(), request.flag("fresh", false));
            Map<String, Object> shown = new java.util.LinkedHashMap<String, Object>();
            shown.put("read", vocabulary.read);
            if (request.text("find", "").isBlank() == false)
            {
                List<Map<String, Object>> found = new java.util.ArrayList<Map<String, Object>>();
                for (String name : vocabulary.find(request.text("find", ""), Integer.parseInt(request.text("limit", "50"))))
                {
                    Map<String, Object> one = new java.util.LinkedHashMap<String, Object>();
                    one.put("name", name);
                    one.put("attribute", vocabulary.attributes.containsKey(name));
                    if (vocabulary.attributes.containsKey(name))
                    {
                        one.put("types", vocabulary.attributes.get(name));
                    }
                    found.add(one);
                }
                shown.put("found", found);
                return shown;
            }
            shown.put("types", vocabulary.types);
            shown.put("attributes", vocabulary.attributes);
            shown.put("classes", vocabulary.classes);
            shown.put("booleans", vocabulary.booleans);
            shown.put("roles", vocabulary.roles);
            return shown;
        });
        add("GET", "/api/selinux/library", ANY_USER, "a client's SELinux tab > Library", "The SELinux library's modules: name, version", request -> {
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (com.delcyon.capo.resources.SelinuxService.LibraryModule module : server.getSelinuxService().library())
            {
                shown.add(Map.of("name", module.name, "version", module.version));
            }
            return shown;
        });
        add("POST", "/api/clients/{client}/selinux/library/import", Permission.VIEW.getPath(), "a client's SELinux tab > Library > Import from the machine", "Reads .te files on it into the library (with a .if and .fc beside each): path, one .te (/root/mymodule.te) or a directory of them (/root) - each one's result. Needs the library's Configuration permission; nothing on the machine changes", request -> server.getSelinuxService().importToLibrary(request.client(), request.text("path", "")));
        add("GET", "/api/clients/{client}/selinux/modules", Permission.VIEW.getPath(), "a client's SELinux tab > Modules", "Its installed policy modules (semodule -l): name, priority (100 the distribution's, 400 added locally), kind, enabled, installed (ms, when known), local; local=true for only those added on the machine", request -> {
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (com.delcyon.capo.resources.SelinuxService.Module module : server.getSelinuxService().modules(request.client()))
            {
                if (request.flag("local", false) && module.isLocal() == false)
                {
                    continue;
                }
                Map<String, Object> one = new LinkedHashMap<String, Object>();
                one.put("name", module.name);
                one.put("priority", module.priority);
                one.put("kind", module.kind);
                one.put("enabled", module.enabled);
                one.put("installed", module.installed);
                one.put("local", module.isLocal());
                shown.add(one);
            }
            return shown;
        });
        add("GET", "/api/selinux/library/{module}", ANY_USER, "a client's SELinux tab > Library > a module", "A library module by what it says: version, style, its .te/.if/.fc text, statements (each removable .te line: line from 0, kind - allow, type, typeattribute, attribute, permissive, role, call, other - text, and for a rule source/target/class/permissions), labels (each .fc line: line, pattern, kind, type), declared, required and permissive types. With client=, problems: what doesn't fit that client's policy (reads its policy words)", request -> {
            com.delcyon.capo.resources.SelinuxService.LibraryModule library = server.getSelinuxService().libraryModule(request.path.get("module"));
            if (library == null)
            {
                throw new IllegalArgumentException("There's no " + request.path.get("module") + " in the library");
            }
            com.delcyon.capo.resources.PolicyModule module = new com.delcyon.capo.resources.PolicyModule(library.name, library.source, library.fileContexts);
            Map<String, Object> shown = describeModule(module);
            shown.put("interfaceSource", library.interfaceSource);
            if (request.text("client", "").isBlank() == false)
            {
                String client = clientNamed(request.text("client", ""));
                List<com.delcyon.capo.resources.SelinuxService.Interface> interfaces = server.getSelinuxService().knownInterfaces(client);
                shown.put("problems", module.check(server.getSelinuxService().vocabulary(client, false), interfaces == null ? null : new java.util.HashSet<String>(interfaces.stream().map(one -> one.name).toList())));
            }
            return shown;
        });
        add("POST", "/api/selinux/library/{module}", ANY_USER, "a module's workspace > Save to library", "Saves a module in the library from its text - te (its .te, whose module line names it {module}), and if, fc (left out or blank: none) - as a new version, or as a new module (needs the library's Configuration permission). Nothing is installed", request -> {
            com.delcyon.capo.resources.SelinuxService.LibraryModule saved = server.getSelinuxService().saveToLibrary(request.path.get("module"), request.text("te", ""), request.text("if", ""), request.text("fc", ""));
            return saved.name + " " + saved.version + " (" + saved.file() + ")";
        });
        add("POST", "/api/selinux/library/{module}/change", ANY_USER, "a client's SELinux tab > Library > a module (by what it says)", "Changes a library module by what it says, and shows it: types [{name, kind: plain|file|log|domain|exec|port}], rules [{source, target, class, permissions[], onAttribute}], calls [\"name(args)\"], labels [{pattern, kind: \"\"|--|-d, type, newType}], permissive [domains], removeTe [.te lines from 0], removeFc [.fc lines], dropPermissions {line: [permissions]}. Answers te, fc, diff (each file's), notes, and problems (with client=: what doesn't fit its policy). build=true (with client=) builds it there, nothing installed (needs Change SELinux there): exit, output, errors by line. save=true saves it in the library as a new version (needs the library's Configuration permission; the version goes up one). Nothing is installed", request -> {
            com.delcyon.capo.resources.SelinuxService selinux = server.getSelinuxService();
            com.delcyon.capo.resources.SelinuxService.LibraryModule library = selinux.libraryModule(request.path.get("module"));
            if (library == null)
            {
                throw new IllegalArgumentException("There's no " + request.path.get("module") + " in the library");
            }
            com.delcyon.capo.resources.PolicyModule module = new com.delcyon.capo.resources.PolicyModule(library.name, library.source, library.fileContexts);
            com.delcyon.capo.resources.PolicyModule.Change change = changeFrom(request.body);
            change.bump = false;
            com.delcyon.capo.resources.PolicyModule.Changed changed = module.apply(change);
            com.delcyon.capo.resources.PolicyModule after = new com.delcyon.capo.resources.PolicyModule(library.name, changed.te, changed.fc);
            Map<String, Object> shown = new java.util.LinkedHashMap<String, Object>();
            shown.put("te", changed.te);
            shown.put("fc", changed.fc);
            shown.put("diff", Map.of("te", module.diff(library.source, changed.te, 2), "fc", module.diff(library.fileContexts == null ? "" : library.fileContexts, changed.fc, 2)));
            shown.put("notes", changed.notes);
            String client = request.text("client", "").isBlank() ? null : clientNamed(request.text("client", ""));
            if (client != null)
            {
                List<com.delcyon.capo.resources.SelinuxService.Interface> interfaces = selinux.knownInterfaces(client);
                shown.put("problems", after.check(selinux.vocabulary(client, false), interfaces == null ? null : new java.util.HashSet<String>(interfaces.stream().map(one -> one.name).toList())));
                if (request.flag("build", false))
                {
                    com.delcyon.capo.resources.SelinuxService.Changed built = selinux.buildModule(client, library.name, changed.te, library.interfaceSource, changed.fc, false);
                    shown.put("build", Map.of("exit", built.exit, "output", built.output, "errors", after.buildErrors(built.output)));
                }
            }
            if (request.flag("save", false))
            {
                com.delcyon.capo.resources.SelinuxService.LibraryModule saved = selinux.saveToLibrary(library.name, changed.te, library.interfaceSource, changed.fc);
                shown.put("saved", saved.name + " " + saved.version + " (" + saved.file() + ")");
            }
            return shown;
        });
        add("POST", "/api/clients/{client}/selinux/denials/count", Permission.VIEW.getPath(), "Status > SELinux column (counted with its checks)", "Counts its SELinux denials now, since its last count (the last day, the first time), by domain and class, and records them for the status pages - only reads the machine; gives its status", request -> server.getClientStatusService().countDenialsNow(request.client()));
        add("GET", "/api/clients/{client}/selinux/denials", Permission.VIEW.getPath(), "a client's SELinux tab > Denials", "What SELinux denied (ausearch), the same denial grouped, newest first: since (boot, recent, today - the default -, yesterday, this-week, this-month), after (ms: only what was denied then or later), domain (its source type) and command to narrow it. Each: command, source, target, targetClass, permissions, path, permissive, count, last", request -> {
            String domain = request.text("domain", "");
            String command = request.text("command", "");
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (com.delcyon.capo.resources.SelinuxService.Denial denial : server.getSelinuxService().denials(request.client(), request.text("since", "today"), Long.parseLong(request.text("after", "0"))))
            {
                if ((domain.isEmpty() || denial.source.equals(domain)) && (command.isEmpty() || denial.command.equals(command)))
                {
                    Map<String, Object> one = new java.util.LinkedHashMap<String, Object>();
                    one.put("command", denial.command);
                    one.put("source", denial.source);
                    one.put("target", denial.target);
                    one.put("targetClass", denial.targetClass);
                    one.put("permissions", denial.permissions);
                    one.put("path", denial.path);
                    one.put("permissive", denial.permissive);
                    one.put("count", denial.count);
                    one.put("last", denial.last);
                    shown.add(one);
                }
            }
            return shown;
        });
        add("GET", "/api/clients/{client}/selinux/advice", Permission.VIEW.getPath(), "a client's SELinux tab > Trace, Narrower ways", "Narrower ways than an allow rule each for what a domain was denied: domain (required), since and after as for denials, module (a library module's name: what a choice would take out of it). From the library's advice (selinux/_advice.xml) and the machine (a program with a domain of its own). suggestions: id, title, why, from (advice or program), domain, commands, kinds, times, choices [{label, breadth - tighter, as-asked or wider -, grants, lines, replaced}], covers (the denials); uncovered: the denials none covers", request -> {
            String domain = request.text("domain", "");
            if (domain.matches("[A-Za-z0-9_]+") == false)
            {
                throw new IllegalArgumentException("Say the domain: domain=wazuh_control_t");
            }
            com.delcyon.capo.resources.SelinuxService selinux = server.getSelinuxService();
            List<com.delcyon.capo.resources.SelinuxService.Denial> denials = selinux.denials(request.client(), request.text("since", "today"), Long.parseLong(request.text("after", "0"))).stream().filter(denial -> denial.source.equals(domain)).toList();
            String moduleName = request.text("module", "");
            com.delcyon.capo.resources.PolicyModule module = null;
            if (moduleName.isEmpty() == false)
            {
                com.delcyon.capo.resources.SelinuxService.LibraryModule library = selinux.libraryModule(moduleName);
                module = library == null ? null : new com.delcyon.capo.resources.PolicyModule(library.name, library.source, library.fileContexts == null ? "" : library.fileContexts);
            }
            com.delcyon.capo.resources.SelinuxAdvice.Advice advice = selinux.advise(request.client(), denials, module);
            Map<String, Object> shown = new java.util.LinkedHashMap<String, Object>();
            List<Map<String, Object>> suggestions = new java.util.ArrayList<Map<String, Object>>();
            for (com.delcyon.capo.resources.SelinuxAdvice.Suggestion suggestion : advice.suggestions)
            {
                Map<String, Object> one = new java.util.LinkedHashMap<String, Object>();
                one.put("id", suggestion.id);
                one.put("title", suggestion.title);
                one.put("why", suggestion.why);
                one.put("from", suggestion.from);
                one.put("domain", suggestion.domain);
                one.put("commands", suggestion.commands());
                one.put("kinds", suggestion.covers.size());
                one.put("times", suggestion.times());
                List<Map<String, Object>> choices = new java.util.ArrayList<Map<String, Object>>();
                for (com.delcyon.capo.resources.SelinuxAdvice.Choice choice : suggestion.choices)
                {
                    Map<String, Object> written = new java.util.LinkedHashMap<String, Object>();
                    written.put("label", choice.label);
                    written.put("breadth", choice.breadth);
                    written.put("grants", choice.grants);
                    written.put("lines", choice.lines);
                    written.put("replaced", choice.replaced);
                    choices.add(written);
                }
                one.put("choices", choices);
                one.put("covers", suggestion.covers.stream().map(denial -> denial.describe() + (denial.command.isEmpty() ? "" : " - " + denial.command) + (denial.path.isEmpty() ? "" : " " + denial.path)).toList());
                suggestions.add(one);
            }
            shown.put("suggestions", suggestions);
            shown.put("uncovered", advice.uncovered.stream().map(denial -> denial.describe() + (denial.command.isEmpty() ? "" : " - " + denial.command) + (denial.path.isEmpty() ? "" : " " + denial.path)).toList());
            return shown;
        });
        add("GET", "/api/clients/{client}/selinux/modules/{module}/compare", Permission.VIEW.getPath(), "a module's workspace > Compare with installed", "The library's module built on the client (nothing installed) and turned into CIL as semodule -i would, compared with what's installed there (semodule -E): state (same, different, not-installed, build-failed, not-in-library), version, onlyInstalled and onlyLibrary (CIL lines), output (a failed build's). Kept as its last comparison", request -> server.getSelinuxService().compare(request.client(), request.path.get("module")));
        add("GET", "/api/clients/{client}/selinux/modules/{module}/installs", Permission.VIEW.getPath(), "a module's workspace > History", "Its installs and removals on the client through capo, newest first: what, version, hash, at, by", request -> server.getSelinuxService().installs(request.client(), request.path.get("module")));
        add("POST", "/api/clients/{client}/selinux/modules/{module}/install", Permission.SELINUX_CHANGE.getPath(), "a module's workspace > Install", "Builds the library's module on the client and installs it (semodule -i, then restorecon on what its .fc labels): exit and output. Logged in its installs", request -> {
            com.delcyon.capo.resources.SelinuxService.Changed changed = server.getSelinuxService().installFromLibrary(request.client(), request.path.get("module"));
            return Map.of("exit", changed.exit, "output", changed.output);
        });
        add("POST", "/api/clients/{client}/selinux/modules/{module}/restart", Permission.VIEW.getPath(), "a module's workspace > Restart its services", "Restarts each service the library's module is for (its Runs as) on the client, one by one (needs the services' permission there): each one's result. Then trace them (selinux/trace?unit=) for what's denied since they started", request -> server.getSelinuxService().restartServices(request.client(), request.path.get("module"), server.getServicesService()));
        add("GET", "/api/selinux/library/{module}/services", ANY_USER, "a module's workspace > Runs as", "The services the library's module is for", request -> server.getSelinuxService().moduleServices(request.path.get("module")));
        add("POST", "/api/selinux/library/{module}/services", ANY_USER, "a module's workspace > Runs as", "Says which services the library's module is for (services: a list; needs the library's Configuration permission) - saved beside it as a new version; the module isn't changed", request -> {
            server.getSelinuxService().setModuleServices(request.path.get("module"), request.list("services"));
            return server.getSelinuxService().moduleServices(request.path.get("module"));
        });
        add("GET", "/api/selinux/library/{module}/history", ANY_USER, "a module's workspace > History", "The library module's versions, newest first: version (its module line's), repositoryVersion (give it as version= for that one), at, by (where capo logged the save), what (current). With version=, that version: its te, if and fc as they were then", request -> {
            if (request.text("version", "").isBlank())
            {
                return server.getSelinuxService().history(request.path.get("module"));
            }
            com.delcyon.capo.resources.SelinuxService.LibraryModule then = server.getSelinuxService().libraryModuleAt(request.path.get("module"), request.text("version", ""));
            Map<String, Object> shown = new java.util.LinkedHashMap<String, Object>();
            shown.put("version", then.version);
            shown.put("te", then.source);
            shown.put("if", then.interfaceSource);
            shown.put("fc", then.fileContexts);
            return shown;
        });
        add("GET", "/api/selinux/library/{module}/where", ANY_USER, "a module's workspace > Where it's installed", "The clients you may see it's on: installed (as their modules were last listed), installedAt, libraryVersion (capo installed the library's version), comparison (its last compare there)", request -> server.getSelinuxService().placements(request.path.get("module"), server.getReleaseService().listVisibleClients()));
        add("POST", "/api/clients/{client}/selinux/restorecon", Permission.SELINUX_CHANGE.getPath(), "a client's SELinux tab > Trace > Put the label right", "Puts the label of the file at path back as the policy says (restorecon -v): exit and output", request -> {
            com.delcyon.capo.resources.SelinuxService.Changed changed = server.getSelinuxService().restorecon(request.client(), request.text("path", ""));
            return Map.of("exit", changed.exit, "output", changed.output);
        });
        add("GET", "/api/clients/{client}/configuration/left-behind", Permission.VIEW.getPath(), "Configuration > Files > Left behind", "Files capo put on it that no policy manages there any more: path, how capo first had it (origin: made, replaced - with the backup kept of what was there -, found, imported), its old rule and after task, and what cleaning it up does (suggested: restore, remove, keep, or \"\" to choose)", request -> {
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (ConfigurationService.LeftBehind left : server.getConfigurationService().leftBehind(request.client()))
            {
                Map<String, Object> one = new java.util.LinkedHashMap<String, Object>();
                one.put("path", left.synced.path);
                one.put("origin", left.synced.origin);
                one.put("backup", left.synced.backup);
                one.put("rule", left.synced.rule);
                one.put("policy", left.synced.policy);
                one.put("after", left.synced.after);
                one.put("suggested", left.suggested);
                shown.add(one);
            }
            return shown;
        });
        add("POST", "/api/clients/{client}/configuration/clean-up", Permission.CONFIGURATION_PUSH.getPath(), "Configuration > Files > Left behind > Clean up", "Cleans up the file at path left behind on it: action restore (what was there before capo put back), remove (into its backups), keep (left, no longer tracked), or left out for what it suggests; only while it's the file capo wrote", request -> server.getConfigurationService().cleanUp(request.client(), request.text("path", ""), request.text("action", "")));
        add("GET", "/api/clients/{client}/configuration/policies", Permission.VIEW.getPath(), "a client's Configuration tab > Policies", "The configuration policies it's in, most closely aimed (then highest priority) first; its own, client-<id>, always", request -> {
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (com.delcyon.capo.configuration.ConfigurationService.Policy policy : server.getConfigurationService().policiesFor(request.client()))
            {
                shown.add(policyMap(policy));
            }
            return shown;
        });
        add("GET", "/api/clients/{client}/configuration/packages", Permission.VIEW.getPath(), "a client's Configuration tab > Packages", "The packages its policies say it should have (or not), each beside what its last package list says: in place or not, from which policy, its mode, and what it beat or fights with", request -> {
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (com.delcyon.capo.configuration.ConfigurationService.PackageStatus status : server.getConfigurationService().packageStatus(request.client()))
            {
                Map<String, Object> one = new java.util.LinkedHashMap<String, Object>();
                one.put("package", status.applied.wanted.name);
                one.put("wanted", status.applied.wanted.describe());
                one.put("policy", status.applied.wanted.policy);
                one.put("installed", status.installed);
                one.put("inPlace", status.inPlace);
                one.put("update", status.update.value);
                one.put("overrides", status.applied.overridden.stream().map(other -> other.describe() + " (policy " + other.policy + ")").toList());
                one.put("conflicts", status.applied.tied.stream().map(other -> other.describe() + " (policy " + other.policy + ")").toList());
                if (status.problem.isEmpty() == false)
                {
                    one.put("problem", status.problem);
                }
                shown.add(one);
            }
            return shown;
        });
        add("POST", "/api/clients/{client}/configuration/packages/apply", Permission.PACKAGES_CHANGE.getPath(), "Configuration > Packages > Install / remove", "Installs or removes its packages that aren't as its policies say (packages: these names; all of them if left out), as one change; follow it with GET .../packages/job", request -> {
            List<String> names = request.list("packages");
            com.delcyon.capo.resources.PackageService.PackageJob job = server.getConfigurationService().applyPackages(request.client(), names.isEmpty() ? null : names);
            return job == null ? "nothing to change on " + request.client() : "changing " + request.client() + "'s packages: " + String.join(", ", job.plan.changes().keySet());
        });

        add("GET", "/api/clients/{client}/configuration/selinux", Permission.VIEW.getPath(), "Configuration > SELinux", "What its policies say its SELinux should be (mode, booleans, modules), each beside how it is: read now (live=true) or as last read; so or not, why it can't be applied, from which policy, its mode", request -> {
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (com.delcyon.capo.resources.SelinuxService.SettingStatus status : server.getSelinuxService().policyStatus(request.client(), request.flag("live", false)))
            {
                Map<String, Object> one = new java.util.LinkedHashMap<String, Object>();
                one.put("setting", status.applied.wanted.label());
                one.put("wanted", status.applied.wanted.describe());
                one.put("policy", status.applied.wanted.policy);
                one.put("now", status.now);
                one.put("inPlace", status.inPlace);
                one.put("problem", status.problem);
                one.put("update", status.update.value);
                one.put("read", status.read);
                shown.add(one);
            }
            return shown;
        });
        add("GET", "/api/clients/{client}/configuration/services", Permission.VIEW.getPath(), "a client's Configuration tab > Services", "The services its policies say should be enabled or disabled, each beside how it is now: so or not, from which policy, its mode, and what it beat or fights with", request -> {
            List<Map<String, Object>> shown = new java.util.ArrayList<Map<String, Object>>();
            for (com.delcyon.capo.configuration.ConfigurationService.ServiceStatus status : server.getConfigurationService().serviceStatus(request.client()))
            {
                Map<String, Object> one = new java.util.LinkedHashMap<String, Object>();
                one.put("service", status.applied.wanted.name);
                one.put("wanted", status.applied.wanted.describe());
                one.put("policy", status.applied.wanted.policy);
                one.put("now", status.now);
                one.put("active", status.active);
                one.put("inPlace", status.inPlace);
                one.put("held", status.hold == null ? "" : status.hold.describe());
                one.put("update", status.update.value);
                one.put("overrides", status.applied.overridden.stream().map(other -> other.describe() + " (policy " + other.policy + ")").toList());
                one.put("conflicts", status.applied.tied.stream().map(other -> other.describe() + " (policy " + other.policy + ")").toList());
                if (status.problem.isEmpty() == false)
                {
                    one.put("problem", status.problem);
                }
                shown.add(one);
            }
            return shown;
        });
        add("POST", "/api/clients/{client}/configuration/services/apply", Permission.SERVICES_CONTROL.getPath(), "Configuration > Services > Apply", "Enables or disables its services that aren't as its policies say (services: these names; all of them if left out): what was done to each", request -> {
            List<String> names = request.list("services");
            return server.getConfigurationService().applyServices(request.client(), names.isEmpty() ? null : names);
        });
        add("POST", "/api/clients/{client}/configuration/services/import", Permission.CONFIGURATION_RULES.getPath(), "Services > Import services", "Into its own policy: whether each of its services is enabled now - those a policy already says, or a shared policy says otherwise, left as they are", request -> server.getConfigurationService().importServices(request.client()));

        //---- servers/compliance
        add("GET", "/api/compliance/tests/{test}", ANY_USER, "the tree's compliance/tests", "A library test's file, as it's kept", request -> server.getConformanceService().text(true, request.path.get("test")));
        add("POST", "/api/compliance/tests/{test}", Permission.LIBRARY_COMPLIANCE.getPath(), "the tree's compliance/tests > edit", "Saves a library test (content), new or as a new version: the schema has to accept it, or nothing changes", request -> {
            server.getConformanceService().save(true, request.path.get("test"), request.text("content", ""));
            return "saved compliance/tests/" + request.path.get("test") + ".xml";
        });
        add("GET", "/api/compliance/policies/{policy}", ANY_USER, "the tree's compliance/policies", "A library policy's file, as it's kept", request -> server.getConformanceService().text(false, request.path.get("policy")));
        add("POST", "/api/compliance/policies/{policy}", Permission.LIBRARY_COMPLIANCE.getPath(), "the tree's compliance/policies > edit", "Saves a library policy (content), new or as a new version: the schema has to accept it, or nothing changes", request -> {
            server.getConformanceService().save(false, request.path.get("policy"), request.text("content", ""));
            return "saved compliance/policies/" + request.path.get("policy") + ".xml";
        });
        add("POST", "/api/clients/{client}/compliance/policies/{policy}", Permission.COMPLIANCE_ASSIGN.getPath(), "Compliance > Assign a policy", "Gives it the policy (assign=false takes it away)", request -> server.getConformanceService().assign(request.path.get("policy"), request.client(), request.flag("assign", true)));
        add("POST", "/api/clients/{client}/compliance/tests/{test}", Permission.COMPLIANCE_ASSIGN.getPath(), "Compliance > Add a test", "Gives it the test (add=false takes it away); a JSON object values, {\"MODULE\": \"wazuh_control\"}, gives its parameters values here", request -> request.flag("add", true) && request.body.has("values") && request.body.get("values").isJsonObject() ? server.getConformanceService().chooseTest(request.client(), request.path.get("test"), values(request)) : server.getConformanceService().chooseTest(request.client(), request.path.get("test"), request.flag("add", true)));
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
        add("POST", "/api/public/delete", Permission.LIBRARY_PUBLIC.getPath(), "the tree's public > Delete", "Removes a public file, or a folder and all in it: path", request -> {
            String path = request.text("path", "");
            server.getPublicFiles().delete(path);
            return "deleted public/" + path;
        });

        //---- library
        add("POST", "/api/tasks/{task}", Permission.LIBRARY_TASKS.getPath(), "Tasks > Workbench > New task", "Makes a new task in the library", request -> server.getTaskService().create(request.path.get("task")));
        add("GET", "/api/tasks/{task}/file", ANY_USER, "Tasks", "A library task's file, as it's kept", request -> server.getTaskService().text(request.path.get("task")));
        add("POST", "/api/tasks/{task}/file", Permission.LIBRARY_TASKS.getPath(), "Tasks > a task's file", "Saves a library task's whole file (content) as a new version: a <task> of that name that works, or nothing changes", request -> {
            server.getTaskService().save(request.path.get("task"), request.text("content", ""));
            return "saved tasks/" + request.path.get("task") + ".xml";
        });
        add("POST", "/api/tasks/{task}/shipped", Permission.LIBRARY_TASKS.getPath(), "Tasks > a task's file", "Puts a task capo ships back as this release ships it, as a new version - how a changed shipped task reaches a server that already has it", request -> {
            server.getTaskService().putBackAsShipped(request.path.get("task"));
            return "tasks/" + request.path.get("task") + ".xml is as shipped";
        });

        //---- releases
        add("POST", "/api/releases/{release}/publish", Permission.RELEASES_PUBLISH.getPath(), "Releases > Publish", "Publishes this server's build as the release", request -> {
            server.getReleaseService().publish(request.path.get("release"));
            return "published " + request.path.get("release");
        });
        add("POST", "/api/releases/{release}/default", Permission.RELEASES_ASSIGN.getPath(), "Releases > Set as default", "Makes it the default release", request -> {
            server.getReleaseService().setAssignments(request.path.get("release"), server.getReleaseService().getTagReleases());
            return "the default is " + request.path.get("release");
        });

        //---- tickets
        add("GET", "/api/tickets", Permission.TICKETS_VIEW.getPath(), "the tree's tickets", "Searches tickets: q (words, \"a phrase\", field:value - state, priority, assigned, client, tag, by, id), state (active - new, open or waiting; the default -, all, or one state), client (with its tags'), tag (with its clients'), assigned (a user, or me: them or a role of theirs)", request -> {
            com.delcyon.capo.tickets.TicketService.Query query = new com.delcyon.capo.tickets.TicketService.Query();
            query.text = request.text("q", "");
            query.state = request.text("state", com.delcyon.capo.tickets.TicketService.ACTIVE);
            query.client = request.text("client", "");
            query.withItsTags = query.client.isEmpty() == false;
            query.tag = request.text("tag", "");
            query.withItsClients = query.tag.isEmpty() == false;
            String assigned = request.text("assigned", "");
            query.assignedTo = assigned.equals("me") ? request.user : assigned;
            return server.getTicketService().search(query);
        });
        add("GET", "/api/tickets/{ticket}", Permission.TICKETS_VIEW.getPath(), "Tickets > a ticket", "A ticket and its history", request -> {
            com.delcyon.capo.tickets.TicketService.Ticket ticket = server.getTicketService().get(request.path.get("ticket"));
            if (ticket == null)
            {
                throw new IllegalArgumentException("There's no ticket " + request.path.get("ticket"));
            }
            return ticket;
        });
        add("POST", "/api/tickets", Permission.TICKETS_CHANGE.getPath(), "Tickets > New ticket", "Opens a ticket: description (its first line or sentence is the title, unless title is given), title, priority (low, normal, high, urgent), client, about (on it: a path, service, package), tag, user, role, page (the capo page it's about, as /clients/capo.client.4?tab=Services&item=fwupd)", request -> {
            com.delcyon.capo.tickets.TicketService.Ticket ticket = new com.delcyon.capo.tickets.TicketService.Ticket();
            ticket.title = request.text("title", "");
            ticket.description = request.text("description", "");
            ticket.priority = request.text("priority", "normal");
            ticket.client = request.text("client", "");
            ticket.about = request.text("about", "");
            ticket.tag = request.text("tag", "");
            ticket.assignedUser = request.text("user", "");
            ticket.assignedRole = request.text("role", "");
            ticket.page = request.text("page", "");
            return server.getTicketService().open(ticket, request.user);
        });
        add("POST", "/api/tickets/batch", Permission.TICKETS_CHANGE.getPath(), "Tickets > check several > Change the checked", "Changes several tickets (ids) at once - any of state, priority, user, role (each given is set on all, \"\" for none; one not given stays each one's), comment - each change in each one's history; a bad ticket or value changes none", request -> {
            com.delcyon.capo.tickets.TicketService.Change change = new com.delcyon.capo.tickets.TicketService.Change();
            change.state = request.text("state", null);
            change.priority = request.text("priority", null);
            change.user = request.text("user", null);
            change.role = request.text("role", null);
            change.comment = request.text("comment", "");
            return server.getTicketService().batch(request.list("ids"), change, request.user);
        });
        add("POST", "/api/tickets/{ticket}/comment", Permission.TICKETS_CHANGE.getPath(), "Tickets > a ticket > Comment", "Comments on it: text", request -> server.getTicketService().comment(request.path.get("ticket"), request.text("text", ""), request.user));
        add("POST", "/api/tickets/{ticket}/state", Permission.TICKETS_CHANGE.getPath(), "Tickets > a ticket > Change state", "Moves it to state (new, open, waiting, resolved, closed), with a note", request -> server.getTicketService().setState(request.path.get("ticket"), request.text("state", ""), request.text("note", ""), request.user));
        add("POST", "/api/tickets/{ticket}/assign", Permission.TICKETS_CHANGE.getPath(), "Tickets > a ticket > Reassign", "Assigns it to user and/or role (neither: no one), with a note", request -> server.getTicketService().assign(request.path.get("ticket"), request.text("user", ""), request.text("role", ""), request.text("note", ""), request.user));
        add("POST", "/api/tickets/{ticket}/edit", Permission.TICKETS_CHANGE.getPath(), "Tickets > a ticket > Edit", "Changes its title, description, priority, client, about or tag (those given; the rest stay)", request -> {
            com.delcyon.capo.tickets.TicketService.Ticket ticket = server.getTicketService().get(request.path.get("ticket"));
            if (ticket == null)
            {
                throw new IllegalArgumentException("There's no ticket " + request.path.get("ticket"));
            }
            com.delcyon.capo.tickets.TicketService.Ticket changed = new com.delcyon.capo.tickets.TicketService.Ticket();
            changed.title = request.text("title", ticket.title);
            changed.description = request.text("description", ticket.description);
            changed.priority = request.text("priority", ticket.priority);
            changed.client = request.text("client", ticket.client);
            changed.about = request.text("about", ticket.about);
            changed.tag = request.text("tag", ticket.tag);
            return server.getTicketService().edit(request.path.get("ticket"), changed, request.user);
        });
    }

    /** a configuration policy as the API shows it */
    private Map<String, Object> comparePolicyMap(com.delcyon.capo.compare.ComparePolicy policy)
    {
        Map<String, Object> shown = new LinkedHashMap<String, Object>();
        shown.put("name", policy.getName());
        shown.put("left", policy.left);
        shown.put("right", policy.right);
        shown.put("paths", policy.paths);
        shown.put("source", policy.source);
        shown.put("rollUp", policy.rollUp);
        shown.put("decisions", policy.decisions.stream().map(this::comparePolicyDecision).toList());
        shown.put("directories", policy.directories);
        return shown;
    }

    private Map<String, Object> comparePolicyDecision(com.delcyon.capo.compare.ComparePolicy.Decision decision)
    {
        Map<String, Object> one = new LinkedHashMap<String, Object>();
        one.put("mark", decision.mark().word());
        one.put("path", decision.path());
        if (decision.only().isEmpty() == false)
        {
            one.put("only", String.join(" ", decision.only()));
        }
        one.put("note", decision.note());
        one.put("by", decision.by());
        one.put("when", decision.when());
        return one;
    }

    private Map<String, Object> policyMap(com.delcyon.capo.configuration.ConfigurationService.Policy policy)
    {
        Map<String, Object> shown = new java.util.LinkedHashMap<String, Object>();
        shown.put("name", policy.name);
        shown.put("appliesTo", policy.appliesTo());
        shown.put("all", policy.all);
        shown.put("tags", policy.tags);
        shown.put("clients", policy.clients);
        shown.put("priority", policy.priority);
        shown.put("every", policy.every);
        shown.put("update", policy.update);
        shown.put("description", policy.description);
        List<Map<String, String>> files = new java.util.ArrayList<Map<String, String>>();
        for (com.delcyon.capo.configuration.ConfigurationService.Rule rule : policy.rules)
        {
            Map<String, String> file = new java.util.LinkedHashMap<String, String>();
            file.put("rule", rule.name);
            file.put("path", rule.path);
            file.put("file", rule.file);
            file.put("ownership", rule.ownership());
            file.put("update", rule.update);
            file.put("after", rule.after);
            files.add(file);
        }
        shown.put("files", files);
        List<Map<String, String>> packages = new java.util.ArrayList<Map<String, String>>();
        for (com.delcyon.capo.configuration.ConfigurationService.PackageWanted wanted : policy.packages)
        {
            Map<String, String> one = new java.util.LinkedHashMap<String, String>();
            one.put("package", wanted.name);
            one.put("state", wanted.state);
            one.put("version", wanted.version);
            one.put("update", wanted.update);
            packages.add(one);
        }
        shown.put("packages", packages);
        List<Map<String, String>> services = new java.util.ArrayList<Map<String, String>>();
        for (com.delcyon.capo.configuration.ConfigurationService.ServiceWanted wanted : policy.services)
        {
            Map<String, String> one = new java.util.LinkedHashMap<String, String>();
            one.put("service", wanted.name);
            one.put("enabled", wanted.enabled + "");
            one.put("running", wanted.running == null ? "" : wanted.running + "");
            one.put("update", wanted.update);
            services.add(one);
        }
        shown.put("services", services);
        List<Map<String, String>> selinux = new java.util.ArrayList<Map<String, String>>();
        for (com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted wanted : policy.selinux)
        {
            Map<String, String> one = new java.util.LinkedHashMap<String, String>();
            one.put("kind", wanted.kind);
            one.put("name", wanted.name);
            one.put("value", wanted.value);
            one.put("update", wanted.update);
            selinux.add(one);
        }
        shown.put("selinux", selinux);
        return shown;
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

    /** a client by its ID, or by its hostname (graylog.admin): one of the clients this caller may see, and only one */
    private String clientNamed(String asked) throws Exception
    {
        if (asked.startsWith("capo.client."))
        {
            return asked;
        }
        List<String> named = new ArrayList<String>();
        for (String clientID : server.getReleaseService().listVisibleClients())
        {
            if (asked.equalsIgnoreCase(server.getReleaseService().getHostname(clientID)))
            {
                named.add(clientID);
            }
        }
        if (named.size() > 1)
        {
            throw new IllegalArgumentException(asked + " is the hostname of " + String.join(", ", named) + " - say which by its client ID");
        }
        return named.isEmpty() ? asked : named.get(0);
    }

    /** checks the call's node for whoever's acting, then does it */
    public Object call(Call call, Request request) throws Exception
    {
        //{client} may be its hostname (graylog.admin)
        if (request.path.get("client") != null)
        {
            request.path.put("client", clientNamed(request.path.get("client")));
        }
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

    /** a call's values object: parameter name -> value */
    private Map<String, String> values(Request request)
    {
        Map<String, String> values = new LinkedHashMap<String, String>();
        request.body.getAsJsonObject("values").entrySet().forEach(entry -> values.put(entry.getKey(), entry.getValue().isJsonNull() ? "" : entry.getValue().getAsString()));
        return values;
    }

    /** a policy module by what it says, as the API shows it */
    private Map<String, Object> describeModule(com.delcyon.capo.resources.PolicyModule module)
    {
        Map<String, Object> shown = new java.util.LinkedHashMap<String, Object>();
        shown.put("name", module.name);
        shown.put("version", module.version());
        shown.put("referenceStyle", module.referenceStyle);
        shown.put("te", module.te);
        shown.put("fc", module.fc);
        List<Map<String, Object>> statements = new java.util.ArrayList<Map<String, Object>>();
        for (com.delcyon.capo.resources.PolicyModule.Statement statement : module.statements())
        {
            Map<String, Object> one = new java.util.LinkedHashMap<String, Object>();
            one.put("line", statement.line);
            one.put("kind", statement.kind);
            one.put("text", statement.text);
            if (statement.allow != null)
            {
                one.put("source", statement.allow.source);
                one.put("target", statement.allow.target);
                one.put("class", statement.allow.targetClass);
                one.put("permissions", statement.allow.permissions);
            }
            if (statement.called != null)
            {
                one.put("called", statement.called);
            }
            statements.add(one);
        }
        shown.put("statements", statements);
        List<Map<String, Object>> labels = new java.util.ArrayList<Map<String, Object>>();
        String[] fcLines = module.fc.split("\n", -1);
        for (int line : module.removableFc())
        {
            com.delcyon.capo.resources.PolicyModule one = new com.delcyon.capo.resources.PolicyModule(module.name, "", fcLines[line]);
            if (one.contexts.isEmpty() == false)
            {
                labels.add(Map.of("line", line, "pattern", one.contexts.get(0).pattern, "kind", one.contexts.get(0).kind, "type", one.contexts.get(0).type));
            }
        }
        shown.put("labels", labels);
        shown.put("declared", module.declaredTypes);
        shown.put("required", module.requiredTypes);
        shown.put("permissive", module.permissive);
        return shown;
    }

    /** a change to a module from a call's JSON */
    private com.delcyon.capo.resources.PolicyModule.Change changeFrom(com.google.gson.JsonObject body)
    {
        com.delcyon.capo.resources.PolicyModule.Change change = new com.delcyon.capo.resources.PolicyModule.Change();
        for (com.google.gson.JsonElement element : array(body, "types"))
        {
            com.google.gson.JsonObject one = element.getAsJsonObject();
            change.types.add(new com.delcyon.capo.resources.PolicyModule.TypeDeclaration(field(one, "name"), one.has("kind") ? field(one, "kind") : "plain"));
        }
        for (com.google.gson.JsonElement element : array(body, "rules"))
        {
            com.google.gson.JsonObject one = element.getAsJsonObject();
            List<String> permissions = new java.util.ArrayList<String>();
            array(one, "permissions").forEach(permission -> permissions.add(permission.getAsString()));
            com.delcyon.capo.resources.PolicyModule.Allow rule = new com.delcyon.capo.resources.PolicyModule.Allow(field(one, "source"), field(one, "target"), field(one, "class"), permissions);
            rule.onAttribute = one.has("onAttribute") && one.get("onAttribute").getAsBoolean();
            change.rules.add(rule);
        }
        array(body, "calls").forEach(call -> change.calls.add(call.getAsString()));
        array(body, "permissive").forEach(domain -> change.permissive.add(domain.getAsString()));
        for (com.google.gson.JsonElement element : array(body, "labels"))
        {
            com.google.gson.JsonObject one = element.getAsJsonObject();
            change.labels.add(new com.delcyon.capo.resources.PolicyModule.FileContext(field(one, "pattern"), one.has("kind") ? field(one, "kind") : "", field(one, "type"), one.has("newType") && one.get("newType").getAsBoolean()));
        }
        array(body, "removeTe").forEach(line -> change.removeTe.add(line.getAsInt()));
        array(body, "removeFc").forEach(line -> change.removeFc.add(line.getAsInt()));
        if (body.has("dropPermissions") && body.get("dropPermissions").isJsonObject())
        {
            for (Map.Entry<String, com.google.gson.JsonElement> drop : body.getAsJsonObject("dropPermissions").entrySet())
            {
                java.util.Set<String> permissions = new java.util.TreeSet<String>();
                drop.getValue().getAsJsonArray().forEach(permission -> permissions.add(permission.getAsString()));
                change.dropPermissions.put(Integer.parseInt(drop.getKey()), permissions);
            }
        }
        if (change.isEmpty())
        {
            throw new IllegalArgumentException("Nothing to change: give types, rules, calls, labels, permissive, removeTe, removeFc or dropPermissions");
        }
        return change;
    }

    private com.google.gson.JsonArray array(com.google.gson.JsonObject object, String name)
    {
        return object.has(name) && object.get(name).isJsonArray() ? object.getAsJsonArray(name) : new com.google.gson.JsonArray();
    }

    private String field(com.google.gson.JsonObject object, String name)
    {
        if (object.has(name) == false || object.get(name).isJsonNull())
        {
            throw new IllegalArgumentException("Missing " + name + " in " + object);
        }
        return object.get(name).getAsString();
    }
}
