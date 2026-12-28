package com.delcyon.capo.resources;

import java.util.List;

import org.junit.Assert;
import org.junit.Test;

/** reading a module's sources, and adding rules from denials, labels and start domains to them */
public class PolicyModuleTest
{
    private static final String WAZUH_TE = String.join("\n", "policy_module(wazuh_control, 1.0.0)", "", "type wazuh_control_t;", "type wazuh_control_exec_t;", "init_daemon_domain(wazuh_control_t, wazuh_control_exec_t)", "", "permissive wazuh_control_t;", "",
            "allow wazuh_control_t self:fifo_file rw_fifo_file_perms;", "allow wazuh_control_t var_log_t:file { open read };", "", "files_read_etc_files(wazuh_control_t)", "");
    private static final String WAZUH_FC = "/var/ossec/bin/wazuh-control\t\t--\tgen_context(system_u:object_r:wazuh_control_exec_t,s0)\n";

    @Test
    public void aModuleSaysWhatItDeclaresAllowsAndLabels()
    {
        PolicyModule module = new PolicyModule("wazuh_control", WAZUH_TE, WAZUH_FC);
        Assert.assertTrue(module.referenceStyle);
        Assert.assertEquals(List.of("wazuh_control_t", "wazuh_control_exec_t"), List.copyOf(module.declaredTypes));
        Assert.assertEquals(List.of("wazuh_control_t"), List.copyOf(module.permissive));
        Assert.assertEquals(List.of("open", "read"), List.copyOf(module.allowed("wazuh_control_t", "var_log_t", "file")));
        Assert.assertEquals(List.of("rw_fifo_file_perms"), List.copyOf(module.allowed("wazuh_control_t", "wazuh_control_t", "fifo_file")));
        Assert.assertEquals("wazuh_control_exec_t", module.contexts.get(0).type);
        Assert.assertEquals("--", module.contexts.get(0).kind);
    }

    @Test
    public void rulesFromDenialsAreAddedWithWhatTheyNeed()
    {
        PolicyModule module = new PolicyModule("wazuh_control", WAZUH_TE, WAZUH_FC);
        PolicyModule.Change change = new PolicyModule.Change();
        change.rules.add(new PolicyModule.Allow("wazuh_control_t", "var_t", "file", List.of("read", "open")));
        change.rules.add(new PolicyModule.Allow("wazuh_control_t", "var_t", "file", List.of("getattr")));
        change.rules.add(new PolicyModule.Allow("wazuh_control_t", "var_log_t", "file", List.of("read", "getattr")));
        change.rules.add(new PolicyModule.Allow("wazuh_control_t", "wazuh_control_t", "capability", List.of("dac_override")));
        change.rules.add(new PolicyModule.Allow("wazuh_control_t", "var_log_t", "file", List.of("open")));
        PolicyModule.Changed changed = module.apply(change);
        Assert.assertEquals(List.of("gen_require(`", "\ttype var_t;", "\ttype var_log_t;", "')", "allow wazuh_control_t var_t:file { getattr open read };", "allow wazuh_control_t var_log_t:file { getattr };", "allow wazuh_control_t self:capability { dac_override };"), changed.addedTe);
        Assert.assertTrue(changed.te.startsWith("policy_module(wazuh_control, 1.0.1)"));
        Assert.assertTrue("what was there stays", changed.te.contains("files_read_etc_files(wazuh_control_t)\n"));
        Assert.assertEquals(WAZUH_FC, changed.fc);
        //all of it allowed already: nothing changes
        PolicyModule.Change again = new PolicyModule.Change();
        again.rules.add(new PolicyModule.Allow("wazuh_control_t", "var_log_t", "file", List.of("read")));
        PolicyModule.Changed same = module.apply(again);
        Assert.assertEquals(WAZUH_TE, same.te);
        Assert.assertEquals(1, same.notes.size());
    }

