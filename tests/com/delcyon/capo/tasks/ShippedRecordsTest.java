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
