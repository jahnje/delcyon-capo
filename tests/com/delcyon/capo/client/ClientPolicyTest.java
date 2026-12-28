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
 * the switches, with anything left out of the file off except onDemand, packages, reboot and tasks, and tasks allowed or
 * denied by name.
 */
public class ClientPolicyTest
{
    private ClientPolicy policy(String body, String capoDir) throws Exception
    {
        Document document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream(("<policy>" + body + "</policy>").getBytes(StandardCharsets.UTF_8)));
        return new ClientPolicy(document, capoDir);
    }

    @Test
    public void readOnlyAndFunctionalTasksAreAllowedOrDeniedByKind() throws Exception
    {
        ClientPolicy both = policy("<tasks default=\"allow\"/>", "/opt/capo");
        Assert.assertNull(both.taskRefusal("processes", "read-only"));
        Assert.assertNull("both kinds by default", both.taskRefusal("restart-service", "functional"));
        ClientPolicy looking = policy("<tasks functional=\"deny\"><allow name=\"restart-jetty\"/></tasks>", "/opt/capo");
        Assert.assertNull(looking.taskRefusal("processes", "read-only"));
        Assert.assertTrue(looking.taskRefusal("restart-service", "functional"), looking.taskRefusal("restart-service", "functional").contains("functional=\"deny\""));
        Assert.assertNotNull("a task that doesn't say is functional", looking.taskRefusal("restart-service", ""));
        Assert.assertNull("an allow naming it still lets it run", looking.taskRefusal("restart-jetty", "functional"));
        ClientPolicy noLooking = policy("<tasks readOnly=\"deny\"><deny name=\"processes\"/></tasks>", "/opt/capo");
        Assert.assertNotNull(noLooking.taskRefusal("listening-ports", "read-only"));
        Assert.assertNull(noLooking.taskRefusal("restart-service", "functional"));
        Assert.assertTrue(looking.describeTasks(), looking.describeTasks().startsWith("read-only only"));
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
    public void switchesDefaultOffExceptOnDemandPackagesRebootServicesAndTasks() throws Exception
    {
        ClientPolicy empty = policy("", "/opt/capo");
        for (ClientPolicy.Permission permission : ClientPolicy.Permission.values())
        {
            Assert.assertEquals(permission.toString(), permission == ClientPolicy.Permission.onDemand || permission == ClientPolicy.Permission.packages || permission == ClientPolicy.Permission.reboot || permission == ClientPolicy.Permission.services || permission == ClientPolicy.Permission.selinux || permission == ClientPolicy.Permission.tasks, empty.isAllowed(permission));
        }
        ClientPolicy set = policy("<commands enabled=\"true\"/><onDemand enabled=\"false\"/>", "/opt/capo");
        Assert.assertTrue(set.isAllowed(ClientPolicy.Permission.commands));
        Assert.assertFalse(set.isAllowed(ClientPolicy.Permission.onDemand));
    }

    @Test
    public void everyTaskIsAllowedUnlessThePolicySaysOtherwise() throws Exception
    {
        Assert.assertTrue(policy("", "/opt/capo").isTaskAllowed("restart-service"));
        Assert.assertTrue(policy("<tasks default=\"allow\"/>", "/opt/capo").isTaskAllowed("restart-service"));
        ClientPolicy some = policy("<tasks><deny name=\"deploy-webapp\"/><deny match=\"pg-.*\"/></tasks>", "/opt/capo");
        Assert.assertTrue(some.isTaskAllowed("restart-service"));
        Assert.assertFalse(some.isTaskAllowed("deploy-webapp"));
        Assert.assertFalse("by its regular expression", some.isTaskAllowed("pg-reload"));
        Assert.assertTrue("the whole name has to match", some.isTaskAllowed("my-pg-reload"));
        Assert.assertTrue(some.taskRefusal("deploy-webapp"), some.taskRefusal("deploy-webapp").contains("<deny name=\"deploy-webapp\"/>"));
    }

    @Test
    public void lockedDownOnlyTheAllowedTasksRunAndADenyAlwaysWins() throws Exception
    {
        ClientPolicy locked = policy("<tasks default=\"deny\"><allow name=\"restart-service\"/><allow match=\"webapp-.*\"/><deny name=\"webapp-deploy\"/></tasks>", "/opt/capo");
        Assert.assertTrue(locked.isTaskAllowed("restart-service"));
        Assert.assertTrue(locked.isTaskAllowed("webapp-probe"));
        Assert.assertFalse("deny wins over a matching allow", locked.isTaskAllowed("webapp-deploy"));
        Assert.assertFalse(locked.isTaskAllowed("reload-postgresql"));
        Assert.assertTrue(locked.taskRefusal("reload-postgresql").contains("no <allow> names it"));
        Assert.assertEquals("only 2 allowed", locked.describeTasks());
        Assert.assertTrue("tasks can run: some are allowed", locked.isAllowed(ClientPolicy.Permission.tasks));
    }

    @Test
    public void anOldPoliciesTasksSwitchStillCounts() throws Exception
    {
        Assert.assertFalse(policy("<tasks enabled=\"false\"/>", "/opt/capo").isTaskAllowed("restart-service"));
        Assert.assertFalse(policy("<tasks enabled=\"false\"/>", "/opt/capo").isAllowed(ClientPolicy.Permission.tasks));
        Assert.assertTrue("it says what in the file refused it", policy("<tasks enabled=\"false\"/>", "/opt/capo").taskRefusal("restart-service").contains("<tasks enabled=\"false\"/>"));
        Assert.assertTrue(policy("<tasks enabled=\"true\"/>", "/opt/capo").isTaskAllowed("restart-service"));
    }

    @Test
    public void aChangedPolicyFileIsReadAgainWithoutARestart() throws Exception
    {
        Path file = Files.createTempFile("capo-policy", ".xml");
        file.toFile().deleteOnExit();
        Files.writeString(file, "<policy><tasks default=\"deny\"/></policy>");
        ClientPolicy policy = new ClientPolicy(file.toFile(), "/opt/capo");
        Assert.assertFalse(policy.isTaskAllowed("restart-service"));
        Files.writeString(file, "<policy><tasks default=\"deny\"><allow name=\"restart-service\"/></tasks></policy>");
        file.toFile().setLastModified(System.currentTimeMillis() + 2000);
        Assert.assertTrue(policy.isTaskAllowed("restart-service"));
        Files.writeString(file, "<policy><tasks broken");
        file.toFile().setLastModified(System.currentTimeMillis() + 4000);
        Assert.assertTrue("a file that doesn't parse leaves it as it was", policy.isTaskAllowed("restart-service"));
    }
}
