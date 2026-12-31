package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.integrity.IntegrityPolicyService.Target;
import com.delcyon.capo.integrity.IntegrityService.Filesystem;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * A client's Integrity tab > Filesystems: what's mounted on it, each with a Watched box - whether a rule above it walks
 * into it. A network filesystem (NFS, CIFS...) isn't by default, a local one is; ticking or unticking says otherwise in
 * the client's own modification (or a tag's), and Default takes that back. A path inside one can still be watched on
 * its own (Watch a path). Scans and Compare's look at the machine now both go by it.
 */
public class WFilesystemsPanel extends WContainerWidget implements HeadedTables, NavLinks, ClientNames
{
    private String clientID;
    private final WText message = new WText("", TextFormat.Plain);
    private final WPushButton read = new WPushButton("Read what's mounted");
    private final WComboBox saveTo = new WComboBox();
    private final WContainerWidget tableBox = new WContainerWidget();
    private final WLineEdit watchPath = new WLineEdit();
    private final WComboBox criteria = new WComboBox();
    private final WPushButton watch = new WPushButton("Watch it");
    private final BusyButtons busy = new BusyButtons(this::notice);
    private List<Filesystem> filesystems = List.of();

    public WFilesystemsPanel()
    {
        setMargin(8, Side.Top);
        WText about = new WText("What's mounted on it, and whether a rule above each walks into it. A filesystem on another machine (NFS, CIFS, GlusterFS...) isn't, unless it's ticked; a local one is, unless it's unticked. A rule that starts inside a filesystem watches what it starts at whatever the box says - unless the box was unticked on purpose. Compare's look at the machine now goes by the same. Reading what's mounted runs the read-only mounts task.", TextFormat.Plain);
        about.setInline(false);
        about.setMargin(6, Side.Bottom);
        addWidget(about);
        WContainerWidget bar = new WContainerWidget();
        read.addStyleClass("btn-primary");
        read.clicked().addListener(this, this::load);
        bar.addWidget(read);
        WText to = new WText(" Changes go to ", TextFormat.Plain);
        to.setMargin(10, Side.Left);
        bar.addWidget(to);
        saveTo.setToolTip("Whose modification a change is saved in: this client's own, or a tag's (every client with it)");
        bar.addWidget(saveTo);
        addWidget(bar);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin: 6px 0; white-space: pre-wrap;");
        addWidget(message);
        tableBox.setAttributeValue("style", "max-height: 480px; overflow: auto; border: 1px solid #ddd;");
        tableBox.setHidden(true);
        addWidget(tableBox);
        WText watchHeading = new WText("Watch a path on its own - a directory or file inside a filesystem that isn't watched", TextFormat.Plain);
        watchHeading.setInline(false);
        watchHeading.setAttributeValue("style", "font-weight: bold; margin-top: 12px;");
        addWidget(watchHeading);
        WContainerWidget watchRow = new WContainerWidget();
        watchRow.setMargin(4, Side.Top);
        watchPath.setPlaceholderText("/documents_nfs/config");
        watchPath.setWidth(new eu.webtoolkit.jwt.WLength(360));
        watchRow.addWidget(watchPath);
        for (String each : List.of("Content", "ReadOnly", "Dynamic", "Growing", "Existence"))
        {
            criteria.addItem(each);
        }
        criteria.setMargin(6, Side.Left);
        criteria.setToolTip("What's compared: Content (and its text), ReadOnly (never changes), Dynamic (permissions only), Growing (a log), Existence");
        watchRow.addWidget(criteria);
        watch.setMargin(6, Side.Left);
        watch.setToolTip("A rule starting at the path, in the chosen modification, and what's there now as its baseline (it has to be tracked)");
        watch.clicked().addListener(this, this::watchPath);
        watchRow.addWidget(watch);
        addWidget(watchRow);
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
    }

    private String actor()
    {
        return ((com.delcyon.capo.webapp.servlets.CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).actor("web");
    }

    private void notice(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin: 6px 0; white-space: pre-wrap;");
    }

    private void problem(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin: 6px 0; white-space: pre-wrap; color: #a94442;");
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID))
        {
            return;
        }
        this.clientID = clientID;
        filesystems = List.of();
        tableBox.clear();
        tableBox.setHidden(true);
        message.setText("");
        saveTo.clear();
        saveTo.addItem("this client's own policy");
        try
        {
            for (String tag : server().getReleaseService().getTags(clientID))
            {
                saveTo.addItem("tag " + tag);
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't list " + clientID + "'s tags", exception);
        }
    }

