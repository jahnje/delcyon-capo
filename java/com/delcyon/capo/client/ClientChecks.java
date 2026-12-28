package com.delcyon.capo.client;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.w3c.dom.Element;

/**
 * A conformance test's checks, run on the client: each looks at the machine - a file, a package, a service, a process,
 * SELinux's mode, a boolean or a module, or a command's result - and says pass, fail or error, with what it saw. They only look: a check never changes
 * anything. What a check may look at is the client policy's to say: files it can read (or list, for a file's details),
 * packages when packages are allowed, services, processes and SELinux when on-demand requests are, and commands only when
 * commands are.
 * <p>
 * A check is an element with attributes; the result goes onto it: result="pass|fail|error", observed (what it saw)
 * and message (why it failed, or the error).
 */
public class ClientChecks
{
    /** the most of a file read to look for text in it */
    private static final int MAXIMUM_READ = 4 * 1024 * 1024;
    /** how long a probe (rpm, systemctl, ps) may take */
    private static final long PROBE_SECONDS = 60;
    private static final long DEFAULT_COMMAND_SECONDS = 30;
    private static final int OBSERVED_LENGTH = 500;

    private final ClientPolicy policy;

    public ClientChecks(ClientPolicy policy)
    {
        this.policy = policy;
    }

    /** runs one check, its result put on it */
    public void run(Element check)
    {
        try
        {
            switch (check.getLocalName() == null ? check.getNodeName() : check.getLocalName())
            {
                case "file":
                    file(check);
                    break;
                case "package":
                    packageCheck(check);
                    break;
                case "service":
                    service(check);
                    break;
                case "process":
                    process(check);
                    break;
                case "task":
                    task(check);
                    break;
                case "selinux":
                    selinux(check);
                    break;
                case "boolean":
                    seBoolean(check);
                    break;
                case "module":
                    module(check);
                    break;
                case "command":
                    error(check, "commands run here only as tasks - make it a task in the server's library and check that (a task check)");
                    break;
                default:
                    error(check, "this client doesn't know a " + check.getNodeName() + " check");
            }
        }
        catch (java.nio.file.AccessDeniedException exception)
        {
            error(check, "couldn't read " + exception.getFile() + ": permission denied - capo's client runs as " + System.getProperty("user.name"));
        }
        catch (java.nio.file.FileSystemException exception)
        {
            error(check, "couldn't read " + exception.getFile() + (exception.getReason() == null ? "" : ": " + exception.getReason()));
        }
        catch (Exception exception)
        {
            error(check, exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
    }

    // ===================================== files =====================================

    /** path; exists (default true), type, owner, group, mode, contains and lacks (regular expressions, by line) */
    private void file(Element check) throws IOException
    {
        File file = new File(check.getAttribute("path"));
        if (check.getAttribute("path").startsWith("/") == false)
        {
            error(check, "the path has to be absolute");
            return;
        }
        boolean readable = policy.canRead(file);
        File parent = file.getParentFile();
        if (readable == false && (parent == null || policy.canList(parent) == false))
        {
            error(check, "this client's policy doesn't let it look at " + file + " (never read)");
            return;
        }
        Path path = file.toPath();
        boolean wanted = flag(check, "exists", true);
        if (Files.exists(path) == false)
        {
            result(check, wanted == false, "not there", wanted ? "it isn't there" : "");
            return;
        }
        if (wanted == false)
        {
            result(check, false, "there", "it's there, and shouldn't be");
            return;
        }
        PosixFileAttributes attributes = Files.readAttributes(path, PosixFileAttributes.class);
        String type = attributes.isDirectory() ? "directory" : attributes.isRegularFile() ? "file" : attributes.isSymbolicLink() ? "link" : "other";
        String mode = mode(attributes);
        String observed = type + " " + attributes.owner().getName() + ":" + attributes.group().getName() + " " + mode;
        List<String> wrong = new ArrayList<String>();
        expect(wrong, check, "type", type);
        expect(wrong, check, "owner", attributes.owner().getName());
        expect(wrong, check, "group", attributes.group().getName());
        if (check.getAttribute("mode").isEmpty() == false && Integer.parseInt(check.getAttribute("mode"), 8) != Integer.parseInt(mode, 8))
        {
            wrong.add("mode is " + mode + ", not " + check.getAttribute("mode"));
        }
        if (check.getAttribute("contains").isEmpty() == false || check.getAttribute("lacks").isEmpty() == false)
        {
            if (readable == false)
            {
                error(check, "this client's policy doesn't let it read " + file + " (never read)");
                return;
            }
            if (attributes.isRegularFile() == false)
            {
                wrong.add("it isn't a file, to look in");
            }
            else
            {
                String text = read(path);
                if (check.getAttribute("contains").isEmpty() == false)
                {
                    String line = firstMatch(text, check.getAttribute("contains"));
                    if (line == null)
                    {
                        wrong.add("no line matches " + check.getAttribute("contains"));
                        observed += instead(text, check.getAttribute("contains"));
                    }
                    else
                    {
                        observed += "; has: " + line.trim();
                    }
                }
                if (check.getAttribute("lacks").isEmpty() == false)
                {
                    String line = firstMatch(text, check.getAttribute("lacks"));
                    if (line != null)
                    {
                        wrong.add("it has: " + line.trim());
                    }
                }
            }
        }
        result(check, wrong.isEmpty(), observed, String.join("; ", wrong));
    }

    private String read(Path path) throws IOException
    {
        byte[] bytes;
        try (java.io.InputStream inputStream = Files.newInputStream(path))
        {
            bytes = inputStream.readNBytes(MAXIMUM_READ);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** the first line a regular expression finds something in, or null */
    private String firstMatch(String text, String regex)
    {
        Pattern pattern = Pattern.compile(regex);
        for (String line : text.split("\n"))
        {
            if (pattern.matcher(line).find())
            {
                return line;
            }
        }
        return null;
    }

    /**
     * what a file has in place of the line it should: a short file's text, or the first line (not a comment) with the
     * setting the expression is after (the first name in it: SELINUX in ^\s*SELINUX=enforcing)
     */
    private String instead(String text, String regex)
    {
        if (text.strip().length() <= 60 && text.strip().contains("\n") == false)
        {
            return "; it reads: " + text.strip();
        }
        java.util.regex.Matcher name = Pattern.compile("^\\^?(?:\\\\s[*+])?([A-Za-z_][A-Za-z0-9_.-]{2,})").matcher(regex);
        if (name.find())
        {
            for (String line : text.split("\n"))
            {
                String trimmed = line.strip();
                if (trimmed.startsWith("#") == false && trimmed.startsWith(name.group(1)))
                {
                    return "; it has: " + trimmed;
                }
            }
        }
        return "";
    }

    private String mode(PosixFileAttributes attributes)
    {
        int mode = 0;
        for (PosixFilePermission permission : attributes.permissions())
        {
            mode |= 1 << (8 - permission.ordinal());
        }
        return String.format("%04o", mode);
    }

    // ===================================== packages =====================================

    /** name (a glob finds any that match); installed (default true), vendor and version (regular expressions) */
    private void packageCheck(Element check) throws Exception
    {
        if (policy.isAllowed(ClientPolicy.Permission.packages) == false)
        {
            error(check, "this client's policy doesn't allow package queries - <packages enabled=\"false\"/> in " + policy.getPolicyFile());
            return;
        }
        String name = check.getAttribute("name");
        boolean glob = name.contains("*") || name.contains("?");
        List<String> command;
        if (new File("/usr/bin/rpm").canExecute() || new File("/bin/rpm").canExecute())
        {
            command = new ArrayList<String>(List.of("rpm", "-q", "--qf", "%{NAME}\\t%|EPOCH?{%{EPOCH}:}:{}|%{VERSION}-%{RELEASE}\\t%{VENDOR}\\n"));
            if (glob)
            {
                command.add("-a");
            }
            command.add(name);
        }
        else if (new File("/usr/bin/dpkg-query").canExecute())
        {
            command = List.of("dpkg-query", "-W", "-f=${Package}\\t${Version}\\t${Maintainer}\\n", name);
        }
        else
        {
            error(check, "no rpm or dpkg-query here to ask");
            return;
        }
        Probe probe = probe(command, PROBE_SECONDS);
        List<String[]> found = new ArrayList<String[]>();
        for (String line : probe.output.split("\n"))
        {
            String[] fields = line.split("\t", -1);
            //rpm -q says "package x is not installed" on stdout
            if (fields.length >= 3 && line.contains("is not installed") == false)
            {
                found.add(fields);
            }
        }
        boolean wanted = flag(check, "installed", true);
        if (found.isEmpty())
        {
            result(check, wanted == false, "not installed", wanted ? name + " isn't installed" : "");
            return;
        }
        List<String> seen = new ArrayList<String>();
        for (String[] fields : found)
        {
            seen.add(fields[0] + " " + fields[1] + (fields[2].isEmpty() || fields[2].equals("(none)") ? "" : " (" + fields[2] + ")"));
        }
        String observed = String.join(", ", seen);
        if (wanted == false)
        {
            result(check, false, observed, "installed, and shouldn't be");
            return;
        }
        List<String> wrong = new ArrayList<String>();
        for (String[] fields : found)
        {
            if (check.getAttribute("vendor").isEmpty() == false && Pattern.compile(check.getAttribute("vendor")).matcher(fields[2]).find() == false)
            {
                wrong.add(fields[0] + " is from " + fields[2] + ", not " + check.getAttribute("vendor"));
            }
            if (check.getAttribute("version").isEmpty() == false && Pattern.compile(check.getAttribute("version")).matcher(fields[1]).find() == false)
            {
                wrong.add(fields[0] + " is " + fields[1] + ", not " + check.getAttribute("version"));
            }
        }
        result(check, wrong.isEmpty(), observed, String.join("; ", wrong));
    }

    // ===================================== services and processes =====================================

    /** where SysV init keeps its scripts: Debian's and others', then Red Hat's */
    private static final List<String> INIT_DIRECTORIES = List.of("/etc/init.d", "/etc/rc.d/init.d");

    /**
     * name (a systemd unit, or an init.d script where there's no systemd); enabled and active (true or false). Seen as
     * "enabled, active" - with "; init.d" when SysV init was asked.
     */
    private void service(Element check) throws Exception
    {
        if (policy.isAllowed(ClientPolicy.Permission.onDemand) == false)
        {
            error(check, "this client's policy doesn't allow on-demand requests");
            return;
        }
        String name = check.getAttribute("name");
        String systemctl = new File("/usr/bin/systemctl").canExecute() ? "/usr/bin/systemctl" : "/bin/systemctl";
        //systemd is running when /run/systemd/system is there: an installed systemctl on a SysV machine can't answer
        boolean systemd = new File(systemctl).canExecute() && new File("/run/systemd/system").isDirectory();
        String enabled;
        String active;
        boolean sysv = false;
        if (systemd)
        {
            //a SysV script under systemd says it's redirecting to systemd-sysv-install first: its state is the last line
            enabled = lastLine(probe(List.of(systemctl, "is-enabled", name), PROBE_SECONDS).output);
            active = lastLine(probe(List.of(systemctl, "is-active", name), PROBE_SECONDS).output);
            if (enabled.startsWith("Failed to get unit file state") || enabled.contains("No such file"))
            {
                enabled = "not-found";
            }
            enabled = enabled.isEmpty() ? "not-found" : enabled;
            active = active.isEmpty() ? "unknown" : active;
        }
        else
        {
            File script = initScript(name);
            if (script == null)
            {
                if (new File(systemctl).canExecute() == false && INIT_DIRECTORIES.stream().noneMatch(directory -> new File(directory).isDirectory()))
                {
                    error(check, "neither systemd nor SysV init here to ask");
                    return;
                }
                enabled = "not-found";
                active = "inactive";
            }
            else
            {
                enabled = sysvEnabled(name) ? "enabled" : "disabled";
                active = sysvActive(script) ? "active" : "inactive";
            }
            sysv = true;
        }
        List<String> wrong = new ArrayList<String>();
        if (check.getAttribute("enabled").isEmpty() == false)
        {
            boolean isEnabled = enabled.equals("enabled") || enabled.equals("enabled-runtime") || enabled.equals("static") || enabled.equals("alias");
            if (isEnabled != flag(check, "enabled", true))
            {
                wrong.add(isEnabled ? "it's enabled" : "it isn't enabled (" + enabled + ")");
            }
        }
        if (check.getAttribute("active").isEmpty() == false)
        {
            boolean isActive = active.equals("active");
            if (isActive != flag(check, "active", true))
            {
                wrong.add(isActive ? "it's running" : "it isn't running (" + active + ")");
            }
        }
        //the SELinux domain its main process runs in
        String domain = "";
        if (check.getAttribute("domain").isEmpty() == false)
        {
            domain = systemd ? mainDomain(systemctl, name) : "can't say (init.d)";
            if (domain.equals(check.getAttribute("domain")) == false)
            {
                wrong.add(domain.equals("not running") ? "it isn't running: its domain can't be seen" : domain.startsWith("can't") ? "its domain " + domain : "it runs as " + domain + ", not " + check.getAttribute("domain"));
            }
        }
        result(check, wrong.isEmpty(), enabled + ", " + active + (sysv ? "; init.d" : "") + (domain.isEmpty() ? "" : "; domain: " + domain), String.join("; ", wrong));
    }

    /**
     * the SELinux type its main process runs as (wazuh_control_t); one that forks without saying its main process: the
     * types of the processes in its cgroup ("a, b" when they differ); "not running"; or "can't say (why)"
     */
    private String mainDomain(String systemctl, String name) throws Exception
    {
        List<String> pids = new ArrayList<String>();
        String pid = lastLine(probe(List.of(systemctl, "show", name, "-p", "MainPID", "--value"), PROBE_SECONDS).output).trim();
        if (pid.matches("\\d+") && pid.equals("0") == false)
        {
            pids.add(pid);
        }
        else
        {
            String cgroup = lastLine(probe(List.of(systemctl, "show", name, "-p", "ControlGroup", "--value"), PROBE_SECONDS).output).trim();
            File procs = new File("/sys/fs/cgroup" + cgroup, "cgroup.procs");
            if (cgroup.startsWith("/") && cgroup.contains("..") == false && procs.canRead())
            {
                for (String line : Files.readAllLines(procs.toPath(), StandardCharsets.ISO_8859_1))
                {
                    if (line.trim().matches("\\d+"))
                    {
                        pids.add(line.trim());
                    }
                }
            }
        }
        if (pids.isEmpty())
        {
            return "not running";
        }
        java.util.Set<String> domains = new java.util.LinkedHashSet<String>();
        for (String one : pids)
        {
            File current = new File("/proc/" + one + "/attr/current");
            if (current.canRead())
            {
                String[] context = Files.readString(current.toPath(), StandardCharsets.ISO_8859_1).replace("\0", "").trim().split(":");
                domains.add(context.length >= 3 ? context[2] : String.join(":", context));
            }
        }
        return domains.isEmpty() ? "can't say (no SELinux context to read)" : String.join(", ", domains);
    }

    // ===================================== SELinux =====================================

    /** SELinux's file system: EL7 and later at /sys/fs/selinux, EL6 at /selinux; null when SELinux is disabled */
    private File selinuxfs()
    {
        for (String path : List.of("/sys/fs/selinux", "/selinux"))
        {
            if (new File(path, "enforce").exists())
            {
                return new File(path);
            }
        }
        return null;
    }

    private String sbin(String name)
    {
        for (String directory : List.of("/usr/sbin", "/usr/bin", "/sbin", "/bin"))
        {
            File file = new File(directory, name);
            if (file.canExecute())
            {
                return file.getPath();
            }
        }
        return null;
    }

    private boolean selinuxAllowed(Element check)
    {
        if (policy.isAllowed(ClientPolicy.Permission.onDemand) == false)
        {
            error(check, "this client's policy doesn't allow on-demand requests");
            return false;
        }
        return true;
    }

    /** mode (now) and boot (SELINUX= in /etc/selinux/config): enforcing, permissive or disabled. Seen as "now: x; at boot: y" */
    private void selinux(Element check) throws Exception
    {
        if (selinuxAllowed(check) == false)
        {
            return;
        }
        File selinuxfs = selinuxfs();
        String now = selinuxfs == null ? "disabled" : Files.readString(new File(selinuxfs, "enforce").toPath()).trim().startsWith("1") ? "enforcing" : "permissive";
        String boot = "not set";
        File config = new File("/etc/selinux/config");
        if (config.canRead())
        {
            for (String line : Files.readAllLines(config.toPath(), StandardCharsets.UTF_8))
            {
                if (line.trim().startsWith("SELINUX="))
                {
                    boot = line.trim().substring("SELINUX=".length()).trim();
                }
            }
        }
        else
        {
            boot = config.exists() ? "unreadable" : "no /etc/selinux/config";
        }
        List<String> wrong = new ArrayList<String>();
        if (check.getAttribute("mode").isEmpty() == false && check.getAttribute("mode").equals(now) == false)
        {
            wrong.add("it's " + now + " now, not " + check.getAttribute("mode"));
        }
        if (check.getAttribute("boot").isEmpty() == false && check.getAttribute("boot").equals(boot) == false)
        {
            wrong.add("at boot it's " + boot + ", not " + check.getAttribute("boot"));
        }
        result(check, wrong.isEmpty(), "now: " + now + "; at boot: " + boot, String.join("; ", wrong));
    }

    /**
     * name; value (now) and boot (what setsebool -P made it, from semanage - which needs policycoreutils-python-utils, and
     * root): on or off. Seen as "now: on; at boot: on"
     */
    private void seBoolean(Element check) throws Exception
    {
        if (selinuxAllowed(check) == false)
        {
            return;
        }
        String name = check.getAttribute("name");
        if (name.matches("[A-Za-z0-9_]+") == false)
        {
            error(check, "a boolean's name is letters, digits and underscores");
            return;
        }
        File selinuxfs = selinuxfs();
        if (selinuxfs == null)
        {
            result(check, false, "SELinux is disabled", "SELinux is disabled: it has no booleans");
            return;
        }
        File file = new File(new File(selinuxfs, "booleans"), name);
        if (file.exists() == false)
        {
            result(check, false, "no such boolean", "it has no boolean " + name + " (a module adds it?)");
            return;
        }
        //"1 1": now, and pending
        String now = Files.readString(file.toPath()).trim().startsWith("1") ? "on" : "off";
        List<String> wrong = new ArrayList<String>();
        List<String> seen = new ArrayList<String>(List.of("now: " + now));
        if (check.getAttribute("value").isEmpty() == false && check.getAttribute("value").equals(now) == false)
        {
            wrong.add("it's " + now + " now, not " + check.getAttribute("value"));
        }
        if (check.getAttribute("boot").isEmpty() == false)
        {
            String semanage = sbin("semanage");
            if (semanage == null)
            {
                error(check, "at boot needs semanage (policycoreutils-python-utils) to read; now it's " + now);
                return;
            }
            Probe probe = probe(List.of(semanage, "boolean", "-l", "-n"), PROBE_SECONDS);
            if (probe.exit != 0)
            {
                error(check, "semanage boolean -l: " + lastLine(probe.output) + "; now it's " + now);
                return;
            }
            java.util.regex.Matcher matcher = Pattern.compile("(?m)^" + name + "\\s+\\(\\s*\\w+\\s*,\\s*(\\w+)\\s*\\)").matcher(probe.output);
            String boot = matcher.find() ? matcher.group(1) : "unknown";
            seen.add("at boot: " + boot);
            if (check.getAttribute("boot").equals(boot) == false)
            {
                wrong.add("at boot it's " + boot + ", not " + check.getAttribute("boot"));
            }
        }
        result(check, wrong.isEmpty(), String.join("; ", seen), String.join("; ", wrong));
    }

    /** name; installed (default true), enabled. Seen as "installed: priority 400; state: enabled" */
    private void module(Element check) throws Exception
    {
        if (selinuxAllowed(check) == false)
        {
            return;
        }
        String name = check.getAttribute("name");
        if (name.matches("[A-Za-z0-9_]+") == false)
        {
            error(check, "a module's name is letters, digits and underscores");
            return;
        }
        String semodule = sbin("semodule");
        if (semodule == null)
        {
            error(check, "semodule isn't installed (policycoreutils)");
            return;
        }
        //the highest priority one is the one in use: 100 abrt pp, or 400 mine pp disabled
        String priority = null;
        boolean enabled = false;
        Probe full = probe(List.of(semodule, "-lfull"), PROBE_SECONDS);
        if (full.exit == 0)
        {
            for (String line : full.output.split("\n"))
            {
                String[] fields = line.trim().split("\\s+");
                if (fields.length >= 3 && fields[0].matches("\\d+") && fields[1].equals(name) && (priority == null || Integer.parseInt(fields[0]) > Integer.parseInt(priority)))
                {
                    priority = fields[0];
                    enabled = (fields.length > 3 && fields[3].equals("disabled")) == false;
                }
            }
        }
        else
        {
            //EL6: name version [Disabled]
            Probe listed = probe(List.of(semodule, "-l"), PROBE_SECONDS);
            if (listed.exit != 0)
            {
                error(check, "semodule -l: " + lastLine(listed.output) + " - capo's client runs as " + System.getProperty("user.name"));
                return;
            }
            for (String line : listed.output.split("\n"))
            {
                String[] fields = line.trim().split("\\s+");
                if (fields[0].equals(name))
                {
                    priority = "";
                    enabled = line.contains("Disabled") == false;
                }
            }
        }
        boolean installed = priority != null;
        List<String> wrong = new ArrayList<String>();
        if (installed != flag(check, "installed", true))
        {
            wrong.add(installed ? "it's installed" : "it isn't installed");
        }
        if (installed && check.getAttribute("enabled").isEmpty() == false && enabled != flag(check, "enabled", true))
        {
            wrong.add(enabled ? "it's enabled" : "it's disabled");
        }
        result(check, wrong.isEmpty(), installed ? "installed: " + (priority.isEmpty() ? "yes" : "priority " + priority) + "; state: " + (enabled ? "enabled" : "disabled") : "installed: no", String.join("; ", wrong));
    }

    private String lastLine(String output)
    {
        String[] lines = output.trim().split("\n");
        return lines[lines.length - 1].trim();
    }

    /** a SysV service's script, or null */
    private File initScript(String name)
    {
        if (name.contains("/"))
        {
            return null;
        }
        for (String directory : INIT_DIRECTORIES)
        {
            File script = new File(directory, name);
            if (script.isFile() && script.canExecute())
            {
                return script;
            }
        }
        return null;
    }

    /** running, by its script's status: LSB says 0 is running (3 stopped, 4 unknown) */
    private boolean sysvActive(File script) throws Exception
    {
        Probe status = probe(List.of(script.getPath(), "status"), PROBE_SECONDS);
        return status.timedOut == false && status.exit == 0;
    }

    /**
     * started at boot: chkconfig where there is one (Red Hat's: it answers for the runlevel it's booted to), otherwise a
     * start link in /etc/rc&lt;n&gt;.d (or /etc/rc.d/rc&lt;n&gt;.d) for the default runlevel - inittab's initdefault, else any of
     * 2 to 5
     */
    private boolean sysvEnabled(String name) throws Exception
    {
        for (String chkconfig : List.of("/sbin/chkconfig", "/usr/sbin/chkconfig"))
        {
            if (new File(chkconfig).canExecute())
            {
                Probe probe = probe(List.of(chkconfig, name), PROBE_SECONDS);
                return probe.timedOut == false && probe.exit == 0;
            }
        }
        List<String> runlevels = new ArrayList<String>(List.of("2", "3", "4", "5"));
        File inittab = new File("/etc/inittab");
        if (inittab.canRead())
        {
            for (String line : Files.readAllLines(inittab.toPath(), java.nio.charset.StandardCharsets.UTF_8))
            {
                String[] fields = line.trim().split(":");
                if (line.startsWith("#") == false && fields.length >= 3 && fields[2].equals("initdefault") && fields[1].matches("[0-6]"))
                {
                    runlevels = List.of(fields[1]);
                }
            }
        }
        java.util.regex.Pattern start = java.util.regex.Pattern.compile("S\\d*" + java.util.regex.Pattern.quote(name));
        for (String runlevel : runlevels)
        {
            for (String directory : List.of("/etc/rc" + runlevel + ".d", "/etc/rc.d/rc" + runlevel + ".d"))
            {
                String[] links = new File(directory).list();
                if (links != null && java.util.Arrays.stream(links).anyMatch(link -> start.matcher(link).matches()))
                {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * match (a regular expression on the process's command line); running (default true); user, and context (its
     * SELinux context, a regular expression): every process that matches has to have them
     */
    private void process(Element check) throws Exception
    {
        if (policy.isAllowed(ClientPolicy.Permission.onDemand) == false)
        {
            error(check, "this client's policy doesn't allow on-demand requests");
            return;
        }
        Pattern match = Pattern.compile(check.getAttribute("match"));
        Probe probe = probe(List.of("ps", "-eo", "pid=,user:32=,label:200=,args="), PROBE_SECONDS);
        long self = ProcessHandle.current().pid();
        List<String[]> found = new ArrayList<String[]>();
        for (String line : probe.output.split("\n"))
        {
            String[] fields = line.trim().split("\\s+", 4);
            if (fields.length == 4 && match.matcher(fields[3]).find() && fields[3].startsWith("ps -eo ") == false && Long.parseLong(fields[0]) != self)
            {
                found.add(fields);
            }
        }
        boolean wanted = flag(check, "running", true);
        if (found.isEmpty())
        {
            result(check, wanted == false, "none running", wanted ? "nothing running matches " + check.getAttribute("match") : "");
            return;
        }
        List<String> seen = new ArrayList<String>();
        List<String> wrong = new ArrayList<String>();
        for (String[] fields : found)
        {
            String args = fields[3].length() > 80 ? fields[3].substring(0, 80) + "..." : fields[3];
            seen.add(fields[0] + " " + fields[1] + " " + fields[2] + " " + args);
            if (check.getAttribute("user").isEmpty() == false && check.getAttribute("user").equals(fields[1]) == false)
            {
                wrong.add(fields[0] + " runs as " + fields[1] + ", not " + check.getAttribute("user"));
            }
            if (check.getAttribute("context").isEmpty() == false && Pattern.compile(check.getAttribute("context")).matcher(fields[2]).find() == false)
            {
                wrong.add(fields[0] + "'s SELinux context is " + fields[2] + ", not " + check.getAttribute("context"));
            }
        }
        if (wanted == false)
        {
            wrong.add("it's running, and shouldn't be");
        }
        result(check, wrong.isEmpty(), String.join("; ", seen), String.join("; ", wrong));
    }

    // ===================================== tasks =====================================

    /**
     * A library task's steps (sent with the check, filled in), run in order by /bin/sh - only when the client's policy
     * allows the task by its name. It passes when every step ends as it should and what they wrote matches output
     * (and has no line matching lacks). timeout: seconds each step may take when its task doesn't say (default 30).
     */
    private void task(Element check) throws Exception
    {
        String name = check.getAttribute("name");
        if (check.getAttribute("problem").isEmpty() == false)
        {
            error(check, check.getAttribute("problem"));
            return;
        }
        String denied = policy.taskRefusal(name, check.getAttribute("kind"));
        if (denied != null)
        {
            error(check, denied);
            return;
        }
        long seconds = check.getAttribute("timeout").isEmpty() ? DEFAULT_COMMAND_SECONDS : Long.parseLong(check.getAttribute("timeout"));
        StringBuilder output = new StringBuilder();
        List<String> stepOutputs = new ArrayList<String>();
        List<String> wrong = new ArrayList<String>();
        int steps = 0;
        for (org.w3c.dom.Node node = check.getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof Element step && "step".equals(step.getLocalName() == null ? step.getNodeName() : step.getLocalName()))
            {
                steps++;
                long stepSeconds = step.getAttribute("timeout").isEmpty() ? seconds : Long.parseLong(step.getAttribute("timeout"));
                Probe probe = probe(List.of("/bin/sh", "-c", step.getAttribute("exec")), stepSeconds);
                output.append(probe.output);
                stepOutputs.add(probe.output);
                int exit = step.getAttribute("exit").isEmpty() ? 0 : Integer.parseInt(step.getAttribute("exit"));
                if (probe.timedOut)
                {
                    wrong.add("step " + steps + " was still running after " + stepSeconds + " s (stopped)");
                    break;
                }
                if (probe.exit != exit)
                {
                    wrong.add("step " + steps + " ended " + probe.exit + ", not " + exit);
                    break;
                }
            }
        }
        if (steps == 0)
        {
            error(check, "the server sent the task " + name + " with no steps");
            return;
        }
        String written = output.toString();
        if (wrong.isEmpty() && check.getAttribute("output").isEmpty() == false && Pattern.compile(check.getAttribute("output"), Pattern.MULTILINE).matcher(written).find() == false)
        {
            wrong.add("its output doesn't match " + check.getAttribute("output"));
        }
        if (wrong.isEmpty() && check.getAttribute("lacks").isEmpty() == false)
        {
            String line = firstMatch(written, check.getAttribute("lacks"));
            if (line != null)
            {
                wrong.add("its output has: " + line.trim());
            }
        }
        //the steps stay here: the server has them
        while (check.getFirstChild() != null)
        {
            check.removeChild(check.getFirstChild());
        }
        //a check with record rules: the server makes records of the steps' output and checks them
        if (check.getAttribute("records").equals("true"))
        {
            List<String> encoded = new ArrayList<String>();
            stepOutputs.forEach(stepOutput -> encoded.add(java.util.Base64.getEncoder().encodeToString(stepOutput.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
            check.setAttribute("outputs", String.join(",", encoded));
        }
        result(check, wrong.isEmpty(), written.isBlank() ? "no output" : shorten(written), String.join("; ", wrong));
    }

    // ===================================== running probes =====================================

    /** what a command wrote (stdout and stderr together) and how it ended */
    private static class Probe
    {
        String output = "";
        int exit;
        boolean timedOut;
    }

    /** runs a command with nothing on its stdin, so it can't wait on a question; stopped after seconds */
    private Probe probe(List<String> command, long seconds) throws Exception
    {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
        builder.environment().put("LC_ALL", "C");
        Process process = builder.start();
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (java.io.InputStream inputStream = process.getInputStream())
            {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = inputStream.read(buffer)) >= 0)
                {
                    synchronized (output)
                    {
                        if (output.size() < MAXIMUM_READ)
                        {
                            output.write(buffer, 0, read);
                        }
                    }
                }
            }
            catch (IOException exception)
            {
                //it ended
            }
        }, "check output");
        reader.setDaemon(true);
        reader.start();
        Probe probe = new Probe();
        if (process.waitFor(seconds, TimeUnit.SECONDS) == false)
        {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            probe.timedOut = true;
        }
        reader.join(2000);
        synchronized (output)
        {
            probe.output = output.toString(StandardCharsets.UTF_8);
        }
        probe.exit = probe.timedOut ? -1 : process.exitValue();
        return probe;
    }

    // ===================================== results =====================================

    private boolean flag(Element check, String attribute, boolean otherwise)
    {
        String value = check.getAttribute(attribute);
        return value.isEmpty() ? otherwise : Boolean.parseBoolean(value);
    }

    private void expect(List<String> wrong, Element check, String attribute, String actual)
    {
        if (check.getAttribute(attribute).isEmpty() == false && check.getAttribute(attribute).equals(actual) == false)
        {
            wrong.add(attribute + " is " + actual + ", not " + check.getAttribute(attribute));
        }
    }

    private void result(Element check, boolean passed, String observed, String message)
    {
        check.setAttribute("result", passed ? "pass" : "fail");
        check.setAttribute("observed", shorten(observed));
        if (passed == false)
        {
            check.setAttribute("message", shorten(message));
        }
    }

    private void error(Element check, String message)
    {
        check.setAttribute("result", "error");
        check.setAttribute("message", shorten(message));
    }

    private String shorten(String text)
    {
        String one = text == null ? "" : text.trim().replaceAll("\\s*\\n\\s*", " | ");
        return one.length() > OBSERVED_LENGTH ? one.substring(0, OBSERVED_LENGTH) + "..." : one;
    }
}