    @Test
    public void labelsAndStartDomainsAreAdded()
    {
        PolicyModule module = new PolicyModule("wazuh_control", WAZUH_TE, WAZUH_FC);
        PolicyModule.Change change = new PolicyModule.Change();
        change.labels.add(new PolicyModule.FileContext("/var/ossec/logs(/.*)?", "", "wazuh_log_t", true));
        PolicyModule.StartDomain start = new PolicyModule.StartDomain();
        start.program = "/usr/bin/rpm";
        start.domain = "rpm_t";
        start.execType = "rpm_exec_t";
        start.startedBy = "wazuh_control_t";
        start.labeledNow = "rpm_exec_t";
        change.domains.add(start);
        PolicyModule.StartDomain own = new PolicyModule.StartDomain();
        own.program = "/var/ossec/bin/wazuh-modulesd";
        own.domain = "wazuh_modulesd_t";
        own.execType = "wazuh_modulesd_exec_t";
        own.startedBy = "wazuh_control_t";
        own.newDomain = true;
        change.domains.add(own);
        PolicyModule.Changed changed = module.apply(change);
        Assert.assertEquals(List.of("gen_require(`", "\ttype rpm_t;", "\ttype rpm_exec_t;", "')", "type wazuh_log_t;", "files_type(wazuh_log_t)", "type wazuh_modulesd_t;", "type wazuh_modulesd_exec_t;", "domain_type(wazuh_modulesd_t)", "domain_entry_file(wazuh_modulesd_t, wazuh_modulesd_exec_t)", "role system_r types wazuh_modulesd_t;", "permissive wazuh_modulesd_t;",
                "domtrans_pattern(wazuh_control_t, rpm_exec_t, rpm_t)", "domtrans_pattern(wazuh_control_t, wazuh_modulesd_exec_t, wazuh_modulesd_t)"), changed.addedTe);
        Assert.assertEquals(List.of("/var/ossec/logs(/.*)?\t\tgen_context(system_u:object_r:wazuh_log_t,s0)", "/var/ossec/bin/wazuh-modulesd\t\t--\tgen_context(system_u:object_r:wazuh_modulesd_exec_t,s0)"), changed.addedFc);
        Assert.assertTrue(changed.fc.startsWith(WAZUH_FC.trim() + "\n\n# added from capo\n"));
    }

    @Test
    public void aPlainModuleRequiresClassesAndCantStartDomains()
    {
        PolicyModule module = new PolicyModule("mine", "module mine 1.0;\n\nrequire {\n\ttype httpd_t;\n}\n", "");
        Assert.assertFalse(module.referenceStyle);
        PolicyModule.Change change = new PolicyModule.Change();
        change.rules.add(new PolicyModule.Allow("httpd_t", "var_t", "file", List.of("read")));
        change.labels.add(new PolicyModule.FileContext("/srv/web(/.*)?", "", "web_content_t", true));
        PolicyModule.Changed changed = module.apply(change);
        Assert.assertTrue(changed.te.startsWith("module mine 1.1;"));
        Assert.assertEquals(List.of("httpd_t"), List.copyOf(module.requiredTypes));
        Assert.assertTrue(module.declaredTypes.isEmpty());
        Assert.assertEquals(List.of("require {", "\ttype var_t;", "\tattribute file_type;", "\tclass file { read };", "}", "type web_content_t;", "typeattribute web_content_t file_type;", "allow httpd_t var_t:file { read };"), changed.addedTe);
        Assert.assertEquals("/srv/web(/.*)?\t\tsystem_u:object_r:web_content_t:s0\n", changed.fc.substring(changed.fc.indexOf('\n') + 1));
        PolicyModule.Change domain = new PolicyModule.Change();
        PolicyModule.StartDomain start = new PolicyModule.StartDomain();
        start.program = "/usr/bin/x";
        start.domain = "x_t";
        start.execType = "x_exec_t";
        domain.domains.add(start);
        Assert.assertThrows(IllegalArgumentException.class, () -> module.apply(domain));
        PolicyModule.Change nonsense = new PolicyModule.Change();
        nonsense.rules.add(new PolicyModule.Allow("httpd_t; allow x", "var_t", "file", List.of("read")));
        Assert.assertThrows(IllegalArgumentException.class, () -> module.apply(nonsense));
    }

