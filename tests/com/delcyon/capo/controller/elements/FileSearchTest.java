package com.delcyon.capo.controller.elements;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

import org.junit.Assert;
import org.junit.Test;

/** reading part of a file, and searching files, as client:read does for a log of any size */
public class FileSearchTest
{
    private final FileSearch search = new FileSearch() {};

    private Path log(Path directory, String name, int lines, String prefix) throws Exception
    {
        StringBuilder text = new StringBuilder();
        for (int line = 1; line <= lines; line++)
        {
            text.append(prefix).append(" line ").append(line).append(line % 10 == 0 ? " ERROR no leader" : " INFO fine").append('\n');
        }
        Path file = directory.resolve(name);
        if (name.endsWith(".gz"))
        {
            try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file)))
            {
                out.write(text.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        else
        {
            Files.writeString(file, text);
        }
        return file;
    }

    /** a tail starts at a whole line and runs to the end; an offset reads from there; Earlier is the stretch before */
    @Test
    public void partsStartAtALine() throws Exception
    {
        Path directory = Files.createTempDirectory("filesearch");
        Path file = log(directory, "server.log", 100, "a");
        long size = Files.size(file);
        FileSearch.Found tail = search.part(file, 0, 0, 100);
        Assert.assertEquals(size, tail.size);
        Assert.assertTrue(tail.text.toString().endsWith("a line 100 ERROR no leader\n"));
        Assert.assertTrue("from a line's start", tail.text.toString().startsWith("a line "));
        Assert.assertEquals(size - tail.text.length(), tail.offset);
        Assert.assertFalse(tail.truncated);
        FileSearch.Found start = search.part(file, 0, 40, 0);
        Assert.assertEquals(0, start.offset);
        Assert.assertTrue(start.truncated);
        Assert.assertTrue(start.text.toString().startsWith("a line 1 INFO"));
        FileSearch.Found past = search.part(file, size + 10, 100, 0);
        Assert.assertEquals("", past.text.toString());
        //a tail bigger than the file is the whole file
        Assert.assertEquals(Files.readString(file), search.part(file, 0, 0, size * 2).text.toString());
    }

    /** matches with line numbers and context, -- between runs that aren't together, as grep -n -C */
    @Test
    public void searchShowsMatchesWithContext() throws Exception
    {
        Path directory = Files.createTempDirectory("filesearch");
        Path file = log(directory, "server.log", 25, "a");
        FileSearch.Found found = search.search(List.of(file), Pattern.compile("leader"), 1, 100, 1 << 20, one -> true);
        Assert.assertEquals(2, found.matches);
        Assert.assertEquals("9-a line 9 INFO fine\n10:a line 10 ERROR no leader\n11-a line 11 INFO fine\n--\n19-a line 19 INFO fine\n20:a line 20 ERROR no leader\n21-a line 21 INFO fine\n", found.text.toString());
        FileSearch.Found first = search.search(List.of(file), Pattern.compile("ERROR"), 0, 1, 1 << 20, one -> true);
        Assert.assertEquals(1, first.matches);
        Assert.assertTrue("stopped at the most matches", first.truncated);
        Assert.assertEquals(0, search.search(List.of(file), Pattern.compile("nothing like it"), 2, 100, 1 << 20, one -> true).matches);
    }

    /** a directory's files matching a glob, newest first, a .gz read through, one its policy says no to skipped */
    @Test
    public void searchesADirectorysLogs() throws Exception
    {
        Path directory = Files.createTempDirectory("filesearch");
        Path current = log(directory, "server.log", 10, "now");
        Path older = log(directory, "server.log.1.gz", 20, "old");
        Path secret = log(directory, "server.log.2", 10, "secret");
        log(directory, "other.log", 10, "other");
        Files.setLastModifiedTime(older, FileTime.fromMillis(System.currentTimeMillis() - 100000));
        Files.setLastModifiedTime(secret, FileTime.fromMillis(System.currentTimeMillis() - 200000));
        Files.setLastModifiedTime(current, FileTime.fromMillis(System.currentTimeMillis()));
        List<Path> files = search.filesToSearch(directory, "server.log*");
        Assert.assertEquals(List.of(current, older, secret), files);
        FileSearch.Found found = search.search(files, Pattern.compile("leader"), 0, 100, 1 << 20, one -> one.equals(secret) == false);
        Assert.assertEquals(3, found.matches);
        Assert.assertEquals(2, found.filesSearched);
        Assert.assertEquals("server.log:10:now line 10 ERROR no leader\nserver.log.1.gz:10:old line 10 ERROR no leader\nserver.log.1.gz:20:old line 20 ERROR no leader\n", found.text.toString());
        //with context: -- between files too
        Assert.assertEquals("server.log:9-now line 9 INFO fine\nserver.log:10:now line 10 ERROR no leader\n--\nserver.log.1.gz:9-old line 9 INFO fine\nserver.log.1.gz:10:old line 10 ERROR no leader\nserver.log.1.gz:11-old line 11 INFO fine\n",
                search.search(List.of(current, older), Pattern.compile("line 10 "), 1, 100, 1 << 20, one -> true).text.toString());
        Assert.assertEquals(1, found.skipped.size());
        Assert.assertEquals(List.of(current), search.filesToSearch(current, "ignored"));
    }

    /** the files under a directory written in or since a window (a log still written), newest first; older ones, and one its policy says no to, left out */
    @Test
    public void listsWhatWasWrittenThen() throws Exception
    {
        Path directory = Files.createTempDirectory("filesearch");
        Files.createDirectories(directory.resolve("graylog-server"));
        Path early = log(directory.resolve("graylog-server"), "server.log.1", 1, "a");
        Path late = log(directory, "messages", 1, "b");
        Path outside = log(directory, "old.log", 1, "c");
        Path secret = log(directory, "secure", 1, "d");
        long now = System.currentTimeMillis();
        Files.setLastModifiedTime(early, FileTime.fromMillis(now - 60000));
        Files.setLastModifiedTime(late, FileTime.fromMillis(now - 30000));
        Files.setLastModifiedTime(secret, FileTime.fromMillis(now - 40000));
        Files.setLastModifiedTime(outside, FileTime.fromMillis(now - 3600000));
        FileSearch.Found found = search.changedBetween(directory, now - 120000, now + 1000, 4, 10, one -> one.equals(secret) == false);
        Assert.assertEquals(2, found.matches);
        String[] lines = found.text.toString().split("\n");
        Assert.assertTrue(lines[0].endsWith("\t" + late));
        Assert.assertTrue(lines[1].endsWith("\t" + early));
        Assert.assertEquals(1, found.skipped.size());
        Assert.assertTrue(search.changedBetween(directory, now - 120000, now, 4, 1, one -> true).truncated);
    }
}
