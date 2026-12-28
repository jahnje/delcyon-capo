package com.delcyon.capo.resources;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.delcyon.capo.resources.SelinuxService.Denial;

/**
 * How a service (or a domain) got the SELinux domain it runs in, traced back to where it starts: systemd (init_t) runs
 * the program the unit starts; that program's label - and the policy's type_transition rules for it - decide the
 * domain; each process it starts keeps that domain unless what it runs takes it into another. Beside each step: what
 * looks wrong (a label the policy says should be otherwise, unconfined, still in systemd's domain, permissive) and the
 * denials since boot of each domain and command. Built from what the client says (its processes, systemctl show, its
 * denials); nothing here asks it anything.
 */
public class SelinuxTrace
{
    /** one process, from /proc */
    public static class Process
    {
        public String pid = "";
        public String parent = "";
        /** system_u:system_r:wazuh_control_t:s0 */
        public String context = "";
        /** its type: wazuh_control_t */
        public String domain = "";
        /** /system.slice/wazuh-agent.service */
        public String cgroup = "";
        public String command = "";
        public String arguments = "";

        /** the unit its cgroup says it's in: wazuh-agent.service ("" none) */
        public String unit()
        {
            String last = cgroup.substring(cgroup.lastIndexOf('/') + 1);
            return last.matches(".+\\.(service|scope)") ? last : "";
        }
    }

    /** the client's processes, and its permissive domains */
    public static class Processes
    {
        public final List<Process> all = new ArrayList<Process>();
        public final Set<String> permissive = new LinkedHashSet<String>();
        /** why the permissive domains aren't known ("" they are) */
        public String permissiveUnknown = "";

        public Process byPid(String pid)
        {
            return all.stream().filter(one -> one.pid.equals(pid)).findFirst().orElse(null);
        }
    }

    /** a program a unit starts */
    public static class Program
    {
        public String path = "";
        /** its label now: system_u:object_r:wazuh_control_exec_t:s0 */
        public String label = "";
        /** the one the policy says, when it differs (restorecon -n -v); "" when it's right */
        public String should = "";
        /** the type_transition rules from init_t by running it; empty with rulesUnknown when sesearch isn't there */
        public final List<String> rules = new ArrayList<String>();
        public String rulesUnknown = "";

        public String labelType()
        {
            return typeOf(label);
        }

        public String shouldType()
        {
            return typeOf(should);
        }

        /** the domain its rules take init_t into, "" none known */
        public String ruleDomain()
        {
            for (String rule : rules)
            {
                //type_transition init_t wazuh_control_exec_t:process wazuh_control_t;
                Matcher matcher = Pattern.compile(":process\\s+([A-Za-z0-9_]+)").matcher(rule);
                if (matcher.find())
                {
                    return matcher.group(1);
                }
            }
            return "";
        }

        private String typeOf(String context)
        {
            String[] parts = context.split(":");
            return parts.length >= 3 ? parts[2] : context;
        }
    }

    /** a unit, from systemctl show */
    public static class Unit
    {
        public final Map<String, String> shown = new LinkedHashMap<String, String>();
        public final List<Program> programs = new ArrayList<Program>();

        public String id()
        {
            return shown.getOrDefault("Id", "");
        }

        public String mainPid()
        {
            return shown.getOrDefault("MainPID", "0");
        }

        public boolean found()
        {
            return "not-found".equals(shown.get("LoadState")) == false && id().isEmpty() == false;
        }
    }

    /** one row of the trace: a step from systemd to the processes running */
    public static class Step
    {
        /** how far in: 0 systemd, 1 the program it starts, 2 and on its processes */
        public int depth;
        /** what it is: "systemd", a program's path, a process's command */
        public String what = "";
        public String pid = "";
        /** the domain it runs in (a program: its label's type) */
        public String domain = "";
        /** how it got there */
        public String how = "";
        /** what looks wrong ("" nothing) */
        public String problem = "";
        /** a path whose label restorecon would put right */
        public String relabel = "";
        public int denialKinds;
        public int denialTimes;
        public boolean main;
        /** its denials, to dig into (not sent by the API: the step's counts are) */
        public final transient List<Denial> denials = new ArrayList<Denial>();
    }

