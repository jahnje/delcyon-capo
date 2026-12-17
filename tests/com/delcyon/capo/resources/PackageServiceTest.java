package com.delcyon.capo.resources;

import java.util.List;
import java.util.stream.Collectors;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.resources.PackageService.InstalledPackage;
import com.delcyon.capo.resources.PackageService.PackageDifference;
import com.delcyon.capo.resources.PackageService.PackageList;

/**
 * FB24955: two clients' package lists compared - by name and architecture, what's only on one side and what's on both
 * in different versions, a package installed in several versions (kernels) compared as its set of versions.
 */
public class PackageServiceTest
{
    private PackageList list(String clientID, String... lines)
    {
        return new PackageList(clientID, "1", "rpm", java.util.Arrays.stream(lines).map(InstalledPackage::new).collect(Collectors.toList()));
    }

    @Test
    public void listsAreComparedByNameAndArch() throws Exception
    {
        PackageList left = list("a",
                "bash\t\t5.1.8\t9.el9\tx86_64\tAlmaLinux\t1700000000\tThe GNU Bourne Again shell",
                "kernel\t\t5.14.0\t611.el9\tx86_64\tAlmaLinux\t1700000000\tThe Linux kernel",
                "kernel\t\t5.14.0\t570.el9\tx86_64\tAlmaLinux\t1700000000\tThe Linux kernel",
                "glibc\t\t2.34\t100.el9\ti686\tAlmaLinux\t1700000000\tlibc",
                "htop\t\t3.3.0\t1.el9\tx86_64\tFedora Project\t1700000000\tviewer",
                "openssl\t1\t3.0.7\t27.el9\tx86_64\tAlmaLinux\t1700000000\ttls");
        PackageList right = list("b",
                "bash\t\t5.1.8\t9.el9\tx86_64\tAlmaLinux\t1700000000\tThe GNU Bourne Again shell",
                "kernel\t\t5.14.0\t611.el9\tx86_64\tAlmaLinux\t1700000000\tThe Linux kernel",
                "glibc\t\t2.34\t100.el9\tx86_64\tAlmaLinux\t1700000000\tlibc",
                "openssl\t1\t3.0.7\t29.el9\tx86_64\tAlmaLinux\t1700000000\ttls",
                "nginx\t\t1.20.1\t14.el9\tx86_64\tAlmaLinux\t1700000000\tweb");
        List<PackageDifference> differences = new PackageService(null).compare(left, right);
        java.util.Map<String, PackageDifference> byKey = differences.stream().collect(Collectors.toMap(difference -> difference.key, difference -> difference));
        Assert.assertFalse("the same", byKey.containsKey("bash.x86_64"));
        Assert.assertEquals("a second kernel", PackageDifference.Kind.differentVersion, byKey.get("kernel.x86_64").kind);
        Assert.assertEquals(2, byKey.get("kernel.x86_64").left.size());
        Assert.assertEquals("another arch is another package", PackageDifference.Kind.onlyLeft, byKey.get("glibc.i686").kind);
        Assert.assertEquals(PackageDifference.Kind.onlyRight, byKey.get("glibc.x86_64").kind);
        Assert.assertEquals(PackageDifference.Kind.onlyLeft, byKey.get("htop.x86_64").kind);
        Assert.assertEquals(PackageDifference.Kind.onlyRight, byKey.get("nginx.x86_64").kind);
        Assert.assertEquals(PackageDifference.Kind.differentVersion, byKey.get("openssl.x86_64").kind);
        Assert.assertEquals("openssl-1:3.0.7-29.el9.x86_64", byKey.get("openssl.x86_64").right.get(0).nevra());
        Assert.assertEquals("bash-5.1.8-9.el9.x86_64", left.packages.stream().filter(p -> p.name.equals("bash")).findFirst().get().nevra());
    }
}
