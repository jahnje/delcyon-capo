package com.delcyon.capo.controller.elements;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientPolicy;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;

/**
 * The machine's services, with systemd (systemctl) or SysV init (its scripts, service and chkconfig):
 * <pre>&lt;client:services action="list"/&gt;</pre> answers manager="systemd|sysv" and a content child (base64): a line a
 * service - name, enabled (enabled, disabled, static, masked, indirect...), active (active, inactive, failed...), sub
 * (running, exited, dead...), since (ms, 0 when it isn't running or can't say) and description, tab separated.
 * <pre>&lt;client:services action="status" name="sshd"/&gt;</pre> answers exit and its status output as content.
 * <pre>&lt;client:services action="journal" name="graylog-server" since="3 hours ago" until="" lines="500" grep="leader"/&gt;</pre>
 * answers its journal (journalctl -u, systemd only): the last lines entries, from since to until, those matching grep.
 * Read-only, as status is. action="jvm": its java processes - heap and GC flags, memory and threads, and jcmd
 * GC.heap_info, jstat -gcutil and jcmd Thread.print (its threads' stacks) where a JDK has them - also read-only.
 * start, stop (with reset-failed when it's left failed), restart, reload, enable and disable (name) change it - only with the policy's services permission (on
 * when the policy leaves it out) - and answer exit, the output as content, and its enabled and active states after.
 * Listing and status only read, and are always allowed.
 */
@ControlElementProvider(name="services")
public class ServicesElement extends AbstractClientSideControl implements ClientSideControl, RunsCommands, SysvInit, JvmLook
{
    public enum Attributes
    {
        action, name, manager, exit, enabled, active, refused, error, since, until, lines, grep, priority
    }

    /** what changes a service: needs the services permission */
    public static final List<String> CHANGES = List.of("start", "stop", "restart", "reload", "enable", "disable");

    /** the most journal lines one look brings back */
    public static final int MOST_JOURNAL_LINES = 5000;
    /** how long one probe of a SysV script's status may take, seconds */
    private static final long STATUS_SECONDS = 10;
    /** how long a start, stop or restart may take, seconds (systemd's own default stop timeout is 90) */
    private static final long CHANGE_SECONDS = 180;
    /** where SysV init keeps its scripts: Debian's and others', then Red Hat's */
    private static final List<String> INIT_DIRECTORIES = List.of("/etc/init.d", "/etc/rc.d/init.d");
    /** what's in an init directory that isn't a service */
    private static final List<String> NOT_SERVICES = List.of("functions", "README", "halt", "killall", "single", "rc", "rcS", "rc.local", "skeleton", "netconsole");

    private static final String[] supportedNamespaces = {CapoApplication.CLIENT_NAMESPACE_URI};

    @Override
    public Attributes[] getAttributes()
    {
        return Attributes.values();
    }