    /** a command seen in a domain's denials */
    public static class Seen
    {
        public String domain = "";
        public String command = "";
        public int kinds;
        public int times;
        public long last;
        /** it was run without leaving the domain (execute_no_trans): it has no domain of its own */
        public boolean inherited;
        /** a process with this command is running in the domain now */
        public boolean running;
        public final transient List<Denial> denials = new ArrayList<Denial>();
    }

    /** the whole of it */
    public static class Trace
    {
        /** what was traced: a unit or a domain */
        public String subject = "";
        public Unit unit;
        public final List<Step> steps = new ArrayList<Step>();
        /** the domains its processes run in (or the one asked for) */
        public final Set<String> domains = new LinkedHashSet<String>();
        public final List<Seen> seen = new ArrayList<Seen>();
        public final List<String> problems = new ArrayList<String>();
        /** domain -> its denials since boot: kinds, times */
        public final Map<String, int[]> denials = new LinkedHashMap<String, int[]>();
        public final Set<String> permissive = new LinkedHashSet<String>();
        public String permissiveUnknown = "";
        /** domain -> the module said to be for it: installed or not, in the library or not */
        public final Map<String, String> modules = new LinkedHashMap<String, String>();
        /** what denials it shows: "since boot", "since wazuh-agent.service started, 2026-12-28 14:02:11 (...)" */
        public String since = "since boot";
        /** from when (ms; 0 boot) */
        public long sinceMs;
        /** kinds of denial before that, not shown */
        public int earlierKinds;
    }

    /** the processes read's lines: P, pid, parent, context, cgroup, command, arguments; permissive, type */
    public Processes parseProcesses(String text)
    {
        Processes processes = new Processes();
        for (String line : text.split("\n"))
        {
            String[] fields = line.split("\t", -1);
            if (fields[0].equals("P") && fields.length >= 7)
            {
                Process process = new Process();
                process.pid = fields[1];
                process.parent = fields[2];
                process.context = fields[3];
                String[] parts = fields[3].split(":");
                process.domain = parts.length >= 3 ? parts[2] : fields[3];
                process.cgroup = fields[4];
                process.command = fields[5];
                process.arguments = fields[6];
                processes.all.add(process);
            }
            else if (fields[0].equals("permissive") && fields.length >= 2)
            {
                processes.permissive.add(fields[1].trim());
            }
            else if (fields[0].equals("permissive?") && fields.length >= 2)
            {
                processes.permissiveUnknown = fields[1].trim();
            }
        }
        return processes;
    }

    /** the unit read's sections: [show] (systemctl show's Name=value lines), then [program path] with label=, should=, rule= */
    public Unit parseUnit(String text)
    {
        Unit unit = new Unit();
        Program program = null;
        boolean show = false;
        for (String line : text.split("\n"))
        {
            if (line.equals("[show]"))
            {
                show = true;
                continue;
            }
            if (line.startsWith("[program ") && line.endsWith("]"))
            {
                show = false;
                program = new Program();
                program.path = line.substring("[program ".length(), line.length() - 1);
                unit.programs.add(program);
                continue;
            }
            int equals = line.indexOf('=');
            if (equals < 0)
            {
                continue;
            }
            String name = line.substring(0, equals);
            String value = line.substring(equals + 1);
            if (show)
            {
                unit.shown.putIfAbsent(name, value);
            }
            else if (program != null)
            {
                switch (name)
                {
                    case "label" -> program.label = value.trim();
                    case "should" -> {
                        //Would relabel /x from system_u:object_r:bin_t:s0 to system_u:object_r:x_exec_t:s0
                        Matcher to = Pattern.compile("\\sto\\s+(\\S+)\\s*$").matcher(value.trim());
                        program.should = to.find() ? to.group(1) : "";
                    }
                    case "rule" -> program.rules.add(value.trim());
                    case "rule?" -> program.rulesUnknown = value.trim();
                    default -> {
                    }
                }
            }
        }
        return unit;
    }

