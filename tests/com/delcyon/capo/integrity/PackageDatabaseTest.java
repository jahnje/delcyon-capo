package com.delcyon.capo.integrity;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Element;

import com.delcyon.capo.client.ClientPackages;

/**
 * FB24955: a client's package database kept on the server - looked up rather than rpm run again for every batch of
 * paths - and EL6's md5 digests checked against a scan's md5, as rpm -V would (its %verify flags, %ghost files, link
 * targets).
 */
public class PackageDatabaseTest
{
    private static final String SSHD_MD5 = "5d41402abc4b2a76b9719d911017c592";

    private byte[] dump(String... lines) throws Exception
    {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes))
        {
            gzip.write((ClientPackages.PACKAGE_FILES_HEADER + "\tabc123\n" + String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    private PackageDatabase.Database database() throws Exception
    {
        //out of order, as rpm -qa gives them; one path two packages have
        return new PackageDatabase.Database(dump(
                "/usr/sbin/sshd\topenssh-server-5.3p1-123.el6.x86_64\t\t1\t" + SSHD_MD5 + "\t0755\troot\troot\tfalse\t\t-1\tfalse",
                "/etc/ssh/sshd_config\topenssh-server-5.3p1-123.el6.x86_64\t\t1\t0123456789abcdef0123456789abcdef\t0600\troot\troot\ttrue\t\t-1\tfalse",
                "/usr/share/doc\tfilesystem-2.4.30-3.el6.x86_64\t\t1\t\t0755\troot\troot\tfalse\t\t-1\tfalse",
                "/usr/share/doc\tman-pages-3.22-20.el6.noarch\t\t1\t\t0755\troot\troot\tfalse\t\t-1\tfalse",
                "/var/log/wtmp\tinitscripts-9.03.58-1.el6.x86_64\t\t1\t\t0664\troot\tutmp\tfalse\t\t-1\ttrue",
                "/etc/passwd\tsetup-2.8.14-23.el6.noarch\t\t1\taaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\t0644\troot\troot\ttrue\t\t" + (8 | 16 | 64) + "\tfalse",
                "/etc/init.d\tchkconfig-1.3.49.5-1.el6.x86_64\t\t1\t\t0777\troot\troot\tfalse\trc.d/init.d\t-1\tfalse",
                "/etc/rc.d/init.d/sshd\topenssh-server-5.3p1-123.el6.x86_64\t\t1\tbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\t0755\troot\troot\tfalse\t\t-1\tfalse",
                ClientPackages.PACKAGE_FILES_LINK + "\t/etc/init.d\t/etc/rc.d/init.d"), 1000);
    }

    @Test
    public void lookedUp() throws Exception
    {
        PackageDatabase.Database database = database();
        Assert.assertEquals("abc123", database.fingerprint);
        Assert.assertEquals(8, database.files());
        Assert.assertEquals(6, database.packages());
        Assert.assertEquals("openssh-server-5.3p1-123.el6.x86_64", database.lines("/usr/sbin/sshd").get(0)[1]);
        Assert.assertEquals(List.of("filesystem-2.4.30-3.el6.x86_64", "man-pages-3.22-20.el6.noarch"), database.lines("/usr/share/doc").stream().map(line -> line[1]).sorted().toList());
        Assert.assertTrue(database.lines("/usr/local/bin/mine").isEmpty());
        Assert.assertTrue(database.lines("/usr/sbin").isEmpty());
        //under a directory the database has as a symlink: found where it really is, named as asked
        List<String[]> throughLink = database.lines("/etc/init.d/sshd");
        Assert.assertEquals(1, throughLink.size());
        Assert.assertEquals("/etc/init.d/sshd", throughLink.get(0)[0]);
        Assert.assertEquals("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", throughLink.get(0)[4]);
    }

    private Element change(String type, String md5, String mode, String target) throws Exception
    {
        Element change = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().newDocument().createElement("change");
        change.setAttribute("kind", "changed");
        ScanEntry entry = new ScanEntry();
        entry.type = type;
        entry.md5 = md5;
        entry.sha256 = "ffff";
        entry.mode = mode;
        entry.owner = "root";
        entry.group = "root";
        entry.target = target;
        change.setAttribute("type", type);
        entry.setNow(change);
        return change;
    }

    @Test
    public void md5Judged() throws Exception
    {
        PackageDatabase.Database database = database();
        IntegrityService integrity = new IntegrityService(null, null);
        String[] sshd = database.lines("/usr/sbin/sshd").get(0);
        Assert.assertEquals("matches", integrity.judge(change("file", SSHD_MD5, "0755", ""), sshd)[0]);
        Assert.assertEquals("differs", integrity.judge(change("file", "00000000000000000000000000000000", "0755", ""), sshd)[0]);
        Assert.assertEquals("differs", integrity.judge(change("file", SSHD_MD5, "0700", ""), sshd)[0]);
        //no md5 taken (an older client): can't be told
        Assert.assertEquals("unknown", integrity.judge(change("file", "", "0755", ""), sshd)[0]);
        //%verify(not md5 size mtime): its content isn't checked, its mode is
        String[] passwd = database.lines("/etc/passwd").get(0);
        Assert.assertEquals("matches", integrity.judge(change("file", SSHD_MD5, "0644", ""), passwd)[0]);
        Assert.assertEquals("differs", integrity.judge(change("file", SSHD_MD5, "0600", ""), passwd)[0]);
        //%ghost: left to the machine
        Assert.assertEquals("matches", integrity.judge(change("file", SSHD_MD5, "0600", ""), database.lines("/var/log/wtmp").get(0))[0]);
        //a symlink's target
        String[] initd = database.lines("/etc/init.d").get(0);
        Assert.assertEquals("matches", integrity.judge(change("symlink", "", "0777", "rc.d/init.d"), initd)[0]);
        Assert.assertEquals("differs", integrity.judge(change("symlink", "", "0777", "/somewhere/else"), initd)[0]);
        //a symlink where its package put a file (authconfig's password-auth -> password-auth-ac), and the other way round
        Assert.assertEquals("differs", integrity.judge(change("symlink", "", "0777", "password-auth-ac"), database.lines("/etc/ssh/sshd_config").get(0))[0]);
        Assert.assertEquals("differs", integrity.judge(change("directory", "", "0755", ""), initd)[0]);
    }

    @Test
    public void scanEntryKeepsMd5() throws Exception
    {
        ScanEntry entry = new ScanEntry();
        entry.path = "/etc/hosts";
        entry.type = "file";
        entry.sha256 = "ab";
        entry.md5 = "cd";
        Assert.assertEquals("cd", new ScanEntry(entry.toLine()).md5);
        //a line from before the column: no md5
        String old = entry.toLine().substring(0, entry.toLine().lastIndexOf('\t'));
        Assert.assertEquals("", new ScanEntry(old).md5);
        Assert.assertEquals("ab", new ScanEntry(old).sha256);
    }

    @Test
    public void scannerTakesMd5AndReusesIt() throws Exception
    {
        Path root = Files.createTempDirectory("capo-md5");
        try
        {
            Files.writeString(root.resolve("a.conf"), "hello");
            String text = "<policy name=\"test\"><criteria name=\"Content\" attributes=\"type mode size sha256\"/><rule start=\"" + root + "\" criteria=\"Content\"/></policy>";
            IntegrityPolicy policy = new IntegrityPolicy(DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))).getDocumentElement());
            IntegrityScanner first = new IntegrityScanner(policy, path -> true, null);
            first.setMd5(true);
            ScanArchive scan = first.scan((entries, path) -> {}, () -> false);
            Assert.assertEquals(SSHD_MD5, scan.entries.get(root + "/a.conf").md5);
            //unchanged: kept, not read again
            IntegrityScanner second = new IntegrityScanner(policy, path -> true, scan);
            second.setMd5(true);
            ScanArchive again = second.scan((entries, path) -> {}, () -> false);
            Assert.assertEquals(1, second.getReused());
            Assert.assertEquals(SSHD_MD5, again.entries.get(root + "/a.conf").md5);
            //without md5 asked for, none
            IntegrityScanner plain = new IntegrityScanner(policy, path -> true, null);
            Assert.assertEquals("", plain.scan((entries, path) -> {}, () -> false).entries.get(root + "/a.conf").md5);
        }
        finally
        {
            Files.deleteIfExists(root.resolve("a.conf"));
            Files.deleteIfExists(root);
        }
    }
}
