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
 * reported and left as they were), who a rule applies to (every client, a tag's, named clients), and library names;
 * a client's imported file winning over any rule, which side changed a file, and what auto-update does about it.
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

    /** two policies as closely aimed at a client (two of its tags): the higher priority wins; the same, a conflict */
    @Test
    public void aHigherPriorityBreaksATieBetweenPolicies()
    {
        Rule release9 = rule("redhat-release-el9", "/etc/redhat-release", "etc/redhat-release@el9", false, List.of("el9"), List.of());
        Rule release10 = rule("redhat-release-el10", "/etc/redhat-release", "etc/redhat-release@el10", false, List.of("el10"), List.of());
        release10.priority = 5;
        List<ConfigurationService.Applied> applied = service.appliedFor("capo.client.6", List.of("el9", "el10"), List.of(release9, release10));
        Assert.assertSame(release10, applied.get(0).rule);
        Assert.assertEquals(List.of(release9), applied.get(0).overridden);
        Assert.assertTrue(applied.get(0).tied.isEmpty());
        //priority only settles a tie: a policy naming the client still beats a tag's at any priority
        Rule own = rule("redhat-release-6", "/etc/redhat-release", "etc/redhat-release@6", false, List.of(), List.of("capo.client.6"));
        applied = service.appliedFor("capo.client.6", List.of("el9", "el10"), List.of(release9, release10, own));
        Assert.assertSame(own, applied.get(0).rule);
        Assert.assertEquals(List.of(release9, release10), applied.get(0).overridden);
    }

    private ConfigurationService.PackageWanted wanted(String name, String state, String version, int priority, boolean all, List<String> tags, List<String> clients)
    {
        ConfigurationService.PackageWanted wanted = new ConfigurationService.PackageWanted();
        wanted.name = name;
        wanted.state = state;
        wanted.version = version;
        wanted.priority = priority;
        wanted.all = all;
        wanted.tags.addAll(tags);
        wanted.clients.addAll(clients);
        return wanted;
    }

    /** assigning a policy: what it adds, what it takes over, and a conflict it brings, in words */
    @Test
    public void theEffectsOfAssigningAPolicyAreSaid()
    {
        Rule aideConf = rule("aide.conf", "/etc/aide.conf", "etc/aide.conf", true, List.of(), List.of());
        aideConf.policy = "every-client";
        Rule aideOld = rule("aide.conf-el6", "/etc/aide.conf", "etc/aide.conf@el6", false, List.of(), List.of("capo.client.10"));
        aideOld.policy = "sl6";
        Rule motd = rule("motd-sl6", "/etc/motd", "etc/motd@sl6", false, List.of(), List.of("capo.client.10"));
        motd.policy = "sl6";
        ConfigurationService.PackageWanted aide = wanted("aide", "installed", "", 0, true, List.of(), List.of());
        aide.policy = "every-client";
        ConfigurationService.PackageWanted aide14 = wanted("aide", "installed", "0.14", 0, false, List.of(), List.of("capo.client.10"));
        aide14.policy = "sl6";
        ConfigurationService.PackageWanted telnet = wanted("telnet", "absent", "", 0, false, List.of(), List.of("capo.client.10"));
        telnet.policy = "sl6";
        ConfigurationService.PackageWanted telnetToo = wanted("telnet", "installed", "", 0, false, List.of(), List.of("capo.client.10"));
        telnetToo.policy = "legacy";
        List<String> tags = List.of("el6");
        ConfigurationService.Effective before = new ConfigurationService.Effective(service.appliedFor("capo.client.10", tags, List.of(aideConf)), service.packagesAppliedFor("capo.client.10", tags, List.of(aide, telnetToo)));
        ConfigurationService.Effective after = new ConfigurationService.Effective(service.appliedFor("capo.client.10", tags, List.of(aideConf, aideOld, motd)), service.packagesAppliedFor("capo.client.10", tags, List.of(aide, aide14, telnet, telnetToo)));
        Assert.assertEquals(List.of(
                "/etc/aide.conf: etc/aide.conf@el6 from sl6 instead of etc/aide.conf from every-client",
                "puts /etc/motd (etc/motd@sl6, from sl6)",
                "aide: installed at 0.14 from sl6 instead of installed from every-client",
                "CONFLICT: package telnet - sl6 and legacy at the same priority"), service.differences(before, after));
        Assert.assertEquals(List.of(
                "/etc/aide.conf: etc/aide.conf from every-client instead of etc/aide.conf@el6 from sl6",
                "stops managing /etc/motd (left behind on the client: Configuration > Files, Left behind, cleans it up)",
                "aide: installed from every-client instead of installed at 0.14 from sl6",
                "telnet: installed from legacy instead of absent from sl6"), service.differences(after, before));
    }

    /** packages from several policies add up; for one package the most closely aimed, then the higher priority, wins */
    @Test
    public void packagesFromPoliciesAddUpAndTheClosestWins()
    {
        ConfigurationService.PackageWanted aide = wanted("aide", "installed", "", 0, true, List.of(), List.of());
        ConfigurationService.PackageWanted yumUtils = wanted("yum-utils", "installed", "", 0, false, List.of("el6"), List.of());
        ConfigurationService.PackageWanted noTelnet = wanted("telnet", "absent", "", 0, false, List.of("el6"), List.of());
        ConfigurationService.PackageWanted telnetHere = wanted("telnet", "installed", "", 0, false, List.of(), List.of("capo.client.10"));
        ConfigurationService.PackageWanted aideOld = wanted("aide", "installed", "0.14", 0, false, List.of("el6"), List.of());
        ConfigurationService.PackageWanted aideOther = wanted("aide", "installed", "0.15", 0, false, List.of("legacy"), List.of());
        List<ConfigurationService.AppliedPackage> applied = service.packagesAppliedFor("capo.client.10", List.of("el6"), List.of(aide, yumUtils, noTelnet, telnetHere, aideOld));
        Assert.assertEquals(List.of("aide", "yum-utils", "telnet"), applied.stream().map(one -> one.wanted.name).toList());
        Assert.assertSame(aideOld, applied.get(0).wanted);
        Assert.assertEquals(List.of(aide), applied.get(0).overridden);
        Assert.assertSame(telnetHere, applied.get(2).wanted);
        Assert.assertEquals(List.of(noTelnet), applied.get(2).overridden);
        //two tags saying different versions: a conflict, unless one has the higher priority
        applied = service.packagesAppliedFor("capo.client.10", List.of("el6", "legacy"), List.of(aideOld, aideOther));
        Assert.assertEquals(List.of(aideOther), applied.get(0).tied);
        aideOther.priority = 1;
        applied = service.packagesAppliedFor("capo.client.10", List.of("el6", "legacy"), List.of(aideOld, aideOther));
        Assert.assertSame(aideOther, applied.get(0).wanted);
        Assert.assertTrue(applied.get(0).tied.isEmpty());
        //two saying the same thing don't fight
        ConfigurationService.PackageWanted aideSame = wanted("aide", "installed", "0.14", 0, false, List.of("legacy"), List.of());
        applied = service.packagesAppliedFor("capo.client.10", List.of("el6", "legacy"), List.of(aideOld, aideSame));
        Assert.assertTrue(applied.get(0).tied.isEmpty());
        //no policy for it: nothing
        Assert.assertTrue(service.packagesAppliedFor("capo.client.3", List.of("el9"), List.of(yumUtils, noTelnet, telnetHere)).isEmpty());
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

    @Test
    public void aClientsImportedFileWinsOverEveryRule()
    {
        Rule hosts = rule("hosts", "/etc/hosts", "etc/hosts", true, List.of(), List.of());
        Rule hostsClient = rule("hosts-capo.client.10", "/etc/hosts", "etc/hosts@capo.client.10", false, List.of(), List.of("capo.client.10"));
        Rule imported = rule("imported:/etc/hosts", "/etc/hosts", "", false, List.of(), List.of("capo.client.10"));
        imported.imported = "repo:/clients/capo.client.10/resources/etc/hosts";
        List<ConfigurationService.Applied> applied = service.appliedFor("capo.client.10", List.of("el6"), List.of(hosts, hostsClient, imported));
        Assert.assertEquals(1, applied.size());
        Assert.assertSame(imported, applied.get(0).rule);
        Assert.assertTrue(applied.get(0).tied.isEmpty());
        Assert.assertEquals(List.of(hosts, hostsClient), applied.get(0).overridden);
        Assert.assertEquals("this client only (imported)", imported.appliesTo());
        //another client doesn't get it
        Assert.assertSame(hosts, service.appliedFor("capo.client.3", List.of(), List.of(hosts, imported)).get(0).rule);
    }

    @Test
    public void theSideThatChangedAFileIsToldFromWhatWasLastInPlace()
    {
        ConfigurationService.Status.State differs = ConfigurationService.Status.State.differs;
        Assert.assertEquals(ConfigurationService.Side.client, service.side("s1", "c2", "s1", differs));
        Assert.assertEquals(ConfigurationService.Side.server, service.side("s2", "s1", "s1", differs));
        Assert.assertEquals(ConfigurationService.Side.both, service.side("s2", "c2", "s1", differs));
        //never known in place: no telling, unless it isn't there at all (a new file)
        Assert.assertEquals(ConfigurationService.Side.unknown, service.side("s1", "c1", null, differs));
        Assert.assertEquals(ConfigurationService.Side.server, service.side("s1", null, null, ConfigurationService.Status.State.missing));
        //removed on the client since it was in place
        Assert.assertEquals(ConfigurationService.Side.client, service.side("s1", null, "s1", ConfigurationService.Status.State.missing));
        //the content's the server's but the owner or mode isn't
        Assert.assertEquals(ConfigurationService.Side.client, service.side("s1", "s1", "s1", ConfigurationService.Status.State.details));
        Assert.assertEquals(ConfigurationService.Side.none, service.side("s1", "s1", "s1", ConfigurationService.Status.State.same));
    }

    private ConfigurationService.Status status(ConfigurationService.Update update, ConfigurationService.Status.State state, ConfigurationService.Side side, boolean held)
    {
        ConfigurationService.Status status = new ConfigurationService.Status(rule("r", "/etc/r", "etc/r", true, List.of(), List.of()));
        status.update = update;
        status.state = state;
        status.side = side;
        if (held)
        {
            status.hold = new ConfigurationService.Hold();
        }
        return status;
    }

    @Test
    public void autoUpdateWritesWhatItsModeSays()
    {
        ConfigurationService.Status.State differs = ConfigurationService.Status.State.differs;
        //manual: never
        Assert.assertNotNull(service.whyNotPushed(status(ConfigurationService.Update.manual, differs, ConfigurationService.Side.server, false)));
        //keep client changes: the server's changes only
        Assert.assertNull(service.whyNotPushed(status(ConfigurationService.Update.keep, differs, ConfigurationService.Side.server, false)));
        Assert.assertNull(service.whyNotPushed(status(ConfigurationService.Update.keep, ConfigurationService.Status.State.missing, ConfigurationService.Side.server, false)));
        Assert.assertEquals("changed on the client", service.whyNotPushed(status(ConfigurationService.Update.keep, differs, ConfigurationService.Side.client, false)));
        Assert.assertNotNull(service.whyNotPushed(status(ConfigurationService.Update.keep, differs, ConfigurationService.Side.both, false)));
        Assert.assertNotNull(service.whyNotPushed(status(ConfigurationService.Update.keep, differs, ConfigurationService.Side.unknown, false)));
        //server always wins: whichever side
        Assert.assertNull(service.whyNotPushed(status(ConfigurationService.Update.server, differs, ConfigurationService.Side.client, false)));
        Assert.assertNull(service.whyNotPushed(status(ConfigurationService.Update.server, ConfigurationService.Status.State.details, ConfigurationService.Side.client, false)));
        //held, in place, or not knowable: never
        Assert.assertTrue(service.whyNotPushed(status(ConfigurationService.Update.server, differs, ConfigurationService.Side.server, true)).startsWith("held"));
        Assert.assertEquals("in place", service.whyNotPushed(status(ConfigurationService.Update.server, ConfigurationService.Status.State.same, ConfigurationService.Side.none, false)));
        Assert.assertNotNull(service.whyNotPushed(status(ConfigurationService.Update.server, ConfigurationService.Status.State.unknown, ConfigurationService.Side.none, false)));
        Assert.assertNotNull(service.whyNotPushed(status(ConfigurationService.Update.server, ConfigurationService.Status.State.unfilled, ConfigurationService.Side.none, false)));
    }

    @Test
    public void aHoldLastsThroughItsLastDay()
    {
        ConfigurationService.Hold hold = new ConfigurationService.Hold();
        java.time.LocalDate today = java.time.LocalDate.of(2026, 12, 22);
        Assert.assertTrue(hold.isActive(today));
        hold.until = today;
        Assert.assertTrue(hold.isActive(today));
        Assert.assertFalse(hold.isActive(today.plusDays(1)));
        hold.by = "admin";
        hold.note = "testing a mirror";
        Assert.assertEquals("held by admin, until 2026-12-22: testing a mirror", hold.describe());
    }

    @Test
    public void updateModesAreReadAsWritten()
    {
        Assert.assertEquals(ConfigurationService.Update.keep, ConfigurationService.Update.of("keep-client-changes"));
        Assert.assertEquals(ConfigurationService.Update.server, ConfigurationService.Update.of("server-wins"));
        Assert.assertEquals(ConfigurationService.Update.manual, ConfigurationService.Update.of("manual"));
        Assert.assertNull(ConfigurationService.Update.of(""));
        Assert.assertNull(ConfigurationService.Update.of("sometimes"));
    }

    /** a push with nothing to run after it says nothing more; one asked to run a task needs the task library (a server) */
    @Test
    public void nothingRunsAfterAPushUnlessAsked()
    {
        Assert.assertEquals("", service.runAfter("capo.client.2", "/etc/aliases", ""));
        Assert.assertEquals("", service.runAfter("capo.client.2", "/etc/aliases", null));
        //no server here: no task library to run it from, so nothing's started and nothing's claimed
        Assert.assertEquals("", service.runAfter("capo.client.2", "/etc/aliases", "newaliases"));
        Rule rule = rule("aliases", "/etc/aliases", "etc/aliases", false, List.of(), List.of("capo.client.2"));
        Assert.assertEquals("", rule.after);
    }

    private ConfigurationService.ServiceWanted wantedService(String name, boolean enabled, String policy, int priority, boolean all, List<String> tags, List<String> clients)
    {
        ConfigurationService.ServiceWanted wanted = new ConfigurationService.ServiceWanted(name, enabled);
        wanted.policy = policy;
        wanted.priority = priority;
        wanted.all = all;
        wanted.tags.addAll(tags);
        wanted.clients.addAll(clients);
        return wanted;
    }

    private com.delcyon.capo.resources.ServicesService.ServiceState state(String name, String enabled, String active)
    {
        return new com.delcyon.capo.resources.ServicesService.ServiceState(String.join("\t", name, enabled, active, "", "0", ""));
    }

    /** services in policies: the most closely aimed wins, then the higher priority; two at one level and priority that disagree tie */
    @Test
    public void servicesFromPoliciesAsPackagesAre()
    {
        ConfigurationService.ServiceWanted everyoneSshd = wantedService("sshd", true, "base", 0, true, List.of(), List.of());
        ConfigurationService.ServiceWanted el6NoCups = wantedService("cups", false, "tag-el6", 0, false, List.of("el6"), List.of());
        ConfigurationService.ServiceWanted ownCups = wantedService("cups", true, "client-capo.client.10", 0, false, List.of(), List.of("capo.client.10"));
        ConfigurationService.ServiceWanted webCups = wantedService("cups", true, "tag-web", 0, false, List.of("web"), List.of());
        List<ConfigurationService.AppliedService> applied = service.servicesAppliedFor("capo.client.10", List.of("el6"), List.of(everyoneSshd, el6NoCups, ownCups));
        Assert.assertEquals(2, applied.size());
        ConfigurationService.AppliedService cups = applied.stream().filter(one -> one.wanted.name.equals("cups")).findFirst().get();
        Assert.assertSame("its own policy beats a tag's", ownCups, cups.wanted);
        Assert.assertEquals(List.of(el6NoCups), cups.overridden);
        //two tags, same priority, saying different things: a tie
        cups = service.servicesAppliedFor("capo.client.3", List.of("el6", "web"), List.of(el6NoCups, webCups)).get(0);
        Assert.assertEquals(1, cups.tied.size());
        //the higher priority wins at the same level
        webCups.priority = 5;
        cups = service.servicesAppliedFor("capo.client.3", List.of("el6", "web"), List.of(el6NoCups, webCups)).get(0);
        Assert.assertSame(webCups, cups.wanted);
        Assert.assertTrue(cups.tied.isEmpty());
        Assert.assertTrue(service.servicesAppliedFor("capo.client.3", List.of("el9"), List.of(el6NoCups, ownCups)).isEmpty());
    }

    /** whether a service is as its policy says */
    @Test
    public void aServiceIsAsItsPolicySaysOrNot()
    {
        ConfigurationService.ServiceWanted on = new ConfigurationService.ServiceWanted("sshd", true);
        ConfigurationService.ServiceWanted off = new ConfigurationService.ServiceWanted("cups", false);
        Assert.assertTrue(service.inPlace(on, state("sshd", "enabled", "active")));
        Assert.assertFalse(service.inPlace(on, state("sshd", "disabled", "inactive")));
        Assert.assertTrue("static starts when it's needed", service.inPlace(on, state("dbus", "static", "active")));
        Assert.assertTrue(service.inPlace(off, state("cups", "disabled", "active")));
        Assert.assertFalse(service.inPlace(off, state("cups", "enabled", "active")));
        Assert.assertTrue("wanted disabled, and not there", service.inPlace(off, null));
        Assert.assertFalse("wanted enabled, and not there", service.inPlace(on, null));
    }

    /** an API edit replaces text that's there exactly once */
    @Test
    public void anEditReplacesOnce()
    {
        String text = "A=\"-Xms1g -Xmx1g\"\nB=1\n";
        Assert.assertEquals("A=\"-Xms3g -Xmx3g\"\nB=1\n", service.replaceOnce(text, "-Xms1g -Xmx1g", "-Xms3g -Xmx3g"));
        for (String old : List.of("nothing like it", "1", ""))
        {
            try
            {
                service.replaceOnce(text, old, "x");
                Assert.fail(old);
            }
            catch (IllegalArgumentException expected)
            {
                //not there, more than once, or nothing
            }
        }
    }

    /** a policy can say running (or stopped) too: as it says only when both are so; not said is either */
    @Test
    public void aPolicyCanSayRunning()
    {
        ConfigurationService.ServiceWanted onAndRunning = new ConfigurationService.ServiceWanted("postfix", true, Boolean.TRUE);
        ConfigurationService.ServiceWanted offAndStopped = new ConfigurationService.ServiceWanted("ovirt-guest-agent", false, Boolean.FALSE);
        Assert.assertEquals("enabled and running", onAndRunning.describe());
        Assert.assertTrue(service.inPlace(onAndRunning, state("postfix", "enabled", "active")));
        Assert.assertFalse("enabled, but stopped", service.inPlace(onAndRunning, state("postfix", "enabled", "inactive")));
        Assert.assertFalse("running wanted, and not there", service.inPlace(onAndRunning, null));
        Assert.assertTrue(service.inPlace(offAndStopped, state("ovirt-guest-agent", "disabled", "inactive")));
        Assert.assertTrue("failed isn't running", service.inPlace(offAndStopped, state("ovirt-guest-agent", "disabled", "failed")));
        Assert.assertFalse(service.inPlace(offAndStopped, state("ovirt-guest-agent", "disabled", "active")));
        Assert.assertTrue("not there is stopped", service.inPlace(offAndStopped, null));
        //running not said: either
        Assert.assertTrue(service.inPlace(new ConfigurationService.ServiceWanted("postfix", true), state("postfix", "enabled", "inactive")));
    }

    /** a tagged policy says el6's x is enabled and running; a client's own says its y is enabled too - both apply there, and its own beats the tag's for the same service */
    @Test
    public void aTagsPolicyAndAClientsOwnAddUp()
    {
        ConfigurationService.ServiceWanted el6Ntpd = wantedService("ntpd", true, "tag-el6", 0, false, List.of("el6"), List.of());
        el6Ntpd.running = Boolean.TRUE;
        ConfigurationService.ServiceWanted ownPostfix = wantedService("postfix", true, "client-capo.client.10", 0, false, List.of(), List.of("capo.client.10"));
        ownPostfix.running = Boolean.TRUE;
        ConfigurationService.ServiceWanted ownNtpdOff = wantedService("ntpd", false, "client-capo.client.10", 0, false, List.of(), List.of("capo.client.10"));
        List<ConfigurationService.AppliedService> applied = service.servicesAppliedFor("capo.client.10", List.of("el6"), List.of(el6Ntpd, ownPostfix));
        Assert.assertEquals(List.of("ntpd", "postfix"), applied.stream().map(one -> one.wanted.name).toList());
        //another el6 client gets the tag's alone
        Assert.assertEquals(List.of("ntpd"), service.servicesAppliedFor("capo.client.11", List.of("el6"), List.of(el6Ntpd, ownPostfix)).stream().map(one -> one.wanted.name).toList());
        //its own saying otherwise beats the tag's
        ConfigurationService.AppliedService ntpd = service.servicesAppliedFor("capo.client.10", List.of("el6"), List.of(el6Ntpd, ownNtpdOff)).get(0);
        Assert.assertSame(ownNtpdOff, ntpd.wanted);
        //the same enabled, but one says running and one doesn't: at one level and priority, that's a conflict
        ConfigurationService.ServiceWanted webNtpd = wantedService("ntpd", true, "tag-web", 0, false, List.of("web"), List.of());
        Assert.assertEquals(1, service.servicesAppliedFor("capo.client.3", List.of("el6", "web"), List.of(el6Ntpd, webNtpd)).get(0).tied.size());
    }

    /**
     * Import services: each that can be enabled or disabled goes into its own policy as it is - unless a policy already
     * says the same, or a shared policy says otherwise (left to win); static, masked and templates aren't for a policy
     */
    @Test
    public void importingServicesTakesInHowTheyAre()
    {
        String own = "client-capo.client.10";
        ConfigurationService.ServiceWanted everyoneSshd = wantedService("sshd", true, "base", 0, true, List.of(), List.of());
        ConfigurationService.ServiceWanted el6NoCups = wantedService("cups", false, "tag-el6", 0, false, List.of("el6"), List.of());
        ConfigurationService.ServiceWanted ownPostfix = wantedService("postfix", true, own, 0, false, List.of(), List.of("capo.client.10"));
        List<ConfigurationService.AppliedService> said = service.servicesAppliedFor("capo.client.10", List.of("el6"), List.of(everyoneSshd, el6NoCups, ownPostfix));
        List<com.delcyon.capo.resources.ServicesService.ServiceState> states = List.of(state("sshd", "enabled", "active"), state("cups", "enabled", "active"), state("postfix", "disabled", "inactive"),
                state("crond", "enabled", "active"), state("kdump", "disabled", "inactive"), state("dbus", "static", "active"), state("ctrl-alt-del", "masked", "inactive"), state("getty@", "enabled", ""));
        List<ConfigurationService.ServiceWanted> adding = new java.util.ArrayList<ConfigurationService.ServiceWanted>();
        ConfigurationService.ServicesImport result = service.importPlan(own, said, states, adding);
        Assert.assertEquals(List.of("sshd"), result.alreadySo);
        Assert.assertEquals("a shared policy says otherwise: left to it", List.of("cups"), result.otherwise);
        //its own policy said otherwise: it's taken in as it is now
        Assert.assertEquals(List.of("postfix", "crond", "kdump"), result.added);
        Assert.assertEquals(List.of(false, true, false), adding.stream().map(one -> one.enabled).toList());
    }

    private ConfigurationService.SelinuxWanted wantedSelinux(String kind, String name, String value, String policy, int priority, boolean all, List<String> tags, List<String> clients)
    {
        ConfigurationService.SelinuxWanted wanted = new ConfigurationService.SelinuxWanted(kind, name, value);
        wanted.policy = policy;
        wanted.priority = priority;
        wanted.all = all;
        wanted.tags.addAll(tags);
        wanted.clients.addAll(clients);
        return wanted;
    }

    /** SELinux settings are applied as services are: one a setting (the mode, each boolean, each module), most closely aimed, then priority */
    @Test
    public void aClientsSelinuxIsWhatItsClosestPolicySays()
    {
        String mode = ConfigurationService.SelinuxWanted.MODE;
        String bool = ConfigurationService.SelinuxWanted.BOOLEAN;
        String module = ConfigurationService.SelinuxWanted.MODULE;
        ConfigurationService.SelinuxWanted everyoneEnforcing = wantedSelinux(mode, "", "enforcing", "base", 0, true, List.of(), List.of());
        ConfigurationService.SelinuxWanted ownPermissive = wantedSelinux(mode, "", "permissive", "client-capo.client.4", 0, false, List.of(), List.of("capo.client.4"));
        ConfigurationService.SelinuxWanted el10Wazuh = wantedSelinux(module, "wazuh_control", "installed", "tag-el10", 0, false, List.of("el10"), List.of());
        ConfigurationService.SelinuxWanted el10Http = wantedSelinux(bool, "httpd_can_network_connect", "on", "tag-el10", 0, false, List.of("el10"), List.of());
        ConfigurationService.SelinuxWanted webHttpOff = wantedSelinux(bool, "httpd_can_network_connect", "off", "tag-web", 0, false, List.of("web"), List.of());
        List<ConfigurationService.AppliedSelinux> applied = service.selinuxAppliedFor("capo.client.4", List.of("el10"), List.of(el10Wazuh, el10Http, everyoneEnforcing, ownPermissive));
        //the mode, then booleans, then modules
        Assert.assertEquals(List.of("selinux:mode", "boolean:httpd_can_network_connect", "module:wazuh_control"), applied.stream().map(one -> one.wanted.key()).toList());
        Assert.assertSame("its own policy beats every client's", ownPermissive, applied.get(0).wanted);
        Assert.assertEquals(List.of(everyoneEnforcing), applied.get(0).overridden);
        //two tags at the same priority saying different things: a conflict
        ConfigurationService.AppliedSelinux http = service.selinuxAppliedFor("capo.client.4", List.of("el10", "web"), List.of(el10Http, webHttpOff)).get(0);
        Assert.assertEquals(1, http.tied.size());
        webHttpOff.priority = 1;
        http = service.selinuxAppliedFor("capo.client.4", List.of("el10", "web"), List.of(el10Http, webHttpOff)).get(0);
        Assert.assertSame(webHttpOff, http.wanted);
        Assert.assertTrue(http.tied.isEmpty());
        //what a setting can be
        for (ConfigurationService.SelinuxWanted wrong : List.of(new ConfigurationService.SelinuxWanted(mode, "", "on"), new ConfigurationService.SelinuxWanted(bool, "x y", "on"), new ConfigurationService.SelinuxWanted(module, "wazuh", "enabled")))
        {
            try
            {
                wrong.check();
                Assert.fail("not a setting: " + wrong.key() + " " + wrong.value);
            }
            catch (IllegalArgumentException expected)
            {
                //it says why
            }
        }
    }

    /** what cleaning up a file left behind does: depends on what was there before capo */
    @Test
    public void cleaningUpPutsBackWhatWasThereBeforeCapo()
    {
        java.util.function.BiFunction<String, String, ConfigurationService.LeftBehind> left = (origin, backup) -> {
            ConfigurationService.Synced synced = new ConfigurationService.Synced();
            synced.path = "/etc/x";
            synced.origin = origin;
            synced.backup = backup;
            return new ConfigurationService.LeftBehind(synced);
        };
        Assert.assertEquals("capo made it: removed", "remove", left.apply("made", "").suggested);
        Assert.assertEquals("written over: the copy from before put back", "restore", left.apply("replaced", "/opt/capo/client/backups/20261228-101010/etc/x").suggested);
        Assert.assertEquals("written over, nothing kept: a person says", "", left.apply("replaced", "").suggested);
        Assert.assertEquals("it was there anyway: kept", "keep", left.apply("found", "").suggested);
        Assert.assertEquals("keep", left.apply("imported", "").suggested);
        Assert.assertEquals("from before capo kept it: a person says", "", left.apply("", "").suggested);
        Assert.assertTrue(left.apply("", "").synced.describeOrigin().contains("not known"));
    }

    /** a put for two tags is one policy each (tag-el9, tag-el10), not one for both; every client is one; clients one each */
    @Test
    public void aPutIsOnePolicyPerTagAndClient()
    {
        List<ConfigurationService.Audience> split = service.audiences(false, new java.util.LinkedHashSet<String>(List.of("el9", "el10")), new java.util.LinkedHashSet<String>(List.of("capo.client.4")));
        Assert.assertEquals(3, split.size());
        Assert.assertEquals(java.util.Set.of("el9"), split.get(0).tags());
        Assert.assertEquals(java.util.Set.of("el10"), split.get(1).tags());
        Assert.assertEquals(java.util.Set.of("capo.client.4"), split.get(2).clients());
        Assert.assertTrue(split.get(2).tags().isEmpty());
        List<ConfigurationService.Audience> every = service.audiences(true, new java.util.LinkedHashSet<String>(List.of("el9")), new java.util.LinkedHashSet<String>());
        Assert.assertEquals(1, every.size());
        Assert.assertTrue(every.get(0).all());
    }
}