    @Override
    public Attributes[] getRequiredAttributes()
    {
        return new Attributes[]{Attributes.action};
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Element processClientSideElement() throws Exception
    {
        Element servicesElement = getControlElementDeclaration();
        Element content = servicesElement.getOwnerDocument().createElement("content");
        try
        {
            String action = getAttributeValue(Attributes.action);
            servicesElement.setAttribute(Attributes.manager.toString(), systemd() ? "systemd" : "sysv");
            if ("list".equals(action))
            {
                content.setTextContent(encode(systemd() ? listSystemd() : listSysv()));
            }
            else
            {
                String name = getAttributeValue(Attributes.name);
                //the whole system's journal: name *
                boolean everything = "journal".equals(action) && "*".equals(name);
                if (everything == false && name == null || everything == false && name.matches("[A-Za-z0-9@][A-Za-z0-9@._:\\\\-]*") == false)
                {
                    throw new IllegalArgumentException("Not a service's name: " + name);
                }
                if ("status".equals(action) == false && "journal".equals(action) == false && "jvm".equals(action) == false && CHANGES.contains(action) == false)
                {
                    throw new IllegalArgumentException("No such action on a service: " + action);
                }
                ClientPolicy policy = ((CapoClient) CapoApplication.getApplication()).getPolicy();
                if (CHANGES.contains(action) && policy.isAllowed(ClientPolicy.Permission.services) == false)
                {
                    servicesElement.setAttribute(Attributes.refused.toString(), "this client's policy doesn't allow changing services - <services enabled=\"false\"/> in " + policy.getPolicyFile());
                }
                else if ("jvm".equals(action))
                {
                    servicesElement.setAttribute(Attributes.exit.toString(), "0");
                    content.setTextContent(encode(report(java.nio.file.Path.of("/proc"), processesOf(name))));
                }
                else
                {
                    Ran ran = systemd() ? actSystemd(action, name) : actSysv(action, name);
                    servicesElement.setAttribute(Attributes.exit.toString(), ran.exit + "");
                    content.setTextContent(encode(ran.output));
                    if (CHANGES.contains(action))
                    {
                        CapoApplication.logger.log(java.util.logging.Level.INFO, "Service " + name + ": " + action + " (the server asked), exit " + ran.exit);
                        String[] state = state(name);
                        servicesElement.setAttribute(Attributes.enabled.toString(), state[0]);
                        servicesElement.setAttribute(Attributes.active.toString(), state[1]);
                    }
                }
            }
        }
        catch (Exception exception)
        {
            servicesElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        //always one child element: the server treats an answer with none as no answer at all
        servicesElement.appendChild(content);
        return (Element) servicesElement.cloneNode(true);
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:services is used through OnDemandService, not in scripts");
    }

    /** journalctl for one unit: since, until (journalctl's own forms - "3 hours ago", "2026-12-29 05:00"), the last lines, grep */
    private List<String> journalCommand(String name)
    {
        String journalctl = new File("/usr/bin/journalctl").canExecute() ? "/usr/bin/journalctl" : "/bin/journalctl";
        List<String> command = new ArrayList<String>("*".equals(name) ? List.of(journalctl, "--no-pager", "-o", "short-iso") : List.of(journalctl, "-u", name, "--no-pager", "-o", "short-iso"));
        String priority = getAttributeValue(Attributes.priority);
        if (priority != null && priority.isBlank() == false)
        {
            if (priority.matches("emerg|alert|crit|err|warning|notice|info|debug|[0-7]") == false)
            {
                throw new IllegalArgumentException("Not a journal priority: " + priority);
            }
            command.add("--priority=" + priority);
        }
        String lines = getAttributeValue(Attributes.lines);
        int count = lines == null || lines.isBlank() ? 200 : Math.max(1, Math.min(MOST_JOURNAL_LINES, Integer.parseInt(lines.trim())));
        command.add("--lines=" + count);
        for (Attributes when : List.of(Attributes.since, Attributes.until))
        {
            String value = getAttributeValue(when);
            if (value != null && value.isBlank() == false)
            {
                if (value.matches("[@A-Za-z0-9 :.+\\-]+") == false)
                {
                    throw new IllegalArgumentException("Not a time journalctl takes: " + value);
                }
                command.add("--" + when + "=" + value.trim());
            }
        }
        String grep = getAttributeValue(Attributes.grep);
        if (grep != null && grep.isBlank() == false)
        {
            command.add("--grep=" + grep);
        }
        return command;
    }

    /** a service's processes: its unit's cgroup (systemd), else its main pid; SysV: its pid file */
    private List<Long> processesOf(String name) throws Exception
    {
        List<Long> pids = new ArrayList<Long>();
        if (systemd())
        {
            String group = lastLine(run(List.of(systemctl(), "show", "-p", "ControlGroup", "--value", name), STATUS_SECONDS).output).trim();
            java.nio.file.Path procs = java.nio.file.Path.of("/sys/fs/cgroup" + group, "cgroup.procs");
            if (group.isEmpty() == false && java.nio.file.Files.isReadable(procs))
            {
                for (String line : java.nio.file.Files.readAllLines(procs))
                {
                    if (line.isBlank() == false)
                    {
                        pids.add(Long.parseLong(line.trim()));
                    }
                }
            }
            if (pids.isEmpty())
            {
                String main = lastLine(run(List.of(systemctl(), "show", "-p", "MainPID", "--value", name), STATUS_SECONDS).output).trim();
                if (main.matches("[1-9][0-9]*"))
                {
                    pids.add(Long.parseLong(main));
                }
            }
        }
        else
        {
            for (String file : List.of("/var/run/" + name + ".pid", "/var/run/" + name + "/" + name + ".pid"))
            {
                java.nio.file.Path pidFile = java.nio.file.Path.of(file);
                if (java.nio.file.Files.isReadable(pidFile))
                {
                    pids.add(Long.parseLong(java.nio.file.Files.readString(pidFile).trim()));
                    break;
                }
            }
        }
        if (pids.isEmpty())
        {
            throw new IllegalStateException(name + " isn't running (no processes to look at)");
        }
        return pids;
    }

    // ===================================== systemd =====================================

    private String systemctl()
    {
        return new File("/usr/bin/systemctl").canExecute() ? "/usr/bin/systemctl" : "/bin/systemctl";
    }

    /** systemd is running when /run/systemd/system is there: an installed systemctl on a SysV machine can't answer */
    private boolean systemd()
    {
        return new File(systemctl()).canExecute() && new File("/run/systemd/system").isDirectory();
    }

    /**
     * every service and timer unit: its unit file's state, and (loaded ones) whether it's running, since when, and
     * what it is - a timer by its whole name (aidecheck.timer), a service without .service (sshd)
     */
    private String listSystemd() throws Exception
    {
        Map<String, String[]> services = new LinkedHashMap<String, String[]>();
        //name: enabled, active, sub, since, description
        for (String line : run(List.of(systemctl(), "list-unit-files", "--type=service,timer", "--no-legend", "--no-pager"), STATUS_SECONDS).output.split("\n"))
        {
            String[] fields = line.trim().split("\\s+");
            if (fields.length >= 2 && isUnit(fields[0]))
            {
                services.put(unit(fields[0]), new String[] { fields[1], "", "", "0", "" });
            }
        }
        for (String line : run(List.of(systemctl(), "list-units", "--type=service,timer", "--all", "--no-legend", "--no-pager", "--plain"), STATUS_SECONDS).output.split("\n"))
        {
            String[] fields = line.trim().split("\\s+", 5);
            if (fields.length >= 4 && isUnit(fields[0]))
            {
                String[] service = services.computeIfAbsent(unit(fields[0]), name -> new String[] { "", "", "", "0", "" });
                if ("not-found".equals(fields[1]) && service[0].isEmpty())
                {
                    service[0] = "not-found";
                }
                service[1] = fields[2];
                service[2] = fields[3];
                service[4] = fields.length > 4 ? fields[4] : "";
            }
        }
        //descriptions of those not loaded, and when the running ones started: one systemctl show for them all
        List<String> shown = new ArrayList<String>();
        for (String name : services.keySet())
        {
            if (name.endsWith("@") == false && name.endsWith("@.timer") == false)
            {
                shown.add(name.endsWith(".timer") ? name : name + ".service");
            }
        }
        if (shown.isEmpty() == false)
        {
            List<String> command = new ArrayList<String>(List.of(systemctl(), "show", "--no-pager", "--property=Id,Description,ActiveState,SubState,ActiveEnterTimestampMonotonic"));
            command.addAll(shown);
            long bootedMillis = bootedMillis();
            Map<String, String> properties = new LinkedHashMap<String, String>();
            for (String line : (run(command, STATUS_SECONDS * 3).output + "\n\n").split("\n"))
            {
                if (line.isBlank())
                {
                    String id = properties.getOrDefault("Id", "");
                    String[] service = services.get(unit(id));
                    if (service != null)
                    {
                        service[1] = properties.getOrDefault("ActiveState", service[1]);
                        service[2] = properties.getOrDefault("SubState", service[2]);
                        if (service[4].isEmpty())
                        {
                            service[4] = properties.getOrDefault("Description", "");
                        }
                        long monotonic = number(properties.getOrDefault("ActiveEnterTimestampMonotonic", "0"));
                        service[3] = monotonic > 0 && bootedMillis > 0 && "active".equals(service[1]) ? (bootedMillis + monotonic / 1000) + "" : "0";
                    }
                    properties.clear();
                    continue;
                }
                int equals = line.indexOf('=');
                if (equals > 0)
                {
                    properties.put(line.substring(0, equals), line.substring(equals + 1));
                }
            }
        }
        StringBuilder lines = new StringBuilder();
        for (Map.Entry<String, String[]> service : services.entrySet())
        {
            String[] fields = service.getValue();
            lines.append(String.join("\t", service.getKey(), fields[0], fields[1], fields[2], fields[3], fields[4].replace('\t', ' '))).append("\n");
        }
        return lines.toString();
    }

    /** a service or timer unit's name, as systemctl lists it */
    private boolean isUnit(String name)
    {
        return name.endsWith(".service") || name.endsWith(".timer");
    }

    /** sshd.service -> sshd; getty@.service -> getty@; aidecheck.timer stays aidecheck.timer */
    private String unit(String name)
    {
        return name.endsWith(".service") ? name.substring(0, name.length() - ".service".length()) : name;
    }

    private Ran actSystemd(String action, String name) throws Exception
    {
        if ("journal".equals(action))
        {
            return run(journalCommand(name), CHANGE_SECONDS);
        }
        if ("status".equals(action))
        {
            return run(List.of(systemctl(), "status", "--no-pager", "--full", "--lines=40", name), STATUS_SECONDS);
        }
        Ran ran = run(List.of(systemctl(), action, name), CHANGE_SECONDS);
        //stopped, it isn't left failed: systemd keeps a failed unit (one whose unit file is gone too) till it's reset
        if ("stop".equals(action) && "failed".equals(lastLine(run(List.of(systemctl(), "is-failed", name), STATUS_SECONDS).output).trim()))
        {
            Ran reset = run(List.of(systemctl(), "reset-failed", name), CHANGE_SECONDS);
            ran.output = ran.output + (ran.output.isEmpty() || ran.output.endsWith("\n") ? "" : "\n") + "systemctl reset-failed " + name + " (exit " + reset.exit + ")" + (reset.output.isBlank() ? "" : ": " + reset.output.strip());
            ran.exit = reset.exit == 0 ? ran.exit : reset.exit;
        }
        return ran;
    }

    // ===================================== SysV =====================================

    /** every init script: whether it starts at boot (chkconfig, else its rc links) and whether it's running (its status) */
    private String listSysv() throws Exception
    {
        Map<String, File> scripts = new java.util.TreeMap<String, File>();
        for (String directory : INIT_DIRECTORIES)
        {
            File[] files = new File(directory).listFiles();
            for (File file : files == null ? new File[0] : files)
            {
                String name = file.getName();
                if (file.isFile() && file.canExecute() && NOT_SERVICES.contains(name) == false && name.matches("[A-Za-z0-9@][A-Za-z0-9@._:-]*") && name.matches(".*\\.(rpmsave|rpmnew|rpmorig|dpkg-old|dpkg-new|bak|orig)") == false)
                {
                    scripts.putIfAbsent(name, file);
                }
            }
        }
        Map<String, Boolean> enabled = sysvEnabled();
        //each script's status at once: some take seconds
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try
        {
            Map<String, java.util.concurrent.Future<Ran>> statuses = new LinkedHashMap<String, java.util.concurrent.Future<Ran>>();
            for (Map.Entry<String, File> script : scripts.entrySet())
            {
                statuses.put(script.getKey(), pool.submit(() -> run(List.of(script.getValue().getPath(), "status"), STATUS_SECONDS)));
            }
            StringBuilder lines = new StringBuilder();
            for (Map.Entry<String, File> script : scripts.entrySet())
            {
                Ran status = statuses.get(script.getKey()).get();
                String active = sysvActive(status);
                String sub = active.equals("active") ? "running" : active.equals("inactive") ? "dead" : "";
                lines.append(String.join("\t", script.getKey(), enabled.getOrDefault(script.getKey(), false) ? "enabled" : "disabled", active, sub, "0", description(script.getValue()))).append("\n");
            }
            return lines.toString();
        }
        finally
        {
            pool.shutdownNow();
        }
    }

    /** which scripts start at boot: chkconfig --list's runlevel now (else any of 2 to 5); without chkconfig, its rc links */
    private Map<String, Boolean> sysvEnabled() throws Exception
    {
        Map<String, Boolean> enabled = new LinkedHashMap<String, Boolean>();
        String chkconfig = chkconfig();
        List<String> runlevels = runlevels();
        if (chkconfig != null)
        {
            for (String line : run(List.of(chkconfig, "--list"), STATUS_SECONDS).output.split("\n"))
            {
                String[] fields = line.trim().split("\\s+");
                if (fields.length >= 8 && fields[1].startsWith("0:"))
                {
                    boolean on = false;
                    for (int index = 1; index < fields.length; index++)
                    {
                        String[] level = fields[index].split(":");
                        on = on || (level.length == 2 && runlevels.contains(level[0]) && level[1].equals("on"));
                    }
                    enabled.put(fields[0], on);
                }
            }
            return enabled;
        }
        for (String runlevel : runlevels)
        {
            for (String directory : List.of("/etc/rc" + runlevel + ".d", "/etc/rc.d/rc" + runlevel + ".d"))
            {
                String[] links = new File(directory).list();
                for (String link : links == null ? new String[0] : links)
                {
                    if (link.matches("S\\d*.+"))
                    {
                        enabled.put(link.replaceFirst("^S\\d*", ""), true);
                    }
                }
            }
        }
        return enabled;
    }

    private String chkconfig()
    {
        for (String chkconfig : List.of("/sbin/chkconfig", "/usr/sbin/chkconfig"))
        {
            if (new File(chkconfig).canExecute())
            {
                return chkconfig;
            }
        }
        return null;
    }

    /** the runlevel it's in (runlevel's answer), else inittab's initdefault, else 2 to 5 */
    private List<String> runlevels() throws Exception
    {
        for (String runlevel : List.of("/sbin/runlevel", "/usr/sbin/runlevel"))
        {
            if (new File(runlevel).canExecute())
            {
                String[] fields = run(List.of(runlevel), STATUS_SECONDS).output.trim().split("\\s+");
                if (fields.length == 2 && fields[1].matches("[1-5]"))
                {
                    return List.of(fields[1]);
                }
            }
        }
        File inittab = new File("/etc/inittab");
        if (inittab.canRead())
        {
            for (String line : Files.readAllLines(inittab.toPath(), StandardCharsets.UTF_8))
            {
                String[] fields = line.trim().split(":");
                if (line.startsWith("#") == false && fields.length >= 3 && fields[2].equals("initdefault") && fields[1].matches("[1-5]"))
                {
                    return List.of(fields[1]);
                }
            }
        }
        return List.of("2", "3", "4", "5");
    }

    /** an init script's description: its LSB header's Short-Description, else chkconfig's description: line */
    private String description(File script)
    {
        try
        {
            String found = "";
            for (String line : Files.readAllLines(script.toPath(), StandardCharsets.ISO_8859_1))
            {
                if (line.startsWith("# Short-Description:"))
                {
                    return line.substring("# Short-Description:".length()).trim();
                }
                if (found.isEmpty() && line.startsWith("# description:"))
                {
                    found = line.substring("# description:".length()).replace("\\", "").trim();
                }
                if (line.startsWith("#") == false && line.isBlank() == false && line.startsWith("### ") == false)
                {
                    break;
                }
            }
            return found;
        }
        catch (Exception exception)
        {
            return "";
        }
    }

    private Ran actSysv(String action, String name) throws Exception
    {
        if ("journal".equals(action))
        {
            throw new IllegalStateException("no journal without systemd: its logs are files under /var/log (the Files tab tails and searches them)");
        }
        File script = null;
        for (String directory : INIT_DIRECTORIES)
        {
            File file = new File(directory, name);
            if (script == null && file.isFile() && file.canExecute())
            {
                script = file;
            }
        }
        if (script == null)
        {
            throw new IllegalArgumentException("There's no init script " + name);
        }
        if ("enable".equals(action) || "disable".equals(action))
        {
            String chkconfig = chkconfig();
            if (chkconfig != null)
            {
                return run(List.of(chkconfig, name, "enable".equals(action) ? "on" : "off"), STATUS_SECONDS);
            }
            for (String updateRcD : List.of("/usr/sbin/update-rc.d", "/sbin/update-rc.d"))
            {
                if (new File(updateRcD).canExecute())
                {
                    return run(List.of(updateRcD, name, action), STATUS_SECONDS);
                }
            }
            throw new IllegalStateException("neither chkconfig nor update-rc.d here to " + action + " it with");
        }
        return run(sysvCommand(action, name, serviceTool(), script), "status".equals(action) ? STATUS_SECONDS : CHANGE_SECONDS);
    }

    /** SysV's service command (Red Hat's /sbin/service, Debian's /usr/sbin/service), or null */
    private String serviceTool()
    {
        for (String service : List.of("/sbin/service", "/usr/sbin/service"))
        {
            if (new File(service).canExecute())
            {
                return service;
            }
        }
        return null;
    }

    /** a service's enabled and active states now */
    private String[] state(String name) throws Exception
    {
        if (systemd())
        {
            String enabled = lastLine(run(List.of(systemctl(), "is-enabled", name), STATUS_SECONDS).output);
            String active = lastLine(run(List.of(systemctl(), "is-active", name), STATUS_SECONDS).output);
            return new String[] { enabled.isEmpty() || enabled.contains(" ") ? "not-found" : enabled, active.isEmpty() ? "unknown" : active };
        }
        return new String[] { sysvEnabled().getOrDefault(name, false) ? "enabled" : "disabled", sysvActive(actSysv("status", name)) };
    }

    /**
     * active, inactive, failed or unknown, from an init script's status: LSB says 0 running, 3 stopped, 1 and 2 dead
     * with a pid or lock file left (failed) - but older scripts exit 1 for plain "not started", so 1 and 2 are failed
     * only when it says dead
     */
    private String sysvActive(Ran status)
    {
        if (status.timedOut)
        {
            return "unknown";
        }
        return switch (status.exit)
        {
            case 0 -> "active";
            case 3 -> "inactive";
            case 1, 2 -> status.output.toLowerCase().contains("dead") ? "failed" : "inactive";
            default -> status.output.toLowerCase().contains("stopped") || status.output.toLowerCase().contains("not running") ? "inactive" : "unknown";
        };
    }

    // ===================================== running things =====================================

    private String lastLine(String output)
    {
        String[] lines = output.trim().split("\n");
        return lines[lines.length - 1].trim();
    }

    /** when the machine booted, ms since 1970 (/proc/stat's btime); 0 where it can't say */
    private long bootedMillis()
    {
        try
        {
            for (String line : Files.readAllLines(java.nio.file.Path.of("/proc/stat")))
            {
                if (line.startsWith("btime "))
                {
                    return Long.parseLong(line.substring(6).trim()) * 1000;
                }
            }
        }
        catch (Exception exception)
        {
            //not Linux
        }
        return 0;
    }

    private long number(String text)
    {
        try
        {
            return Long.parseLong(text.trim());
        }
        catch (NumberFormatException exception)
        {
            return 0;
        }
    }

    private String encode(String text)
    {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
