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
    public void aDenialWithTheNodeFirstIsRead()
    {
        //auditd with name_format = hostname, as on axy.gal
        String audit = "node=axy.gal type=AVC msg=audit(1798675629.126:1119): avc:  denied  { read } for  pid=542054 comm=\"java\" name=\"featurebase.jar\" dev=\"sda1\" ino=131368 scontext=system_u:system_r:featurebase_t:s0 tcontext=unconfined_u:object_r:var_t:s0 tclass=file permissive=1";
        List<Denial> denials = new SelinuxService(null, null).groupDenials(audit);
        Assert.assertEquals(1, denials.size());
        Assert.assertEquals("featurebase_t", denials.get(0).source);
        Assert.assertEquals("var_t", denials.get(0).target);
        Assert.assertTrue(denials.get(0).permissive);
        Assert.assertTrue("kept without the node, as audit2why takes it", denials.get(0).lines.get(0).startsWith("type=AVC"));
    }

    @Test
    public void denialsAreGroupedTheSameWayTheyWereDenied()
    {
        List<Denial> denials = new SelinuxService(null, null).groupDenials(AUDIT);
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
    public void onlyWhatWasDeniedSinceShows()
    {
        SelinuxService service = new SelinuxService(null, null);
        //the two at ...801 are before; the one at ...901 is at the time asked for (its ms dropped)
        List<Denial> since = service.groupDenials(AUDIT, 1798462901999L);
        Assert.assertEquals(1, since.size());
        Assert.assertEquals(1, since.get(0).count);
        Assert.assertEquals(2, service.groupDenials(AUDIT, 0).size());
        Assert.assertTrue(service.groupDenials(AUDIT, 1798462999000L).isEmpty());
    }

    @Test
    public void aModuleSaysWhenItWasInstalled()
    {
        Assert.assertEquals(1798462801000L, new Module("400\twazuh_control\tpp\tenabled\t1798462801000").installed);
        Assert.assertEquals("an older client doesn't say", 0, new Module("400\twazuh_control\tpp\tenabled").installed);
    }

    @Test
    public void nothingDeniedIsNoDenials()
    {
        Assert.assertTrue(new SelinuxService(null, null).groupDenials("").isEmpty());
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

    @Test
    public void aModulesNameAndVersionComeFromItsModuleLine()
    {
        String source = "# made by audit2allow\n\nmodule wazuh_control 1.2.3;\n\nrequire {\n\ttype init_t;\n}\n";
        Assert.assertEquals("wazuh_control", new SelinuxService(null, null).declaredName(source));
        Assert.assertEquals("1.2.3", new SelinuxService.LibraryModule("wazuh_control", source).version);
        Assert.assertEquals("selinux/wazuh_control.te", new SelinuxService.LibraryModule("wazuh_control", source).file());
        //the reference policy's style, as sepolicy generate writes it
        String generated = "policy_module(wazuh_control, 1.0.0)\n\ntype wazuh_control_t;\n";
        Assert.assertEquals("wazuh_control", new SelinuxService(null, null).declaredName(generated));
        SelinuxService.LibraryModule module = new SelinuxService.LibraryModule("wazuh_control", generated, "## <summary>interfaces</summary>", "/var/ossec/bin/wazuh-control -- gen_context(...)");
        Assert.assertEquals("1.0.0", module.version);
        Assert.assertTrue(module.isReferenceStyle());
        Assert.assertEquals("wazuh_control.te, .if, .fc", module.files());
        Assert.assertFalse(new SelinuxService.LibraryModule("wazuh_control", source).isReferenceStyle());
        for (String notOne : new String[] { "", "require { type init_t; }", "module 9bad 1.0;" })
        {
            try
            {
                new SelinuxService(null, null).declaredName(notOne);
                Assert.fail("not a module: " + notOne);
            }
            catch (IllegalArgumentException expected)
            {
                //it says why
            }
        }
    }

    private SelinuxService.SettingStatus compared(SelinuxService.Kept kept, String kind, String name, String value, SelinuxService.LibraryModule library) throws Exception
    {
        SelinuxService.SettingStatus status = new SelinuxService.SettingStatus(new com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux(new com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted(kind, name, value)));
        new SelinuxService(null, null).compare(status, kept, library);
        return status;
    }

    /** whether each setting is as its policy says, beside the last read */
    @Test
    public void aSettingIsAsItsPolicySaysOrNot() throws Exception
    {
        String mode = com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODE;
        String bool = com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.BOOLEAN;
        String module = com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODULE;
        SelinuxService.Kept kept = new SelinuxService.Kept();
        Assert.assertTrue("not read yet", compared(kept, mode, "", "enforcing", null).problem.startsWith("not read yet"));
        kept.status = new SelinuxService.Status();
        kept.status.enabled = true;
        kept.status.mode = "permissive";
        kept.status.bootMode = "enforcing";
        kept.statusRead = 1;
        SelinuxService.SettingStatus enforcing = compared(kept, mode, "", "enforcing", null);
        Assert.assertFalse("permissive now, enforcing at boot: not so until it's set now", enforcing.inPlace);
        Assert.assertTrue(enforcing.isApplicable());
        kept.status.mode = "enforcing";
        Assert.assertTrue(compared(kept, mode, "", "enforcing", null).inPlace);
        //disabled at boot, still on: only a reboot does it
        kept.status.bootMode = "disabled";
        SelinuxService.SettingStatus disabled = compared(kept, mode, "", "disabled", null);
        Assert.assertFalse(disabled.inPlace);
        Assert.assertFalse(disabled.isApplicable());
        Assert.assertTrue(disabled.problem.contains("reboot"));

        kept.booleans = List.of(new SeBoolean("httpd_can_network_connect\ton\toff\tAllow HTTPD scripts to connect\t"), new SeBoolean("abrt_anon_write\toff\toff\tAllow ABRT\tlocal"));
        kept.booleansRead = 1;
        Assert.assertFalse("on now, off at boot: not so", compared(kept, bool, "httpd_can_network_connect", "on", null).inPlace);
        Assert.assertTrue(compared(kept, bool, "abrt_anon_write", "off", null).inPlace);
        Assert.assertTrue(kept.booleans.get(1).local);
        Assert.assertFalse(compared(kept, bool, "no_such", "on", null).isApplicable());

        kept.modules = List.of(new Module("400\twazuh_control\tpp\tenabled"), new Module("400\told_thing\tpp\tdisabled"));
        kept.modulesRead = 1;
        SelinuxService.LibraryModule library = new SelinuxService.LibraryModule("wazuh_control", "policy_module(wazuh_control, 1.0.0)\n");
        Assert.assertTrue("installed, not by capo: which version isn't known - so", compared(kept, module, "wazuh_control", "installed", library).inPlace);
        kept.installed.put("wazuh_control", "an older source's hash");
        SelinuxService.SettingStatus older = compared(kept, module, "wazuh_control", "installed", library);
        Assert.assertFalse(older.inPlace);
        Assert.assertEquals("installed, not the library's version", older.now);
        kept.installed.put("wazuh_control", new SelinuxService(null, null).sourceHash(library.source, null, null));
        Assert.assertTrue(compared(kept, module, "wazuh_control", "installed", library).inPlace);
        Assert.assertFalse("disabled isn't installed and enabled", compared(kept, module, "old_thing", "installed", library).inPlace);
        Assert.assertFalse(compared(kept, module, "old_thing", "removed", null).inPlace);
        Assert.assertTrue(compared(kept, module, "gone", "removed", null).inPlace);
        Assert.assertFalse("not in the library: can't be applied", compared(kept, module, "gone", "installed", null).isApplicable());
    }

    /** what the client's compare says, as a comparison */
    @Test
    public void comparisonsAreRead()
    {
        SelinuxService service = new SelinuxService(null, null);
        SelinuxService.Comparison same = new SelinuxService.Comparison();
        service.parseComparison("SAME\n", same);
        Assert.assertEquals("same", same.state);
        SelinuxService.Comparison different = new SelinuxService.Comparison();
        different.version = "1.0.11";
        service.parseComparison("DIFFERENT\n-(allow wazuh_control_t self (capability (kill)))\n+(typeattributeset cil_gen_require var_t)\n", different);
        Assert.assertEquals("different", different.state);
        Assert.assertEquals(List.of("(allow wazuh_control_t self (capability (kill)))"), different.onlyInstalled);
        Assert.assertEquals(List.of("(typeattributeset cil_gen_require var_t)"), different.onlyLibrary);
        Assert.assertEquals("installed, but not the library's 1.0.11 (1 lines only installed, 1 only in the library's)", different.describe());
        SelinuxService.Comparison none = new SelinuxService.Comparison();
        service.parseComparison("NOT-INSTALLED\nlibsemanage: module not found\n", none);
        Assert.assertEquals("not installed", none.describe());
        SelinuxService.Comparison failed = new SelinuxService.Comparison();
        service.parseComparison("BUILD-FAILED\nwazuh_control.te:3:ERROR 'x'", failed);
        Assert.assertEquals("build-failed", failed.state);
        Assert.assertTrue(failed.output.startsWith("wazuh_control.te:3"));
    }

    @Test
    public void aCountLooksBackFarEnough()
    {
        SelinuxService service = new SelinuxService(null, null);
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        //noon on the 15th
        long now = java.time.LocalDateTime.of(2026, 12, 15, 12, 0).atZone(zone).toInstant().toEpochMilli();
        long hour = 60 * 60 * 1000L;
        Assert.assertEquals("today", service.sinceKeyword(now - 3 * hour, now));
        //just after midnight: too close to say it's today on the client's clock
        Assert.assertEquals("yesterday", service.sinceKeyword(now - 12 * hour + 10 * 60 * 1000L, now));
        Assert.assertEquals("yesterday", service.sinceKeyword(now - 24 * hour, now));
        Assert.assertEquals("this-month", service.sinceKeyword(now - 5 * 24 * hour, now));
        Assert.assertEquals("boot", service.sinceKeyword(now - 40 * 24 * hour, now));
    }

    @Test
    public void aCountSaysItsDomains()
    {
        SelinuxService.DenialCount count = new SelinuxService.DenialCount();
        count.byDomain.put("httpd_t", new java.util.LinkedHashMap<String, Integer>(java.util.Map.of("file", 6)));
        count.byDomain.get("httpd_t").put("dir", 2);
        Assert.assertEquals(8, count.count("httpd_t"));
        Assert.assertEquals(0, count.count("sshd_t"));
        Assert.assertEquals("httpd_t 8 (file 6, dir 2)", count.describe());
    }
}
