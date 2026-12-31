package com.delcyon.capo.security;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;


/**
 * The vault: what's set is never given back - not in the list, not in its files - and reaches a run only as a step's
 * environment; a GRUB password is kept as GRUB's own hash; an account's keys are ssh-&lt;account&gt;.
 */
public class VaultServiceTest
{
    private File directory() throws Exception
    {
        File directory = Files.createTempDirectory("vault").toFile();
        directory.deleteOnExit();
        return directory;
    }

    @Test
    public void whatsSetIsNeverGivenBack() throws Exception
    {
        File directory = directory();
        VaultService vault = new VaultService(directory);
        VaultService.Entry entry = vault.set("db-token", "secret", "", "s3cret-value-here", "the database's", "pat");
        Assert.assertEquals("db-token", entry.name());
        Assert.assertEquals(12, entry.fingerprint().length());
        Assert.assertFalse(vault.list().toString().contains("s3cret-value-here"));
        String stored = Files.readString(new File(directory, "vault.xml").toPath());
        Assert.assertFalse("the file has it encrypted", stored.contains("s3cret-value-here"));
        Assert.assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(new File(directory, "vault.xml").toPath())));
        Assert.assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(new File(directory, "vault.key").toPath())));
        //the same value, the same fingerprint; another, another
        Assert.assertEquals(entry.fingerprint(), vault.set("db-token", "secret", "", "s3cret-value-here", "", "pat").fingerprint());
        Assert.assertNotEquals(entry.fingerprint(), vault.set("db-token", "secret", "", "something-else", "", "pat").fingerprint());
        Assert.assertEquals(1, vault.list().size());
        vault.remove("db-token", "pat");
        Assert.assertTrue(vault.list().isEmpty());
    }

    @Test
    public void aRunsStepGetsTheValueInItsEnvironmentNotItsCommand() throws Exception
    {
        VaultService vault = new VaultService(directory());
        vault.set("api.key", "secret", "", "abcd-1234-efgh", "", "pat");
        Document document = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
        Element step = document.createElement("step");
        step.setAttribute("exec", "curl -H \"X-Key: @@vault:api.key@@\" https://example");
        Element other = document.createElement("step");
        other.setAttribute("exec", "echo @@vault:nothing-here@@");
        Set<String> missing = new LinkedHashSet<String>();
        vault.attach(List.of(step, other), missing);
        Assert.assertFalse(step.getAttribute("exec").contains("abcd-1234-efgh"));
        Assert.assertTrue(step.getAttribute("exec").contains("curl -H \"X-Key: $CAPO_VAULT_API_KEY\""));
        Assert.assertTrue("a client from before the vault stops", step.getAttribute("exec").startsWith("[ -n \"${CAPO_VAULT_API_KEY+x}\" ] || {"));
        Element env = (Element) step.getElementsByTagName("env").item(0);
        Assert.assertEquals("CAPO_VAULT_API_KEY", env.getAttribute("name"));
        Assert.assertEquals("abcd-1234-efgh", env.getAttribute("value"));
        Assert.assertEquals(Set.of("vault:nothing-here"), missing);
    }

    @Test
    public void aGrubPasswordIsKeptAsGrubsHash() throws Exception
    {
        VaultService vault = new VaultService(directory());
        String hash = vault.grubHash("correct horse");
        String[] parts = hash.split("\\.");
        Assert.assertEquals("grub.pbkdf2.sha512.10000", String.join(".", parts[0], parts[1], parts[2], parts[3]));
        //what grub2-mkpasswd-pbkdf2 would check it with
        byte[] salt = HexFormat.of().parseHex(parts[4]);
        PBEKeySpec spec = new PBEKeySpec("correct horse".toCharArray(), salt, 10000, 512);
        Assert.assertEquals(parts[5], HexFormat.of().withUpperCase().formatHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).getEncoded()));
        vault.set("grub", "grub-password", "", "correct horse", "", "pat");
        Document document = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
        Element step = document.createElement("step");
        step.setAttribute("exec", "H=@@vault:grub@@");
        vault.attach(List.of(step), new LinkedHashSet<String>());
        String value = ((Element) step.getElementsByTagName("env").item(0)).getAttribute("value");
        Assert.assertTrue(value.startsWith("grub.pbkdf2.sha512.10000."));
        Assert.assertFalse(value.contains("correct horse"));
    }

    @Test
    public void anAccountsKeysAreSshAccountAndOnlyKeys() throws Exception
    {
        VaultService vault = new VaultService(directory());
        String keys = "# mine\nssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExampleKeyOnly pat@desk\n\n";
        Assert.assertEquals("ssh-pat", vault.set("", "ssh-keys", "pat", keys, "", "pat").name());
        try
        {
            vault.set("pats-keys", "ssh-keys", "pat", keys, "", "pat");
            Assert.fail("an account's keys are ssh-<account>");
        }
        catch (IllegalArgumentException expected)
        {
            Assert.assertTrue(expected.getMessage().contains("ssh-pat"));
        }
        try
        {
            vault.set("", "ssh-keys", "pat", "-----BEGIN OPENSSH PRIVATE KEY-----", "", "pat");
            Assert.fail("only public key lines");
        }
        catch (IllegalArgumentException expected)
        {
            Assert.assertTrue(expected.getMessage().startsWith("Not an SSH public key line"));
        }
        Document document = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
        Element step = document.createElement("step");
        step.setAttribute("exec", "K=@@vault:ssh-pat@@");
        vault.attach(List.of(step), new LinkedHashSet<String>());
        Assert.assertEquals("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExampleKeyOnly pat@desk\n", ((Element) step.getElementsByTagName("env").item(0)).getAttribute("value"));
    }
}
