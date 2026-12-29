package com.delcyon.capo.webapp.widgets;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.function.Consumer;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.elements.FileSearch;
import com.delcyon.capo.resources.ServicesService;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * What happened on a client around a time, read-only: the whole journal's warnings and worse then, and the log files
 * written then (newest first), each opened in the file browser to tail or search. For "it broke at 05:36 - why?".
 */
public class WAroundTime extends WContainerWidget implements ClientNames, NavLinks
{
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    /** how long it waits for the client (ms) */
    private static final long TIMEOUT = 120000;

    private final String clientID;
    private final Consumer<String> open;
    private final WContainerWidget found = new WContainerWidget();

    /** open: shows a file in the file browser */
    public WAroundTime(String clientID, Consumer<String> open)
    {
        this.clientID = clientID;
        this.open = open;
        WLineEdit when = new WLineEdit(LocalDateTime.now().minusHours(1).format(WHEN));
        when.setWidth(new WLength(140));
        when.setToolTip("yyyy-mm-dd hh:mm, the server's time zone (" + ZoneId.systemDefault() + ")");
        WLineEdit minutes = new WLineEdit("15");
        minutes.setWidth(new WLength(50));
        WLineEdit directory = new WLineEdit("/var/log");
        directory.setWidth(new WLength(160));
        directory.setToolTip("Where its logs are: the files under it (4 levels down) written then are listed");
        WPushButton look = new WPushButton("Look");
        look.setMargin(6, Side.Left);
        addWidget(new WText("Around ", TextFormat.Plain));
        addWidget(when);
        addWidget(new WText(" \u00b1 ", TextFormat.Plain));
        addWidget(minutes);
        addWidget(new WText(" minutes: the journal's warnings and worse, and the files under ", TextFormat.Plain));
        addWidget(directory);
        addWidget(new WText(" written then or since", TextFormat.Plain));
        addWidget(look);
        found.setMargin(6, Side.Top);
        addWidget(found);
        look.clicked().addListener(this, () -> look(when.getText(), minutes.getText(), directory.getText()));
    }

    private void look(String when, String minutes, String directory)
    {
        found.clear();
        LocalDateTime time;
        long around;
        try
        {
            time = LocalDateTime.parse(when.trim(), WHEN);
            around = Math.max(1, Math.min(24 * 60, Long.parseLong(minutes.trim())));
        }
        catch (DateTimeParseException | NumberFormatException exception)
        {
            found.addWidget(say("Write it as yyyy-mm-dd hh:mm, and minutes as a number", "#a94442"));
            return;
        }
        long from = time.minusMinutes(around).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        long to = time.plusMinutes(around).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        CapoServer server = (CapoServer) CapoApplication.getApplication();
        //the journal, as instants: the same moment whatever the client's zone
        WText heading = say("The journal, warnings and worse, " + time.minusMinutes(around).format(WHEN) + " to " + time.plusMinutes(around).format(WHEN), "#333");
        heading.setAttributeValue("style", "font-weight: bold;");
        found.addWidget(heading);
        try
        {
            ServicesService.Result journal = server.getServicesService().journal(clientID, "*", "@" + from / 1000, "@" + to / 1000, 1000, "", "warning");
            found.addWidget(box(journal.output.isBlank() || journal.output.contains("-- No entries --") ? "(none)" : journal.output));
        }
        catch (Exception exception)
        {
            found.addWidget(say("Couldn't read its journal: " + exception.getMessage(), "#a94442"));
        }
        WText files = say("Files under " + directory + " written then or since (newest first) - open one to tail or search it", "#333");
        files.setAttributeValue("style", "font-weight: bold; margin-top: 8px;");
        found.addWidget(files);
        try
        {
            FileSearch.Found changed = server.getOnDemandService().changed(clientID, directory.trim(), from, to, 4, 200, TIMEOUT);
            if (changed.matches == 0)
            {
                found.addWidget(say("(none)", "#6c757d"));
            }
            WContainerWidget tableBox = new WContainerWidget();
            tableBox.setAttributeValue("style", "max-height: 300px; overflow: auto;");
            WTable table = new WTable();
            int row = 0;
            for (String line : changed.text.toString().split("\n"))
            {
                String[] fields = line.split("\t", 3);
                if (fields.length < 3)
                {
                    continue;
                }
                table.getElementAt(row, 0).addWidget(new WText(fields[0].replace('T', ' '), TextFormat.Plain));
                table.getElementAt(row, 1).addWidget(new WText(fields[1], TextFormat.Plain));
                String path = fields[2];
                table.getElementAt(row, 2).addWidget(navLink(path, "Open " + path + " - tail or search it", () -> open.accept(path)));
                for (int column = 0; column < 3; column++)
                {
                    table.getElementAt(row, column).setAttributeValue("style", "padding: 2px 10px 2px 0;");
                }
                row++;
            }
            tableBox.addWidget(table);
            found.addWidget(tableBox);
            if (changed.truncated)
            {
                found.addWidget(say("Only the newest 200 of " + changed.matches + " shown: narrow the time or the directory", "#8a6d3b"));
            }
            if (changed.skipped.isEmpty() == false)
            {
                found.addWidget(say("Left out: " + String.join("; ", changed.skipped), "#6c757d"));
            }
        }
        catch (Exception exception)
        {
            found.addWidget(say("Couldn't list them: " + exception.getMessage(), "#a94442"));
        }
    }

    private WText say(String text, String color)
    {
        WText said = new WText(text, TextFormat.Plain);
        said.setInline(false);
        said.setAttributeValue("style", "color: " + color + ";");
        return said;
    }

    private WText box(String text)
    {
        WText shown = new WText(text, TextFormat.Plain);
        shown.setInline(false);
        shown.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; max-height: 300px; border: 1px solid #ddd; padding: 5px; margin-top: 4px;");
        return shown;
    }
}