    @Test
    public void audit2whySaysWhetherItsAllowedNow()
    {
        SelinuxService service = new SelinuxService(null, null);
        Assert.assertEquals("missing", service.readWhy("\nWas caused by:\nMissing type enforcement (TE) allow rule.\n\nYou can use audit2allow to generate a loadable module to allow this access.\n").state);
        Assert.assertEquals("allowed", service.readWhy("Was caused by:\nUnknown - would be allowed by active policy\nPossible mismatch between this policy and the one under which the audit message was generated.\n").state);
        SelinuxService.Why bool = service.readWhy("Was caused by:\nThe boolean httpd_can_network_connect was set incorrectly.\nDescription:\nAllow httpd to can network connect\n\nAllow access by executing:\n# setsebool -P httpd_can_network_connect 1\n");
        Assert.assertEquals("boolean", bool.state);
        Assert.assertEquals("httpd_can_network_connect", bool.booleanName);
    }

    @Test
    public void riskyDenialsAreSaidSo()
    {
        SelinuxTrace tracer = new SelinuxTrace();
        SelinuxService.Denial run = new SelinuxService.Denial();
        run.source = "wazuh_control_t";
        run.target = "rpm_exec_t";
        run.permissions = "execute execute_no_trans";
        run.path = "/usr/bin/rpm";
        Assert.assertTrue(tracer.caution(run).contains("a domain of its own"));
        SelinuxService.Denial read = new SelinuxService.Denial();
        read.source = "wazuh_control_t";
        read.target = "var_log_t";
        read.permissions = "read open";
        Assert.assertEquals("", tracer.caution(read));
        read.target = "shadow_t";
        Assert.assertTrue(tracer.caution(read).contains("shadow_t"));
        SelinuxService.Denial write = new SelinuxService.Denial();
        write.source = "x_t";
        write.target = "bin_t";
        write.permissions = "write";
        Assert.assertTrue(tracer.caution(write).contains("changes bin_t"));
        write.target = "etc_t";
        Assert.assertTrue(tracer.caution(write).startsWith("etc_t is every file under /etc"));
    }

    @Test
    public void labelingMovesRulesOffACatchAllType() throws Exception
    {
        String te = "policy_module(wazuh_control, 1.0.1)\ntype wazuh_control_t;\ntype wazuh_control_exec_t;\ninit_daemon_domain(wazuh_control_t, wazuh_control_exec_t)\ngen_require(`\n\ttype var_t;\n')\nallow wazuh_control_t var_t:file { getattr open read };\nallow wazuh_control_t self:fifo_file rw_fifo_file_perms;\n";
        PolicyModule module = new PolicyModule("wazuh_control", te, "/var/ossec/bin/wazuh-control\t--\tgen_context(system_u:object_r:wazuh_control_exec_t,s0)\n");
        PolicyModule.Change change = new PolicyModule.Change();
        PolicyModule.FileContext label = new PolicyModule.FileContext("/var/ossec(/.*)?", "", "wazuh_var_t", true);
        label.replaces = "var_t";
        change.labels.add(label);
        change.rules.add(new PolicyModule.Allow("wazuh_control_t", "var_t", "file", List.of("write", "create")));
        PolicyModule.Changed changed = module.apply(change);
        Assert.assertEquals(List.of("allow wazuh_control_t var_t:file { getattr open read };"), changed.removedTe);
        Assert.assertFalse(changed.te.contains(" var_t:file"));
        Assert.assertTrue(changed.te, changed.te.contains("allow wazuh_control_t wazuh_var_t:file { create getattr open read write };"));
        Assert.assertTrue(changed.te.contains("files_type(wazuh_var_t)"));
        Assert.assertTrue(changed.te.contains("policy_module(wazuh_control, 1.0.2)"));
        Assert.assertTrue(changed.fc.contains("/var/ossec(/.*)?\t\tgen_context(system_u:object_r:wazuh_var_t,s0)"));
        Assert.assertTrue(changed.te.contains("self:fifo_file"));
        Assert.assertEquals(List.of("2 rules on var_t moved to wazuh_var_t"), changed.moved);
    }

