package com.delcyon.capo.controller.elements;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

/** a service's Java processes from /proc: which are java, their memory flags, their memory now */
public class JvmLookTest
{
    private final JvmLook look = new JvmLook() {};

    private void process(Path proc, long pid, String command, String status) throws Exception
    {
        Files.createDirectories(proc.resolve(pid + ""));
        Files.write(proc.resolve(pid + "/cmdline"), (String.join("\0", command.split(" ")) + "\0").getBytes(StandardCharsets.UTF_8));
        Files.writeString(proc.resolve(pid + "/status"), status);
    }

    @Test
    public void findsTheJavaAndItsHeap() throws Exception
    {
        Path proc = Files.createTempDirectory("proc");
        process(proc, 10, "/bin/sh /usr/share/graylog-server/bin/graylog-server", "Name:\tsh\nUid:\t990\t990\t990\t990\nVmRSS:\t    2048 kB\n");
        process(proc, 11, "/usr/share/graylog-server/jvm/bin/java -Xms3g -Xmx3g -server -XX:+UseG1GC -XX:-OmitStackTraceInFastThrow -jar graylog.jar server", "Name:\tjava\nUid:\t990\t990\t990\t990\nVmHWM:\t 3355443 kB\nVmRSS:\t 3145728 kB\nThreads:\t212\n");
        Assert.assertEquals(List.of(11L), look.javaProcesses(proc, List.of(10L, 11L, 12L)));
        List<String> lines = look.describe(proc, 11);
        Assert.assertEquals("pid 11: /usr/share/graylog-server/jvm/bin/java", lines.get(0));
        Assert.assertEquals("  memory and GC flags: -Xms3g -Xmx3g -XX:+UseG1GC", lines.get(1));
        Assert.assertTrue(lines.contains("  resident now: 3072 MB"));
        Assert.assertTrue(lines.contains("  resident at its peak: 3276 MB"));
        Assert.assertTrue(lines.contains("  threads: 212"));
        Assert.assertEquals(List.of("pid 99: gone"), look.describe(proc, 99));
        Assert.assertTrue(look.describe(proc, 10).get(1).contains("none"));
        Path passwd = Files.createTempFile("passwd", "");
        Files.writeString(passwd, "root:x:0:0:root:/root:/bin/bash\ngraylog:x:990:990::/var/lib/graylog-server:/sbin/nologin\n");
        Assert.assertEquals("graylog", look.userNamed(passwd, "990"));
        Assert.assertNull(look.userNamed(passwd, "5"));
    }
}