    /** reads what's mounted, in the background */
    public void load()
    {
        if (clientID == null || busy.isBusy())
        {
            return;
        }
        String client = clientID;
        String by = actor();
        busy.run(read, "Reading", () -> server().getIntegrityService().filesystems(client, by), (List<Filesystem> found) -> {
            filesystems = found;
            message.setText("");
            showTable();
        }, exception -> problem("Couldn't read what's mounted: " + exception.getMessage()));
    }

    private void showTable()
    {
        tableBox.clear();
        tableBox.setHidden(false);
        WTable table = headed();
        table.addStyleClass("table table-condensed");
        String[] headers = { "Watched", "Mount point", "Kind", "Type", "From", "Said", "Rules" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        int row = 1;
        for (Filesystem filesystem : filesystems)
        {
            WCheckBox watched = new WCheckBox();
            watched.setChecked(filesystem.watched());
            watched.setToolTip(filesystem.watched() ? "Walked into from a rule above it - untick to leave it out" : "Not walked into from a rule above it - tick to watch all of it");
            watched.changed().addListener(this, () -> set(filesystem, watched.isChecked()));
            if (filesystem.path().equals("/"))
            {
                watched.setDisabled(true);
                watched.setToolTip("/ is where rules start, not a filesystem one walks into");
            }
            table.getElementAt(row, 0).addWidget(watched);
            table.getElementAt(row, 1).addWidget(new WText(filesystem.path(), TextFormat.Plain));
            WText kind = new WText(filesystem.network() ? "network" : "local", TextFormat.Plain);
            kind.setAttributeValue("style", filesystem.network() ? "color: #31708f; font-weight: bold;" : "");
            table.getElementAt(row, 2).addWidget(kind);
            table.getElementAt(row, 3).addWidget(new WText(filesystem.type(), TextFormat.Plain));
            table.getElementAt(row, 4).addWidget(new WText(filesystem.source(), TextFormat.Plain));
            WContainerWidget said = new WContainerWidget();
            if (filesystem.said() == null)
            {
                said.addWidget(new WText("its kind's default", TextFormat.Plain));
            }
            else
            {
                WText who = new WText((filesystem.said() ? "watch" : "leave out") + " (" + filesystem.from() + ") ", TextFormat.Plain);
                said.addWidget(who);
                said.addWidget(navLink("default", "Take back what's said here, leaving it to its kind (" + (filesystem.network() ? "not watched" : "watched") + ")", () -> set(filesystem, null)));
            }
            table.getElementAt(row, 5).addWidget(said);
            List<String> rules = new ArrayList<String>(filesystem.rulesInside());
            String rulesText = rules.isEmpty() ? (filesystem.reached() ? "" : "no rule reaches it") : "inside: " + String.join(", ", rules);
            WText rulesCell = new WText(rulesText, TextFormat.Plain);
            rulesCell.setAttributeValue("style", "color: #6c757d; font-size: 12px;");
            table.getElementAt(row, 6).addWidget(rulesCell);
            row++;
        }
        tableBox.addWidget(table);
    }

    /** the modification the bar names: this client's, or a tag's */
    private Target target()
    {
        return saveTo.getCurrentIndex() <= 0 ? Target.client : Target.tag;
    }

    private String targetName()
    {
        return saveTo.getCurrentIndex() <= 0 ? clientID : saveTo.getCurrentText().getValue().substring("tag ".length());
    }

    private void set(Filesystem filesystem, Boolean watch)
    {
        try
        {
            server().getIntegrityPolicyService().setFilesystem(target(), targetName(), filesystem.path(), watch);
            String said = watch == null ? filesystem.path() + " left to its kind" : filesystem.path() + (watch ? " watched" : " not watched");
            notice(said + (target() == Target.client ? " on " + nameOf(clientID) : " for " + targetName()) + ". The next scan goes by it.");
            filesystems = server().getIntegrityService().filesystems(clientID, actor());
            showTable();
        }
        catch (Exception exception)
        {
            problem("Couldn't change it: " + exception.getMessage());
            showTable();
        }
    }

    private void watchPath()
    {
        String path = watchPath.getText().trim();
        if (path.startsWith("/") == false)
        {
            problem("Give an absolute path to watch");
            return;
        }
        String client = clientID;
        Target target = target();
        String name = targetName();
        String chosen = criteria.getCurrentText().getValue();
        busy.run(watch, "Watching", () -> server().getIntegrityService().watchAndBaseline(client, path, chosen, target, name), (String result) -> {
            notice(result);
            watchPath.setText("");
            if (filesystems.isEmpty() == false)
            {
                load();
            }
        }, exception -> problem("Couldn't watch it: " + exception.getMessage()));
    }
}
