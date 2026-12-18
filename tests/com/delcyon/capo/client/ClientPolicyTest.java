package com.delcyon.capo.client;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;

/**
 * FB24955: a client's policy - the never-read list (globs, directories, symlinks followed), writes only where allowed,
 * and the switches, with anything left out of the file off except onDemand.
 */
public class ClientPolicyTest
{
    private ClientPolicy policy(String body, String capoDir) throws Exception
    {
        Document document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream(("<policy>" + body + "</policy>").getBytes(StandardCharsets.UTF_8)));
        return new ClientPolicy(document, capoDir);
    }

    @Test
    public void neverReadCoversFilesDirectoriesAndGlobs() throws Exception
    {
        ClientPolicy policy = policy("<neverRead path=\"/etc/shadow\"/><neverRead path=\"/root/.ssh/**\"/><neverRead path=\"**/*.key\"/><neverRead path=\"/etc/ssh/ssh_host_*_key\"/>", "/opt/capo");
        Assert.assertFalse(policy.canRead(new File("/etc/shadow")));
        Assert.assertTrue(policy.canRead(new File("/etc/hosts")));
        Assert.assertFalse("the directory itself", policy.canRead(new File("/root/.ssh")));
        Assert.assertFalse(policy.canRead(new File("/root/.ssh/authorized_keys")));
        Assert.assertTrue(policy.canRead(new File("/root/.bashrc")));
        Assert.assertFalse(policy.canRead(new File("/srv/app/tls/server.key")));
        Assert.assertFalse(policy.canRead(new File("/etc/ssh/ssh_host_ed25519_key")));
        Assert.assertTrue("the public half", policy.canRead(new File("/etc/ssh/ssh_host_ed25519_key.pub")));
    }

    @Test
    public void aSymlinkIsCheckedByWhereItLeads() throws Exception
    {
        Path directory = Files.createTempDirectory("capo-policy");
        Path secret = Files.writeString(directory.resolve("secret.txt"), "no");
        Path link = Files.createSymbolicLink(directory.resolve("innocent.txt"), secret);
        ClientPolicy policy = policy("<neverRead path=\"" + secret.toRealPath() + "\"/>", "/opt/capo");
        Assert.assertFalse(policy.canRead(link.toFile()));
        Assert.assertFalse(policy.canRead(new File(directory.toFile(), "./sub/../secret.txt")));
    }

    @Test
    public void writesOnlyWhereAllowedAndNeverToANeverReadFile() throws Exception
    {
        ClientPolicy policy = policy("<allowWrite path=\"/etc/motd\"/><allowWrite path=\"${capo.dir}/managed/**\"/><allowWrite path=\"/etc/shadow\"/><neverRead path=\"/etc/shadow\"/>", "/opt/capo");
        Assert.assertTrue(policy.canWrite(new File("/etc/motd")));
        Assert.assertTrue(policy.canWrite(new File("/opt/capo/managed/hosts")));
        Assert.assertFalse(policy.canWrite(new File("/etc/hosts")));
        Assert.assertFalse("never-read wins", policy.canWrite(new File("/etc/shadow")));
    }

    /** the policy a new client starts with: the server writes anywhere (configuration management) but the secrets */
    @Test
    public void theDefaultPolicyWritesAnywhereButTheNeverReadPaths() throws Exception
    {
        Document document;
        try (java.io.InputStream defaults = new java.io.FileInputStream("resources/defaults/client_policy.xml"))
        {
            document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(defaults);
        }
        ClientPolicy policy = new ClientPolicy(document, "/opt/capo");
        Assert.assertTrue(policy.canWrite(new File("/etc/hosts")));
        Assert.assertTrue(policy.canWrite(new File("/etc/ssh/sshd_config")));
        Assert.assertTrue(policy.canWrite(new File("/home/someone/.zshrc")));
        Assert.assertFalse(policy.canWrite(new File("/etc/shadow")));
        Assert.assertFalse(policy.canWrite(new File("/etc/ssh/ssh_host_ed25519_key")));
        Assert.assertFalse(policy.canWrite(new File("/root/.ssh/authorized_keys")));
        Assert.assertFalse(policy.canWrite(new File("/opt/capo/config/keystore")));
    }

    @Test
    public void theDefaultPolicyReadsPostgresConfigAndLogsButNotItsData() throws Exception
    {
        Document document;
        try (java.io.InputStream defaults = new java.io.FileInputStream("resources/defaults/client_policy.xml"))
        {
            document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(defaults);
        }
        ClientPolicy policy = new ClientPolicy(document, "/opt/capo");
        Assert.assertTrue(policy.canRead(new File("/var/lib/pgsql/18/data/postgresql.conf")));
        Assert.assertTrue(policy.canRead(new File("/var/lib/pgsql/18/data/pg_hba.conf")));
        Assert.assertTrue(policy.canRead(new File("/var/lib/pgsql/18/data/log/postgresql-Thu.log")));
        Assert.assertTrue(policy.canRead(new File("/var/lib/pgsql/18/data/PG_VERSION")));
        Assert.assertTrue(policy.canRead(new File("/var/lib/pgsql/data/postgresql.conf")));
        Assert.assertTrue(policy.canRead(new File("/var/lib/pgsql/18/initdb.log")));
        Assert.assertFalse(policy.canRead(new File("/var/lib/pgsql/18/data/base/16384/1259")));
        Assert.assertFalse(policy.canRead(new File("/var/lib/pgsql/18/data/global/pg_control")));
        Assert.assertFalse(policy.canRead(new File("/var/lib/pgsql/.pgpass")));
        Assert.assertFalse(policy.canRead(new File("/var/lib/pgsql/18/data")));
        //the way down can be listed, to get there; somewhere else in it can't
        Assert.assertTrue(policy.canList(new File("/var/lib/pgsql")));
        Assert.assertTrue(policy.canList(new File("/var/lib/pgsql/18")));
        Assert.assertTrue(policy.canList(new File("/var/lib/pgsql/18/data")));
        Assert.assertTrue(policy.canList(new File("/var/lib/pgsql/18/data/log")));
        Assert.assertFalse(policy.canList(new File("/var/lib/pgsql/18/data/base")));
        Assert.assertFalse(policy.canList(new File("/var/lib/mysql")));
    }

    @Test
    public void switchesDefaultOffExceptOnDemandPackagesAndReboot() throws Exception
    {
        ClientPolicy empty = policy("", "/opt/capo");
        for (ClientPolicy.Permission permission : ClientPolicy.Permission.values())
        {
            Assert.assertEquals(permission.toString(), permission == ClientPolicy.Permission.onDemand || permission == ClientPolicy.Permission.packages || permission == ClientPolicy.Permission.reboot, empty.isAllowed(permission));
        }
        ClientPolicy set = policy("<commands enabled=\"true\"/><onDemand enabled=\"false\"/>", "/opt/capo");
        Assert.assertTrue(set.isAllowed(ClientPolicy.Permission.commands));
        Assert.assertFalse(set.isAllowed(ClientPolicy.Permission.onDemand));
    }
}
