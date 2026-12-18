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
