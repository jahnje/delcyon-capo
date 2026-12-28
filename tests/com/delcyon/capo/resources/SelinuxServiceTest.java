package com.delcyon.capo.resources;

import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.resources.SelinuxService.Denial;
import com.delcyon.capo.resources.SelinuxService.Module;
import com.delcyon.capo.resources.SelinuxService.SeBoolean;

public class SelinuxServiceTest
{
    private static final String AUDIT = String.join("\n",
            "----",
            "time->Mon Dec 28 07:00:01 2026",
            "type=PROCTITLE msg=audit(1798462801.123:4410): proctitle=2F7573722F7362696E2F6169646500",
            "type=AVC msg=audit(1798462801.123:4410): avc:  denied  { read } for  pid=4021 comm=\"aide\" name=\"shadow\" dev=\"dm-0\" ino=1234 scontext=system_u:system_r:aide_t:s0 tcontext=system_u:object_r:shadow_t:s0 tclass=file permissive=0",
            "----",
            "type=AVC msg=audit(1798462901.500:4420): avc:  denied  { read } for  pid=4030 comm=\"aide\" name=\"gshadow\" dev=\"dm-0\" ino=1240 scontext=system_u:system_r:aide_t:s0 tcontext=system_u:object_r:shadow_t:s0 tclass=file permissive=0",
            "----",
            "type=AVC msg=audit(1798462000.000:4400): avc:  denied  { name_connect } for  pid=900 comm=\"java\" dest=5432 scontext=system_u:system_r:jetty_t:s0 tcontext=system_u:object_r:postgresql_port_t:s0 tclass=tcp_socket permissive=1",
            "type=SYSCALL msg=audit(1798462000.000:4400): arch=c000003e syscall=42 success=yes exit=0");

    @Test
    public void denialsAreGroupedTheSameWayTheyWereDenied()
    {
        List<Denial> denials = new SelinuxService(null).groupDenials(AUDIT);
        Assert.assertEquals(2, denials.size());
        Denial aide = denials.get(0);
        Assert.assertEquals("the most recent first", "aide", aide.command);
        Assert.assertEquals(2, aide.count);
        Assert.assertEquals("aide_t", aide.source);
        Assert.assertEquals("shadow_t", aide.target);
        Assert.assertEquals("file", aide.targetClass);
        Assert.assertEquals("read", aide.permissions);
        Assert.assertEquals("shadow", aide.path);
        Assert.assertFalse(aide.permissive);
        Assert.assertEquals(1798462901000L, aide.last);
        Assert.assertEquals("its audit lines are kept for audit2allow", 2, aide.lines.size());
        Denial jetty = denials.get(1);
        Assert.assertEquals("jetty_t \u2192 postgresql_port_t tcp_socket { name_connect }", jetty.describe());
        Assert.assertTrue(jetty.permissive);
    }

    @Test
    public void nothingDeniedIsNoDenials()
    {
        Assert.assertTrue(new SelinuxService(null).groupDenials("").isEmpty());
    }

    @Test
    public void booleansAndModules()
    {
        SeBoolean changed = new SeBoolean("httpd_can_network_connect\ton\toff\tAllow httpd to can network connect");
        Assert.assertTrue(changed.on);
        Assert.assertTrue(changed.isChanged());
        Assert.assertFalse("no default known: not changed", new SeBoolean("x\ton\t\t").isChanged());
        Assert.assertTrue(new Module("400\tcapo_aide\tpp\tenabled").isLocal());
        Assert.assertFalse(new Module("100\tabrt\tpp\tenabled").isLocal());
        Assert.assertFalse(new Module("400\told\tcil\tdisabled").enabled);
    }
}
