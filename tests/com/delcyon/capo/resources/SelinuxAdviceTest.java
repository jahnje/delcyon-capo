package com.delcyon.capo.resources;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Assert;
import org.junit.Test;

/** narrower ways than an allow rule each: the shipped advice, on what a wazuh agent was denied */
public class SelinuxAdviceTest
{
    private final SelinuxAdvice advice;

    public SelinuxAdviceTest() throws Exception
    {
        try (java.io.InputStream inputStream = getClass().getClassLoader().getResourceAsStream("defaults/selinux/_advice.xml"))
        {
            advice = new SelinuxAdvice(DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(inputStream).getDocumentElement());
        }
    }

    private SelinuxService.Denial denial(String command, String target, String targetClass, String permissions, String path)
    {
        SelinuxService.Denial denial = new SelinuxService.Denial();
        denial.command = command;
        denial.source = "wazuh_control_t";
        denial.target = target.equals("self") ? "wazuh_control_t" : target;
        denial.targetClass = targetClass;
        denial.permissions = permissions;
        denial.path = path;
        denial.count = 2;
        return denial;
    }

    private SelinuxAdvice.Suggestion find(SelinuxAdvice.Advice found, String id)
    {
        return found.suggestions.stream().filter(one -> one.id.equals(id)).findFirst().orElseThrow(() -> new AssertionError("no " + id + " in " + found.suggestions.stream().map(one -> one.id).toList()));
    }

