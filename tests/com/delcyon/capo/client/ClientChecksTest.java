package com.delcyon.capo.client;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/**
 * FB24955: conformance checks run on the client - they say pass, fail or error with what they saw, and the client's
 * policy decides what they may look at (never-read files, and tasks - the only way commands run - by name).
 */
public class ClientChecksTest
{
    private ClientChecks checks(String policyBody) throws Exception
    {
        Document document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream(("<policy>" + policyBody + "</policy>").getBytes(StandardCharsets.UTF_8)));
        return new ClientChecks(new ClientPolicy(document, "/opt/capo"));
    }

    private Element run(ClientChecks checks, String check) throws Exception
    {
        Element element = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream(check.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
        checks.run(element);
        return element;
    }

    @Test
    public void aFileHasTheLinesItShouldAndItsModeAndNotTheOnesItShouldnt() throws Exception
    {
        Path file = Files.createTempFile("capo-check", ".conf");
        Files.writeString(file, "# comment\nPermitRootLogin prohibit-password\nPasswordAuthentication no\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        ClientChecks checks = checks("");
        Assert.assertEquals("pass", run(checks, "<file path='" + file + "' mode='0600' contains='^PasswordAuthentication\\s+no' lacks='^\\s*PermitRootLogin\\s+yes'/>").getAttribute("result"));
        Element wrongMode = run(checks, "<file path='" + file + "' mode='0644'/>");
        Assert.assertEquals("fail", wrongMode.getAttribute("result"));
        Assert.assertTrue(wrongMode.getAttribute("message"), wrongMode.getAttribute("message").contains("mode is 0600, not 0644"));
        Element has = run(checks, "<file path='" + file + "' lacks='^PermitRootLogin'/>");
        Assert.assertEquals("fail", has.getAttribute("result"));
        Assert.assertTrue(has.getAttribute("message"), has.getAttribute("message").contains("PermitRootLogin prohibit-password"));
        Assert.assertEquals("pass", run(checks, "<file path='" + file + ".gone' exists='false'/>").getAttribute("result"));
        Assert.assertEquals("fail", run(checks, "<file path='" + file + ".gone'/>").getAttribute("result"));
    }

    @Test
    public void aFailedContainsSaysWhatTheFileHasInstead() throws Exception
    {
        Path config = Files.createTempFile("capo-check", ".conf");
        Files.writeString(config, "# SELINUX=enforcing would be right\nSELINUX=permissive\nSELINUXTYPE=targeted\n");
        Element setting = run(checks(""), "<file path='" + config + "' contains='^\\s*SELINUX=enforcing\\s*$'/>");
        Assert.assertEquals("fail", setting.getAttribute("result"));
        Assert.assertTrue(setting.getAttribute("observed"), setting.getAttribute("observed").endsWith("it has: SELINUX=permissive"));
        Path flag = Files.createTempFile("capo-check", ".flag");
        Files.writeString(flag, "0\n");
        Assert.assertTrue(run(checks(""), "<file path='" + flag + "' contains='^1'/>").getAttribute("observed").endsWith("it reads: 0"));
    }

    @Test
    public void aNeverReadFileIsntLookedIn() throws Exception
    {
        Path file = Files.createTempFile("capo-check", ".key");
        Files.writeString(file, "secret\n");
        Element check = run(checks("<neverRead path='**/*.key'/>"), "<file path='" + file + "' contains='secret'/>");
        Assert.assertEquals("error", check.getAttribute("result"));
        Assert.assertFalse("it says nothing of what's in it", check.getAttribute("observed").contains("secret"));
    }

    @Test
    public void aBareCommandIsRefusedCommandsRunOnlyAsTasks() throws Exception
    {
        Element refused = run(checks("<commands enabled='true'/>"), "<command exec='echo hello'/>");
        Assert.assertEquals("error", refused.getAttribute("result"));
        Assert.assertTrue(refused.getAttribute("message"), refused.getAttribute("message").contains("only as tasks"));
    }

    @Test
    public void aTaskCheckRunsItsStepsWhenThePolicyAllowsTheTask() throws Exception
    {
        ClientChecks allowed = checks("");
        Element passed = run(allowed, "<task name='probe' output='^there$'><step exec='echo hello'/><step exec='echo there'/></task>");
        Assert.assertEquals(passed.getAttribute("message"), "pass", passed.getAttribute("result"));
        Assert.assertNull("the steps don't go back", passed.getFirstChild());
        Element failed = run(allowed, "<task name='probe'><step exec='exit 3'/><step exec='echo never'/></task>");
        Assert.assertEquals("fail", failed.getAttribute("result"));
        Assert.assertTrue(failed.getAttribute("message"), failed.getAttribute("message").contains("step 1 ended 3, not 0"));
        Assert.assertEquals("pass", run(allowed, "<task name='probe'><step exec='exit 3' exit='3'/></task>").getAttribute("result"));
        Element slow = run(allowed, "<task name='probe' timeout='1'><step exec='sleep 30'/></task>");
        Assert.assertEquals("fail", slow.getAttribute("result"));
        Assert.assertTrue(slow.getAttribute("message").contains("still running"));
        Element denied = run(checks("<tasks><deny name='probe'/></tasks>"), "<task name='probe'><step exec='touch /tmp/should-not-run'/></task>");
        Assert.assertEquals("error", denied.getAttribute("result"));
        Assert.assertTrue(denied.getAttribute("message"), denied.getAttribute("message").contains("denies the task probe"));
        //a check with record rules: each step's output comes back, for the server to make records of
        Element records = run(allowed, "<task name='probe' records='true'><step exec='echo one'/><step exec='printf \"a b\\\\nc d\\\\n\"'/></task>");
        Assert.assertEquals("pass", records.getAttribute("result"));
        String[] outputs = records.getAttribute("outputs").split(",", -1);
        Assert.assertEquals(2, outputs.length);
        Assert.assertEquals("one\n", new String(java.util.Base64.getDecoder().decode(outputs[0]), java.nio.charset.StandardCharsets.UTF_8));
        Assert.assertEquals("a b\nc d\n", new String(java.util.Base64.getDecoder().decode(outputs[1]), java.nio.charset.StandardCharsets.UTF_8));
        Assert.assertFalse("only when asked", passed.hasAttribute("outputs"));
        Assert.assertEquals("a task the server couldn't find", "error", run(allowed, "<task name='gone' problem='there is no task gone in the library'/>").getAttribute("result"));
    }

    @Test
    public void aProcessIsFoundByItsCommandLineWithItsUser() throws Exception
    {
        ClientChecks checks = checks("<onDemand enabled='true'/>");
        String me = System.getProperty("user.name");
        Process sleeper = new ProcessBuilder("sleep", "31.4159").start();
        try
        {
            Element found = run(checks, "<process match='^sleep 31\\.4159$' user='" + me + "'/>");
            Assert.assertEquals(found.getAttribute("message"), "pass", found.getAttribute("result"));
            Assert.assertTrue(found.getAttribute("observed").contains(sleeper.pid() + ""));
            Assert.assertEquals("fail", run(checks, "<process match='^sleep 31\\.4159$' user='nobody-at-all'/>").getAttribute("result"));
            Assert.assertEquals("fail", run(checks, "<process match='^sleep 31\\.4159$' running='false'/>").getAttribute("result"));
        }
        finally
        {
            sleeper.destroyForcibly();
        }
        Assert.assertEquals("pass", run(checks, "<process match='^no-such-thing-running-here$' running='false'/>").getAttribute("result"));
    }

    @Test
    public void aPackageIsFoundWithItsVendor() throws Exception
    {
        if (Files.isExecutable(Path.of("/usr/bin/rpm")) == false)
        {
            return;
        }
        ClientChecks checks = checks("<packages enabled='true'/>");
        Element bash = run(checks, "<package name='bash'/>");
        Assert.assertEquals(bash.getAttribute("message"), "pass", bash.getAttribute("result"));
        Assert.assertTrue(bash.getAttribute("observed"), bash.getAttribute("observed").startsWith("bash "));
        Assert.assertEquals("fail", run(checks, "<package name='bash' vendor='^Nobody Ever$'/>").getAttribute("result"));
        Assert.assertEquals("pass", run(checks, "<package name='no-such-package-anywhere' installed='false'/>").getAttribute("result"));
        Assert.assertEquals("error", run(checks("<packages enabled='false'/>"), "<package name='bash'/>").getAttribute("result"));
    }

    /** SELinux checks only look: they're run against this machine, when it has SELinux */
    @Test
    public void selinuxChecksSayWhatItIsNowAndAtBoot() throws Exception
    {
        java.io.File selinuxfs = new java.io.File("/sys/fs/selinux/enforce");
        org.junit.Assume.assumeTrue("SELinux is on here", selinuxfs.exists());
        String now = Files.readString(selinuxfs.toPath()).trim().startsWith("1") ? "enforcing" : "permissive";
        ClientChecks checks = checks("");
        Element mode = run(checks, "<selinux mode='" + now + "'/>");
        Assert.assertEquals(mode.getAttribute("message"), "pass", mode.getAttribute("result"));
        Assert.assertTrue(mode.getAttribute("observed"), mode.getAttribute("observed").startsWith("now: " + now + "; at boot: "));
        Element wrong = run(checks, "<selinux mode='disabled'/>");
        Assert.assertEquals("fail", wrong.getAttribute("result"));
        Assert.assertTrue(wrong.getAttribute("message"), wrong.getAttribute("message").contains("it's " + now + " now, not disabled"));
        //a boolean, as it is now - and the other way
        java.io.File[] booleans = new java.io.File("/sys/fs/selinux/booleans").listFiles();
        org.junit.Assume.assumeTrue(booleans != null && booleans.length > 0);
        String name = booleans[0].getName();
        String value = Files.readString(booleans[0].toPath()).trim().startsWith("1") ? "on" : "off";
        Assert.assertEquals("pass", run(checks, "<boolean name='" + name + "' value='" + value + "'/>").getAttribute("result"));
        Element other = run(checks, "<boolean name='" + name + "' value='" + (value.equals("on") ? "off" : "on") + "'/>");
        Assert.assertEquals("fail", other.getAttribute("result"));
        Assert.assertEquals("now: " + value, other.getAttribute("observed"));
        Element missing = run(checks, "<boolean name='no_such_boolean_here' value='on'/>");
        Assert.assertEquals("fail", missing.getAttribute("result"));
        Assert.assertEquals("error", run(checks, "<boolean name='bad name' value='on'/>").getAttribute("result"));
        //a module that isn't there: so when it mustn't be (or an error where semodule needs root)
        Element module = run(checks, "<module name='no_such_module_here' installed='false'/>");
        Assert.assertTrue(module.getAttribute("message"), java.util.List.of("pass", "error").contains(module.getAttribute("result")));
        //they only look when on-demand requests are allowed
        Assert.assertEquals("error", run(checks("<onDemand enabled='false'/>"), "<selinux mode='enforcing'/>").getAttribute("result"));
    }
}
