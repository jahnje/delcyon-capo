package com.delcyon.capo.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Test;
import org.w3c.dom.Document;

import com.delcyon.capo.integrity.IntegrityPolicy;
import com.delcyon.capo.integrity.ScanArchive;

public class ClientSnapshotsTest
{
    private ClientSnapshots snapshots(File capoDir) throws Exception
    {
        Document document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream("<policy/>".getBytes(StandardCharsets.UTF_8)));
        ClientPolicy clientPolicy = new ClientPolicy(document, capoDir.getPath());
        return new ClientSnapshots(clientPolicy.getIntegrityDirectory(), clientPolicy);
    }

    private IntegrityPolicy policy(File start) throws Exception
    {
        String text = "<policy name='snapshot'><criteria name='All' attributes='type mode owner group size target sha256'/><rule start='" + start.getPath() + "' criteria='All' archive='none'/></policy>";
        return new IntegrityPolicy(DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))).getDocumentElement());
    }

    private ClientSnapshots.Snapshot waitFor(ClientSnapshots.Snapshot snapshot) throws Exception
    {
        for (int tries = 0; tries < 200 && snapshot.getStatus() == ClientSnapshots.Status.running; tries++)
        {
            Thread.sleep(50);
        }
        return snapshot;
    }

    @Test
    public void runsInTheBackgroundAndIsFetchedInPiecesThenDiscarded() throws Exception
    {
        File capoDir = Files.createTempDirectory("snapshots-test").toFile();
        File tree = new File(capoDir.getParentFile(), capoDir.getName() + "-tree");
        new File(tree, "a/b").mkdirs();
        for (int index = 0; index < 50; index++)
        {
            Files.writeString(new File(tree, "a/b/file" + index).toPath(), "content " + index);
        }
        ClientSnapshots snapshots = snapshots(capoDir);
        ClientSnapshots.Snapshot snapshot = waitFor(snapshots.start("compare-1", policy(tree)));
        assertEquals(snapshot.getError(), ClientSnapshots.Status.done, snapshot.getStatus());
        assertEquals(53, snapshot.getEntries());
        //in pieces of 100 bytes
        ByteArrayOutputStream fetched = new ByteArrayOutputStream();
        byte[] piece;
        while ((piece = snapshots.read("compare-1", fetched.size(), 100)).length > 0)
        {
            assertTrue(piece.length <= 100);
            fetched.write(piece);
        }
        assertEquals(snapshot.getSize(), fetched.size());
        assertEquals(snapshot.getSha256(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(fetched.toByteArray())));
        ScanArchive archive = new ScanArchive(fetched.toByteArray());
        assertTrue(archive.entries.containsKey(new File(tree, "a/b/file7").getPath()));
        snapshots.discard("compare-1");
        assertNull(snapshots.get("compare-1"));
        assertFalse(new File(snapshots.getDirectory(), "compare-1.zip").exists());
    }

    @Test
    public void aCancelledSnapshotStopsAndKeepsNothing() throws Exception
    {
        File capoDir = Files.createTempDirectory("snapshots-test").toFile();
        File tree = new File(capoDir.getParentFile(), capoDir.getName() + "-tree");
        new File(tree, "a").mkdirs();
        for (int index = 0; index < 3000; index++)
        {
            Files.writeString(new File(tree, "a/file" + index).toPath(), "content " + index);
        }
        ClientSnapshots snapshots = snapshots(capoDir);
        ClientSnapshots.Snapshot snapshot = snapshots.start("compare-2", policy(tree));
        snapshots.cancel("compare-2");
        waitFor(snapshot);
        assertEquals(ClientSnapshots.Status.cancelled, snapshot.getStatus());
        assertFalse(new File(snapshots.getDirectory(), "compare-2.zip").exists());
        assertFalse(new File(snapshots.getDirectory(), "compare-2.zip.partial").exists());
        try
        {
            snapshots.read("compare-2", 0, 100);
            throw new AssertionError("a cancelled snapshot can't be read");
        }
        catch (IllegalStateException expected)
        {
        }
    }

    @Test
    public void startingAgainClearsWhatAnEarlierRunLeft() throws Exception
    {
        File capoDir = Files.createTempDirectory("snapshots-test").toFile();
        File leftOver = new File(capoDir, ClientSnapshots.SNAPSHOTS_DIRECTORY + "/old.zip");
        leftOver.getParentFile().mkdirs();
        Files.writeString(leftOver.toPath(), "old");
        snapshots(capoDir);
        assertFalse(leftOver.exists());
    }

    @Test
    public void refusesAnIdThatIsntOne() throws Exception
    {
        File capoDir = Files.createTempDirectory("snapshots-test").toFile();
        try
        {
            snapshots(capoDir).start("../x", policy(capoDir));
            throw new AssertionError("refused");
        }
        catch (IllegalArgumentException expected)
        {
        }
    }
}
