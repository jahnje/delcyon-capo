package com.delcyon.capo.resources;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.resources.DiskUsageService.Sizing;

/** the disk-usage task's output read: the filesystem, the directories' sizes, the files deleted but held open */
public class DiskUsageServiceTest
{
    private static final String OUTPUT = "== df\n"
            //EL6's df -P puts a long device name on a line of its own in some versions: the numbers are the last five
            + "/dev/mapper/VolGroup-lv_root 8890601472 7928967168 503197696      95% /\n"
            + "== du\n"
            + "1048576\t/var/log/audit\n"
            + "6291456\t/var/log\n"
            + "5368709120\t/var/lib/mysql\n"
            + "5469372416\t/var/lib\n"
            + "5475663872\t/var\n"
            + "du: cannot read directory '/proc/1/fd': Permission denied\n"
            + "7516192768\t/\n"
            + "== held\n"
            + "209715200\t1234\trsyslogd\t/var/log/messages-old\n"
            + "== done\n";

    private Sizing sized()
    {
        Sizing sizing = new Sizing();
        sizing.path = "/";
        new DiskUsageService(null).read(sizing, OUTPUT);
        return sizing;
    }

    @Test
    public void itsFilesystem()
    {
        Sizing sizing = sized();
        Assert.assertEquals("/dev/mapper/VolGroup-lv_root", sizing.device);
        Assert.assertEquals("/", sizing.mount);
        Assert.assertEquals(8890601472L, sizing.size);
        Assert.assertEquals(7928967168L, sizing.used);
        Assert.assertEquals(503197696L, sizing.available);
    }

    @Test
    public void itsDirectories()
    {
        Sizing sizing = sized();
        Assert.assertEquals(5368709120L, sizing.sizeOf("/var/lib/mysql"));
        Assert.assertEquals(7516192768L, sizing.sizeOf("/"));
        //under 1 MB, or another filesystem
        Assert.assertEquals(0, sizing.sizeOf("/var/spool"));
        //du's complaint isn't a size
        Assert.assertEquals(6, sizing.directories.size());
        Assert.assertTrue(sizing.covers("/var/lib"));
    }

    @Test
    public void aSizingCoversWhatsUnderIt()
    {
        Sizing sizing = new Sizing();
        sizing.path = "/var";
        Assert.assertTrue(sizing.covers("/var"));
        Assert.assertTrue(sizing.covers("/var/log"));
        Assert.assertFalse(sizing.covers("/variable"));
        Assert.assertFalse(sizing.covers("/"));
        Assert.assertEquals(-1, sizing.sizeOf("/home"));
    }

    @Test
    public void heldOpen()
    {
        Sizing sizing = sized();
        Assert.assertEquals(1, sizing.held.size());
        Assert.assertEquals("rsyslogd", sizing.held.get(0).command);
        Assert.assertEquals("/var/log/messages-old", sizing.held.get(0).path);
        Assert.assertEquals(209715200L, sizing.heldBytes());
    }
}
