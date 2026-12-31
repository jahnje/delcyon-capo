package com.delcyon.capo.server;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.tests.util.ProcessTestClient;
import com.delcyon.capo.tests.util.TestServer;
import com.delcyon.capo.tests.util.Util;

/**
 * FB24955 steps 1 and 2: a client running as a service stands by between check-ins, and the server asks it for things
 * when it wants them - a directory listing, a file - through OnDemandService. The client's default policy refuses a
 * never-read file, and any write.
 */
public class OnDemandServiceTest
{
    private static final long TIMEOUT = 60000;
    private ProcessTestClient client;

    @After
    public void shutdown() throws Exception
    {
        if (client != null)
        {
            client.stop();
        }
        TestServer.shutdown();
    }

    private String standingByClient(OnDemandService onDemandService) throws Exception
    {
        long giveUp = System.currentTimeMillis() + TIMEOUT;
        while (onDemandService.getStandingByClientIDs().isEmpty())
        {
            Assert.assertTrue("a client stood by - see " + client.getLog(), System.currentTimeMillis() < giveUp && client.isAlive());
            Thread.sleep(500);
        }
        return onDemandService.getStandingByClientIDs().iterator().next();
    }

    @Test
    public void aNameWithAColonIsKeptAsANodeAndComesBack()
    {
        OnDemandService onDemand = new OnDemandService();
        Assert.assertEquals("ifcfg-eth1%3A99", onDemand.repositoryName("ifcfg-eth1:99"));
        Assert.assertEquals("ifcfg-eth1:99", onDemand.fileName(onDemand.repositoryName("ifcfg-eth1:99")));
        Assert.assertEquals("a name without one stays as it was", "main.cf", onDemand.repositoryName("main.cf"));
    }

    @Test
    public void theServerListsAndReadsWhenItWantsAndThePolicyHolds() throws Exception
    {
        Util.copyTree("test-data/capo", "capo", true, true);
        Path directory = Files.createTempDirectory("capo-on-demand");
        String content = "read on demand " + System.nanoTime() + "\n";
        Files.writeString(directory.resolve("notes.txt"), content);
        Files.write(directory.resolve("big.bin"), new byte[4096]);
        Files.createDirectory(directory.resolve("sub"));

        TestServer.start();
        //a default script with nothing in it: test-data's walks a large stored client tree, which isn't what's tested here
        Util.writeData("repo:/controller/default.xml", ("<server:Capo xmlns:server=\"http://www.delcyon.com/capo-server\" mainGroup=\"default\" name=\"main\">"
                + "<server:group name=\"default\"/></server:Capo>").getBytes(StandardCharsets.UTF_8));
        //test-data's repository carries a 2012 update script; clients run update at startup now (self-update is on), so use today's
        Util.writeData("repo:/controller/update.xml", java.nio.file.Files.readAllBytes(java.nio.file.Path.of("resources/defaults/update.xml")));
        client = new ProcessTestClient(File.createTempFile("capo-on-demand-client", ".log"), "--CAPO_DIR", new File("capo/client").getAbsolutePath(), "--CLIENT_AS_SERVICE", "true");
        OnDemandService onDemandService = ((CapoServer) CapoApplication.getApplication()).getOnDemandService();
        String clientID = standingByClient(onDemandService);

        //list a directory: an entry per child, with its type and size, nothing read
        Element listing = onDemandService.list(clientID, directory.toString(), TIMEOUT);
        NodeList entries = listing.getElementsByTagName("entry");
        Assert.assertEquals(3, entries.getLength());
        Element notes = (Element) entries.item(1);
        Assert.assertEquals("notes.txt", notes.getAttribute("name"));
        Assert.assertEquals("file", notes.getAttribute("type"));
        Assert.assertEquals(content.length() + "", notes.getAttribute("size"));
        Assert.assertEquals("directory", ((Element) entries.item(2)).getAttribute("type"));

        //as the web page does: list /etc, open a file in it, then import it (another read) a few seconds later
        onDemandService.list(clientID, "/etc", TIMEOUT);
        byte[] hostname = onDemandService.read(clientID, "/etc/hostname", 100000, TIMEOUT);
        Thread.sleep(4000);
        Assert.assertArrayEquals(hostname, onDemandService.read(clientID, "/etc/hostname", 100000, TIMEOUT));

        //read a file - twice, the second in the same standby session as the first
        Assert.assertEquals(content, new String(onDemandService.read(clientID, directory.resolve("notes.txt").toString(), 100000, TIMEOUT), StandardCharsets.UTF_8));
        Thread.sleep(5000); //as a person clicking would
        Assert.assertEquals(content, new String(onDemandService.read(clientID, directory.resolve("notes.txt").toString(), 100000, TIMEOUT), StandardCharsets.UTF_8));
        //too big for what was asked
        try
        {
            onDemandService.read(clientID, directory.resolve("big.bin").toString(), 1024, TIMEOUT);
            Assert.fail("a 4096 byte file read with a 1024 byte limit");
        }
        catch (IllegalArgumentException expected)
        {
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains("4096 bytes"));
        }

        //never read, whatever is asked: the listing marks it, and reading it is refused before anything is read
        Element etc = onDemandService.list(clientID, "/etc", TIMEOUT);
        NodeList etcEntries = etc.getElementsByTagName("entry");
        boolean sawShadow = false;
        for (int index = 0; index < etcEntries.getLength(); index++)
        {
            Element entry = (Element) etcEntries.item(index);
            if (entry.getAttribute("name").equals("shadow"))
            {
                sawShadow = true;
                Assert.assertTrue(entry.hasAttribute("refused"));
                Assert.assertEquals("false", entry.getAttribute("readable"));
            }
        }
        Assert.assertTrue("/etc/shadow was in the listing", sawShadow);
        try
        {
            onDemandService.read(clientID, "/etc/shadow", 100000, TIMEOUT);
            Assert.fail("read /etc/shadow");
        }
        catch (SecurityException expected)
        {
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains("never reads"));
        }

        //no writes: the default policy allows none
        File written = directory.resolve("written.txt").toFile();
        try
        {
            onDemandService.ask(clientID, session -> {
                ResourceDescriptor resourceDescriptor = session.getParentGroup().getResourceDescriptor(session, "remote:file:" + written);
                try
                {
                    resourceDescriptor.writeBlock(session.getParentGroup(), "should not be here".getBytes(StandardCharsets.UTF_8));
                }
                finally
                {
                    resourceDescriptor.release(session.getParentGroup());
                }
                return null;
            }, TIMEOUT);
            Assert.fail("wrote " + written);
        }
        catch (Exception expected)
        {
            Assert.assertTrue(String.valueOf(expected.getMessage()), String.valueOf(expected.getMessage()).contains("policy"));
        }
        Assert.assertFalse(written.exists());
    }
}
