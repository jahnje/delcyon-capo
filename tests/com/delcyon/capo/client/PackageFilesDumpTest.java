package com.delcyon.capo.client;

import org.junit.Assert;
import org.junit.Test;

/** FB24955: rpm's lines of every package's files as the dump the server keeps has them */
public class PackageFilesDumpTest
{
    @Test
    public void rpmLinesConverted()
    {
        ClientPackages packages = new ClientPackages();
        //EL6: no epoch, no header digest, no algorithm (md5), a config file, rpm's "everything" verify flags
        Assert.assertEquals("/etc/ssh/sshd_config\topenssh-server-5.3p1-123.el6.x86_64\t\t1\tabc\t0600\troot\troot\ttrue\t\t4294967295\tfalse",
                packages.packageFileLine("/etc/ssh/sshd_config\topenssh-server\t(none)\t5.3p1\t123.el6\tx86_64\t(none)\t(none)\tabc\t100600\troot\troot\t1\t\t4294967295"));
        //an epoch, sha256, a %ghost file, %verify(not md5 size mtime)
        Assert.assertEquals("/var/log/wtmp\tinitscripts-1:9.49-1.el10.x86_64\thhh\t8\t\t0664\troot\tutmp\tfalse\t\t88\ttrue",
                packages.packageFileLine("/var/log/wtmp\tinitscripts\t1\t9.49\t1.el10\tx86_64\thhh\t8\t\t100664\troot\tutmp\t64\t\t88"));
        //a symlink's target
        Assert.assertEquals("/etc/init.d\tchkconfig-1.3-1.el6.x86_64\t\t1\t\t0777\troot\troot\tfalse\trc.d/init.d\t4294967295\tfalse",
                packages.packageFileLine("/etc/init.d\tchkconfig\t(none)\t1.3\t1.el6\tx86_64\t(none)\t1\t\t120777\troot\troot\t0\trc.d/init.d\t-1"));
        //%verify(not md5 size mtime), as rpm prints it
        Assert.assertTrue(packages.packageFileLine("/etc/passwd\tsetup\t(none)\t2.8.14\t20.el6\tnoarch\t(none)\t8\tabc\t100644\troot\troot\t17\t\t4294967261").endsWith("\t4294967261\tfalse"));
        Assert.assertTrue(packages.packageFileLine("/etc/passwd\tsetup\t(none)\t2.8.14\t20.el6\tnoarch\t(none)\t8\tabc\t100644\troot\troot\t17\t\t-35").endsWith("\t4294967261\tfalse"));
        Assert.assertNull(packages.packageFileLine("(contains no files)"));
    }
}
