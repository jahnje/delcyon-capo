package com.delcyon.capo.util.diff;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.util.diff.InputStreamTokenizer.TokenList;

/**
 * A line diff's script: one unchanged line between two changes stays unchanged (the windowed matching only matched runs
 * of two or more), every script gives back both sides, and it's the shortest there is.
 */
public class DiffScriptTest
{
    /** the script's entries, as "= a", "- b", "+ X" */
    private List<String> script(String base, String other) throws Exception
    {
        String differences = new Diff(new ByteArrayInputStream(base.getBytes(StandardCharsets.UTF_8)), new ByteArrayInputStream(other.getBytes(StandardCharsets.UTF_8)), TokenList.NEW_LINE).getDifferences();
        List<String> entries = new ArrayList<String>();
        byte[] bytes = differences.getBytes(StandardCharsets.UTF_8);
        Matcher header = Pattern.compile("([-+=])\\((\\d+),(\\d+)\\)\\[(\\d+)\\]").matcher(differences);
        int at = 0;
        while (at < bytes.length)
        {
            int close = differences.indexOf(']', at);
            header.region(at, close + 1);
            Assert.assertTrue("a diff entry at " + at + ": " + differences, header.lookingAt());
            int length = Integer.parseInt(header.group(4));
            entries.add(header.group(1) + " " + new String(bytes, close + 1, length, StandardCharsets.UTF_8));
            at = close + 1 + length;
        }
        return entries;
    }

    @Test
    public void aSingleUnchangedLineBetweenChanges() throws Exception
    {
        Assert.assertEquals(List.of("= a\n", "- b\n", "+ X\n", "= c\n"), script("a\nb\nc\n", "a\nX\nc\n"));
        Assert.assertEquals(List.of("= a\n", "= b\n", "- c\n", "+ X\n", "= d\n"), script("a\nb\nc\nd\n", "a\nb\nX\nd\n"));
        Assert.assertEquals(List.of("= a\n", "- b\n", "+ B\n", "= c\n", "- d\n", "+ d2\n", "+ d3\n", "= e\n", "+ f\n"), script("a\nb\nc\nd\ne\n", "a\nB\nc\nd2\nd3\ne\nf\n"));
    }

    @Test
    public void givesBackBothSidesInTheFewestChanges() throws Exception
    {
        Random random = new Random(24955);
        String[] common = { "", "}", "# x", "a", "b" };
        for (int run = 0; run < 1500; run++)
        {
            List<String> base = new ArrayList<String>();
            int size = 1 + random.nextInt(40);
            for (int index = 0; index < size; index++)
            {
                base.add(random.nextInt(3) == 0 ? common[random.nextInt(common.length)] : "line " + random.nextInt(1000));
            }
            List<String> other = new ArrayList<String>(base);
            for (int edit = random.nextInt(7); edit > 0 && other.isEmpty() == false; edit--)
            {
                int at = random.nextInt(other.size());
                switch (random.nextInt(3))
                {
                    case 0 -> other.add(at, "new " + random.nextInt(100));
                    case 1 -> other.remove(at);
                    default -> other.set(at, "changed " + random.nextInt(100));
                }
            }
            String baseText = String.join("\n", base) + "\n";
            String otherText = other.isEmpty() ? "" : String.join("\n", other) + "\n";
            StringBuilder rebuiltBase = new StringBuilder();
            StringBuilder rebuiltOther = new StringBuilder();
            int changes = 0;
            for (String entry : script(baseText, otherText))
            {
                char kind = entry.charAt(0);
                String line = entry.substring(2);
                if (kind != '+')
                {
                    rebuiltBase.append(line);
                }
                if (kind != '-')
                {
                    rebuiltOther.append(line);
                }
                changes += kind == '=' ? 0 : 1;
            }
            Assert.assertEquals(baseText, rebuiltBase.toString());
            Assert.assertEquals(otherText, rebuiltOther.toString());
            int[][] longest = new int[base.size() + 1][other.size() + 1];
            for (int row = base.size() - 1; row >= 0; row--)
            {
                for (int column = other.size() - 1; column >= 0; column--)
                {
                    longest[row][column] = base.get(row).equals(other.get(column)) ? longest[row + 1][column + 1] + 1 : Math.max(longest[row + 1][column], longest[row][column + 1]);
                }
            }
            Assert.assertEquals("run " + run, base.size() + other.size() - 2 * longest[0][0], changes);
        }
    }

    /** past the most changes it works out exactly, the windowed matching still gives back both sides */
    @Test
    public void veryDifferentLargeInputs() throws Exception
    {
        StringBuilder base = new StringBuilder();
        StringBuilder other = new StringBuilder();
        for (int index = 0; index < 4000; index++)
        {
            base.append("base ").append(index).append('\n');
            other.append(index % 50 == 0 ? "base " + index : "other " + index).append('\n');
        }
        StringBuilder rebuiltBase = new StringBuilder();
        StringBuilder rebuiltOther = new StringBuilder();
        for (String entry : script(base.toString(), other.toString()))
        {
            if (entry.charAt(0) != '+')
            {
                rebuiltBase.append(entry.substring(2));
            }
            if (entry.charAt(0) != '-')
            {
                rebuiltOther.append(entry.substring(2));
            }
        }
        Assert.assertEquals(base.toString(), rebuiltBase.toString());
        Assert.assertEquals(other.toString(), rebuiltOther.toString());
    }
}
