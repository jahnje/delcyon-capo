package com.delcyon.capo.tasks;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import com.delcyon.capo.tasks.Records.Record;

/** FB24955: the shipped tasks' records make sense of their commands' real output (samples taken from a Fedora/Alma machine) */
public class ShippedRecordsTest
{
    private Records records(String task) throws Exception
    {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document document = factory.newDocumentBuilder().parse(new File("resources/defaults/tasks/" + task + ".xml"));
        return new Records((Element) document.getDocumentElement().getElementsByTagName("records").item(0));
    }

    private List<Record> parsed(String task) throws Exception
    {
        return records(task).records(Files.readString(new File("tests/com/delcyon/capo/tasks/samples/" + task + ".txt").toPath()));
    }

    @Test
    public void processes() throws Exception
    {
        List<Record> processes = parsed("processes");
        Assert.assertTrue(processes.size() > 10);
        Record systemd = processes.get(0);
        Assert.assertEquals("system_u:system_r:init_t:s0", systemd.fields.get("label"));
        Assert.assertEquals("root", systemd.fields.get("user"));
        Assert.assertEquals("systemd", systemd.fields.get("program"));
        Assert.assertEquals("root | systemd", systemd.key);
        for (Record process : processes)
        {
            Assert.assertFalse("kernel threads are dropped: " + process.fields, process.fields.get("arg").startsWith("["));
            Assert.assertFalse(process.fields.get("program").contains("/"));
        }
        Map<String, Record> byKey = records("processes").byKey(processes);
        Assert.assertTrue(byKey.containsKey("root | systemd"));
        Assert.assertTrue("a script is its program, not python3", byKey.containsKey("root | firewalld"));
        Assert.assertTrue(byKey.containsKey("root | tuned"));
        Assert.assertEquals("system_u:system_r:firewalld_t:s0", byKey.get("root | firewalld").fields.get("label"));
        Assert.assertTrue("avahi-daemon: chroot helper", byKey.containsKey("avahi | avahi-daemon"));
        Assert.assertEquals(2, byKey.get("root | wdavdaemon").count);
        Assert.assertTrue("sh -c runs a command line: it's sh", byKey.containsKey("root | sh"));
    }

    @Test
    public void aideSchedulesAndTheRulesOnThem() throws Exception
    {
        List<Record> schedules = parsed("aide-schedules");
        Assert.assertEquals(3, schedules.size());
        Assert.assertEquals("timer", schedules.get(0).fields.get("kind"));
        Assert.assertEquals("*-*-* 02:30:00", schedules.get(0).fields.get("when"));
        Assert.assertEquals("cron | /etc/cron.daily | /etc/cron.daily/aide", schedules.get(1).key);
        Assert.assertEquals("no (not executable)", schedules.get(2).fields.get("on"));
        //aide-scheduled-daily's rules: a timer and cron.daily both on is AIDE run twice
        Records records = records("aide-schedules");
        Document twice = records.parse(Files.readString(new File("tests/com/delcyon/capo/tasks/samples/aide-schedules.txt").toPath()));
        String twiceSaid = records.check(twice, "@on = 'yes'", "", "1", new StringBuilder());
        Assert.assertTrue(twiceSaid, twiceSaid.startsWith("2 records, not 1") && twiceSaid.contains("aidecheck.timer") && twiceSaid.contains("/etc/cron.daily/aide"));
        Assert.assertNull(records.check(twice, "@on = 'yes' and @often != 'daily'", "", "0", new StringBuilder()));
        Document once = records.parse("timer\taidecheck.timer (aidecheck.service)\t/var/aide-nightly-check\t*-*-* 02:30:00\tdaily\tyes\n");
        Assert.assertNull(records.check(once, "@on = 'yes'", "", "1", new StringBuilder()));
        Document weekly = records.parse("cron\t/etc/cron.weekly\t/etc/cron.weekly/aide\tcron.weekly\tweekly\tyes\n");
        Assert.assertNotNull(records.check(weekly, "@on = 'yes' and @often != 'daily'", "", "0", new StringBuilder()));
        Assert.assertEquals("0 records, not 1", records.check(records.parse(""), "@on = 'yes'", "", "1", new StringBuilder()));
    }

