package com.delcyon.capo.configuration;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.configuration.ConfigurationService.Filled;
import com.delcyon.capo.configuration.ConfigurationService.Rule;
import com.delcyon.capo.server.OnDemandService;

/**
 * FB24955: copy rules - a library file filled in per client (@@NAME@@ placeholders, the ones without a value
 * reported and left as they were), who a rule applies to (every client, a tag's, named clients), and library names.
 */
public class ConfigurationServiceTest
{
    private final ConfigurationService service = new ConfigurationService(new OnDemandService(), null, null, null);

    private Rule rule(String name, String path, String file, boolean all, List<String> tags, List<String> clients)
    {
        Rule rule = new Rule();
        rule.name = name;
        rule.path = path;
        rule.file = file;
        rule.all = all;
        rule.tags.addAll(tags);
        rule.clients.addAll(clients);
        return rule;
    }

    @Test
    public void aLinksTargetIsTakenFromItsOwnDirectory()
    {
        Assert.assertEquals("/etc/almalinux-release", service.followLink("/etc/redhat-release", "almalinux-release"));
        Assert.assertEquals("/usr/lib/os-release", service.followLink("/etc/os-release", "../usr/lib/os-release"));
        Assert.assertEquals("/opt/x/y", service.followLink("/etc/a/b", "/opt/x/./y"));
        Assert.assertEquals("/b", service.followLink("/a", "b"));
    }

    @Test
    public void theRuleAimedMostCloselyAtAClientWins()
    {
        Rule hosts = rule("hosts", "/etc/hosts", "etc/hosts", true, List.of(), List.of());
        Rule hostsWeb = rule("hosts-web", "/etc/hosts", "etc/hosts@web", false, List.of("web"), List.of());
        Rule release = rule("redhat-release", "/etc/redhat-release", "etc/redhat-release", true, List.of(), List.of());
        Rule release9 = rule("redhat-release-el9", "/etc/redhat-release", "etc/redhat-release@el9", false, List.of("el9"), List.of());
        Rule release10 = rule("redhat-release-el10", "/etc/redhat-release", "etc/redhat-release@el10", false, List.of("el10"), List.of());
        Rule hostsClient3 = rule("hosts-capo.client.3", "/etc/hosts", "etc/hosts@capo.client.3", false, List.of(), List.of("capo.client.3"));
        List<Rule> rules = List.of(hosts, hostsWeb, release, release9, release10, hostsClient3);
        //el9 and web: its tag's hosts over everyone's, the el9 redhat-release over everyone's
        List<ConfigurationService.Applied> applied = service.appliedFor("capo.client.4", List.of("el9", "web"), rules);
        Assert.assertEquals(2, applied.size());
        Assert.assertSame(hostsWeb, applied.get(0).rule);
        Assert.assertEquals(List.of(hosts), applied.get(0).overridden);
        Assert.assertSame(release9, applied.get(1).rule);
        Assert.assertEquals(List.of(release), applied.get(1).overridden);
        Assert.assertTrue(applied.get(1).tied.isEmpty());
        //the client's own beats its tag's and everyone's
        applied = service.appliedFor("capo.client.3", List.of("el10", "web"), rules);
        Assert.assertSame(hostsClient3, applied.get(0).rule);
        Assert.assertEquals(List.of(hosts, hostsWeb), applied.get(0).overridden);
        Assert.assertSame(release10, applied.get(1).rule);
        //no tag of its: everyone's
        applied = service.appliedFor("capo.client.5", List.of(), rules);
        Assert.assertSame(hosts, applied.get(0).rule);
        Assert.assertSame(release, applied.get(1).rule);
        //two tags it has, as closely aimed: a tie
        applied = service.appliedFor("capo.client.6", List.of("el9", "el10"), rules);
        Assert.assertSame(release9, applied.get(1).rule);
        Assert.assertEquals(List.of(release10), applied.get(1).tied);
        Assert.assertEquals(List.of(release), applied.get(1).overridden);
    }

    @Test
    public void variantNamesCarryWhomTheyreFor()
    {
        Assert.assertEquals("etc/redhat-release@el9", service.suggestLibraryName("/etc/redhat-release", "el9"));
        Assert.assertEquals("etc/hosts", service.suggestLibraryName("/etc/hosts", ""));
        Assert.assertEquals("redhat-release-el9", service.suggestRuleName("/etc/redhat-release", "el9"));
        Assert.assertEquals("hosts-capo.client.3", service.suggestRuleName("/etc/hosts", "capo.client.3"));
        Assert.assertEquals("hosts", service.suggestRuleName("/etc/hosts", ""));
    }

    @Test
    public void placeholdersAreFilledAndMissingOnesReported()
    {
        Filled filled = service.fill("server @@NTP@@ iburst\n# @@HOSTNAME@@ / @@NOPE@@ / @@lower@@ / @@NTP@@\n".getBytes(StandardCharsets.UTF_8), Map.of("NTP", "10.0.0.1", "HOSTNAME", "build.gal"));
        Assert.assertEquals("server 10.0.0.1 iburst\n# build.gal / @@NOPE@@ / @@lower@@ / 10.0.0.1\n", new String(filled.content, StandardCharsets.UTF_8));
        Assert.assertEquals(List.of("NTP", "HOSTNAME", "NOPE"), List.copyOf(filled.used));
        Assert.assertEquals(List.of("NOPE"), List.copyOf(filled.missing));
        //a value with $ and \ goes in as it is
        Assert.assertEquals("a $1 \\b", new String(service.fill("a @@X@@".getBytes(StandardCharsets.UTF_8), Map.of("X", "$1 \\b")).content, StandardCharsets.UTF_8));
        //not text: left alone
        byte[] binary = { 0, '@', '@', 'X', '@', '@' };
        Assert.assertArrayEquals(binary, service.fill(binary, Map.of("X", "y")).content);
    }

    @Test
    public void rulesApplyToEveryoneTagsOrClients()
    {
        Rule rule = new Rule();
        rule.tags.add("web");
        rule.clients.add("capo.client.4");
        Assert.assertTrue(rule.appliesTo("capo.client.3", List.of("db", "web")));
        Assert.assertTrue(rule.appliesTo("capo.client.4", List.of()));
        Assert.assertFalse(rule.appliesTo("capo.client.5", List.of("db")));
        Assert.assertEquals("tag web; capo.client.4", rule.appliesTo());
        rule.all = true;
        Assert.assertTrue(rule.appliesTo("capo.client.5", List.of()));
        Assert.assertEquals("every client", rule.appliesTo());
        rule.owner = "root";
        rule.mode = "0600";
        Assert.assertEquals("root:root 0600", rule.ownership());
    }

    @Test
    public void libraryNamesStayInTheLibrary()
    {
        Assert.assertEquals("repo:/configuration/library/etc/ssh/sshd_config", service.libraryURI("etc/ssh/sshd_config"));
        Assert.assertEquals("etc/ssh/sshd_config", service.suggestLibraryName("/etc/ssh/sshd_config"));
        for (String bad : List.of("../x", "a/../b", "/etc/x", "a//b", "a/./b", "", "a b"))
        {
            try
            {
                service.libraryURI(bad);
                Assert.fail(bad + " was taken");
            }
            catch (IllegalArgumentException expected)
            {
                //refused
            }
        }
    }
}
