package com.delcyon.capo.integrity;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Element;

import com.delcyon.capo.integrity.IntegrityPolicy.Decision;

/**
 * FB24955: integrity policies - a base policy's rules, stop points, excludes, includes, overrides and secrets decide each
 * path, the most specific rule and override winning; tag and client modifications change a base and say what they did.
 */
public class IntegrityPolicyTest
{
    private static final String BASE = "<policy name=\"base\">"
            + "<criteria name=\"ReadOnly\" attributes=\"type mode owner group size mtime sha256\"/>"
            + "<criteria name=\"Dynamic\" attributes=\"type mode owner group\"/>"
            + "<criteria name=\"Growing\" attributes=\"type mode size inode\" growing=\"true\"/>"
            + "<secret path=\"/etc/shadow\"/><secret path=\"**/*.key\"/>"
            + "<exclude glob=\"*.swp\"/>"
            + "<ruleGroup name=\"config\" severity=\"8000\">"
            + "  <rule start=\"/etc\" criteria=\"ReadOnly\" archive=\"text\">"
            + "    <stop path=\"/etc/mtab\"/><exclude glob=\"*.rpmnew\"/>"
            + "    <override path=\"/etc/adjtime\" criteria=\"Dynamic\" severity=\"100\" autoApprove=\"true\"/>"
            + "  </rule>"
            + "</ruleGroup>"
            + "<ruleGroup name=\"logs\" severity=\"300\">"
            + "  <rule start=\"/var/log\" criteria=\"Growing\" autoApprove=\"true\"/>"
            + "</ruleGroup>"
            + "<rule start=\"/home\" criteria=\"Dynamic\" recurse=\"1\"/>"
            + "<rule start=\"/opt\" criteria=\"ReadOnly\"><include glob=\"*.conf\"/></rule>"
            + "</policy>";

    private Element xml(String text) throws Exception
    {
        return DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
    }

    private IntegrityPolicy base() throws Exception
    {
        return new IntegrityPolicy(xml(BASE));
    }

    @Test
    public void rulesDecideEachPath() throws Exception
    {
        IntegrityPolicy policy = base();
        Decision hosts = policy.decide("/etc/hosts", false);
        Assert.assertTrue(hosts.watched);
        Assert.assertEquals("ReadOnly", hosts.criteria.name);
        Assert.assertEquals("the group's severity", 8000, hosts.severity);
        Assert.assertTrue("text archived", hosts.archive);
        Assert.assertFalse(hosts.autoApprove);

        Assert.assertFalse("stop point", policy.decide("/etc/mtab", false).watched);
        Assert.assertFalse("rule exclude", policy.decide("/etc/yum.conf.rpmnew", false).watched);
        Assert.assertFalse("global exclude", policy.decide("/etc/.hosts.swp", false).watched);
        Assert.assertFalse("no rule", policy.decide("/tmp/x", false).watched);

        Decision adjtime = policy.decide("/etc/adjtime", false);
        Assert.assertEquals("Dynamic", adjtime.criteria.name);
        Assert.assertEquals(100, adjtime.severity);
        Assert.assertTrue(adjtime.autoApprove);

        Decision log = policy.decide("/var/log/messages", false);
        Assert.assertTrue(log.criteria.growing);
        Assert.assertEquals(300, log.severity);
        Assert.assertTrue(log.autoApprove);
    }

    @Test
    public void secretsAreListedButNeverRead() throws Exception
    {
        IntegrityPolicy policy = base();
        Decision shadow = policy.decide("/etc/shadow", false);
        Assert.assertTrue(shadow.watched);
        Assert.assertTrue(shadow.secret);
        Assert.assertFalse("never archived", shadow.archive);
        Assert.assertTrue(policy.decide("/etc/pki/tls/private/server.key", false).secret);
        Assert.assertFalse(policy.decide("/etc/hosts", false).secret);
    }

    @Test
    public void recursionAndIncludes() throws Exception
    {
        IntegrityPolicy policy = base();
        Assert.assertTrue(policy.decide("/home/alice", true).watched);
        Assert.assertFalse("recurse=1 stops a scan going further", policy.decide("/home/alice", true).descend);
        Assert.assertFalse(policy.decide("/home/alice/.bashrc", false).watched);
        Assert.assertTrue(policy.decide("/opt/app/app.conf", false).watched);
        Assert.assertFalse("not an include", policy.decide("/opt/app/app.jar", false).watched);
        Assert.assertTrue("directories are still walked", policy.decide("/opt/app", true).descend);
        Assert.assertTrue("above a start point a scan passes through", policy.decide("/var", true).descend);
        Assert.assertFalse(policy.decide("/var", true).watched);
    }

    @Test
    public void aStopPointBeforeItsRuleStillStops() throws Exception
    {
        IntegrityPolicy policy = base();
        policy.apply(xml("<modification>"
                + "<stop path=\"/var/named/chroot/var/named/data\"/>"
                + "<rule start=\"/var/named/chroot/var/named\" criteria=\"ReadOnly\"/>"
                + "</modification>"), "client capo.client.13");
        Assert.assertTrue(policy.decide("/var/named/chroot/var/named/gal", false).watched);
        Decision log = policy.decide("/var/named/chroot/var/named/data/named2.run", false);
        Assert.assertFalse(log.reason, log.watched);
        Assert.assertTrue(log.reason.startsWith("stop point /var/named/chroot/var/named/data"));
    }

