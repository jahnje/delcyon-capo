package com.delcyon.capo.webapp.widgets;

import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.resources.SelinuxAdvice;
import com.delcyon.capo.resources.SelinuxService;

/** a denial's status in Trace and Denials: allowed now, not logged now, added, a narrower way, needs a decision */
public class DenialFactsTest
{
    private SelinuxService.Denial denial(String command, String target, String targetClass, String permissions)
    {
        SelinuxService.Denial denial = new SelinuxService.Denial();
        denial.command = command;
        denial.source = "wazuh_control_t";
        denial.target = target.equals("self") ? "wazuh_control_t" : target;
        denial.targetClass = targetClass;
        denial.permissions = permissions;
        denial.path = "";
        denial.count = 1;
        return denial;
    }

    private SelinuxService.Why why(String state, String said)
    {
        SelinuxService.Why why = new SelinuxService.Why();
        why.state = state;
        why.said = said;
        return why;
    }

    @Test
    public void statusFromWhatsKnown()
    {
        DenialFacts facts = new DenialFacts();
        SelinuxService.Denial allowed = denial("df", "tmpfs_t", "filesystem", "getattr");
        SelinuxService.Denial quiet = denial("netstat", "self", "cap_userns", "sys_ptrace");
        SelinuxService.Denial open = denial("mkdir", "wazuh_var_t", "dir", "create");
        facts.whys.put(allowed.key(), why("allowed", ""));
        facts.whys.put(quiet.key(), why("other", "Unknown - should be dontaudit'd by active policy"));
        facts.whys.put(open.key(), why("missing", ""));
        Assert.assertEquals("allowed now", facts.status(allowed)[0]);
        Assert.assertEquals("not logged now", facts.status(quiet)[0]);
        Assert.assertTrue(facts.decided(quiet));
        Assert.assertEquals("needs a decision", facts.status(open)[0]);
        Assert.assertFalse(facts.decided(open));
        Assert.assertEquals("1 allowed now, 1 not logged now, 1 needs a decision", facts.status(List.of(allowed, quiet, open))[0]);
        facts.added.put(open.key(), "a rule");
        Assert.assertEquals("added: a rule", facts.status(open)[0]);
        Assert.assertTrue(facts.decided(open));
        Assert.assertEquals("1 allowed now, 1 not logged now, 1 added", facts.status(List.of(allowed, quiet, open))[0]);
        facts.clear();
        Assert.assertEquals("needs a decision", facts.status(open)[0]);
    }

    @Test
    public void tighterWayFirstAndNarrowerWayStatus() throws Exception
    {
        SelinuxAdvice advice;
        try (java.io.InputStream inputStream = getClass().getClassLoader().getResourceAsStream("defaults/selinux/_advice.xml"))
        {
            advice = new SelinuxAdvice(DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(inputStream).getDocumentElement());
        }
        SelinuxService.Denial dnf = denial("dnf", "rpm_var_lib_t", "file", "create");
        SelinuxAdvice.Advice found = advice.advise(List.of(dnf), java.util.Map.of(), null);
        DenialFacts facts = new DenialFacts();
        facts.suggested(found);
        SelinuxAdvice.Suggestion packages = facts.suggestionFor(dnf);
        Assert.assertNotNull(packages);
        Assert.assertEquals("needs a decision - a narrower way", facts.status(dnf)[0]);
        //its first way is the wider rpm_domtrans: the tighter one is picked till another is
        Assert.assertEquals("wider", packages.choices.get(0).breadth);
        Assert.assertEquals("tighter", facts.choice(packages).breadth);
        facts.chosen.put(facts.key(packages), 0);
        Assert.assertEquals("wider", facts.choice(packages).breadth);
        //found again for the domain: in place of the old
        facts.suggested(advice.advise(List.of(dnf), java.util.Map.of(), null));
        Assert.assertEquals(1, facts.suggestions.size());
    }
}
