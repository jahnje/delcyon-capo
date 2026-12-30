package com.delcyon.capo.webapp.widgets;

import java.io.ByteArrayInputStream;
import java.text.SimpleDateFormat;
import java.util.Date;

import com.delcyon.capo.compare.CompareService;
import com.delcyon.capo.integrity.IntegrityPolicy;
import com.delcyon.capo.integrity.ScanEntry;
import com.delcyon.capo.util.diff.Diff;
import com.delcyon.capo.util.diff.InputStreamTokenizer.TokenList;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * One path on two sides: their settings next to each other (differences marked; times and inodes shown, not
 * compared), then their text as a diff - or what there is of it. Compare's detail, and a group's.
 */
public class WEntryDiff extends WContainerWidget
{
    private static final String MUTED = "color: #6c757d;";
    private static final String PROBLEM = "color: #a94442;";

    /** leftName/rightName: the headers (Left (capo.client.3), GPU...); an entry null when it isn't there */
    public WEntryDiff(String leftName, ScanEntry left, byte[] leftContent, String rightName, ScanEntry right, byte[] rightContent)
    {
        this(leftName, left, leftContent, rightName, right, rightContent, true);
    }

    /** withSettings false: the contents only (a side that isn't a file anywhere - a library file - has no settings) */
    public WEntryDiff(String leftName, ScanEntry left, byte[] leftContent, String rightName, ScanEntry right, byte[] rightContent, boolean withSettings)
    {
        this(leftName, left, leftContent, rightName, right, rightContent, withSettings ? Part.both : Part.contents);
    }

    /** which of the two to show: a page with tabs shows each in its own */
    public enum Part
    {
        settings, contents, both
    }

    public WEntryDiff(String leftName, ScanEntry left, byte[] leftContent, String rightName, ScanEntry right, byte[] rightContent, Part part)
    {
        if (part != Part.contents)
        {
            if (part == Part.both)
            {
                addWidget(section("Settings"));
            }
            addWidget(settings(leftName, left, rightName, right));
        }
        if (part != Part.settings)
        {
            if (part == Part.both)
            {
                addWidget(section("Contents"));
            }
            addWidget(contents(leftName, left, leftContent, rightName, right, rightContent));
        }
    }

    private WTable settings(String leftName, ScanEntry left, String rightName, ScanEntry right)
    {
        WTable table = new WTable();
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px; margin-top: 4px;");
        String[] headers = { "", leftName, rightName };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; font-size: 12.5px; padding: 4px 6px; background: #e3eaf1; color: #0f1f2c; border-bottom: 2px solid #0b62a4; text-align: left;");
        }
        int row = 1;
        for (String attribute : IntegrityPolicy.ATTRIBUTES)
        {
            boolean compared = CompareService.COMPARED.contains(attribute) && left != null && right != null && left.attributes.contains(attribute) && right.attributes.contains(attribute);
            String leftValue = left == null ? "(not there)" : display(attribute, left.value(attribute), left.attributes.contains(attribute));
            String rightValue = right == null ? "(not there)" : display(attribute, right.value(attribute), right.attributes.contains(attribute));
            boolean differs = compared && leftValue.equals(rightValue) == false && (attribute.equals("sha256") == false || (left.sha256.isEmpty() == false && right.sha256.isEmpty() == false));
            String background = differs ? "#fcf8e3" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            String[] cells = { attribute, leftValue, rightValue };
            for (int column = 0; column < cells.length; column++)
            {
                table.getElementAt(row, column).addWidget(new WText(cells[column], TextFormat.Plain));
                table.getElementAt(row, column).setAttributeValue("style", "padding: 3px 6px; border-bottom: 1px solid #eee; background: " + background + "; word-break: break-all;" + (column == 0 ? " white-space: nowrap; font-weight: bold;" + (CompareService.COMPARED.contains(attribute) ? "" : " color: #999; font-weight: normal;") : ""));
            }
            row++;
        }
        return table;
    }

    private String display(String attribute, String value, boolean known)
    {
        if (known == false && value.isEmpty() || (known == false && (attribute.equals("mode") || attribute.equals("owner") || attribute.equals("group"))))
        {
            return "-";
        }
        if (attribute.equals("mtime") || attribute.equals("ctime"))
        {
            return value.equals("0") ? "-" : new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(Long.parseLong(value)));
        }
        if (attribute.equals("size"))
        {
            return String.format("%,d", Long.parseLong(value));
        }
        return value;
    }

    private WContainerWidget contents(String leftName, ScanEntry left, byte[] leftContent, String rightName, ScanEntry right, byte[] rightContent)
    {
        WContainerWidget contents = new WContainerWidget();
        boolean secret = (left != null && left.secret) || (right != null && right.secret);
        if (secret)
        {
            contents.addWidget(line("It's a secret on a side: never read, so there's no content to show.", MUTED));
            return contents;
        }
        if (leftContent != null && rightContent != null)
        {
            if (java.util.Arrays.equals(leftContent, rightContent))
            {
                contents.addWidget(line("The same on both sides.", MUTED));
                contents.addWidget(text(new String(leftContent, java.nio.charset.StandardCharsets.UTF_8), path(left, right)));
                return contents;
            }
            try
            {
                WDiffWidget diff = new WDiffWidget();
                diff.setHeaders(leftName, rightName);
                diff.setPath(path(left, right));
                diff.setDiff(new Diff(new ByteArrayInputStream(leftContent), new ByteArrayInputStream(rightContent), TokenList.NEW_LINE).getDifferences(), WDiffWidget.DiffFormat.CAPO);
                contents.addWidget(diff);
            }
            catch (Exception exception)
            {
                contents.addWidget(line("Couldn't compare them: " + exception.getMessage(), PROBLEM));
            }
        }
        else if (leftContent != null || rightContent != null)
        {
            contents.addWidget(line("Only " + (leftContent != null ? leftName : rightName) + "'s text was kept:", MUTED));
            contents.addWidget(text(new String(leftContent != null ? leftContent : rightContent, java.nio.charset.StandardCharsets.UTF_8), path(left, right)));
        }
        else if ((left != null && "file".equals(left.type)) || (right != null && "file".equals(right.type)))
        {
            contents.addWidget(line("No text to show (not text, over 256 KB, or not kept by this source).", MUTED));
        }
        return contents;
    }

    /** the path a side is, for its kind of file */
    private String path(ScanEntry left, ScanEntry right)
    {
        return left != null && left.path.isEmpty() == false ? left.path : right != null ? right.path : "";
    }

    /** a file's text, colored for its kind (js/capo-highlight.js) */
    private WText text(String content, String path)
    {
        WText text = new WText(content, TextFormat.Plain);
        text.setInline(false);
        text.addStyleClass("capo-text-pane");
        text.addStyleClass("capo-hl");
        text.setAttributeValue("data-ace-path", path == null ? "" : path);
        text.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; border: 1px solid #ddd; padding: 5px; margin-top: 4px;");
        return text;
    }

    private WText section(String title)
    {
        WText section = new WText(title, TextFormat.Plain);
        section.setInline(false);
        section.setAttributeValue("style", "font-weight: bold; margin-top: 14px; border-bottom: 1px solid #ddd;");
        return section;
    }

    private WText line(String content, String style)
    {
        WText line = new WText(content, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", style + " margin: 2px 0;");
        return line;
    }
}
