package com.delcyon.capo.compare;

import java.util.List;

import org.junit.Assert;
import org.junit.Test;

/** FB24955: moving what's set up on one machine to another - what each of its files is for */
public class OriginsTest
{
    private final CompareService compare = new CompareService(null, null);

    @Test
    public void packageNames()
    {
        Assert.assertEquals("openssh-server", compare.packageName("openssh-server-5.3p1-104.el6.x86_64"));
        Assert.assertEquals("httpd", compare.packageName("httpd-2.2.15-39.el6.x86_64"));
        Assert.assertEquals("apache2", compare.packageName("apache2"));
    }

    /** a service whose name is part of the path, the longest first; else its package; else where it is */
    @Test
    public void groups()
    {
        List<String> services = List.of("gal-web", "network", "smb", "gal");
        Assert.assertEquals("service gal-web", compare.group("/etc/init.d/gal-web", "", services));
        Assert.assertEquals("service gal-web", compare.group("/opt/gal-web/conf/server.xml", "", services));
        Assert.assertEquals("service smb", compare.group("/etc/samba/smb.conf", "samba-common", services));
        Assert.assertEquals("service network", compare.group("/etc/sysconfig/network-scripts/ifcfg-eth0", "initscripts", services));
        Assert.assertEquals("package postfix", compare.group("/etc/postfix/main.cf", "postfix", services));
        Assert.assertEquals("no package: /home/jeremiah", compare.group("/home/jeremiah/.bashrc", "", services));
        Assert.assertEquals("no package: /etc", compare.group("/etc/fstab", "", services));
        Assert.assertEquals("service gal-web", compare.group("/etc/rc.d/rc3.d/S99gal-web", "", services));
        Assert.assertEquals("generated: alternatives", compare.group("/etc/alternatives/java", "", services));
        Assert.assertEquals("generated: SELinux's compiled policy", compare.group("/etc/selinux/targeted/modules/active/base.pp", "", services));
        Assert.assertEquals("no package: /etc/selinux", compare.group("/etc/selinux/targeted/contexts/files/file_contexts.local", "", services));
        //a name only part of a word isn't the service
        Assert.assertEquals("no package: /etc", compare.group("/etc/smbusers", "", services));
    }

    /** where a service's linked init script lives: its target's directory, the one above a bin; none in a package's place */
    @Test
    public void homes()
    {
        Assert.assertEquals("/var/jetty-6.1.15", compare.home("/etc/rc.d/init.d/gal-web", "/var/jetty-6.1.15/bin/jetty.sh"));
        Assert.assertEquals("/opt/app", compare.home("/etc/init.d/app", "../../../opt/app/app.sh"));
        Assert.assertNull(compare.home("/etc/systemd/system/x.service", "/usr/lib/systemd/system/x.service"));
        Assert.assertNull(compare.home("/etc/init.d/x", ""));
    }
}
