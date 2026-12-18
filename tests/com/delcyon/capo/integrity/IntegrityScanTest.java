package com.delcyon.capo.integrity;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.stream.Collectors;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import com.delcyon.capo.integrity.ScanComparison.Change;
import com.delcyon.capo.integrity.ScanComparison.Kind;

/**
 * FB24955: an integrity scan of a directory by a policy, and what a second scan finds against it - edits, permission
 * changes, added and removed files, a log that grows (fine) or shrinks (not), auto-approved paths going straight into
 * the baseline, secrets and the client's never-read files recorded but never hashed, and unchanged files keeping their
 * hashes without being read again.
 */
public class IntegrityScanTest
{
    private Path root;

    @Before
    public void makeTree() throws Exception
    {
        root = Files.createTempDirectory("capo-integrity");
        Files.createDirectories(root.resolve("etc/app"));
        Files.createDirectories(root.resolve("log"));
        Files.createDirectories(root.resolve("cache"));
        Files.writeString(root.resolve("etc/app/app.conf"), "port=8080\n");
        Files.writeString(root.resolve("etc/app/old.conf"), "old\n");
        Files.writeString(root.resolve("etc/app/same.conf"), "untouched\n");
        Files.createDirectories(root.resolve("etc/app/scans"));
        Files.writeString(root.resolve("etc/app/scans/1.zip"), "the client's own scan\n");
        Files.writeString(root.resolve("etc/app/server.key"), "PRIVATE\n");
        Files.writeString(root.resolve("etc/app/private.txt"), "never read\n");
        Files.writeString(root.resolve("etc/adjtime"), "0.0 0 0.0\n");
        Files.writeString(root.resolve("log/app.log"), "line 1\nline 2\n");
        Files.writeString(root.resolve("log/rotated.log"), "lots of lines\nlots of lines\n");
        Files.writeString(root.resolve("cache/x"), "churn\n");
    }