    @Test
    public void narrowerWaysForAnAgent()
    {
        List<SelinuxService.Denial> denials = new ArrayList<SelinuxService.Denial>(List.of(
                denial("df", "tmpfs_t", "filesystem", "getattr", "/"),
                denial("df", "cgroup_t", "filesystem", "getattr", "/"),
                denial("ps", "chronyd_t", "process", "getattr", ""),
                denial("ps", "self", "cap_userns", "sys_ptrace", ""),
                denial("auditctl", "self", "capability", "audit_control", ""),
                denial("auditctl", "self", "netlink_audit_socket", "create nlmsg_read", ""),
                denial("dnf", "rpm_var_cache_t", "file", "create setattr unlink", "metadata_lock.pid"),
                denial("sudo", "self", "capability", "setuid", ""),
                denial("wazuh-modulesd", "self", "capability", "dac_override", ""),
                denial("wazuh-modulesd", "self", "capability", "dac_read_search", ""),
                denial("wazuh-agentd", "self", "capability", "setuid", ""),
                denial("wazuh-modulesd", "etc_t", "file", "create", ".pwd.lock"),
                denial("rm", "tmp_t", "file", "unlink", "aurules.otO4Ow2Y"),
                denial("netstat", "proc_net_t", "lnk_file", "read", "net"),
                denial("nothing-known", "weird_t", "file", "write", "x")));
        Map<String, SelinuxAdvice.Program> programs = Map.of(
                "auditctl", new SelinuxAdvice.Program("auditctl\t/usr/bin/auditctl\tauditctl_exec_t\tlogging_domtrans_auditctl\tauditctl_t"),
                "dnf", new SelinuxAdvice.Program("dnf\t/usr/bin/dnf\trpm_exec_t\trpm_domtrans\trpm_t"));
        PolicyModule module = new PolicyModule("wazuh_control", "policy_module(wazuh_control, 1.0.11)\ntype wazuh_control_t;\ngen_require(`\n\ttype tmp_t;\n')\nallow wazuh_control_t tmp_t:file { create open write };\n", "");
        SelinuxAdvice.Advice found = advice.advise(denials, programs, module);

        //a macro saying it exactly
        SelinuxAdvice.Suggestion sizes = find(found, "filesystem-sizes");
        Assert.assertEquals(2, sizes.covers.size());
        Assert.assertEquals(List.of("fs_getattr_all_fs(wazuh_control_t)"), sizes.choices.get(0).lines);
        //a program with its own domain
        SelinuxAdvice.Suggestion auditctl = find(found, "program:auditctl");
        Assert.assertEquals(2, auditctl.covers.size());
        Assert.assertEquals("tighter", auditctl.choices.get(0).breadth);
        Assert.assertEquals(List.of("logging_domtrans_auditctl(wazuh_control_t)"), auditctl.choices.get(0).lines);
        //the advice naming a command comes first: dnf's choice, its own domain marked wider
        SelinuxAdvice.Suggestion packages = find(found, "package-queries");
        Assert.assertEquals("wider", packages.choices.get(0).breadth);
        Assert.assertTrue(packages.choices.get(1).lines.contains("dontaudit wazuh_control_t rpm_var_cache_t:file { create setattr unlink };"));
        Assert.assertTrue(packages.choices.get(1).change.rules.get(0).dontaudit);
        //sudo's setuid is a configuration check, the daemon's its own
        Assert.assertEquals("sudo", find(found, "configuration-checks").covers.get(0).command);
        Assert.assertEquals(List.of("allow wazuh_control_t self:capability { setuid };"), find(found, "daemon-identity").choices.get(0).lines);
        Assert.assertEquals(List.of("dontaudit wazuh_control_t self:capability { dac_override };"), find(found, "dac-override").choices.get(0).lines);
        Assert.assertEquals(List.of("dontaudit wazuh_control_t self:cap_userns { sys_ptrace };"), find(found, "ptrace").choices.get(0).lines);
        Assert.assertEquals(List.of("dontaudit wazuh_control_t etc_t:file { create };"), find(found, "password-lock").choices.get(0).lines);
        //its own tmp type, taking out the module's rule on tmp_t
        SelinuxAdvice.Choice tmp = find(found, "own-tmp").choices.get(0);
        Assert.assertEquals("wazuh_control_tmp_t", tmp.change.types.get(0).name);
        Assert.assertEquals(List.of("allow wazuh_control_t tmp_t:file { create open write };"), tmp.replaced);
        Assert.assertTrue(tmp.change.calls.contains("files_tmp_filetrans(wazuh_control_t, wazuh_control_tmp_t, { file dir })"));
        //and what nothing covers
        Assert.assertEquals(1, found.uncovered.size());
        Assert.assertEquals("nothing-known", found.uncovered.get(0).command);

        //the choice put in the module: the tmp type, its rules, the rule on tmp_t out
        PolicyModule.Changed changed = module.apply(tmp.change);
        Assert.assertTrue(changed.te, changed.te.contains("files_tmp_file(wazuh_control_tmp_t)"));
        Assert.assertTrue(changed.te, changed.te.contains("files_tmp_filetrans(wazuh_control_t, wazuh_control_tmp_t, { file dir })"));
        Assert.assertFalse(changed.te, changed.te.contains("tmp_t:file"));
        //and a dontaudit
        PolicyModule.Changed quiet = module.apply(packages.choices.get(1).change);
        Assert.assertTrue(quiet.te, quiet.te.contains("dontaudit wazuh_control_t rpm_var_cache_t:file { create setattr unlink };"));
        Assert.assertTrue(quiet.te, quiet.te.contains("rpm_read_db(wazuh_control_t)"));
        //what one way allows, another's dontaudit leaves out
        PolicyModule.Change both = new PolicyModule.Change();
        both.rules.addAll(find(found, "daemon-identity").choices.get(0).change.rules);
        both.rules.addAll(find(found, "configuration-checks").choices.get(0).change.rules);
        both.rules.addAll(find(found, "dac-override").choices.get(0).change.rules);
        PolicyModule.Changed merged = module.apply(both);
        Assert.assertTrue(merged.te, merged.te.contains("allow wazuh_control_t self:capability { setuid };"));
        Assert.assertTrue(merged.te, merged.te.contains("dontaudit wazuh_control_t self:capability { dac_override };"));
    }
}
