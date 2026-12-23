package com.delcyon.capo.server;

import org.junit.Assert;
import org.junit.Test;

public class ReleaseServiceOSTagTest
{
    private final ReleaseService releaseService = new ReleaseService();

    @Test
    public void redHatAndItsRebuildsAreElAndTheirMajorVersion()
    {
        Assert.assertEquals("el9", releaseService.osTag("almalinux", "rhel centos fedora", "9.6"));
        Assert.assertEquals("el10", releaseService.osTag("rhel", "fedora", "10.0"));
        Assert.assertEquals("el8", releaseService.osTag("rocky", "rhel centos fedora", "8.10"));
        //EL6: no os-release; the client reads /etc/redhat-release ("Scientific Linux release 6.7 (Carbon)": scientific, like rhel)
        Assert.assertEquals("el6", releaseService.osTag("scientific", "rhel", "6.7"));
        Assert.assertEquals("el6", releaseService.osTag("scientific", "", "6.10"));
        Assert.assertEquals("el6", releaseService.osTag("centos", "rhel", "6.9"));
        Assert.assertEquals("el6", releaseService.osTag("centos", "", "6"));
        Assert.assertEquals("el9", releaseService.osTag("ol", "fedora", "9.4"));
        Assert.assertEquals("el9", releaseService.osTag("someclone", "rhel fedora", "9"));
    }

    @Test
    public void othersAreTheirIdAndMajorVersion()
    {
        Assert.assertEquals("fedora43", releaseService.osTag("fedora", "", "43"));
        Assert.assertEquals("ubuntu24", releaseService.osTag("ubuntu", "debian", "24.04"));
        Assert.assertEquals("debian12", releaseService.osTag("debian", "", "12"));
        Assert.assertEquals("arch", releaseService.osTag("arch", "", ""));
        Assert.assertEquals("", releaseService.osTag("", "", "9"));
    }
}
