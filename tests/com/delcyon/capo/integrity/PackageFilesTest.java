package com.delcyon.capo.integrity;

import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

/** FB24955: a client's files beside what its packages say - what was made or edited there */
public class PackageFilesTest
{
    private final PackageFiles files = new PackageFiles(new IntegrityService(null, null));

    private ScanEntry entry(String path, String type, String sha256, String mode, String owner)
    {
        ScanEntry entry = new ScanEntry();
        entry.path = path;
        entry.type = type;
        entry.sha256 = sha256;
        entry.mode = mode;
        entry.owner = owner;
        entry.group = owner;
        return entry;
    }

    /** a package's line for a path: path, package, header, algorithm (8 is sha256), digest, mode, user, group, config */
    private String[] line(String path, String pkg, String algorithm, String digest, String mode, boolean config)
    {
        return new String[] { path, pkg, "h", algorithm, digest, mode, "root", "root", config + "" };
    }

    @Test
    public void madeHereEditedFromItsPackageAsInstalledAndCantTell() throws Exception
    {
        List<ScanEntry> scanned = List.of(
                entry("/etc/myapp.conf", "file", "aa", "0644", "root"),
                entry("/etc/ssh/sshd_config", "file", "bb", "0600", "root"),
                entry("/etc/hosts", "file", "cc", "0644", "root"),
                entry("/etc/old.conf", "file", "dd", "0644", "root"),
                entry("/etc/sudoers", "file", "ee", "0640", "root"));
        Map<String, List<String[]>> owners = Map.of(
                "/etc/ssh/sshd_config", List.<String[]>of(line("/etc/ssh/sshd_config", "openssh-server-9.9-1.el10.x86_64", "8", "ff", "0600", true)),
                "/etc/hosts", List.<String[]>of(line("/etc/hosts", "setup-2.14-1.el10.noarch", "8", "cc", "0644", true)),
                "/etc/old.conf", List.<String[]>of(line("/etc/old.conf", "old-1-1.noarch", "1", "md5", "0644", false)),
                "/etc/sudoers", List.<String[]>of(line("/etc/sudoers", "sudo-1.9-1.el10.x86_64", "8", "ee", "0440", true)));
        PackageFiles.Result result = files.compare(scanned, owners);
        Assert.assertEquals(5, result.looked);
        Assert.assertEquals("hosts is as setup installed it", 1, result.matched);
        Map<String, PackageFiles.Found> found = new java.util.HashMap<String, PackageFiles.Found>();
        result.found.forEach(one -> found.put(one.path, one));
        Assert.assertEquals(PackageFiles.Kind.unpackaged, found.get("/etc/myapp.conf").kind);
        Assert.assertEquals(PackageFiles.Kind.differs, found.get("/etc/ssh/sshd_config").kind);
        Assert.assertTrue(found.get("/etc/ssh/sshd_config").why, found.get("/etc/ssh/sshd_config").why.contains("contents"));
        Assert.assertTrue("a config file", found.get("/etc/ssh/sshd_config").config);
        Assert.assertEquals("openssh-server-9.9-1.el10.x86_64", found.get("/etc/ssh/sshd_config").packages);
        Assert.assertEquals("its package gives an md5, not a sha256", PackageFiles.Kind.unknown, found.get("/etc/old.conf").kind);
        Assert.assertEquals(PackageFiles.Kind.differs, found.get("/etc/sudoers").kind);
        Assert.assertTrue(found.get("/etc/sudoers").why, found.get("/etc/sudoers").why.contains("mode 0640, installed 0440"));
        Assert.assertFalse(found.containsKey("/etc/hosts"));
    }

    @Test
    public void underIsDirectoriesOrGlobs()
    {
        List<java.util.regex.Pattern> under = files.underPatterns("/etc, /usr/local/, **/*.service");
        java.util.function.Predicate<String> in = path -> under.stream().anyMatch(pattern -> pattern.matcher(path).matches());
        Assert.assertTrue(in.test("/etc/hosts"));
        Assert.assertTrue(in.test("/etc/ssh/sshd_config"));
        Assert.assertTrue(in.test("/usr/local/bin/backup.sh"));
        Assert.assertTrue(in.test("/usr/lib/systemd/system/myapp.service"));
        Assert.assertFalse(in.test("/etcetera/x"));
        Assert.assertFalse(in.test("/usr/bin/ls"));
        Assert.assertTrue("nothing given: everything", files.underPatterns(" , ").isEmpty());
    }

    @Test
    public void showsOnlyTheChangedLines() throws Exception
    {
        StringBuilder before = new StringBuilder();
        for (int line = 1; line <= 40; line++)
        {
            before.append("line ").append(line).append("\n");
        }
        String after = before.toString().replace("line 20\n", "line twenty\n").replace("line 35\n", "");
        String html = new com.delcyon.capo.util.LineDiff() {}.changedLines(before.toString(), after, "theirs", "ours");
        Assert.assertTrue(html, html.contains("\u2212 line 20") && html.contains("+ line twenty") && html.contains("\u2212 line 35"));
        Assert.assertTrue(html, html.contains("line 17") && html.contains("line 23") && html.contains("line 38"));
        Assert.assertTrue("far from a change isn't shown", html.contains("line 5<") == false && html.contains("line 27<") == false);
        Assert.assertTrue(html, html.contains("(2 lines)") && html.contains("(1 line)"));
    }

    /** rpm -V's and dpkg --verify's lines: a file changed in time alone is as installed; ? alone can't be told */
    @Test
    public void verifyOutput()
    {
        Map<String, String> flagged = files.flagged(String.join("\n",
                "S.5....T.  c /etc/httpd/conf/httpd.conf", //EL7+ (9 flags)
                "S.5....T  c /etc/samba/smb.conf", //EL6's rpm 4.8 (8 flags)
                ".......T.    /usr/share/doc/x", //time alone
                ".M.......    /var/www", //a directory's mode, no type letter
                "missing   c /etc/sysconfig/gal", //gone
                "??5?????? c /etc/default/apache2", //dpkg
                "package foo is not installed"));
        Assert.assertEquals("S.5....T.", flagged.get("/etc/httpd/conf/httpd.conf"));
        Assert.assertEquals("S.5....T", flagged.get("/etc/samba/smb.conf"));
        Assert.assertFalse(flagged.containsKey("/usr/share/doc/x"));
        Assert.assertEquals(".M.......", flagged.get("/var/www"));
        Assert.assertEquals("missing", flagged.get("/etc/sysconfig/gal"));
        Assert.assertEquals("??5??????", flagged.get("/etc/default/apache2"));
        Assert.assertEquals(5, flagged.size());
    }
}
