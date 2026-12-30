package com.delcyon.capo.resources;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.resources.PackageService.InstalledPackage;

/** an rpm's header read for what the server makes available: its name, epoch, version, release, arch and summary */
public class ServerPackagesTest
{
    private final ServerPackages packages = new ServerPackages(null);

    @Test
    public void aHeaderGivesItsNameVersionArchAndSummary() throws Exception
    {
        InstalledPackage info = packages.read(new ByteArrayInputStream(rpm()), "test.rpm");
        Assert.assertEquals("bellsoft-java21", info.name);
        Assert.assertEquals("3", info.epoch);
        Assert.assertEquals("21.0.8.0.0.12", info.version);
        Assert.assertEquals("1", info.release);
        Assert.assertEquals("x86_64", info.arch);
        Assert.assertEquals(ServerPackages.FROM, info.vendor);
        Assert.assertEquals("BellSoft Liberica JDK", info.summary);
        Assert.assertEquals("bellsoft-java21-3:21.0.8.0.0.12-1.x86_64", info.nevra());
    }

    @Test(expected = java.io.IOException.class)
    public void notAnRpmIsSaid() throws Exception
    {
        packages.read(new ByteArrayInputStream(new byte[200]), "not.rpm");
    }

    /** the real one, where the test server keeps it */
    @Test
    public void theBellSoftRpm() throws Exception
    {
        File[] found = new File(System.getProperty("serverPackages", "/nonexistent")).listFiles((folder, name) -> name.endsWith(".rpm"));
        org.junit.Assume.assumeTrue(found != null && found.length > 0);
        try (InputStream input = new FileInputStream(found[0]))
        {
            InstalledPackage info = packages.read(input, found[0].getName());
            Assert.assertFalse(info.name.isEmpty());
            System.out.println(found[0].getName() + ": " + info.nevra() + " - " + info.summary);
        }
    }

    /** a lead, a signature header with nothing in it, then a header with these tags */
    private byte[] rpm() throws Exception
    {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        byte[] lead = new byte[96];
        lead[0] = (byte) 0xed;
        lead[1] = (byte) 0xab;
        lead[2] = (byte) 0xee;
        lead[3] = (byte) 0xdb;
        out.write(lead);
        header(out, new Object[0][]);
        header(out, new Object[][] { { 1000, 6, "bellsoft-java21" }, { 1001, 6, "21.0.8.0.0.12" }, { 1002, 6, "1" }, { 1003, 4, 3 }, { 1004, 9, "BellSoft Liberica JDK" }, { 1022, 6, "x86_64" } });
        return bytes.toByteArray();
    }

    private void header(DataOutputStream out, Object[][] tags) throws Exception
    {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        out.write(new byte[] { (byte) 0x8e, (byte) 0xad, (byte) 0xe8, 1, 0, 0, 0, 0 });
        out.writeInt(tags.length);
        ByteArrayOutputStream index = new ByteArrayOutputStream();
        DataOutputStream indexOut = new DataOutputStream(index);
        for (Object[] tag : tags)
        {
            int type = (Integer) tag[1];
            if (type == 4)
            {
                while (data.size() % 4 != 0)
                {
                    data.write(0);
                }
            }
            indexOut.writeInt((Integer) tag[0]);
            indexOut.writeInt(type);
            indexOut.writeInt(data.size());
            indexOut.writeInt(1);
            if (type == 4)
            {
                new DataOutputStream(data).writeInt((Integer) tag[2]);
            }
            else
            {
                data.write(((String) tag[2]).getBytes(StandardCharsets.UTF_8));
                data.write(0);
            }
        }
        out.writeInt(data.size());
        out.write(index.toByteArray());
        out.write(data.toByteArray());
    }
}