    /**
     * the trace of a unit (unit not null) or of a domain: its steps from systemd, the commands its domains' denials
     * show, and what looks wrong
     */
    public Trace trace(Unit unit, String domain, Processes processes, List<Denial> denials)
    {
        return trace(unit, domain, processes, denials, "since boot");
    }

    /** since: what the denials given are ("since boot", "since wazuh-agent.service started ...") */
    public Trace trace(Unit unit, String domain, Processes processes, List<Denial> denials, String since)
    {
        Trace trace = new Trace();
        trace.since = since;
        String when = since.replaceAll(",.*$", "").replaceAll(" \\(.*$", "");
        trace.unit = unit;
        trace.permissive.addAll(processes.permissive);
        trace.permissiveUnknown = processes.permissiveUnknown;
        List<Process> involved = new ArrayList<Process>();
        if (unit != null)
        {
            trace.subject = unit.id();
            Process systemd = processes.byPid("1");
            Step first = new Step();
            first.what = systemd == null ? "systemd" : systemd.command;
            first.pid = "1";
            first.domain = systemd == null ? "" : systemd.domain;
            first.how = "starts " + unit.id() + (unit.shown.getOrDefault("SELinuxContext", "").isEmpty() ? "" : " (its unit sets SELinuxContext=" + unit.shown.get("SELinuxContext") + ")");
            trace.steps.add(first);
            for (Process process : processes.all)
            {
                if (process.unit().equals(unit.id()))
                {
                    involved.add(process);
                }
            }
            Process main = processes.byPid(unit.mainPid());
            for (Program program : unit.programs)
            {
                Step step = new Step();
                step.depth = 1;
                step.what = program.path;
                step.domain = program.labelType();
                String into = program.ruleDomain();
                step.how = into.isEmpty() == false ? "the policy takes systemd into " + into + " by running it (" + program.rules.get(0) + ")" : program.rulesUnknown.isEmpty() ? "no rule takes systemd into a domain of its own by running it" : "the unit starts it";
                if (program.should.isEmpty() == false && program.shouldType().equals(program.labelType()) == false)
                {
                    step.problem = "labeled " + program.labelType() + ", but the policy says " + program.shouldType() + " - put the label right (restorecon)";
                    step.relabel = program.path;
                    trace.problems.add(program.path + " is labeled " + program.labelType() + "; the policy says " + program.shouldType() + ": restorecon puts it right, and the service gets its domain at its next start.");
                }
                else if (main != null && into.isEmpty() == false && into.equals(main.domain) == false)
                {
                    step.problem = "the policy says " + into + ", but its main process runs as " + main.domain;
                }
                trace.steps.add(step);
            }
            String state = unit.shown.getOrDefault("ActiveState", "?");
            if (unit.found() && List.of("active", "activating", "reloading", "deactivating").contains(state) == false)
            {
                trace.problems.add(unit.id() + " isn't running (" + state + "): only how it would start can be traced.");
            }
            else if (unit.found() && involved.isEmpty())
            {
                trace.problems.add(unit.id() + " is " + state + " with nothing running in it (one that runs and ends): only how it starts can be traced.");
            }
            if (unit.found() == false)
            {
                trace.problems.add("There's no " + (unit.id().isEmpty() ? "such unit" : unit.id()) + " here.");
            }
        }
        else
        {
            trace.subject = domain;
            for (Process process : processes.all)
            {
                if (process.domain.equals(domain))
                {
                    involved.add(process);
                }
            }
            trace.domains.add(domain);
        }
        //the processes as a tree: those whose parent isn't among them first, each followed by its children
        Set<String> pids = new LinkedHashSet<String>();
        involved.forEach(process -> pids.add(process.pid));
        for (Process process : involved)
        {
            if (pids.contains(process.parent) == false)
            {
                addTree(trace, process, involved, processes, unit, unit == null ? 0 : 2, denials, new LinkedHashSet<String>());
            }
        }
        for (Process process : involved)
        {
            trace.domains.add(process.domain);
        }
        //each domain's denials, and the commands they show
        for (String one : trace.domains)
        {
            int[] counts = new int[2];
            Map<String, Seen> commands = new LinkedHashMap<String, Seen>();
            for (Denial denial : denials)
            {
                if (denial.source.equals(one) == false)
                {
                    continue;
                }
                counts[0]++;
                counts[1] += denial.count;
                Seen seen = commands.computeIfAbsent(denial.command, command -> {
                    Seen made = new Seen();
                    made.domain = one;
                    made.command = command;
                    return made;
                });
                seen.kinds++;
                seen.times += denial.count;
                seen.denials.add(denial);
                seen.last = Math.max(seen.last, denial.last);
            }
            //run from this domain without a domain of its own: execute_no_trans on the program
            for (Denial denial : denials)
            {
                if (denial.source.equals(one) && denial.permissions.contains("execute_no_trans"))
                {
                    String program = denial.path.substring(denial.path.lastIndexOf('/') + 1);
                    for (Seen seen : commands.values())
                    {
                        if (program.isEmpty() == false && (program.equals(seen.command) || program.startsWith(seen.command) && seen.command.length() == 15))
                        {
                            seen.inherited = true;
                        }
                    }
                }
            }
            for (Seen seen : commands.values())
            {
                seen.running = involved.stream().anyMatch(process -> process.domain.equals(one) && process.command.equals(seen.command));
            }
            List<Seen> sorted = new ArrayList<Seen>(commands.values());
            sorted.sort((a, b) -> Integer.compare(b.times, a.times));
            trace.seen.addAll(sorted);
            //what ran in it and ended (netstat, rpm): in the tree too, under what runs, so every denial is there to dig to
            for (Seen ended : sorted)
            {
                if (ended.running)
                {
                    continue;
                }
                Step step = new Step();
                step.depth = unit == null ? 0 : 2;
                step.what = ended.command.isEmpty() ? "(no command)" : ended.command;
                step.domain = one;
                step.how = "ran in " + one + " and ended" + (ended.inherited ? ", without a domain of its own (execute_no_trans)" : "");
                step.denialKinds = ended.kinds;
                step.denialTimes = ended.times;
                step.denials.addAll(ended.denials);
                trace.steps.add(step);
            }
            trace.denials.put(one, counts);
            if (one.equals("unconfined_service_t"))
            {
                trace.problems.add("It runs unconfined (unconfined_service_t): no policy is written for it - the program it starts is labeled bin_t or usr_t. A module with a domain for it, and its .fc labeling the program, gives it one.");
            }
            else if (one.equals("init_t") && unit != null)
            {
                trace.problems.add("Its processes stayed in systemd's own domain (init_t).");
            }
            if (trace.permissive.contains(one))
            {
                trace.problems.add(one + " is permissive: what it's denied is only logged" + (counts[0] == 0 ? "." : " - " + counts[0] + " kinds " + when + ", " + counts[1] + " times. A module allowing them (audit2allow on Denials, filtered to it) lets it run enforced."));
            }
            else if (counts[0] > 0)
            {
                trace.problems.add(one + " was denied " + counts[0] + " kinds of thing " + when + ", " + counts[1] + " times.");
            }
            long inherited = commands.values().stream().filter(seen -> seen.inherited).count();
            if (inherited > 0)
            {
                trace.problems.add(inherited + " command" + (inherited == 1 ? " was" : "s were") + " run from " + one + " without a domain of their own (execute_no_trans): their denials are " + one + "'s too.");
            }
        }
        return trace;
    }