    @Test
    public void catchAllTypesAreCautioned()
    {
        SelinuxService.Denial denial = new SelinuxService.Denial();
        denial.source = "wazuh_control_t";
        denial.target = "var_t";
        denial.targetClass = "file";
        denial.permissions = "read";
        Assert.assertTrue(new SelinuxTrace().caution(denial).startsWith("var_t is every file under /var"));
    }

    @Test
    public void diffShowsWhatChanges()
    {
        PolicyModule module = new PolicyModule("x", "policy_module(x, 1.0.0)\n", "");
        List<String> diff = module.diff("a\nb\nc\nd\ne\nf\ng\n", "a\nb\nc\nd\nE\nf\ng\nh\n", 1);
        Assert.assertEquals(List.of("\u2026", " d", "-e", "+E", " f", " g", "+h"), diff);
    }

    @Test
    public void aLaterChangeGoesOnTheEndOfCaposSection() throws Exception
    {
        PolicyModule module = new PolicyModule("x", "policy_module(x, 1.0.1)\ntype x_t;\n\n########################################\n#\n# Added from capo (denials, labels, domains)\n#\nallow x_t etc_t:file { read };\n", "");
        PolicyModule.Change change = new PolicyModule.Change();
        change.rules.add(new PolicyModule.Allow("x_t", "etc_t", "file", List.of("write")));
        String te = module.apply(change).te;
        Assert.assertEquals(1, te.split("Added from capo", -1).length - 1);
        Assert.assertTrue(te, te.endsWith("allow x_t etc_t:file { read };\ngen_require(`\n\ttype etc_t;\n')\nallow x_t etc_t:file { write };\n"));
    }

    @Test
    public void macrosAreCalledOnce() throws Exception
    {
        PolicyModule module = new PolicyModule("wazuh_control", "policy_module(wazuh_control, 1.0.5)\ntype wazuh_control_t;\ndomain_use_interactive_fds(wazuh_control_t)\n", "");
        PolicyModule.Change change = new PolicyModule.Change();
        change.calls.add("domain_read_all_domains_state( wazuh_control_t )");
        change.calls.add("domain_use_interactive_fds(wazuh_control_t)");
        PolicyModule.Changed changed = module.apply(change);
        Assert.assertEquals(List.of("domain_read_all_domains_state(wazuh_control_t)"), changed.addedTe);
        Assert.assertEquals(List.of("domain_use_interactive_fds(wazuh_control_t) - it's called already"), changed.notes);
        change.calls.add("rm -rf /");
        try
        {
            module.apply(change);
            Assert.fail("not a call");
        }
        catch (IllegalArgumentException expected)
        {
            //refused
        }
    }

    @Test
    public void macrosAreMatchedToTheirDenials()
    {
        SelinuxService service = new SelinuxService(null, null);
        SelinuxService.Denial ps = new SelinuxService.Denial();
        ps.command = "ps";
        ps.source = "wazuh_control_t";
        ps.target = "sshd_t";
        ps.targetClass = "dir";
        ps.permissions = "search";
        SelinuxService.Denial bind = new SelinuxService.Denial();
        bind.source = "wazuh_control_t";
        bind.target = "ssh_port_t";
        bind.targetClass = "tcp_socket";
        bind.permissions = "name_bind";
        String said = "AV\twazuh_control_t\tsshd_t\tdir\tgetattr search\nIF\tdomain_read_all_domains_state(wazuh_control_t)\t1\nIF\tssh_read_state(wazuh_control_t)\t0\nALL\tdomain_read_all_domains_state(wazuh_control_t)\t2\nAV\twazuh_control_t\tssh_port_t\ttcp_socket\tname_bind\n";
        SelinuxService.Macros macros = service.readMacros(said, List.of(ps, bind));
        Assert.assertEquals(3, macros.byDenial.get(ps.key()).size());
        Assert.assertTrue("on the domain attribute", macros.byDenial.get(ps.key()).get(2).broad);
        Assert.assertEquals("domain_read_all_domains_state", macros.byDenial.get(ps.key()).get(0).name());
        Assert.assertFalse("no macro for it", macros.byDenial.containsKey(bind.key()));
        Assert.assertEquals("no index", service.readMacros("ERROR\tno index\n", List.of(ps)).problem);
        Assert.assertEquals("it reaches all of a kind - see what it grants", service.caution(macros.byDenial.get(ps.key()).get(0)));
        SelinuxService.Interface one = new SelinuxService.Interface("domain_read_all_domains_state\tRead the process state of all domains.\tdomain");
        Assert.assertEquals(List.of("domain"), one.params);
        Assert.assertFalse(one.template);
        Assert.assertTrue(new SelinuxService.Interface("portage_compile_domain\tTemplate for portage sandbox.\tdomain\tinterface").template);
    }

