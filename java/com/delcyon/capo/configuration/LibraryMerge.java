package com.delcyon.capo.configuration;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A client's copy of a file beside a library file: the blocks of lines where the client's differs from the library's
 * filled in for it, each of which can be taken into the library file as it is kept - its @@NAME@@ placeholders intact
 * everywhere else. Only what's filled in is compared, so a placeholder line whose value matches isn't a difference.
 * <p>
 * A block can only be taken line for line when the kept file and the filled-in one have the same lines - no value
 * spans lines; otherwise there are no blocks to take (the file's edited as text instead).
 */
public class LibraryMerge
{
    /** one run of differing lines: [from, to) in the client's lines and in the library's (kept and filled in alike) */
    public record Block(int clientFrom, int clientTo, int libraryFrom, int libraryTo, Set<String> placeholders) {}

    /** a larger middle than this (client lines x library lines) is one block, rather than matched line by line */
    private static final long MAXIMUM_CELLS = 4_000_000L;
    private static final Pattern PLACEHOLDER = Pattern.compile("@@([A-Za-z0-9_]+)@@");

    public final List<String> client;
    public final List<String> kept;
    public final List<String> filled;
    /** line for line: the kept file and the filled-in one have the same number of lines */
    public final boolean lineForLine;
    public final List<Block> blocks = new ArrayList<Block>();
    /** per line pair in order: '=' the same, '-' only the client's, '+' only the library's; with each side's index */
    private final List<int[]> script = new ArrayList<int[]>();

    public LibraryMerge(byte[] client, byte[] kept, byte[] filled)
    {
        this.client = lines(client);
        this.kept = lines(kept);
        this.filled = lines(filled);
        this.lineForLine = this.kept.size() == this.filled.size();
        compare();
    }

    /** the lines, each with its newline (the last may have none) */
    public List<String> lines(byte[] content)
    {
        List<String> lines = new ArrayList<String>();
        if (content == null)
        {
            return lines;
        }
        String text = new String(content, StandardCharsets.UTF_8);
        int start = 0;
        for (int index = 0; index < text.length(); index++)
        {
            if (text.charAt(index) == '\n')
            {
                lines.add(text.substring(start, index + 1));
                start = index + 1;
            }
        }
        if (start < text.length())
        {
            lines.add(text.substring(start));
        }
        return lines;
    }

    private void compare()
    {
        int clientSize = client.size();
        int librarySize = filled.size();
        int prefix = 0;
        while (prefix < clientSize && prefix < librarySize && client.get(prefix).equals(filled.get(prefix)))
        {
            prefix++;
        }
        int suffix = 0;
        while (suffix < clientSize - prefix && suffix < librarySize - prefix && client.get(clientSize - 1 - suffix).equals(filled.get(librarySize - 1 - suffix)))
        {
            suffix++;
        }
        for (int index = 0; index < prefix; index++)
        {
            script.add(new int[] { '=', index, index });
        }
        int clientEnd = clientSize - suffix;
        int libraryEnd = librarySize - suffix;
        middle(prefix, clientEnd, prefix, libraryEnd);
        for (int index = 0; index < suffix; index++)
        {
            script.add(new int[] { '=', clientEnd + index, libraryEnd + index });
        }
        //runs of differences, as blocks
        int at = 0;
        while (at < script.size())
        {
            if (script.get(at)[0] == '=')
            {
                at++;
                continue;
            }
            int clientFrom = -1;
            int libraryFrom = -1;
            int clientTo = -1;
            int libraryTo = -1;
            int runStart = at;
            while (at < script.size() && script.get(at)[0] != '=')
            {
                at++;
            }
            //where the run sits on each side: after the last same line before it
            int clientAt = runStart == 0 ? 0 : script.get(runStart - 1)[1] + 1;
            int libraryAt = runStart == 0 ? 0 : script.get(runStart - 1)[2] + 1;
            clientFrom = clientAt;
            libraryFrom = libraryAt;
            clientTo = clientAt;
            libraryTo = libraryAt;
            for (int index = runStart; index < at; index++)
            {
                int[] step = script.get(index);
                if (step[0] == '-')
                {
                    clientTo = step[1] + 1;
                }
                else
                {
                    libraryTo = step[2] + 1;
                }
            }
            Set<String> placeholders = new LinkedHashSet<String>();
            if (lineForLine)
            {
                for (int index = libraryFrom; index < libraryTo; index++)
                {
                    Matcher matcher = PLACEHOLDER.matcher(kept.get(index));
                    while (matcher.find())
                    {
                        placeholders.add(matcher.group(1));
                    }
                }
            }
            blocks.add(new Block(clientFrom, clientTo, libraryFrom, libraryTo, placeholders));
        }
    }

    /** the lines between the same start and end, matched by their longest common run of lines */
    private void middle(int clientFrom, int clientTo, int libraryFrom, int libraryTo)
    {
        int clientCount = clientTo - clientFrom;
        int libraryCount = libraryTo - libraryFrom;
        if ((long) clientCount * libraryCount > MAXIMUM_CELLS)
        {
            for (int index = clientFrom; index < clientTo; index++)
            {
                script.add(new int[] { '-', index, -1 });
            }
            for (int index = libraryFrom; index < libraryTo; index++)
            {
                script.add(new int[] { '+', -1, index });
            }
            return;
        }
        int[][] longest = new int[clientCount + 1][libraryCount + 1];
        for (int row = clientCount - 1; row >= 0; row--)
        {
            for (int column = libraryCount - 1; column >= 0; column--)
            {
                longest[row][column] = client.get(clientFrom + row).equals(filled.get(libraryFrom + column)) ? longest[row + 1][column + 1] + 1 : Math.max(longest[row + 1][column], longest[row][column + 1]);
            }
        }
        int row = 0;
        int column = 0;
        while (row < clientCount || column < libraryCount)
        {
            if (row < clientCount && column < libraryCount && client.get(clientFrom + row).equals(filled.get(libraryFrom + column)))
            {
                script.add(new int[] { '=', clientFrom + row, libraryFrom + column });
                row++;
                column++;
            }
            else if (row < clientCount && (column == libraryCount || longest[row + 1][column] >= longest[row][column + 1]))
            {
                //the client's lines of a change first, then the library's: shown across from each other
                script.add(new int[] { '-', clientFrom + row, -1 });
                row++;
            }
            else
            {
                script.add(new int[] { '+', -1, libraryFrom + column });
                column++;
            }
        }
    }

    /** the kept file with a block's client lines in place of its library lines */
    public byte[] take(Block block)
    {
        if (lineForLine == false)
        {
            throw new IllegalStateException("A value spans lines here, so a block can't be taken line for line; edit it as text");
        }
        StringBuilder taken = new StringBuilder();
        kept.subList(0, block.libraryFrom()).forEach(taken::append);
        client.subList(block.clientFrom(), block.clientTo()).forEach(taken::append);
        kept.subList(block.libraryTo(), kept.size()).forEach(taken::append);
        return taken.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** the comparison in the capo diff format WDiffWidget shows: "=(client line,library line)[bytes]line", 1-based */
    public String capoDiff()
    {
        StringBuilder diff = new StringBuilder();
        int clientLine = 0;
        int libraryLine = 0;
        for (int[] step : script)
        {
            String line;
            if (step[0] == '=')
            {
                clientLine = step[1] + 1;
                libraryLine = step[2] + 1;
                line = client.get(step[1]);
            }
            else if (step[0] == '-')
            {
                clientLine = step[1] + 1;
                line = client.get(step[1]);
            }
            else
            {
                libraryLine = step[2] + 1;
                line = filled.get(step[2]);
            }
            diff.append((char) step[0]).append('(').append(clientLine).append(',').append(libraryLine).append(")[").append(line.getBytes(StandardCharsets.UTF_8).length).append(']').append(line);
        }
        return diff.toString();
    }
}
