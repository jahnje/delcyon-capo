package com.delcyon.capo.resourcemanager.remote;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.CapoApplication.ApplicationState;
import com.delcyon.capo.tests.util.ExternalTestClient;
import com.delcyon.capo.tests.util.TestServer;
import com.delcyon.capo.tests.util.Util;

/**
 * FB24955: the server reads a file from a client, end to end - a client logs in over SSL and runs the server's default
 * controller script, which syncs a file anywhere on the client's file system (remote:file:/absolute/path) to the server.
 * This is the path a read-only capo client will answer, and on Java 21 it broke twice: the server read the client's AUTH
 * line with one read() and so rejected the connection the file comes back on, and TLS 1.3's session ids made the
 * client's signature fail.
 */
public class RemoteFileReadTest
{
    private ExternalTestClient externalTestClient;

    @After
    public void shutdown() throws Exception
    {
        if (externalTestClient != null)
        {
            externalTestClient.shutdown();
        }
        TestServer.shutdown();
    }

    @Test
    public void theServerReadsAFileFromTheClient() throws Exception
    {
        Util.copyTree("test-data/capo", "capo", true, true);
        File clientFile = File.createTempFile("capo-remote-read", ".txt");
        clientFile.deleteOnExit();
        String content = "read from the client's file system " + System.nanoTime() + "\nsecond line\n";
        Files.writeString(clientFile.toPath(), content);
        File serverCopy = new File(clientFile.getParentFile(), clientFile.getName() + ".server-copy");
        serverCopy.deleteOnExit();
        serverCopy.delete();

        TestServer.start();
        String script = "<server:Capo xmlns:server=\"http://www.delcyon.com/capo-server\" mainGroup=\"default\" name=\"main\">"
                + "<server:group name=\"default\">"
                + "<server:sync src=\"remote:file:" + clientFile.getCanonicalPath() + "\" dest=\"file:" + serverCopy.getCanonicalPath() + "\"/>"
                + "</server:group></server:Capo>";
        Util.writeData("repo:/controller/default.xml", script.getBytes(StandardCharsets.UTF_8));
        //test-data's repository carries a 2012 update script; clients run update at startup now (self-update is on), so use today's
        Util.writeData("repo:/controller/update.xml", java.nio.file.Files.readAllBytes(java.nio.file.Path.of("resources/defaults/update.xml")));

        externalTestClient = new ExternalTestClient();
        externalTestClient.startClient(ApplicationState.READY); //READY once its first round of requests, default included, is done

        Assert.assertTrue("the server has its copy of " + clientFile, serverCopy.exists());
        Assert.assertEquals(content, Files.readString(serverCopy.toPath()));
        assertNoExceptions("client", externalTestClient.getExceptionList());
        assertNoExceptions("server", TestServer.getExceptionList());
    }

    private void assertNoExceptions(String side, CopyOnWriteArrayList<Exception> exceptionList)
    {
        if (exceptionList != null && exceptionList.isEmpty() == false)
        {
            exceptionList.get(0).printStackTrace();
            Assert.fail("the " + side + " threw " + exceptionList.get(0));
        }
    }
}