    @Test
    public void aRuleOnAnAttributeRequiresTheAttribute() throws Exception
    {
        PolicyModule module = new PolicyModule("wazuh_control", "policy_module(wazuh_control, 1.0.5)\ntype wazuh_control_t;\n", "");
        PolicyModule.Change change = new PolicyModule.Change();
        for (String permission : List.of("signull", "getsession", "getpgid"))
        {
            PolicyModule.Allow rule = new PolicyModule.Allow("wazuh_control_t", "domain", "process", List.of(permission));
            rule.onAttribute = true;
            change.rules.add(rule);
        }
        PolicyModule.Changed changed = module.apply(change);
        Assert.assertEquals(List.of("gen_require(`", "\tattribute domain;", "')", "allow wazuh_control_t domain:process { getpgid getsession signull };"), changed.addedTe);
    }

    @Test
    public void aMacroForSomeOfATargetsPermissionsFitsOnlyThose()
    {
        SelinuxService service = new SelinuxService(null, null);
        SelinuxService.Denial signull = new SelinuxService.Denial();
        signull.source = "wazuh_control_t";
        signull.target = "fwupd_t";
        signull.targetClass = "process";
        signull.permissions = "signull";
        SelinuxService.Denial getpgid = new SelinuxService.Denial();
        getpgid.source = "wazuh_control_t";
        getpgid.target = "fwupd_t";
        getpgid.targetClass = "process";
        getpgid.permissions = "getpgid";
        String said = "AV\twazuh_control_t\tfwupd_t\tprocess\tgetpgid getsession signull\nALL\tdomain_signull_all_domains(wazuh_control_t)\t0\tsignull\nALL\tdomain_getpgid_all_domains(wazuh_control_t)\t0\tgetpgid\nTYPE\tfwupd_t\tdaemon domain\nATTR\tdomain\t1104\nATTR\tdaemon\t310\n";
        SelinuxService.Macros macros = service.readMacros(said, List.of(signull, getpgid));
        Assert.assertEquals(List.of("domain_signull_all_domains(wazuh_control_t)"), macros.byDenial.get(signull.key()).stream().map(macro -> macro.call).toList());
        Assert.assertEquals(List.of("domain_getpgid_all_domains(wazuh_control_t)"), macros.byDenial.get(getpgid.key()).stream().map(macro -> macro.call).toList());
        Assert.assertEquals(java.util.Set.of("daemon", "domain"), macros.attributes.get("fwupd_t"));
        Assert.assertEquals(Integer.valueOf(1104), macros.sizes.get("domain"));
    }

    private static final String WAZUH = "policy_module(wazuh_control, 1.0.5)\n\ntype wazuh_control_t;\ntype wazuh_var_t;\nfiles_type(wazuh_var_t)\n\ngen_require(`\n\ttype tmp_t;\n\ttype net_conf_t;\n')\n\nallow wazuh_control_t tmp_t:file { create rename unlink write };\nallow wazuh_control_t net_conf_t:file { open read };\nallow wazuh_control_t wazuh_var_t:dir { search };\ndomain_read_all_domains_state(wazuh_control_t)\n";

    @Test
    public void onlyStatementsCanBeTakenOut()
    {
        PolicyModule module = new PolicyModule("wazuh_control", WAZUH, "/var/ossec(/.*)?\t\tgen_context(system_u:object_r:wazuh_var_t,s0)\n");
        //type, type, files_type, the three rules, the call - not policy_module, not the require block
        Assert.assertEquals(java.util.Set.of(2, 3, 4, 11, 12, 13, 14), module.removableTe());
        Assert.assertEquals(java.util.Set.of(0), module.removableFc());
    }

