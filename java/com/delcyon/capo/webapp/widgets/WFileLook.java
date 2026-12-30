package com.delcyon.capo.webapp.widgets;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.elements.FileSearch;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.OnDemandService;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/**
 * Looking into a file of any size on a client, read-only: its tail (and Earlier, a stretch before what's shown), or a
 * search - the lines matching a regular expression, with context lines, as grep -n -C. For a directory, a search of
 * its files matching a glob (server.log*), newest first, .gz read through. Everything goes through the client, so its
 * policy decides what can be read.
 */
public class WFileLook extends WContainerWidget implements ClientNames
{
    /** how long it waits for the client (ms): a search of big logs takes a while */
    private static final long TIMEOUT = 120000;
    /** the most text one look brings back (bytes) */
    private static final long MOST = 1024 * 1024;

    private final String clientID;
    private final String path;
    private final WText said = new WText("", TextFormat.Plain);
    private final WText shown = new WText("", TextFormat.Plain);
    private final WContainerWidget more = new WContainerWidget();

    public WFileLook(String clientID, String path, boolean directory)
    {
        this.clientID = clientID;
        this.path = path;
        setMargin(6, Side.Top);
        setMargin(6, Side.Bottom);
        WContainerWidget bar = new WContainerWidget();
        if (directory == false)
        {
            WLineEdit kilobytes = new WLineEdit("64");
            kilobytes.setWidth(new WLength(60));
            kilobytes.setToolTip("How much of its end, in KB (at most " + (MOST / 1024) + ")");
            WPushButton tail = new WPushButton("Tail");
            tail.setToolTip("Its last KB (from a line's start) - for a log of any size");
            tail.clicked().addListener(this, () -> tail(kilobytes.getText()));
            bar.addWidget(tail);
            bar.addWidget(new WText(" its last ", TextFormat.Plain));
            bar.addWidget(kilobytes);
            bar.addWidget(new WText(" KB \u00a0\u00a0 or \u00a0", TextFormat.Plain));
        }
        WLineEdit pattern = new WLineEdit();
        pattern.setPlaceholderText("a regular expression, e.g. leader|ERROR");
        pattern.setWidth(new WLength(280));
        WLineEdit context = new WLineEdit("2");
        context.setWidth(new WLength(40));
        context.setToolTip("Lines shown before and after each match");
        WLineEdit files = new WLineEdit("*");
        files.setWidth(new WLength(120));
        files.setToolTip("Which of its files: a glob, e.g. server.log* (newest first; .gz read through)");
        WCheckBox ignoreCase = new WCheckBox("ignore case");
        ignoreCase.setMargin(6, Side.Left);
        WPushButton search = new WPushButton("Search");
        search.setMargin(6, Side.Left);
        search.setToolTip("The lines matching it" + (directory ? " in the files matching the glob" : "") + ", with line numbers and context (as grep -n -C); at most 500 matches or " + (MOST / 1024) + " KB");
        search.clicked().addListener(this, () -> search(pattern.getText(), context.getText(), directory ? files.getText() : "", ignoreCase.isChecked()));
        pattern.enterPressed().addListener(this, () -> search(pattern.getText(), context.getText(), directory ? files.getText() : "", ignoreCase.isChecked()));
        bar.addWidget(new WText(directory ? "Search its files " : "Search it for ", TextFormat.Plain));
        if (directory)
        {
            bar.addWidget(files);
            bar.addWidget(new WText(" for ", TextFormat.Plain));
        }
        bar.addWidget(pattern);
        bar.addWidget(new WText(" \u00b1 ", TextFormat.Plain));
        bar.addWidget(context);
        bar.addWidget(new WText(" lines", TextFormat.Plain));
        bar.addWidget(ignoreCase);
        bar.addWidget(search);
        addWidget(bar);
        said.setInline(false);
        said.setMargin(4, Side.Top);
        addWidget(said);
        more.setInline(false);
        addWidget(more);
        shown.setInline(false);
        shown.setHidden(true);
        shown.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; max-height: 500px; border: 1px solid #ddd; padding: 5px; margin-top: 5px;");
        shown.addStyleClass("capo-hl");
        shown.setAttributeValue("data-ace-path", path);
        addWidget(shown);
    }