    @After
    public void removeTree() throws Exception
    {
        try (var paths = Files.walk(root))
        {
            for (Path path : paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList()))
            {
                Files.deleteIfExists(path);
            }
        }
    }

    private IntegrityPolicy policy() throws Exception
    {
        String text = "<policy name=\"test\">"
                + "<criteria name=\"Content\" attributes=\"type mode owner group size target sha256\"/>"
                + "<criteria name=\"Dynamic\" attributes=\"type mode owner group\"/>"
                + "<criteria name=\"Growing\" attributes=\"type mode owner group size inode\" growing=\"true\"/>"
                + "<secret path=\"**/*.key\"/>"
                + "<rule start=\"" + root + "/etc\" criteria=\"Content\" severity=\"8000\" archive=\"text\">"
                + "  <override path=\"" + root + "/etc/adjtime\" criteria=\"Content\" severity=\"100\" autoApprove=\"true\"/>"
                + "</rule>"
                + "<rule start=\"" + root + "/log\" criteria=\"Growing\" severity=\"300\"/>"
                + "</policy>";
        return new IntegrityPolicy(DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))).getDocumentElement());
    }

    private ScanArchive scan(ScanArchive previous) throws Exception
    {
        IntegrityScanner scanner = new IntegrityScanner(policy(), path -> path.getFileName().toString().equals("private.txt") == false, previous);
        scanner.skip(root.resolve("etc/app/scans"));
        //through bytes, as it goes from client to server
        return new ScanArchive(scanner.scan((entries, path) -> {}, () -> false).toBytes());
    }

    @Test
    public void skipsTheKernelsOwnFilesystems() throws Exception
    {
        java.io.File etc = new java.io.File(root.toFile(), "etc");
        new java.io.File(etc, "proc").mkdirs();
        new java.io.File(etc, "with space").mkdirs();
        java.nio.file.Files.writeString(new java.io.File(etc, "proc/kmsg").toPath(), "never ends");
        java.nio.file.Files.writeString(new java.io.File(etc, "with space/trace").toPath(), "never ends");
        java.io.File mounts = java.io.File.createTempFile("mounts", "");
        java.nio.file.Files.writeString(mounts.toPath(), "/dev/sda1 / xfs rw 0 0\nproc " + etc + "/proc proc rw 0 0\nnone " + etc + "/with\\040space tracefs rw 0 0\n/dev/sda2 " + etc + " xfs rw 0 0\n");
        IntegrityScanner scanner = new IntegrityScanner(policy(), path -> true, null);
        scanner.skipVirtualFilesystems(mounts.toPath());
        ScanArchive scan = scanner.scan((entries, path) -> {}, () -> false);
        Assert.assertTrue(scan.entries.containsKey(etc.getPath()));
        Assert.assertFalse(scan.entries.containsKey(etc + "/proc/kmsg"));
        Assert.assertFalse(scan.entries.containsKey(etc + "/with space/trace"));
        mounts.delete();
    }

    @Test
    public void aScanRecordsWhatThePolicyWatches() throws Exception
    {
        ScanArchive scan = scan(null);
        ScanEntry conf = scan.entries.get(root + "/etc/app/app.conf");
        Assert.assertNotNull(conf);
        Assert.assertEquals("file", conf.type);
        Assert.assertEquals(64, conf.sha256.length());
        Assert.assertEquals(8000, conf.severity);
        Assert.assertEquals("port=8080\n", new String(scan.content.get(root + "/etc/app/app.conf"), StandardCharsets.UTF_8));
        Assert.assertEquals("directory", scan.entries.get(root + "/etc/app").type);
        Assert.assertTrue(scan.entries.get(root + "/etc/app/server.key").secret);
        Assert.assertEquals("a secret isn't hashed", "", scan.entries.get(root + "/etc/app/server.key").sha256);
        Assert.assertFalse("nor archived", scan.content.containsKey(root + "/etc/app/server.key"));
        Assert.assertEquals("the client never reads it", "", scan.entries.get(root + "/etc/app/private.txt").sha256);
        Assert.assertTrue(scan.entries.get(root + "/log/app.log").growing);
        Assert.assertEquals("Growing doesn't hash", "", scan.entries.get(root + "/log/app.log").sha256);
        Assert.assertNull("no rule covers it", scan.entries.get(root + "/cache/x"));
        Assert.assertNull("the client's own scans", scan.entries.get(root + "/etc/app/scans"));
        Assert.assertNull(scan.entries.get(root + "/etc/app/scans/1.zip"));
        Assert.assertEquals("0", scan.info.getProperty("hashesReused"));
    }

    @Test
    public void aSecondScanFindsTheChanges() throws Exception
    {
        ScanArchive baseline = scan(null);
        Files.writeString(root.resolve("etc/app/app.conf"), "port=9090\n");
        Files.setPosixFilePermissions(root.resolve("etc/app/old.conf"), PosixFilePermissions.fromString("rw-------"));
        Files.writeString(root.resolve("etc/app/new.conf"), "new\n");
        Files.delete(root.resolve("etc/app/server.key"));
        Files.writeString(root.resolve("etc/adjtime"), "1.0 0 0.0\n");
        Files.writeString(root.resolve("log/app.log"), "line 3\n", java.nio.file.StandardOpenOption.APPEND);
        Files.writeString(root.resolve("log/rotated.log"), "x\n");
        Files.writeString(root.resolve("cache/x"), "more churn\n");

        //the baseline came from a client that didn't skip its scans yet
        ScanEntry ownScans = new ScanEntry();
        ownScans.path = root + "/etc/app/scans";
        ownScans.type = "directory";
        ownScans.attributes.add("type");
        baseline.entries.put(ownScans.path, ownScans);
        ScanArchive scan = scan(baseline);
        Assert.assertEquals("the untouched file keeps its hash, unread", "1", scan.info.getProperty("hashesReused"));
        Assert.assertEquals("and its archived content", "untouched\n", new String(scan.content.get(root + "/etc/app/same.conf"), StandardCharsets.UTF_8));
        ScanComparison comparison = new ScanComparison(baseline, scan, policy());
        java.util.Map<String, Change> byPath = comparison.changes.stream().collect(Collectors.toMap(change -> change.path.substring(root.toString().length()), change -> change));

        Assert.assertEquals(Kind.changed, byPath.get("/etc/app/app.conf").kind);
        Assert.assertTrue(byPath.get("/etc/app/app.conf").attributes.contains("sha256"));
        Assert.assertEquals(java.util.List.of("mode"), byPath.get("/etc/app/old.conf").attributes);
        Assert.assertEquals(Kind.added, byPath.get("/etc/app/new.conf").kind);
        Assert.assertEquals(Kind.removed, byPath.get("/etc/app/server.key").kind);
        Assert.assertFalse("a growing log that grew is fine", byPath.containsKey("/log/app.log"));
        Assert.assertTrue("one that shrank isn't", byPath.get("/log/rotated.log").attributes.contains("size (shrank)"));
        Assert.assertFalse("not watched", byPath.containsKey("/cache/x"));
        Assert.assertFalse("skipped by the client, so dropped rather than removed", byPath.containsKey("/etc/app/scans"));
        Assert.assertTrue(comparison.dropped.contains(root + "/etc/app/scans"));
        Assert.assertTrue(byPath.get("/etc/adjtime").isAutoApproved());

        //auto-approved changes go into the baseline; the rest wait
        ScanArchive promoted = comparison.promote(baseline, scan, comparison.getAutoApproved());
        Assert.assertEquals(scan.entries.get(root + "/etc/adjtime").sha256, promoted.entries.get(root + "/etc/adjtime").sha256);
        Assert.assertEquals(baseline.entries.get(root + "/etc/app/app.conf").sha256, promoted.entries.get(root + "/etc/app/app.conf").sha256);
        Assert.assertEquals("1.0 0 0.0\n", new String(promoted.content.get(root + "/etc/adjtime"), StandardCharsets.UTF_8));
        ScanComparison next = new ScanComparison(promoted, scan, policy());
        Assert.assertTrue(next.changes.stream().noneMatch(change -> change.path.endsWith("/etc/adjtime")));
        Assert.assertEquals(comparison.getPending().size(), next.changes.size());
    }

    @Test
    public void aFileIsDescribedAsAScanWouldDescribeIt() throws Exception
    {
        ScanEntry scanned = scan(null).entries.get(root + "/etc/app/app.conf");
        ScanEntry described = new ScanEntry(root.resolve("etc/app/app.conf"), true);
        for (String attribute : IntegrityPolicy.ATTRIBUTES)
        {
            Assert.assertEquals(attribute, scanned.value(attribute), described.value(attribute));
        }
    }

    @Test
    public void namesWithTabsAndNewlinesSurvive() throws Exception
    {
        Files.writeString(root.resolve("etc/app/odd\tname\nhere"), "x\n");
        ScanArchive scan = scan(null);
        Assert.assertTrue(scan.entries.containsKey(root + "/etc/app/odd\tname\nhere"));
    }
}
