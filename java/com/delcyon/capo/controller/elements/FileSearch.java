package com.delcyon.capo.controller.elements;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Reading part of a file and searching files, for client:read - so a log of any size can be looked at: its tail, a
 * stretch of it from an offset, or the lines matching a pattern (with context, as grep -n -C), in it or in a
 * directory's files (a glob: server.log*), newest first, .gz ones read through. Read-only.
 */
public interface FileSearch
{
    /** what a part or a search found: the text, how big the file was, where the part started, and whether there was more */
    class Found
    {
        public final StringBuilder text = new StringBuilder();
        public long size;
        public long offset;
        public int matches;
        public int filesSearched;
        public boolean truncated;
        /** a file in the directory it couldn't read (its policy, or an error), and why */
        public final List<String> skipped = new ArrayList<String>();
    }

    /**
     * Part of a file: tail > 0 its last tail bytes, else length bytes from offset (an offset past its end gives
     * nothing). Starts at a line's start when it can (a tail, or an offset inside a line, skips the partial first line).
     */
    default Found part(Path path, long offset, long length, long tail) throws IOException
    {
        Found found = new Found();
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r"))
        {
            long size = file.length();
            found.size = size;
            long start = tail > 0 ? Math.max(0, size - tail) : Math.max(0, Math.min(offset, size));
            long count = tail > 0 ? size - start : Math.max(0, Math.min(length, size - start));
            byte[] bytes = new byte[(int) Math.min(count, Integer.MAX_VALUE - 8)];
            file.seek(start);
            file.readFully(bytes);
            int skip = 0;
            if (start > 0)
            {
                //not from its start: begin at the next whole line, if there's one in the part
                file.seek(start - 1);
                if (file.read() != '\n')
                {
                    for (int index = 0; index < bytes.length; index++)
                    {
                        if (bytes[index] == '\n')
                        {
                            skip = index + 1;
                            break;
                        }
                    }
                }
            }
            found.offset = start + skip;
            found.truncated = start + bytes.length < size;
            found.text.append(new String(bytes, skip, bytes.length - skip, StandardCharsets.UTF_8));
        }
        return found;
    }

    /**
     * The files under directory (down to depth levels) written during or since from-to (ms): last written at from or
     * later - a log still being written was written then too - and not made after to (where the file system says when
     * it was made); newest first, at most most of them: each a line - when last written (ISO, the machine's zone),
     * size, path. One readable says no to is left out.
     */
    default Found changedBetween(Path directory, long from, long to, int depth, int most, Predicate<Path> readable) throws IOException
    {
        Found found = new Found();
        List<Path> files = new ArrayList<Path>();
        java.util.Map<Path, Long> times = new java.util.HashMap<Path, Long>();
        try (java.util.stream.Stream<Path> walk = Files.walk(directory, depth))
        {
            walk.forEach(file -> {
                try
                {
                    if (Files.isRegularFile(file))
                    {
                        java.nio.file.attribute.BasicFileAttributes attributes = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
                        long time = attributes.lastModifiedTime().toMillis();
                        long made = attributes.creationTime().toMillis();
                        //no birth time: it says its last write
                        boolean madeAfter = made != time && made > to;
                        if (time >= from && madeAfter == false)
                        {
                            if (readable.test(file))
                            {
                                files.add(file);
                                times.put(file, time);
                            }
                            else
                            {
                                found.skipped.add(file + ": this client's policy never reads it");
                            }
                        }
                    }
                }
                catch (IOException exception)
                {
                    found.skipped.add(file + ": " + exception.getMessage());
                }
            });
        }
        catch (java.io.UncheckedIOException exception)
        {
            //a directory it couldn't go into: what it found so far
            found.skipped.add(exception.getMessage());
        }
        files.sort(Comparator.comparingLong((Path file) -> times.get(file)).reversed());
        found.matches = files.size();
        found.truncated = files.size() > most;
        for (Path file : files.subList(0, Math.min(most, files.size())))
        {
            long size;
            try
            {
                size = Files.size(file);
            }
            catch (IOException exception)
            {
                size = -1;
            }
            found.text.append(java.time.Instant.ofEpochMilli(times.get(file)).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().withNano(0)).append('\t').append(size).append('\t').append(file).append('\n');
        }
        return found;
    }

