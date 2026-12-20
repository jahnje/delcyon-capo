package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the documentation's markdown into XHTML: headings (#, ##, ###), paragraphs, lists (- or *, nested by
 * indentation), fenced code blocks, `code`, **bold** and [links](...). Everything in the text is escaped; the only
 * markup is what this makes. A link to page:&lt;name&gt; or element:&lt;name&gt; becomes an anchor with a
 * data-doc attribute (the page follows those itself); http(s) links open in a new window; any other is left as text.
 */
public class MarkdownRenderer
{
    private static final Pattern HEADING = Pattern.compile("^(#{1,4})\\s+(.*)$");
    private static final Pattern ITEM = Pattern.compile("^(\\s*)[-*]\\s+(.*)$");
    private static final Pattern INLINE = Pattern.compile("`([^`]+)`|\\*\\*(.+?)\\*\\*|\\[([^\\]]+)\\]\\(([^)\\s]+)\\)");

    public String render(String markdown)
    {
        StringBuilder html = new StringBuilder();
        String[] lines = markdown.replace("\r", "").split("\n", -1);
        List<String> paragraph = new ArrayList<>();
        //the list items open: each one's indentation
        List<Integer> open = new ArrayList<>();
        for (int index = 0; index < lines.length; index++)
        {
            String line = lines[index];
            if (line.stripLeading().startsWith("```"))
            {
                flush(html, paragraph);
                closeLists(html, open, -1);
                StringBuilder code = new StringBuilder();
                for (index++; index < lines.length && lines[index].stripLeading().startsWith("```") == false; index++)
                {
                    code.append(lines[index]).append('\n');
                }
                html.append("<pre style=\"background: #f6f8fa; border: 1px solid #e1e4e8; border-radius: 4px; padding: 8px 10px; overflow-x: auto; font-size: 12px;\">").append(escape(code.toString())).append("</pre>");
                continue;
            }
            Matcher heading = HEADING.matcher(line);
            Matcher item = ITEM.matcher(line);
            if (line.isBlank())
            {
                flush(html, paragraph);
            }
            else if (heading.matches())
            {
                flush(html, paragraph);
                closeLists(html, open, -1);
                int level = heading.group(1).length();
                String style = level == 1 ? "font-size: 22px; margin: 0 0 10px 0;" : level == 2 ? "font-size: 17px; margin: 18px 0 6px 0;" : "font-size: 14px; margin: 14px 0 4px 0;";
                html.append("<h").append(level + 1).append(" style=\"").append(style).append("\">").append(inline(heading.group(2))).append("</h").append(level + 1).append(">");
            }
            else if (item.matches())
            {
                flush(html, paragraph);
                int indent = item.group(1).length();
                if (open.isEmpty() || indent > open.get(open.size() - 1))
                {
                    html.append("<ul style=\"margin: 4px 0 4px 0; padding-left: 22px;\">");
                    open.add(indent);
                }
                else
                {
                    closeLists(html, open, indent);
                    html.append("</li>");
                }
                html.append("<li style=\"margin: 2px 0;\">").append(inline(item.group(2)));
            }
            else if (open.isEmpty() == false && line.startsWith(" "))
            {
                //a list item's text going on
                html.append(' ').append(inline(line.strip()));
            }
            else
            {
                closeLists(html, open, -1);
                paragraph.add(line.strip());
            }
        }
        flush(html, paragraph);
        closeLists(html, open, -1);
        return html.toString();
    }

    /** closes the lists deeper than indent (all of them for -1) */
    private void closeLists(StringBuilder html, List<Integer> open, int indent)
    {
        while (open.isEmpty() == false && (indent < 0 || open.get(open.size() - 1) > indent))
        {
            html.append("</li></ul>");
            open.remove(open.size() - 1);
        }
    }

    private void flush(StringBuilder html, List<String> paragraph)
    {
        if (paragraph.isEmpty() == false)
        {
            html.append("<p style=\"margin: 6px 0 8px 0; line-height: 1.45;\">").append(inline(String.join(" ", paragraph))).append("</p>");
            paragraph.clear();
        }
    }

    private String inline(String text)
    {
        StringBuilder html = new StringBuilder();
        Matcher matcher = INLINE.matcher(text);
        int at = 0;
        while (matcher.find())
        {
            html.append(escape(text.substring(at, matcher.start())));
            if (matcher.group(1) != null)
            {
                html.append("<code style=\"background: #f0f2f4; padding: 0 3px; border-radius: 3px; font-size: 92%;\">").append(escape(matcher.group(1))).append("</code>");
            }
            else if (matcher.group(2) != null)
            {
                html.append("<b>").append(inline(matcher.group(2))).append("</b>");
            }
            else
            {
                html.append(link(matcher.group(3), matcher.group(4)));
            }
            at = matcher.end();
        }
        html.append(escape(text.substring(at)));
        return html.toString();
    }

    private String link(String text, String target)
    {
        if (target.matches("(page|element):[A-Za-z0-9._\\-]+") || target.matches("capo:/[A-Za-z0-9._\\-/]*"))
        {
            //capo:/tasks/processes.xml opens that place in the tree
            return "<a href=\"javascript:void(0)\" data-doc=\"" + escape(target) + "\">" + escape(text) + "</a>";
        }
        if (target.matches("https?://[^\"'<>\\s]+"))
        {
            return "<a href=\"" + escape(target) + "\" target=\"_blank\" rel=\"noopener\">" + escape(text) + "</a>";
        }
        return escape(text);
    }

    public String escape(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
