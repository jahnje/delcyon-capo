package com.delcyon.capo.util;

import org.junit.Assert;
import org.junit.Test;

/** FB24955: the Integrity tab's path filter - globs as people type them */
public class PathGlobsTest implements PathGlobs
{
    private boolean matches(String glob, String path)
    {
        return pathPattern(glob).matcher(path).matches();
    }

    @Test
    public void oneStarStaysInADirectoryTwoGoUnder()
    {
        Assert.assertTrue(matches("/etc/*.conf", "/etc/dnf.conf"));
        Assert.assertFalse(matches("/etc/*.conf", "/etc/dnf/dnf.conf"));
        Assert.assertTrue(matches("/etc/**.conf", "/etc/dnf/dnf.conf"));
        Assert.assertTrue(matches("/etc/**/*.conf", "/etc/dnf/dnf.conf"));
        Assert.assertTrue(matches("/var/log/messages-2026122?", "/var/log/messages-20261221"));
        Assert.assertFalse(matches("/var/log/messages-2026122?", "/var/log/messages-202612210"));
    }

    @Test
    public void aDirectoryWithSlashStarStarIsItselfAndEverythingUnder()
    {
        Assert.assertTrue(matches("/var/cache/**", "/var/cache"));
        Assert.assertTrue(matches("/var/cache/**", "/var/cache/dnf/x.solv"));
        Assert.assertFalse(matches("/var/cache/**", "/var/cached"));
    }

    @Test
    public void notStartingWithSlashMatchesTheEndAndNoWildcardsMatchesAnywhere()
    {
        Assert.assertTrue(matches("*.pyc", "/usr/lib/python3/x/__pycache__/a.cpython-312.pyc"));
        Assert.assertTrue(matches("cron.d/*", "/etc/cron.d/0hourly"));
        Assert.assertFalse(matches("cron.d/*", "/etc/anacron.d/x"));
        Assert.assertTrue(matches("**/site-packages/**", "/usr/lib/python3/site-packages/a/b.py"));
        Assert.assertTrue(matches("pgsql", "/var/lib/pgsql/18/data/postgresql.conf"));
        Assert.assertTrue("dots are dots", matches("/etc/a.b", "/etc/a.b") && matches("/etc/a.b*", "/etc/a.bc") && matches("/etc/a.b*", "/etc/axb") == false);
    }
}
