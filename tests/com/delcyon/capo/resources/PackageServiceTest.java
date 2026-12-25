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

    @Test
    public void aGroupIsComparedWithItsReference() throws Exception
    {
        String bash = "bash\t\t5.1.8\t9.el9\tx86_64\tAlmaLinux\t1700000000\tshell";
        String vim = "vim-minimal\t2\t8.2.2637\t21.el9\tx86_64\tAlmaLinux\t1700000000\tvi";
        PackageList clean = list("clean", bash, vim);
        PackageList one = list("one", bash, vim, "htop\t\t3.3.0\t1.el9\tx86_64\tFedora Project\t1700000000\tviewer");
        PackageList two = list("two", bash, "vim-minimal\t2\t8.2.2637\t22.el9\tx86_64\tAlmaLinux\t1700000000\tvi", "htop\t\t3.3.0\t1.el9\tx86_64\tFedora Project\t1700000000\tviewer");
        PackageList three = list("three", vim);
        java.util.TreeMap<String, java.util.Map<String, PackageDifference>> rows = new PackageService(null).compareGroup(clean, List.of(one, two, three));
        Assert.assertFalse("bash: the same where it's there", rows.get("bash.x86_64").containsKey("one"));
        Assert.assertEquals("bash: missing on three only", java.util.Set.of("three"), rows.get("bash.x86_64").keySet());
        Assert.assertEquals(PackageDifference.Kind.onlyLeft, rows.get("bash.x86_64").get("three").kind);
        Assert.assertEquals("htop: extra on one and two", java.util.Set.of("one", "two"), rows.get("htop.x86_64").keySet());
        Assert.assertEquals(PackageDifference.Kind.onlyRight, rows.get("htop.x86_64").get("one").kind);
        Assert.assertEquals("vim: another version on two", java.util.Set.of("two"), rows.get("vim-minimal.x86_64").keySet());
        Assert.assertEquals(3, rows.size());
    }

    @Test
    public void versionsCompareAsRpmDoes() throws Exception
    {
        PackageService service = new PackageService(null);
        //rpm's own test cases (rpmvercmp)
        String[][] cases = { { "1.0", "1.0", "0" }, { "1.0", "2.0", "-1" }, { "2.0", "1.0", "1" }, { "2.0.1", "2.0.1", "0" }, { "2.0", "2.0.1", "-1" }, { "2.0.1a", "2.0.1", "1" }, { "5.5p1", "5.5p2", "-1" },
                { "5.5p10", "5.5p1", "1" }, { "10xyz", "10.1xyz", "-1" }, { "xyz10", "xyz10.1", "-1" }, { "1.0aa", "1.0a", "1" }, { "10.0001", "10.1", "0" }, { "10.0039", "10.0039", "0" }, { "4.999.9", "5.0", "-1" },
                { "20101121", "20101122", "-1" }, { "2_0", "2.0", "0" }, { "a", "a", "0" }, { "1.0~rc1", "1.0", "-1" }, { "1.0~rc1", "1.0~rc2", "-1" }, { "1.0~rc1~git123", "1.0~rc1", "-1" }, { "1.0a", "1.0", "1" },
                { "6.0.rc1", "6.0", "1" }, { "1b.fc17", "1.fc17", "-1" }, { "5.14.0", "5.14.0", "0" }, { "611.el9", "570.el9", "1" } };
        for (String[] test : cases)
        {
            Assert.assertEquals(test[0] + " vs " + test[1], Integer.parseInt(test[2]), service.compareVersionStrings(test[0], test[1]));
        }
    }

    @Test
    public void aPlanMakesTheTargetMatch() throws Exception
    {
        PackageList source = list("a",
                "htop\t\t3.3.0\t1.el9\tx86_64\tFedora\t1\tviewer",
                "openssl\t1\t3.0.7\t29.el9\tx86_64\tAlma\t1\ttls",
                "zlib\t\t1.2.11\t40.el9\tx86_64\tAlma\t1\tz",
                "kernel\t\t5.14.0\t611.el9\tx86_64\tAlma\t1\tk",
                "kernel\t\t5.14.0\t570.el9\tx86_64\tAlma\t1\tk");
        PackageList target = list("b",
                "openssl\t1\t3.0.7\t27.el9\tx86_64\tAlma\t1\ttls",
                "zlib\t\t1.2.11\t41.el9\tx86_64\tAlma\t1\tz",
                "nginx\t\t1.20.1\t14.el9\tx86_64\tAlma\t1\tweb",
                "kernel\t\t5.14.0\t611.el9\tx86_64\tAlma\t1\tk",
                "kernel\t\t5.14.0\t503.el9\tx86_64\tAlma\t1\tk");
        PackageService service = new PackageService(null);
        java.util.List<String> keys = service.compare(source, target).stream().map(difference -> difference.key).toList();
        PackageService.PackagePlan plan = service.plan(source, target, keys);
        Assert.assertEquals(java.util.List.of("htop-3.3.0-1.el9.x86_64", "kernel-5.14.0-570.el9.x86_64"), plan.install.stream().sorted().toList());
        Assert.assertEquals(java.util.List.of("openssl-1:3.0.7-29.el9.x86_64"), plan.upgrade);
        Assert.assertEquals(java.util.List.of("zlib-1.2.11-40.el9.x86_64"), plan.downgrade);
        Assert.assertEquals(java.util.List.of("nginx.x86_64"), plan.remove);
        Assert.assertTrue("no installed kernel is removed", plan.remove.stream().noneMatch(name -> name.startsWith("kernel")));
        Assert.assertEquals(1, plan.leftAlone.size());
        PackageService.PackagePlan some = service.plan(source, target, java.util.List.of("htop.x86_64"));
        Assert.assertEquals(java.util.List.of("htop-3.3.0-1.el9.x86_64"), some.install);
        Assert.assertTrue(some.upgrade.isEmpty() && some.remove.isEmpty());
    }

    /** an update kept with a check (its line) is the same package made again from it: the Packages tab lists them from there */
    @Test
    public void anUpdateKeptByItsLineComesBackWhole()
    {
        String line = "openssl\t1\t3.0.7\t27.el9\tx86_64\tAlmaLinux\t1734567890\tUtilities from the general purpose cryptography library";
        InstalledPackage update = new InstalledPackage(line);
        Assert.assertEquals(line, update.line());
        InstalledPackage again = new InstalledPackage(update.line());
        Assert.assertEquals("openssl.x86_64", again.key());
        Assert.assertEquals("1:3.0.7-27.el9", again.evr());
        Assert.assertEquals("AlmaLinux", again.vendor);
        Assert.assertEquals("Utilities from the general purpose cryptography library", again.summary);
        //never installed: no install time, and none made up
        Assert.assertEquals("", new InstalledPackage(new InstalledPackage("htop\t\t3.3.0\t1.el9\tx86_64\t\t\tAn interactive process viewer").line()).line().split("\t", -1)[6]);
    }
}
