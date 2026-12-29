package com.delcyon.capo.controller.elements;

import java.io.File;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

/** FB24955: SysV init (EL6) starts and stops services through its service command */
public class ServicesElementTest
{
    @Test
    public void sysvGoesThroughServiceWhenItsThere()
    {
        SysvInit element = new SysvInit() {};
        File script = new File("/etc/rc.d/init.d/postfix");
        Assert.assertEquals(List.of("/sbin/service", "postfix", "restart"), element.sysvCommand("restart", "postfix", "/sbin/service", script));
        Assert.assertEquals(List.of("/sbin/service", "postfix", "status"), element.sysvCommand("status", "postfix", "/sbin/service", script));
        //no service command: the script itself
        Assert.assertEquals(List.of("/etc/rc.d/init.d/postfix", "stop"), element.sysvCommand("stop", "postfix", null, script));
    }
}
