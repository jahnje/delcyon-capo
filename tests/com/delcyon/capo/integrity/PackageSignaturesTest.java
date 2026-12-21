package com.delcyon.capo.integrity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Test;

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
}
