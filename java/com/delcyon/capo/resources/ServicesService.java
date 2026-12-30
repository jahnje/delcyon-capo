package com.delcyon.capo.resources;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.w3c.dom.Element;

import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * A client's services (systemd units, or SysV init scripts): listed from the machine (client:services), the last list
 * kept under repo:/clients/&lt;id&gt;/services, and started, stopped, restarted, reloaded - or enabled and disabled, which
 * only its configuration policies do (ConfigurationService.applyServices).
 */
public class ServicesService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    public static final String SERVICES = "services";
    /** when its services were last imported into its own configuration policy */
    private static final String IMPORTED = "imported";
    /** how long listing them, or a status, may take */
    private static final long TIMEOUT = 2 * 60 * 1000L;
    /** how long a start, stop or restart may take (the client gives up on one after 180 seconds) */
    private static final long CHANGE_TIMEOUT = 4 * 60 * 1000L;

    private final OnDemandService onDemandService;

    public ServicesService(OnDemandService onDemandService)
    {
        this.onDemandService = onDemandService;
    }

    /** one service as listed */
    public static class ServiceState
    {
        public final String name;
        /** its unit file's state: enabled, disabled, static, masked, indirect, generated, not-found... (SysV: enabled or disabled) */
        public final String enabled;
        /** active, inactive, failed, activating... */
        public final String active;
        /** running, exited, dead... */
        public final String sub;
        /** when it started (ms), 0 when it isn't running or can't say */
        public final long since;
        public final String description;

        public ServiceState(String line)
        {
            String[] fields = line.split("\t", -1);
            if (fields.length < 6)
            {
                throw new IllegalArgumentException("Not a service line: " + line);
            }
            name = fields[0];
            enabled = fields[1];
            active = fields[2];
            sub = fields[3];
            long started = 0;
            try
            {
                started = Long.parseLong(fields[4].trim());
            }
            catch (NumberFormatException exception)
            {
                //can't say
            }
            since = started;
            description = fields[5];
        }

        /** started at boot */
        public boolean isEnabled()
        {
            return enabled.equals("enabled") || enabled.equals("enabled-runtime");
        }

        /** a policy can say whether it's enabled: it's enabled or disabled now (not static, masked, a template...) */
        public boolean isSwitchable()
        {
            return (enabled.equals("enabled") || enabled.equals("disabled")) && name.endsWith("@") == false && name.endsWith("@.timer") == false;
        }

        public boolean isRunning()
        {
            return active.equals("active");
        }

        public boolean isFailed()
        {
            return active.equals("failed");
        }

        /** failed, and meant to run: a disabled service that's failed (dead, a pid or lock file left - Stop clears it) isn't something down, nor one whose unit file is gone (removed while failed: systemd remembers it till it's reset) */
        public boolean isDown()
        {
            return isFailed() && enabled.equals("disabled") == false && enabled.equals("masked") == false && isGone() == false;
        }

        /** its unit file is gone: systemd lists it only because it remembers it (failed, till it's reset) */
        public boolean isGone()
        {
            return enabled.equals("not-found");
        }
    }

    /** a client's services as listed at one time */
    public static class ServiceList
    {
        public final String clientID;
        /** when it was listed: yyyyMMdd-HHmmss */
        public final String id;
        /** systemd or sysv */
        public final String manager;
        public final List<ServiceState> services;

        ServiceList(String clientID, String id, String manager, List<ServiceState> services)
        {
            this.clientID = clientID;
            this.id = id;
            this.manager = manager;
            this.services = services;
        }

        public Map<String, ServiceState> byName()
        {
            Map<String, ServiceState> byName = new LinkedHashMap<String, ServiceState>();
            for (ServiceState service : services)
            {
                byName.put(service.name, service);
            }
            return byName;
        }

        /** when it was listed, ms */
        public long time()
        {
            try
            {
                return new SimpleDateFormat("yyyyMMdd-HHmmss").parse(id).getTime();
            }
            catch (Exception exception)
            {
                return 0;
            }
        }
    }

    /** what a status or a change said: its exit, its output, and (a change) the service's states after */
    public static class Result
    {
        public final int exit;
        public final String output;
        public final String enabled;
        public final String active;

        Result(int exit, String output, String enabled, String active)
        {
            this.exit = exit;
            this.output = output;
            this.enabled = enabled;
            this.active = active;
        }
    }

    /** lists a client's services now, keeps the list, and returns it */
    public ServiceList list(String clientID) throws Exception
    {
        Element answer = onDemandService.ask(clientID, session -> session.services("list", null), TIMEOUT);
        String text = content(answer);
        String id = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        String manager = answer.getAttribute("manager");
        List<String> kept = kept(clientID);
        writeBytes(clientURI(clientID) + "/" + id + "." + manager + ".tsv", text.getBytes(StandardCharsets.UTF_8));
        for (String old : kept)
        {
            if (old.startsWith(id) == false)
            {
                delete(clientURI(clientID) + "/" + old);
            }
        }
        return new ServiceList(clientID, id, manager, parse(text));
    }

    /** the client's last list, or null if it's never been listed */
    public ServiceList latest(String clientID) throws Exception
    {
        List<String> kept = kept(clientID);
        if (kept.isEmpty())
        {
            return null;
        }
        String file = kept.get(kept.size() - 1);
        String[] parts = file.split("\\.");
        byte[] bytes = readBytes(clientURI(clientID) + "/" + file);
        return new ServiceList(clientID, parts[0], parts.length > 2 ? parts[1] : "", parse(bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8)));
    }

    /** the list now, when it's connected; else the last one kept (null when there's none) */
    public ServiceList latestOrList(String clientID) throws Exception
    {
        try
        {
            return list(clientID);
        }
        catch (Exception exception)
        {
            ServiceList latest = latest(clientID);
            if (latest == null)
            {
                throw exception;
            }
            return latest;
        }
    }

    /** a service's status: what systemctl status (or its script's status) says */
    public Result status(String clientID, String name) throws Exception
    {
        Element answer = onDemandService.ask(clientID, session -> session.services("status", name), TIMEOUT);
        return new Result(exit(answer), content(answer), "", "");
    }

    /**
     * A service's journal (systemd): its last lines entries from since to until (journalctl's forms: "3 hours ago",
     * "2026-12-29 05:00"; empty: not said), only those matching grep when it's said. Read-only.
     */
    public Result journal(String clientID, String name, String since, String until, int lines, String grep) throws Exception
    {
        return journal(clientID, name, since, until, lines, grep, "");
    }

    /** a journal look with a priority (warning: warnings and worse); name * is the whole system's journal */
    public Result journal(String clientID, String name, String since, String until, int lines, String grep, String priority) throws Exception
    {
        java.util.Map<String, String> more = new java.util.LinkedHashMap<String, String>();
        more.put("priority", priority == null ? "" : priority);
        more.put("since", since == null ? "" : since.trim());
        more.put("until", until == null ? "" : until.trim());
        more.put("lines", Math.max(1, Math.min(com.delcyon.capo.controller.elements.ServicesElement.MOST_JOURNAL_LINES, lines)) + "");
        more.put("grep", grep == null ? "" : grep);
        Element answer = onDemandService.ask(clientID, session -> session.services("journal", name, more), CHANGE_TIMEOUT);
        return new Result(exit(answer), content(answer), "", "");
    }

    /**
     * A look at a service's Java processes, read-only: heap and GC flags, memory and threads (/proc), and jcmd
     * GC.heap_info, jstat -gcutil and its threads' stacks (jcmd Thread.print) where a JDK has them
     */
    public Result jvm(String clientID, String name) throws Exception
    {
        Element answer = onDemandService.ask(clientID, session -> session.services("jvm", name), CHANGE_TIMEOUT);
        return new Result(exit(answer), content(answer), "", "");
    }

    /**
     * start, stop, restart or reload a service - or enable or disable it, which only its configuration policies do.
     * Its list is read again after, so what's kept is how it is now.
     */
    public Result change(String clientID, String name, String action) throws Exception
    {
        return change(clientID, name, action, true);
    }

    /** relist false: several changed one after another are listed once, after the last */
    public Result change(String clientID, String name, String action, boolean relist) throws Exception
    {
        if (com.delcyon.capo.controller.elements.ServicesElement.CHANGES.contains(action) == false)
        {
            throw new IllegalArgumentException("Not a change to a service: " + action);
        }
        Element answer = onDemandService.ask(clientID, session -> session.services(action, name), CHANGE_TIMEOUT);
        Result result = new Result(exit(answer), content(answer), answer.getAttribute("enabled"), answer.getAttribute("active"));
        if (relist)
        {
            try
            {
                list(clientID);
            }
            catch (Exception exception)
            {
                //the change is done; the list is read next time
            }
        }
        return result;
    }

    /** when its services were last imported into its own configuration policy (ms), 0 when they never have been */
    public long importedAt(String clientID) throws Exception
    {
        byte[] bytes = readBytes(clientURI(clientID) + "/" + IMPORTED);
        try
        {
            return bytes == null ? 0 : Long.parseLong(new String(bytes, StandardCharsets.UTF_8).trim());
        }
        catch (NumberFormatException exception)
        {
            return 0;
        }
    }

    /** its services were imported into its own configuration policy just now */
    public void imported(String clientID) throws Exception
    {
        writeBytes(clientURI(clientID) + "/" + IMPORTED, (System.currentTimeMillis() + "").getBytes(StandardCharsets.UTF_8));
    }

    List<ServiceState> parse(String text)
    {
        List<ServiceState> services = new ArrayList<ServiceState>();
        for (String line : text.split("\n"))
        {
            if (line.isBlank() == false && line.split("\t", -1).length >= 6)
            {
                services.add(new ServiceState(line));
            }
        }
        services.sort(java.util.Comparator.comparing((ServiceState service) -> service.name, String.CASE_INSENSITIVE_ORDER));
        return services;
    }

    private String content(Element answer)
    {
        org.w3c.dom.Node content = answer.getElementsByTagName("content").item(0);
        return content == null ? "" : new String(Base64.getDecoder().decode(content.getTextContent().trim()), StandardCharsets.UTF_8);
    }

    private int exit(Element answer)
    {
        try
        {
            return Integer.parseInt(answer.getAttribute("exit"));
        }
        catch (NumberFormatException exception)
        {
            return -1;
        }
    }

    /** the lists kept, oldest first */
    private List<String> kept(String clientID) throws Exception
    {
        List<String> kept = new ArrayList<String>();
        for (String name : childNames(clientURI(clientID)))
        {
            if (name.endsWith(".tsv"))
            {
                kept.add(name);
            }
        }
        java.util.Collections.sort(kept);
        return kept;
    }

    private String clientURI(String clientID)
    {
        if (clientID == null || clientID.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a client id: " + clientID);
        }
        return "repo:/clients/" + clientID + "/" + SERVICES;
    }
}
