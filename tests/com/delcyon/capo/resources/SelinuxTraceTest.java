package com.delcyon.capo.resources;

import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.resources.SelinuxService.Denial;

/** tracing a service's domain back to systemd, from what the client says */
public class SelinuxTraceTest
{
    private static final String PROCESSES = String.join("\n",
            "P\t1\t0\tsystem_u:system_r:init_t:s0\t/init.scope\tsystemd\t/usr/lib/systemd/systemd --switched-root",
            "P\t900\t1\tsystem_u:system_r:wazuh_control_t:s0\t/system.slice/wazuh-agent.service\twazuh-execd\t/var/ossec/bin/wazuh-execd",
            "P\t901\t1\tsystem_u:system_r:wazuh_control_t:s0\t/system.slice/wazuh-agent.service\twazuh-logcollec\t/var/ossec/bin/wazuh-logcollector",
            "P\t950\t901\tsystem_u:system_r:wazuh_control_t:s0\t/system.slice/wazuh-agent.service\tsh\tsh -c netstat",
            "P\t960\t1\tsystem_u:system_r:sshd_t:s0-s0:c0.c1023\t/system.slice/sshd.service\tsshd\tsshd: /usr/sbin/sshd -D",
            "permissive\twazuh_control_t", "");
    private static final String UNIT = String.join("\n", "[show]", "Id=wazuh-agent.service", "LoadState=loaded", "ActiveState=active", "MainPID=900", "ControlGroup=/system.slice/wazuh-agent.service",
            "ExecStart={ path=/var/ossec/bin/wazuh-control ; argv[]=/var/ossec/bin/wazuh-control start ; }",
            "[program /var/ossec/bin/wazuh-control]", "label=system_u:object_r:bin_t:s0", "should=Would relabel /var/ossec/bin/wazuh-control from system_u:object_r:bin_t:s0 to system_u:object_r:wazuh_control_exec_t:s0",
            "rule?=sesearch isn't installed (setools-console)", "");

    private Denial denial(String command, String source, String permissions, String path, int count)
    {
        Denial denial = new Denial();
        denial.command = command;
        denial.source = source;
        denial.target = "bin_t";
        denial.targetClass = "file";
        denial.permissions = permissions;
        denial.path = path;
        denial.count = count;
        denial.last = 1000L * count;
        return denial;
    }

    @Test
    public void aServiceIsTracedFromSystemdToItsProcesses()
    {
        SelinuxTrace tracer = new SelinuxTrace();
        SelinuxTrace.Processes processes = tracer.parseProcesses(PROCESSES);
        Assert.assertEquals(5, processes.all.size());
        Assert.assertEquals("wazuh-agent.service", processes.byPid("901").unit());
        SelinuxTrace.Unit unit = tracer.parseUnit(UNIT);
        Assert.assertEquals("900", unit.mainPid());
        Assert.assertEquals("wazuh_control_exec_t", unit.programs.get(0).shouldType());
        List<Denial> denials = List.of(denial("wazuh-logcollec", "wazuh_control_t", "execute execute_no_trans", "/usr/bin/sh", 2), denial("sh", "wazuh_control_t", "read", "/etc/passwd", 3), denial("netstat", "wazuh_control_t", "read", "fd", 1), denial("sshd", "sshd_t", "read", "x", 1));
        SelinuxTrace.Trace trace = tracer.trace(unit, null, processes, denials);
        Assert.assertEquals("wazuh-agent.service", trace.subject);
        Assert.assertEquals(List.of("wazuh_control_t"), List.copyOf(trace.domains));
        //systemd, the program, then the processes as a tree: execd (main), logcollector, and its sh under it
        //then what ran and ended (netstat), its denials to dig to
        Assert.assertEquals(List.of("systemd", "/var/ossec/bin/wazuh-control", "wazuh-execd", "wazuh-logcollec", "sh", "netstat"), trace.steps.stream().map(step -> step.what).toList());
        Assert.assertEquals(List.of(0, 1, 2, 2, 3, 2), trace.steps.stream().map(step -> step.depth).toList());
        Assert.assertEquals(1, trace.steps.get(5).denials.size());
        Assert.assertEquals("", trace.steps.get(5).pid);
        Assert.assertTrue(trace.steps.get(2).main);
        Assert.assertEquals("/var/ossec/bin/wazuh-control", trace.steps.get(1).relabel);
        Assert.assertEquals("kept wazuh-logcollec's domain", trace.steps.get(4).how);
        Assert.assertEquals(1, trace.steps.get(4).denialKinds);
        Assert.assertEquals(3, trace.steps.get(4).denialTimes);
        Assert.assertArrayEquals(new int[] { 3, 6 }, trace.denials.get("wazuh_control_t"));
        //sh ran from it without a domain of its own; netstat isn't running now
        SelinuxTrace.Seen sh = trace.seen.stream().filter(seen -> seen.command.equals("sh")).findFirst().get();
        Assert.assertTrue(sh.inherited);
        Assert.assertTrue(sh.running);
        Assert.assertFalse(trace.seen.stream().filter(seen -> seen.command.equals("netstat")).findFirst().get().running);
        Assert.assertTrue(String.join("\n", trace.problems), trace.problems.stream().anyMatch(problem -> problem.contains("restorecon")));
        Assert.assertTrue(trace.problems.stream().anyMatch(problem -> problem.startsWith("wazuh_control_t is permissive")));
        Assert.assertFalse("running, as one that forks (no main pid) is too", trace.problems.stream().anyMatch(problem -> problem.contains("isn't running")));
        Assert.assertFalse(tracer.trace(tracer.parseUnit(UNIT.replace("MainPID=900", "MainPID=0")), null, processes, denials).problems.stream().anyMatch(problem -> problem.contains("isn't running")));
        Assert.assertTrue(tracer.trace(tracer.parseUnit(UNIT.replace("ActiveState=active", "ActiveState=inactive")), null, processes, denials).problems.stream().anyMatch(problem -> problem.contains("isn't running (inactive)")));
    }

    @Test
    public void aDomainIsTracedToTheProcessesInIt()
    {
        SelinuxTrace tracer = new SelinuxTrace();
        SelinuxTrace.Trace trace = tracer.trace(null, "sshd_t", tracer.parseProcesses(PROCESSES), List.of());
        Assert.assertEquals(1, trace.steps.size());
        Assert.assertEquals("systemd (init_t) ran it into sshd_t; in sshd.service", trace.steps.get(0).how);
        Assert.assertTrue(trace.seen.isEmpty());
    }
}