    /** types whose files hold secrets or the system itself, and the permissions that give a domain the run of the machine */
    private static final Set<String> SENSITIVE_TYPES = Set.of("shadow_t", "security_t", "kernel_t", "boot_t", "bin_t", "lib_t", "etc_t", "usr_t", "sysfs_t", "proc_kcore_t", "memory_device_t", "fixed_disk_device_t", "selinux_config_t", "default_t", "auditd_log_t", "sshd_key_t", "cert_t");
    private static final Set<String> SENSITIVE_PERMISSIONS = Set.of("sys_admin", "sys_module", "sys_ptrace", "sys_rawio", "dac_override", "dac_read_search", "setuid", "setgid", "execmem", "execstack", "execheap", "execmod", "setenforce", "load_policy", "relabelfrom", "relabelto", "ptrace", "mac_admin", "mac_override", "transition", "dyntransition", "module_load");
    /** the types a path has when nothing labels it otherwise: a rule on one reaches every such file, not just the program's */
    public static final Map<String, String> CATCH_ALL = Map.of("var_t", "/var", "usr_t", "/usr", "etc_t", "/etc", "tmp_t", "/tmp", "default_t", "/", "file_t", "/");
    private static final Set<String> CHANGING = Set.of("write", "append", "create", "unlink", "rename", "setattr", "link", "add_name", "remove_name", "rmdir", "reparent");

