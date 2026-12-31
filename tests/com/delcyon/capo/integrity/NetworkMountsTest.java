package com.delcyon.capo.integrity;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Collectors;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * FB24955 (T-20): a scan - and so Compare's look at a machine now - doesn't walk into a network filesystem's mount
 * (judici-web's NFS document store) from a rule above it, unless the policy says to watch it; a rule starting inside
 * one watches just that; and the policy can leave a local filesystem out.
 */
public class NetworkMountsTest
{
    private Path root;
    private Path mounts;

    @Before
    public void makeTree() throws Exception
    {
        root = Files.createTempDirectory("capo-mounts");
        Files.createDirectories(root.resolve("srv/app"));
        Files.writeString(root.resolve("srv/app/app.conf"), "port=8080\n");
        Files.createDirectories(root.resolve("srv/documents/2026/cases"));
        Files.writeString(root.resolve("srv/documents/2026/cases/1.pdf"), "a document\n");
        Files.writeString(root.resolve("srv/documents/index.xml"), "<index/>\n");
        Files.createDirectories(root.resolve("srv/scratch"));
        Files.writeString(root.resolve("srv/scratch/x"), "local, left out\n");
        mounts = root.resolve("mounts");
        Files.writeString(mounts, "/dev/sda2 / ext4 rw 0 0\n"
                + "gluster3:/mnt/storage/jdocs " + root + "/srv/documents nfs4 ro 0 0\n"
                + "/dev/sdb1 " + root + "/srv/scratch xfs rw 0 0\n"
                + "proc /proc proc rw 0 0\n");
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

    private ScanArchive scan(String extra) throws Exception
    {
        String text = "<policy name=\"test\">"
                + "<criteria name=\"Content\" attributes=\"type mode owner group size target sha256\"/>"
                + "<rule start=\"" + root + "/srv\" criteria=\"Content\"/>"
                + extra
                + "</policy>";
        IntegrityPolicy policy = new IntegrityPolicy(DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))).getDocumentElement());
        IntegrityScanner scanner = new IntegrityScanner(policy, path -> true, null);
        scanner.skipVirtualFilesystems(mounts);
        return scanner.scan((entries, path) -> {}, () -> false);
    }

    @Test
    public void networkMountNotWalkedByDefault() throws Exception
    {
        ScanArchive scan = scan("");
        Assert.assertTrue(scan.entries.containsKey(root + "/srv/app/app.conf"));
        Assert.assertTrue(scan.entries.containsKey(root + "/srv/scratch/x"));
        Assert.assertFalse(scan.entries.containsKey(root + "/srv/documents"));
        Assert.assertFalse(scan.entries.containsKey(root + "/srv/documents/index.xml"));
        //told to the server, so what it had there isn't called removed
        Assert.assertTrue(scan.info.getProperty("skipped").contains(root + "/srv/documents"));
        Assert.assertEquals(root + "/srv/documents", scan.info.getProperty("mountsLeftOut"));
    }

    @Test
    public void networkMountWatchedWhenSaid() throws Exception
    {
        ScanArchive scan = scan("<filesystem path=\"" + root + "/srv/documents\" watch=\"true\"/>");
        Assert.assertTrue(scan.entries.containsKey(root + "/srv/documents/2026/cases/1.pdf"));
        Assert.assertEquals("", scan.info.getProperty("mountsLeftOut"));
    }

    @Test
    public void ruleInsideNetworkMountWatchesJustThat() throws Exception
    {
        ScanArchive scan = scan("<rule start=\"" + root + "/srv/documents/index.xml\" criteria=\"Content\"/>");
        Assert.assertTrue(scan.entries.containsKey(root + "/srv/documents/index.xml"));
        Assert.assertFalse(scan.entries.containsKey(root + "/srv/documents/2026/cases/1.pdf"));
        //a rule watches inside it, so the server isn't told to drop it
        Assert.assertFalse(scan.info.getProperty("skipped").contains(root + "/srv/documents"));
    }

    @Test
    public void localFilesystemLeftOutWhenSaid() throws Exception
    {
        ScanArchive scan = scan("<filesystem path=\"" + root + "/srv/scratch\" watch=\"false\"/>");
        Assert.assertFalse(scan.entries.containsKey(root + "/srv/scratch/x"));
        Assert.assertTrue(scan.entries.containsKey(root + "/srv/app/app.conf"));
    }

    /** as the server sends it to a client: an attribute, which a client from before it ignores */
    @Test
    public void sentToClientsAsAnAttribute() throws Exception
    {
        String text = "<policy name=\"test\"><criteria name=\"Content\" attributes=\"type sha256\"/><filesystem path=\"/documents_nfs\" watch=\"true\"/><filesystem path=\"/scratch\" watch=\"false\"/></policy>";
        IntegrityPolicy policy = new IntegrityPolicy(DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))).getDocumentElement());
        org.w3c.dom.Document document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().newDocument();
        org.w3c.dom.Element forClient = policy.toElement(document, false);
        Assert.assertEquals("/documents_nfs=true;/scratch=false", forClient.getAttribute("filesystems"));
        Assert.assertEquals(0, forClient.getElementsByTagName("filesystem").getLength());
        IntegrityPolicy onClient = new IntegrityPolicy(forClient);
        Assert.assertEquals(Boolean.TRUE, onClient.watchesFilesystem("/documents_nfs"));
        Assert.assertEquals(Boolean.FALSE, onClient.watchesFilesystem("/scratch"));
        Assert.assertNull(onClient.watchesFilesystem("/other"));
        Assert.assertEquals(2, policy.toElement(document, true).getElementsByTagName("filesystem").getLength());
    }

    /** the Integrity tab's Filesystems: findmnt's lines beside the policy (judici-web's NFS stores, a rule inside one) */
    @Test
    public void filesystemsBesideThePolicy() throws Exception
    {
        String text = "<policy name=\"test\"><criteria name=\"Content\" attributes=\"type sha256\"/>"
                + "<rule start=\"/etc\" criteria=\"Content\"/><rule start=\"/srv\" criteria=\"Content\"/><rule start=\"/documents_nfs/config\" criteria=\"Content\"/>"
                + "<filesystem path=\"/srv/scratch\" watch=\"false\"/></policy>";
        IntegrityPolicy policy = new IntegrityPolicy(DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))).getDocumentElement());
        String findmnt = String.join("\n", "/ ext4 /dev/sda2 rw,relatime", "/proc proc proc rw", "/run tmpfs tmpfs rw",
                "/efiling_nfs nfs4 gluster3:/mnt/storage/efiling rw,vers=4.2",
                "/documents_nfs nfs4 gluster3:/mnt/storage/jdocs ro,vers=4.2",
                "/srv/scratch xfs /dev/sdb1 rw",
                "/mnt/my\\x20share cifs //nas/share rw",
                //an NFS server's and USB's kernel filesystems (web.gal): not mounts to watch, nor network ones
                "/proc/fs/nfsd nfsd nfsd rw", "/proc/bus/usb usbfs /proc/bus/usb rw");
        java.util.List<IntegrityService.Filesystem> found = new IntegrityService(null, null).filesystems(findmnt, policy);
        Assert.assertEquals(java.util.List.of("/", "/efiling_nfs", "/documents_nfs", "/srv/scratch", "/mnt/my share"), found.stream().map(IntegrityService.Filesystem::path).toList());
        IntegrityService.Filesystem efiling = found.get(1);
        Assert.assertTrue(efiling.network());
        Assert.assertFalse(efiling.watched());
        Assert.assertFalse(efiling.reached());
        IntegrityService.Filesystem documents = found.get(2);
        Assert.assertEquals(java.util.List.of("/documents_nfs/config"), documents.rulesInside());
        Assert.assertTrue(documents.reached());
        IntegrityService.Filesystem scratch = found.get(3);
        Assert.assertFalse(scratch.network());
        Assert.assertFalse(scratch.watched());
        Assert.assertEquals(Boolean.FALSE, scratch.said());
        Assert.assertEquals("policy test", scratch.from());
        Assert.assertTrue(scratch.reached());
        Assert.assertTrue(found.get(4).network());
    }
}
