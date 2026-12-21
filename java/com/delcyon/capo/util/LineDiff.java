package com.delcyon.capo.util;

import java.util.ArrayList;
import java.util.List;

/** two texts compared line by line, shown as the changed lines with a little around them */
public interface LineDiff
{
    /** lines either side of a change shown with it */
    int CONTEXT = 3;

    /** text made safe in HTML */
    default String escapeForDiff(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }

    /**
     * a unified diff of two texts, as HTML: each run of changes with CONTEXT lines around it, removed lines red and
     * added green, each run headed by its line numbers
     */
    default String changedLines(String before, String after, String beforeLabel, String afterLabel)
    {
        String[] left = before.split("\n", -1);
        String[] right = after.split("\n", -1);
        if ((long) left.length * right.length > 25_000_000L)
        {
            return "<div style='color: #6c757d;'>Too long to diff line by line here: use side by side.</div>";
        }
        //longest common subsequence, from the end
        int[][] common = new int[left.length + 1][right.length + 1];
        for (int i = left.length - 1; i >= 0; i--)
        {
            for (int j = right.length - 1; j >= 0; j--)
            {
                common[i][j] = left[i].equals(right[j]) ? common[i + 1][j + 1] + 1 : Math.max(common[i + 1][j], common[i][j + 1]);
            }
        }
        //each line: ' ' same, '-' only before, '+' only after; with its line numbers
        List<Character> kinds = new ArrayList<Character>();
        List<String> lines = new ArrayList<String>();
        List<int[]> numbers = new ArrayList<int[]>();
        int i = 0, j = 0;
        while (i < left.length || j < right.length)
        {
            if (i < left.length && j < right.length && left[i].equals(right[j]))
            {
                kinds.add(' ');
                lines.add(left[i]);
                numbers.add(new int[] { ++i, ++j });
            }
            else if (j < right.length && (i == left.length || common[i][j + 1] >= common[i + 1][j]))
            {
                kinds.add('+');
                lines.add(right[j]);
                numbers.add(new int[] { i, ++j });
            }
            else
            {
                kinds.add('-');
                lines.add(left[i]);
                numbers.add(new int[] { ++i, j });
            }
        }
        boolean[] shown = new boolean[kinds.size()];
        int changes = 0;
        for (int index = 0; index < kinds.size(); index++)
        {
            if (kinds.get(index) != ' ')
            {
                changes++;
                for (int near = Math.max(0, index - CONTEXT); near <= Math.min(kinds.size() - 1, index + CONTEXT); near++)
                {
                    shown[near] = true;
                }
            }
        }
        if (changes == 0)
        {
            return "<div style='color: #6c757d;'>The same text (it differs in line endings or bytes only).</div>";
        }
        long removed = kinds.stream().filter(kind -> kind == '-').count();
        long added = kinds.stream().filter(kind -> kind == '+').count();
        StringBuilder html = new StringBuilder();
        html.append("<div style='margin: 4px 0;'><span style='color: #a94442; font-weight: 600;'>\u2212 ").append(escapeForDiff(beforeLabel)).append(" (").append(removed).append(removed == 1 ? " line" : " lines").append(")</span>&nbsp;&nbsp;&nbsp;<span style='color: #3c763d; font-weight: 600;'>+ ").append(escapeForDiff(afterLabel)).append(" (").append(added).append(added == 1 ? " line" : " lines").append(")</span></div>");
        html.append("<div style='font-family: monospace; font-size: 12px; border: 1px solid #ddd; max-height: 560px; overflow: auto; white-space: pre-wrap;'>");
        for (int index = 0; index < kinds.size(); index++)
        {
            if (shown[index] == false)
            {
                continue;
            }
            if (index == 0 || shown[index - 1] == false)
            {
                html.append("<div style='background: #d9edf7; color: #31708f; padding: 1px 6px;'>line ").append(Math.max(1, numbers.get(index)[0])).append(" / ").append(Math.max(1, numbers.get(index)[1])).append("</div>");
            }
            char kind = kinds.get(index);
            String style = kind == '-' ? "background: #f2dede; color: #a94442;" : kind == '+' ? "background: #dff0d8; color: #3c763d;" : "color: #333;";
            html.append("<div style='padding: 0 6px; ").append(style).append("'>").append(kind == ' ' ? "&nbsp;" : kind == '-' ? "\u2212" : "+").append(" ").append(escapeForDiff(lines.get(index))).append("</div>");
        }
        html.append("</div>");
        return html.toString();
    }
}