    @Test
    public void aideLastRunAndTheRuleOnIt() throws Exception
    {
        //only its record line: systemctl status's lines after it aren't records
        List<Record> runs = parsed("aide-last-run");
        Assert.assertEquals(1, runs.size());
        Assert.assertEquals("aidecheck.service", runs.get(0).key);
        Assert.assertEquals("7", runs.get(0).fields.get("exit"));
        Assert.assertEquals("differences found", runs.get(0).fields.get("outcome"));
        //aide-ran-recently's rule, HOURS 26: changes found is a working run; an error, a stale run or none isn't
        String expect = "@outcome != 'never' and @outcome != 'error' and @hours != '' and number(@hours) lt 26";
        Records records = records("aide-last-run");
        Assert.assertNull(records.check(records.parse("last-run\taidecheck.service\t1798359076\t7\t7\tdifferences found\n"), "", expect, "1", new StringBuilder()));
        Assert.assertNotNull(records.check(records.parse("last-run\taidecheck.service\t1798359076\t7\t17\terror\n"), "", expect, "1", new StringBuilder()));
        Assert.assertNotNull(records.check(records.parse("last-run\t/var/log/aide/aide.log\t1798000000\t100\t-\tno differences\n"), "", expect, "1", new StringBuilder()));
        Assert.assertNotNull(records.check(records.parse("last-run\t/var/log/aide\t0\t\t-\tnever\n"), "", expect, "1", new StringBuilder()));
    }

    @Test
    public void listeningPorts() throws Exception
    {
        List<Record> ports = parsed("listening-ports");
        Assert.assertEquals(12, ports.size());
        Record wsdd = ports.stream().filter(port -> "192.0.2.10".equals(port.fields.get("address"))).findFirst().orElseThrow();
        Assert.assertEquals("udp", wsdd.fields.get("protocol"));
        Assert.assertEquals("3702", wsdd.fields.get("port"));
        Assert.assertEquals("192.0.2.10", wsdd.fields.get("address"));
        Assert.assertEquals("udp | 192.0.2.10 | 3702", wsdd.key);
    }

    @Test
    public void enabledServices() throws Exception
    {
        List<Record> services = parsed("enabled-services");
        Assert.assertEquals(20, services.size());
        Assert.assertEquals("accounts-daemon.service", services.get(0).key);
        Assert.assertEquals("enabled", services.get(0).fields.get("state"));
    }

    /** without systemd (SysV init, EL6): the step's chkconfig branch, run on chkconfig --list's output, gives the same records - xinetd's left out */
    @Test
    public void enabledServicesWithSysvInit() throws Exception
    {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document document = factory.newDocumentBuilder().parse(new File("resources/defaults/tasks/enabled-services.xml"));
        String exec = ((Element) document.getDocumentElement().getElementsByTagName("step").item(0)).getAttribute("exec");
        Assert.assertTrue(exec, exec.contains("[ -d /run/systemd/system ]") && exec.contains("chkconfig --list"));
        String sysv = exec.replace("[ -d /run/systemd/system ]", "false").replace("chkconfig --list", "cat " + new File("tests/com/delcyon/capo/tasks/samples/chkconfig-list.txt").getAbsolutePath());
        Process process = new ProcessBuilder("/bin/sh", "-c", sysv).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        Assert.assertEquals(output, 0, process.waitFor());
        List<Record> services = records("enabled-services").records(output);
        Assert.assertEquals(output, 5, services.size());
        Assert.assertEquals("auditd.service", services.get(0).key);
        Assert.assertEquals("enabled", services.get(0).fields.get("state"));
        Assert.assertEquals("disabled", services.get(2).fields.get("state"));
    }

    @Test
    public void kernelModules() throws Exception
    {
        List<Record> modules = parsed("kernel-modules");
        Assert.assertEquals("the header is skipped", 14, modules.size());
        Assert.assertNotEquals("Module", modules.get(0).key);
    }

    /** an AIDE report as 0.18 and 0.19 write one (made up in its format, not taken from a machine): each path under Added, Removed and Changed entries */
    @Test
    public void aideCheck() throws Exception
    {
        List<Record> changes = parsed("aide-check");
        Assert.assertEquals(5, changes.size());
        Map<String, Record> byKey = records("aide-check").byKey(changes);
        Assert.assertTrue(byKey.keySet().toString(), byKey.containsKey("added | /etc/sudoers.d/admins"));
        Assert.assertTrue(byKey.containsKey("added | /root/setupScripts"));
        Assert.assertTrue(byKey.containsKey("removed | /etc/cron.d/old-job"));
        Assert.assertEquals("f ... .C...", byKey.get("changed | /etc/ssh/sshd_config").fields.get("what"));
        Assert.assertEquals("f ... p ....", byKey.get("changed | /etc/login.defs").fields.get("what"));
        for (Record change : changes)
        {
            Assert.assertFalse("the detail section's File: lines aren't changes", change.fields.get("path").contains("File"));
        }
        //aide-update's records are the same
        Assert.assertEquals(5, records("aide-update").records(Files.readString(new File("tests/com/delcyon/capo/tasks/samples/aide-check.txt").toPath())).size());
    }
}
