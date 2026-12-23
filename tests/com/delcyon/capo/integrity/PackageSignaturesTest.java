package com.delcyon.capo.integrity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Test;
import static org.junit.Assert.fail;

/**
 * A real AlmaLinux 10 package's start (setup-2.14.5-7.el10.noarch: lead, signature header and header, as fetched by
 * range from its repository) checked with AlmaLinux 10's key.
 */
public class PackageSignaturesTest
{
    private static final Path SAMPLES = Path.of("tests/com/delcyon/capo/integrity/samples");
    private final PackageSignatures signatures = new PackageSignatures();

    private List<PackageSignatures.Key> almaKey() throws Exception
    {
        return signatures.parseKeys(Files.readString(SAMPLES.resolve("RPM-GPG-KEY-AlmaLinux-10"), StandardCharsets.UTF_8));
    }

    private byte[] header() throws Exception
    {
        return Files.readAllBytes(SAMPLES.resolve("setup-2.14.5-7.el10.noarch.rpm-header"));
    }

    @Test
    public void theKeyReadsWithItsFingerprint() throws Exception
    {
        List<PackageSignatures.Key> keys = almaKey();
        assertEquals("EE6DB7B98F5BF5EDD9DA0DE5DEE5C11CC2A1E572", keys.get(0).fingerprint);
        assertEquals("DEE5C11CC2A1E572", keys.get(0).keyID);
        assertTrue(keys.get(0).userID, keys.get(0).userID.contains("AlmaLinux OS 10"));
        assertTrue(keys.get(0).isUsable());
    }

    @Test
    public void aSignedHeaderVerifiesAndGivesItsFiles() throws Exception
    {
        PackageSignatures.Checked checked = signatures.checkPackageStart("setup-2.14.5-7.el10.noarch", header(), almaKey());
        assertTrue(checked.why, checked.verified);
        assertEquals("EE6DB7B98F5BF5EDD9DA0DE5DEE5C11CC2A1E572", checked.key);
        //rpm -q --qf %{SHA256HEADER} setup
        assertEquals("cd458745ce95db712bd325f37ec24ae191f71c7c88c7a4c0bf3de8a1853d7608", checked.headerDigest);
        PackageSignatures.SignedFile passwd = checked.files.get("/etc/passwd");
        assertEquals("20f397fda486be2f4a6199cf39e7ce4e2a99abcecb571574bd1b375ea0d99228", passwd.digest);
        assertEquals(8, passwd.algorithm);
        assertEquals("0644", passwd.mode);
        assertEquals("root", passwd.owner);
        assertTrue(passwd.config);
    }

    @Test
    public void aChangedHeaderOrAnotherNameOrAnUntrustedKeyDoesNot() throws Exception
    {
        byte[] tampered = header();
        //a byte in the header's data (well past the signature header)
        tampered[tampered.length - 100] ^= 1;
        PackageSignatures.Checked checked = signatures.checkPackageStart("setup-2.14.5-7.el10.noarch", tampered, almaKey());
        assertFalse(checked.verified);
        assertTrue(checked.why, checked.why.contains("doesn't verify"));
        checked = signatures.checkPackageStart("setup-2.14.5-8.el10.noarch", header(), almaKey());
        assertFalse(checked.verified);
        assertTrue(checked.why, checked.why.contains("the repository gave setup-2.14.5-7.el10.noarch"));
        checked = signatures.checkPackageStart("setup-2.14.5-7.el10.noarch", header(), List.of());
        assertFalse(checked.verified);
        assertTrue(checked.why, checked.why.contains("DEE5C11CC2A1E572, which isn't trusted"));
    }

    /** a newc entry: header, name padded to 4, data padded to 4 */
    /**
     * Older distributions (Scientific Linux 6, CentOS 5) sign with DSA: a package built and signed here with a
     * throwaway DSA-1024 key, SHA-1 (rpm puts it in the DSA header tag, 267), checks as a signed one does.
     */
    @Test
    public void aDsaSignedHeaderVerifies() throws Exception
    {
        List<PackageSignatures.Key> dsaKey = signatures.parseKeys(Files.readString(SAMPLES.resolve("capo-dsa-test-key.asc"), StandardCharsets.UTF_8));
        assertEquals("3298A356867B51439D4D0639A978B55092F424A0", dsaKey.get(0).fingerprint);
        assertEquals(17, dsaKey.get(0).algorithm);
        assertTrue(dsaKey.get(0).isUsable());
        byte[] rpm = Files.readAllBytes(SAMPLES.resolve("dsatest-1.0-1.noarch.rpm"));
        PackageSignatures.Checked checked = signatures.checkPackageStart("dsatest-1.0-1.noarch", rpm, dsaKey);
        assertTrue(checked.why, checked.verified);
        assertEquals("3298A356867B51439D4D0639A978B55092F424A0", checked.key);
        assertTrue(checked.files.get("/etc/dsatest.conf").config);
        //and a changed header doesn't; nor does another key
        byte[] tampered = rpm.clone();
        //a byte of its summary, in the signed header
        int summary = new String(rpm, StandardCharsets.ISO_8859_1).indexOf("capo DSA signature test");
        assertTrue(summary > 0);
        tampered[summary] ^= 1;
        checked = signatures.checkPackageStart("dsatest-1.0-1.noarch", tampered, dsaKey);
        assertFalse(checked.verified);
        checked = signatures.checkPackageStart("dsatest-1.0-1.noarch", rpm, almaKey());
        assertFalse(checked.verified);
        assertTrue(checked.why, checked.why.contains("A978B55092F424A0, which isn't trusted"));
    }

    private void entry(java.io.ByteArrayOutputStream out, int inode, int links, String name, String data)
    {
        byte[] bytes = data.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String header = String.format("070701%08X%08X%08X%08X%08X%08X%08X%08X%08X%08X%08X%08X%08X", inode, 0100644, 0, 0, links, 0, bytes.length, 0, 0, 0, 0, name.length() + 1, 0);
        out.writeBytes(header.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        out.writeBytes((name + "\0").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        while (out.size() % 4 != 0)
        {
            out.write(0);
        }
        out.writeBytes(bytes);
        while (out.size() % 4 != 0)
        {
            out.write(0);
        }
    }

    @Test
    public void takesOneFileFromAPayload() throws Exception
    {
        java.io.ByteArrayOutputStream cpio = new java.io.ByteArrayOutputStream();
        entry(cpio, 1, 1, "./etc/a.conf", "first\n");
        entry(cpio, 2, 2, "./etc/linked", "");
        entry(cpio, 3, 1, "./etc/ssh/sshd_config", "Port 22\nPermitRootLogin no\n");
        entry(cpio, 2, 2, "./etc/linked-too", "shared\n");
        entry(cpio, 0, 1, "TRAILER!!!", "");
        assertEquals("Port 22\nPermitRootLogin no\n", new String(signatures.fromPayload(new java.io.ByteArrayInputStream(cpio.toByteArray()), "./etc/ssh/sshd_config", 1 << 20)));
        assertEquals("first\n", new String(signatures.fromPayload(new java.io.ByteArrayInputStream(cpio.toByteArray()), "./etc/a.conf", 1 << 20)));
        //a hard link's content comes with its last link
        assertEquals("shared\n", new String(signatures.fromPayload(new java.io.ByteArrayInputStream(cpio.toByteArray()), "./etc/linked", 1 << 20)));
        try
        {
            signatures.fromPayload(new java.io.ByteArrayInputStream(cpio.toByteArray()), "./etc/missing", 1 << 20);
            fail("no such file");
        }
        catch (IllegalStateException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("no /etc/missing"));
        }
    }
}