    @Test
    public void tagAndClientModificationsChangeTheBase() throws Exception
    {
        IntegrityPolicy policy = base();
        policy.apply(xml("<modification>"
                + "<rule start=\"/opt/judici\" criteria=\"ReadOnly\" severity=\"9000\" archive=\"text\"/>"
                + "<override path=\"/opt/judici/logs\" criteria=\"Growing\" autoApprove=\"true\"/>"
                + "<stop path=\"/etc/pki/ca-trust/extracted\"/>"
                + "</modification>"), "tag judici-web");
        policy.apply(xml("<modification>"
                + "<removeStop path=\"/etc/mtab\"/>"
                + "<override path=\"/etc/resolv.conf\" criteria=\"Dynamic\"/>"
                + "<secret path=\"/opt/judici/prefs.xml\"/>"
                + "<removeRule start=\"/home\"/>"
                + "</modification>"), "client capo.client.3");

        Decision war = policy.decide("/opt/judici/judici.war", false);
        Assert.assertEquals("the more specific rule wins over /opt's", 9000, war.severity);
        Assert.assertTrue(war.reason.contains("tag judici-web"));
        Assert.assertTrue("/opt's include doesn't apply under /opt/judici", war.watched);
        Assert.assertTrue(policy.decide("/opt/judici/logs/judici.log", false).criteria.growing);
        Assert.assertFalse(policy.decide("/etc/pki/ca-trust/extracted/pem/tls-ca-bundle.pem", false).watched);
        Assert.assertTrue("the client took the stop point out", policy.decide("/etc/mtab", false).watched);
        Assert.assertEquals("Dynamic", policy.decide("/etc/resolv.conf", false).criteria.name);
        Assert.assertTrue(policy.decide("/opt/judici/prefs.xml", false).secret);
        Assert.assertFalse(policy.decide("/home/alice", true).watched);
        Assert.assertTrue(policy.getNotes().toString(), policy.getNotes().stream().anyMatch(note -> note.equals("client capo.client.3: removed rule /home")));
    }

    @Test
    public void mistakesAreRefused() throws Exception
    {
        assertRefused("<policy name=\"x\"><rule start=\"/etc\" criteria=\"Nope\"/></policy>", "isn't defined");
        assertRefused("<policy name=\"x\"><criteria name=\"C\" attributes=\"sha1\"/></policy>", "no attribute 'sha1'");
        assertRefused("<policy name=\"x\"><criteria name=\"C\" attributes=\"type\"/><rule start=\"etc\" criteria=\"C\"/></policy>", "absolute");
        assertRefused("<policy name=\"x\"><criteria name=\"C\" attributes=\"type\"/><rule start=\"/etc\" criteria=\"C\"><stop path=\"/var\"/></rule></policy>", "isn't under it");
        assertRefused("<policy name=\"x\"><criteria name=\"C\" attributes=\"type\"/><rule start=\"/etc\" criteria=\"C\" severity=\"20000\"/></policy>", "severity");
        IntegrityPolicy policy = base();
        try
        {
            policy.apply(xml("<modification><override path=\"/etc/hosts\" criteria=\"Missing\"/></modification>"), "tag t");
            Assert.fail("an unknown criteria set");
        }
        catch (IllegalArgumentException illegalArgumentException)
        {
            Assert.assertTrue(illegalArgumentException.getMessage(), illegalArgumentException.getMessage().contains("Missing"));
        }
    }

    @Test
    public void theShippedPolicyReads() throws Exception
    {
        try (InputStream inputStream = new java.io.FileInputStream("resources/defaults/integrity/linux-base.xml"))
        {
            Element element = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(inputStream).getDocumentElement();
            IntegrityPolicy policy = new IntegrityPolicy(element);
            Assert.assertEquals("linux-base", policy.getName());
            Assert.assertTrue(policy.decide("/etc/ssh/sshd_config", false).watched);
            Assert.assertTrue(policy.decide("/etc/shadow", false).secret);
            Assert.assertTrue(policy.decide("/etc/ssh/ssh_host_ed25519_key", false).secret);
            Assert.assertFalse(policy.decide("/etc/ssh/ssh_host_ed25519_key.pub", false).secret);
            Assert.assertTrue(policy.decide("/var/log/messages", false).autoApprove);
            Assert.assertFalse(policy.decide("/var/log/messages-20261201", false).watched);
            Assert.assertFalse(policy.decide("/opt/app/logs/app.log", false).watched);
            Assert.assertEquals(10000, policy.decide("/usr/bin/sudo", false).severity);
            Assert.assertTrue(policy.decide("/home/alice", true).watched);
            Assert.assertFalse(policy.decide("/home/alice/notes.txt", false).watched);
        }
    }

    private void assertRefused(String text, String expected) throws Exception
    {
        try
        {
            new IntegrityPolicy(xml(text));
            Assert.fail("should be refused: " + text);
        }
        catch (IllegalArgumentException illegalArgumentException)
        {
            Assert.assertTrue(illegalArgumentException.getMessage(), illegalArgumentException.getMessage().contains(expected));
        }
    }
}