    /** the files to search: path itself, or a directory's regular files matching glob (all when empty), newest first */
    default List<Path> filesToSearch(Path path, String glob) throws IOException
    {
        if (Files.isDirectory(path) == false)
        {
            return List.of(path);
        }
        PathMatcher matcher = glob == null || glob.isBlank() ? null : FileSystems.getDefault().getPathMatcher("glob:" + glob);
        List<Path> files = new ArrayList<Path>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(path))
        {
            for (Path entry : entries)
            {
                if (Files.isRegularFile(entry) && (matcher == null || matcher.matches(entry.getFileName())))
                {
                    files.add(entry);
                }
            }
        }
        files.sort(Comparator.comparingLong((Path file) -> {
            try
            {
                return Files.getLastModifiedTime(file).toMillis();
            }
            catch (IOException exception)
            {
                return 0L;
            }
        }).reversed());
        return files;
    }

    /**
     * The lines matching pattern in files (each: name:line: text; context lines name-line- text; -- between runs), up
     * to maxMatches matches or maxBytes of text, whichever comes first (truncated then). A file readable says no to is
     * skipped and said; a .gz is read through.
     */
    default Found search(List<Path> files, Pattern pattern, int context, int maxMatches, long maxBytes, Predicate<Path> readable)
    {
        Found found = new Found();
        boolean several = files.size() > 1;
        for (Path file : files)
        {
            if (found.truncated)
            {
                break;
            }
            if (readable.test(file) == false)
            {
                found.skipped.add(file + ": this client's policy never reads it");
                continue;
            }
            found.filesSearched++;
            String name = several ? file.getFileName() + ":" : "";
            try (InputStream raw = Files.newInputStream(file); BufferedReader reader = new BufferedReader(new InputStreamReader(file.getFileName().toString().endsWith(".gz") ? new GZIPInputStream(raw) : raw, StandardCharsets.UTF_8)))
            {
                Deque<String> before = new ArrayDeque<String>();
                long lineNumber = 0;
                long lastShown = 0;
                int after = 0;
                String line;
                while ((line = reader.readLine()) != null)
                {
                    lineNumber++;
                    boolean match = pattern.matcher(line).find();
                    if (match && found.matches >= maxMatches)
                    {
                        found.truncated = true;
                        break;
                    }
                    if (match)
                    {
                        found.matches++;
                        long first = lineNumber - before.size();
                        //-- between runs that aren't together (with context, as grep): in this file, or from the last file's
                        if (context > 0 && (lastShown > 0 ? first > lastShown + 1 : found.text.length() > 0))
                        {
                            found.text.append("--\n");
                        }
                        for (String earlier : before)
                        {
                            found.text.append(name).append(first++).append("-").append(earlier).append('\n');
                        }
                        before.clear();
                        found.text.append(name).append(lineNumber).append(":").append(line).append('\n');
                        lastShown = lineNumber;
                        after = context;
                    }
                    else if (after > 0)
                    {
                        found.text.append(name).append(lineNumber).append("-").append(line).append('\n');
                        lastShown = lineNumber;
                        after--;
                    }
                    else if (context > 0)
                    {
                        before.addLast(line);
                        if (before.size() > context)
                        {
                            before.removeFirst();
                        }
                    }
                    if (found.text.length() > maxBytes)
                    {
                        found.truncated = true;
                        break;
                    }
                }
            }
            catch (IOException exception)
            {
                found.skipped.add(file + ": " + exception.getMessage());
            }
        }
        return found;
    }
}