    @Test
    public void aRuleTakenOutGoesWithWhatOnlyItRequired() throws Exception
    {
        PolicyModule module = new PolicyModule("wazuh_control", WAZUH, "");
        PolicyModule.Change change = new PolicyModule.Change();
        change.removeTe.add(11);
        change.removeTe.add(14);
        PolicyModule.Changed changed = module.apply(change);
        Assert.assertTrue(changed.te, changed.te.contains("policy_module(wazuh_control, 1.0.6)"));
        Assert.assertFalse(changed.te.contains("tmp_t"));
        Assert.assertFalse(changed.te.contains("domain_read_all_domains_state"));
        Assert.assertTrue(changed.te.contains("\ttype net_conf_t;"));
        Assert.assertEquals(List.of("type tmp_t;"), changed.tidied);
        Assert.assertEquals("tmp_t", changed.removedAllows.get(0).target);
        Assert.assertTrue(changed.removes);
    }

    @Test
    public void permissionsComeOutOfARule() throws Exception
    {
        PolicyModule module = new PolicyModule("wazuh_control", WAZUH, "");
        PolicyModule.Change change = new PolicyModule.Change();
        change.dropPermissions.put(11, new java.util.TreeSet<String>(List.of("rename", "unlink")));
        PolicyModule.Changed changed = module.apply(change);
        Assert.assertTrue(changed.te, changed.te.contains("allow wazuh_control_t tmp_t:file { create write };"));
        Assert.assertEquals(Integer.valueOf(11), changed.rewritten.get("allow wazuh_control_t tmp_t:file { create write };"));
        Assert.assertEquals(java.util.Set.of("rename", "unlink"), changed.removedAllows.get(0).permissions);
        //every permission out: the rule goes, and what only it required
        change.dropPermissions.put(12, new java.util.TreeSet<String>(List.of("open", "read")));
        Assert.assertFalse(module.apply(change).te.contains("net_conf_t"));
    }

    @Test
    public void aTypeStillUsedStays() throws Exception
    {
        PolicyModule module = new PolicyModule("wazuh_control", WAZUH, "/var/ossec(/.*)?\t\tgen_context(system_u:object_r:wazuh_var_t,s0)\n");
        PolicyModule.Change change = new PolicyModule.Change();
        change.removeTe.add(3);
        try
        {
            module.apply(change);
            Assert.fail("wazuh_var_t is still used");
        }
        catch (IllegalArgumentException expected)
        {
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains("wazuh_var_t:dir") && expected.getMessage().contains(".fc"));
        }
        change.removeTe.add(4);
        change.removeTe.add(13);
        change.removeFc.add(0);
        PolicyModule.Changed changed = module.apply(change);
        Assert.assertFalse(changed.te.contains("wazuh_var_t"));
        Assert.assertFalse(changed.fc.contains("wazuh_var_t"));
        change.removeTe.add(0);
        try
        {
            module.apply(change);
            Assert.fail("policy_module stays");
        }
        catch (IllegalArgumentException expected)
        {
            //it can't be taken out
        }
    }

    @Test
    public void removingAndAddingTogether() throws Exception
    {
        PolicyModule module = new PolicyModule("wazuh_control", WAZUH, "");
        PolicyModule.Change change = new PolicyModule.Change();
        change.removeTe.add(11);
        change.rules.add(new PolicyModule.Allow("wazuh_control_t", "tmp_t", "dir", List.of("search")));
        PolicyModule.Changed changed = module.apply(change);
        //tmp_t is still required: the added rule uses it
        Assert.assertTrue(changed.te, changed.te.contains("allow wazuh_control_t tmp_t:dir { search };"));
        Assert.assertTrue(changed.te, changed.te.contains("type tmp_t;"));
        Assert.assertTrue(changed.te, changed.te.contains("policy_module(wazuh_control, 1.0.6)"));
        Assert.assertFalse(changed.te.contains("tmp_t:file"));
    }
}
