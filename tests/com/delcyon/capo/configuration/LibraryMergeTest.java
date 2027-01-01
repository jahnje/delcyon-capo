package com.delcyon.capo.configuration;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

/**
 * Taking a client's changed lines into a library file that has placeholders: web2.judici's rsyslog.conf has four
 * lines the library's hasn't, and the library's sends logs to @@LOG_TARGET@@ - which has to stay a placeholder.
 */
public class LibraryMergeTest
{
    private static final String KEPT = "module(load=\"imuxsock\")\nSysSock.Use=\"off\"\n\nmodule(load=\"imjournal\")\n*.* @@@LOG_TARGET@@:514\n";
    private static final String FILLED = KEPT.replace("@@LOG_TARGET@@", "monitor.admin");
    private static final String CLIENT = "module(load=\"imuxsock\")\nSysSock.Use=\"off\"\n$MaxMessageSize 5k\n$IMUxSockRateLimitBurst 0\n\nmodule(load=\"imjournal\")\n*.* @monitor.admin:514\n";

    private byte[] bytes(String text)
    {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void takesAddedLinesKeepingPlaceholders()
    {
        LibraryMerge merge = new LibraryMerge(bytes(CLIENT), bytes(KEPT), bytes(FILLED));
        Assert.assertTrue(merge.lineForLine);
        Assert.assertEquals(1, merge.blocks.size());
        LibraryMerge.Block block = merge.blocks.get(0);
        Assert.assertEquals(2, block.clientFrom());
        Assert.assertEquals(4, block.clientTo());
        Assert.assertEquals(block.libraryFrom(), block.libraryTo());
        Assert.assertTrue(block.placeholders().isEmpty());
        String taken = new String(merge.take(block), StandardCharsets.UTF_8);
        Assert.assertEquals("module(load=\"imuxsock\")\nSysSock.Use=\"off\"\n$MaxMessageSize 5k\n$IMUxSockRateLimitBurst 0\n\nmodule(load=\"imjournal\")\n*.* @@@LOG_TARGET@@:514\n", taken);
        //taken, filled in it's the client's: nothing left to take
        Assert.assertTrue(new LibraryMerge(bytes(CLIENT), bytes(taken), bytes(taken.replace("@@LOG_TARGET@@", "monitor.admin"))).blocks.isEmpty());
    }

    @Test
    public void aChangedPlaceholderLineSaysWhichItReplaces()
    {
        String client = FILLED.replace("monitor.admin", "graylog.admin");
        LibraryMerge merge = new LibraryMerge(bytes(client), bytes(KEPT), bytes(FILLED));
        Assert.assertEquals(1, merge.blocks.size());
        Assert.assertEquals(Set.of("LOG_TARGET"), merge.blocks.get(0).placeholders());
        Assert.assertTrue(new String(merge.take(merge.blocks.get(0)), StandardCharsets.UTF_8).endsWith("*.* @graylog.admin:514\n"));
    }

    @Test
    public void changedAndRemovedLines()
    {
        String kept = "a\nb\nc\nd\ne\n";
        String client = "a\nB\nc\ne\nf";
        LibraryMerge merge = new LibraryMerge(bytes(client), bytes(kept), bytes(kept));
        Assert.assertEquals(3, merge.blocks.size());
        byte[] all = bytes(kept);
        //taken last to first, each block's lines stay where they were
        for (int index = merge.blocks.size() - 1; index >= 0; index--)
        {
            LibraryMerge working = new LibraryMerge(bytes(client), all, all);
            all = working.take(working.blocks.get(index));
        }
        Assert.assertEquals(client, new String(all, StandardCharsets.UTF_8));
        Assert.assertEquals("=(1,1)[2]a\n-(2,1)[2]B\n+(2,2)[2]b\n=(3,3)[2]c\n+(3,4)[2]d\n=(4,5)[2]e\n-(5,5)[1]f", new LibraryMerge(bytes(client), bytes(kept), bytes(kept)).capoDiff());
    }

    @Test
    public void aValueSpanningLinesLeavesNothingToTakeLineForLine()
    {
        String kept = "a\n@@BLOCK@@\nz\n";
        LibraryMerge merge = new LibraryMerge(bytes("a\nx\ny\nq\nz\n"), bytes(kept), bytes("a\nx\ny\nz\n"));
        Assert.assertFalse(merge.lineForLine);
        Assert.assertEquals(List.of(), merge.blocks.get(0).placeholders().stream().toList());
        Assert.assertThrows(IllegalStateException.class, () -> merge.take(merge.blocks.get(0)));
    }
}