    /** why allowing a denial needs a second look ("" it doesn't): what it reaches, or what it would let the domain do */
    public String caution(Denial denial)
    {
        List<String> said = new ArrayList<String>();
        Set<String> permissions = new LinkedHashSet<String>(List.of(denial.permissions.split("\\s+")));
        if (permissions.contains("execute_no_trans"))
        {
            said.add("it runs " + (denial.path.isEmpty() ? "a program" : denial.path) + " inside " + denial.source + " - a domain of its own for it is usually better");
        }
        for (String permission : permissions)
        {
            if (SENSITIVE_PERMISSIONS.contains(permission))
            {
                said.add(permission + " is a powerful permission");
            }
        }
        if (CATCH_ALL.containsKey(denial.target))
        {
            said.add(denial.target + " is every file under " + CATCH_ALL.get(denial.target) + " with no label of its own - label the path instead (label it\u2026)");
        }
        else if (denial.target.equals("shadow_t") || denial.target.equals("security_t") || denial.target.equals("selinux_config_t") || denial.target.equals("sshd_key_t"))
        {
            said.add("it reaches " + denial.target);
        }
        else if (SENSITIVE_TYPES.contains(denial.target) || denial.target.endsWith("_exec_t"))
        {
            if (permissions.stream().anyMatch(CHANGING::contains))
            {
                said.add("it changes " + denial.target + " files");
            }
        }
        return String.join("; ", said);
    }

    private void addTree(Trace trace, Process process, List<Process> involved, Processes processes, Unit unit, int depth, List<Denial> denials, Set<String> done)
    {
        if (done.add(process.pid) == false)
        {
            return;
        }
        Step step = new Step();
        step.depth = depth;
        step.what = process.command;
        step.pid = process.pid;
        step.domain = process.domain;
        step.main = unit != null && process.pid.equals(unit.mainPid());
        Process parent = processes.byPid(process.parent);
        if (parent == null)
        {
            step.how = "parent " + process.parent + " is gone";
        }
        else if (parent.domain.equals(process.domain))
        {
            step.how = "kept " + parent.command + "'s domain";
        }
        else
        {
            step.how = parent.command + " (" + parent.domain + ") ran it into " + process.domain;
        }
        if (unit == null && process.unit().isEmpty() == false)
        {
            step.how = step.how + "; in " + process.unit();
        }
        if (process.domain.equals("unconfined_service_t"))
        {
            step.problem = "unconfined";
        }
        else if (process.domain.equals("init_t") && unit != null)
        {
            step.problem = "still in systemd's domain";
        }
        for (Denial denial : denials)
        {
            if (denial.source.equals(process.domain) && denial.command.equals(process.command))
            {
                step.denialKinds++;
                step.denialTimes += denial.count;
                step.denials.add(denial);
            }
        }
        trace.steps.add(step);
        for (Process child : involved)
        {
            if (child.parent.equals(process.pid))
            {
                addTree(trace, child, involved, processes, unit, depth + 1, denials, done);
            }
        }
    }
}