    private OnDemandService onDemand()
    {
        return ((CapoServer) CapoApplication.getApplication()).getOnDemandService();
    }

    private void tail(String kilobytes)
    {
        long bytes;
        try
        {
            bytes = Math.max(1, Math.min(MOST, Long.parseLong(kilobytes.trim()) * 1024));
        }
        catch (NumberFormatException exception)
        {
            fail("Not a number of KB: " + kilobytes);
            return;
        }
        try
        {
            show(onDemand().tail(clientID, path, bytes, TIMEOUT), bytes);
        }
        catch (Exception exception)
        {
            fail("Couldn't read its tail: " + exception.getMessage());
        }
    }

    /** a part: where it is in the file, and Earlier for the stretch before it */
    private void show(FileSearch.Found found, long bytes)
    {
        long end = found.offset + found.text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        said.setText(path + ": bytes " + found.offset + " to " + end + " of " + found.size + (found.offset == 0 ? " (from its start)" : "") + (end >= found.size ? " (to its end)" : ""));
        said.setAttributeValue("style", "color: #333;");
        //its tail is the file's own text: colored for its kind (js/capo-highlight.js)
        shown.setAttributeValue("data-ace-mode", "");
        shown.setText(found.text.toString());
        shown.setHidden(false);
        shown.doJavaScript(shown.getJsRef() + ".scrollTop = " + shown.getJsRef() + ".scrollHeight;");
        more.clear();
        if (found.offset > 0)
        {
            long from = Math.max(0, found.offset - bytes);
            WPushButton earlier = new WPushButton("Earlier");
            earlier.setToolTip("The " + (found.offset - from) / 1024 + " KB before what's shown");
            earlier.clicked().addListener(this, () -> {
                try
                {
                    show(onDemand().part(clientID, path, from, found.offset - from, TIMEOUT), bytes);
                }
                catch (Exception exception)
                {
                    fail("Couldn't read it: " + exception.getMessage());
                }
            });
            more.addWidget(earlier);
        }
    }

    private void search(String pattern, String context, String files, boolean ignoreCase)
    {
        if (pattern.isBlank())
        {
            fail("Say what to look for");
            return;
        }
        int lines;
        try
        {
            lines = Math.max(0, Math.min(50, Integer.parseInt(context.trim().isEmpty() ? "0" : context.trim())));
        }
        catch (NumberFormatException exception)
        {
            fail("Not a number of lines: " + context);
            return;
        }
        more.clear();
        try
        {
            FileSearch.Found found = onDemand().search(clientID, path, files, pattern, ignoreCase, lines, 500, MOST, TIMEOUT);
            said.setText(found.matches + (found.matches == 1 ? " line matches" : " lines match") + " /" + pattern + "/" + (found.filesSearched > 1 ? " in " + found.filesSearched + " files" : "") + (found.truncated ? " - only the first shown (500 matches or " + (MOST / 1024) + " KB): narrow it" : "")
                    + (found.skipped.isEmpty() ? "" : "; skipped " + String.join("; ", found.skipped)));
            said.setAttributeValue("style", found.matches == 0 ? "color: #6c757d;" : "color: #333;");
            //grep -n's lines, numbered: left plain
            shown.setAttributeValue("data-ace-mode", "text");
            shown.setText(found.text.toString());
            shown.setHidden(found.matches == 0);
        }
        catch (java.util.regex.PatternSyntaxException exception)
        {
            fail("Not a regular expression: " + exception.getDescription());
        }
        catch (Exception exception)
        {
            fail("Couldn't search " + path + " on " + nameOf(clientID) + ": " + exception.getMessage());
        }
    }

    private void fail(String text)
    {
        said.setText(text);
        said.setAttributeValue("style", "color: #a94442;");
    }
}
