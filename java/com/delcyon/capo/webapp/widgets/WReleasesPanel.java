package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.ReleaseService;
import com.delcyon.capo.server.ReleaseService.Resolution;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * Client releases, on the /releases node: publish this server's build as a release, set the default release and which
 * release each tag gets, and see every client - its tags, pin, the release it should run (and why), the one it runs
 * and its last update.
 */
public class WReleasesPanel extends WContainerWidget implements QuietRefresh, com.delcyon.capo.security.Secured
{
    /** the default or a tag's release has been chosen and not saved: reading again leaves the choice */
    private boolean choosingDefault;
    private boolean choosingTagRelease;

    /** releases, assignments, or a client's update record changed: read again, leaving choices not saved yet */
    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        if (changes.touches("/releases", "/clients"))
        {
            load();
        }
    }

    private static final String NONE = "(none)";
    private final WContainerWidget defaultBox = new WContainerWidget();
    private final WText defaultText = new WText("", TextFormat.UnsafeXHTML);
    private final eu.webtoolkit.jwt.WCheckBox newestIsDefault = new eu.webtoolkit.jwt.WCheckBox("Each new release becomes the default");

    private final WText message = new WText();
    private final WTable releasesTable = new WTable();
    private final WLineEdit publishName = new WLineEdit();
    private final WComboBox defaultRelease = new WComboBox();
    private final WTable tagsTable = new WTable();
    private final WLineEdit newTag = new WLineEdit();
    private final WComboBox newTagRelease = new WComboBox();
    private final WTable clientsTable = new WTable();
    private final WPushButton updateAll = new WPushButton();
    /** publishing and choosing releases: shown to those who may manage releases */
    private WContainerWidget defaultBar;
    private WContainerWidget publishBar;
    private WContainerWidget tagBar;
    private final WResultLines results = new WResultLines();
    /** restarts sent, not answered yet: client to its future (the release it's moving to) */
    private final Map<String, java.util.concurrent.CompletableFuture<String>> restarting = new TreeMap<String, java.util.concurrent.CompletableFuture<String>>();
    /** clients told to update, and when: the table's read again until they're on it (or a few minutes have gone) */
    private final Map<String, Long> updating = new TreeMap<String, Long>();
    private final eu.webtoolkit.jwt.WTimer timer = new eu.webtoolkit.jwt.WTimer();
    private static final long WATCH_MILLIS = 5 * 60 * 1000;

    public WReleasesPanel()
    {
        setMargin(10);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-bottom: 10px;");
        addWidget(message);

        //the default release, at the top: what new and unpinned clients run, and setting it
        defaultBox.setAttributeValue("style", "border: 1px solid #bce8f1; background: #d9edf7; padding: 10px 12px; margin-bottom: 10px;");
        defaultText.setInline(false);
        defaultBox.addWidget(defaultText);
        defaultBar = new WContainerWidget();
        defaultBar.setAttributeValue("style", "display: flex; align-items: center; gap: 8px; margin-top: 6px; flex-wrap: wrap;");
        defaultBar.addWidget(new WText("Make the default"));
        defaultRelease.setAttributeValue("style", "width: auto; display: inline-block;");
        defaultBar.addWidget(defaultRelease);
        WPushButton defaultButton = new WPushButton("Set as default");
        defaultButton.addStyleClass("btn-primary");
        defaultButton.clicked().addListener(this, () -> saveAssignments(null, null));
        defaultBar.addWidget(defaultButton);
        newestIsDefault.setMargin(16, Side.Left);
        newestIsDefault.setToolTip("Publishing a release makes it the default - while capo's being worked on, so new installs and unpinned clients get the newest");
        newestIsDefault.checked().addListener(this, () -> setNewestIsDefault(true));
        newestIsDefault.unChecked().addListener(this, () -> setNewestIsDefault(false));
        defaultBar.addWidget(newestIsDefault);
        defaultBox.addWidget(defaultBar);
        addWidget(defaultBox);

        addWidget(heading("Releases"));
        releasesTable.addStyleClass("table table-condensed");
        releasesTable.setHeaderCount(1);
        addWidget(releasesTable);
        publishBar = new WContainerWidget();
        publishBar.addWidget(new WText("Publish this server's build as release "));
        publishBar.addWidget(publishName);
        WPushButton publishButton = new WPushButton("Publish");
        publishButton.setMargin(5, Side.Left);
        publishButton.clicked().addListener(this, this::publish);
        publishBar.addWidget(publishButton);
        addWidget(publishBar);

        defaultRelease.changed().addListener(this, () -> choosingDefault = true);
        newTagRelease.changed().addListener(this, () -> choosingTagRelease = true);
        addWidget(heading("Which release clients run"));
        addWidget(new WText("By tag (a client's pin beats these; these beat the default):"));
        tagsTable.addStyleClass("table table-condensed");
        tagsTable.setHeaderCount(1);
        addWidget(tagsTable);
        tagBar = new WContainerWidget();
        tagBar.addWidget(new WText("Tag "));
        tagBar.addWidget(newTag);
        tagBar.addWidget(new WText(" gets release "));
        tagBar.addWidget(newTagRelease);
        WPushButton assignButton = new WPushButton("Assign");
        assignButton.setMargin(5, Side.Left);
        assignButton.clicked().addListener(this, () -> saveAssignments(newTag.getText().trim(), newTagRelease.getCurrentText().toString()));
        tagBar.addWidget(assignButton);
        addWidget(tagBar);

        addWidget(heading("Clients"));
        updateAll.setToolTip("Restarts each client that isn't on the release it should run; it checks its release as it starts and switches to it");
        updateAll.clicked().addListener(this, this::updateAllNow);
        addWidget(updateAll);
        addWidget(results);
        timer.setInterval(java.time.Duration.ofSeconds(1));
        timer.timeout().addListener(this, this::tick);
        clientsTable.addStyleClass("table table-condensed");
        clientsTable.setHeaderCount(1);
        addWidget(clientsTable);
    }

    private WText heading(String text)
    {
        WText heading = new WText(text);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; font-size: 120%; margin-top: 15px; margin-bottom: 5px;");
        return heading;
    }

    private ReleaseService releaseService()
    {
        return ((CapoServer) CapoApplication.getApplication()).getReleaseService();
    }

    /** reads everything again */
    public void load()
    {
        try
        {
            ReleaseService releaseService = releaseService();
            boolean manages = security().actorMay(com.delcyon.capo.security.Permission.MANAGE_RELEASES, null);
            defaultBar.setHidden(manages == false);
            publishBar.setHidden(manages == false);
            tagBar.setHidden(manages == false);
            //newest first, by version number (0.1.18.10 after 0.1.18.9); a name that isn't one last
            List<String> releases = new java.util.ArrayList<String>(releaseService.listReleases());
            releases.sort((one, other) -> compareVersions(other, one));
            String current = releaseService.getDefaultRelease();
            String newest = releases.stream().filter(release -> release.matches("[0-9.]+")).findFirst().orElse("");
            List<String> following = new java.util.ArrayList<String>();
            for (String clientID : releaseService.listVisibleClients())
            {
                if ("default".equals(releaseService.resolve(clientID).reason))
                {
                    String hostname = releaseService.getHostname(clientID);
                    following.add(hostname.isEmpty() ? clientID : hostname + " (" + clientID + ")");
                }
            }
            defaultText.setText("<span style='font-size: 120%;'>Default release: <b>" + (current.isEmpty() ? "none" : escape(current)) + "</b></span>"
                    + (current.isEmpty() ? "" : current.equals(newest) ? " <span style='color: #3c763d;'>(the newest)</span>" : " <span style='color: #8a6d3b; font-weight: bold;'>(not the newest: " + escape(newest) + " is)</span>")
                    + "<div style='margin-top: 4px;'>New installs get it" + (following.isEmpty() ? "; no client follows it now (each has a pin or a tag release)." : ", and so do the clients with no pin or tag release: " + escape(String.join(", ", following)) + ".") + "</div>");
            newestIsDefault.setChecked(releaseService.isNewestTheDefault());
            releasesTable.clear();
            header(releasesTable, "Release", "Published", "Capo build", "Jars", "");
            int row = 1;
            for (String release : releases)
            {
                Element manifest = releaseService.getManifest(release);
                cell(releasesTable, row, 0, release);
                cell(releasesTable, row, 1, when(manifest.getAttribute("published")));
                cell(releasesTable, row, 2, manifest.getAttribute("capoVersion"));
                cell(releasesTable, row, 3, manifest.getElementsByTagName("file").getLength() + "");
                if (release.equals(current))
                {
                    WText badge = new WText("default");
                    badge.setAttributeValue("style", "background: #31708f; color: #fff; padding: 1px 8px; border-radius: 8px; font-size: 12px;");
                    releasesTable.getElementAt(row, 4).addWidget(badge);
                    releasesTable.getRowAt(row).setStyleClass("info");
                }
                else if (manages)
                {
                    WText make = new WText("make default");
                    make.setAttributeValue("style", "cursor: pointer; color: #337ab7; text-decoration: underline; font-size: 12px;");
                    make.clicked().addListener(this, () -> {
                        choosingDefault = true;
                        fill(defaultRelease, releases, release);
                        saveAssignments(null, null);
                    });
                    releasesTable.getElementAt(row, 4).addWidget(make);
                }
                row++;
            }
            if (publishName.getText().isEmpty())
            {
                publishName.setText(CapoApplication.getApplication().getVersion());
            }

            fill(defaultRelease, releases, choosingDefault ? defaultRelease.getCurrentText().toString() : releaseService.getDefaultRelease());
            fill(newTagRelease, releases, choosingTagRelease ? newTagRelease.getCurrentText().toString() : null);
            tagsTable.clear();
            header(tagsTable, "Tag", "Release", "");
            row = 1;
            for (Map.Entry<String, String> tagRelease : releaseService.getTagReleases().entrySet())
            {
                cell(tagsTable, row, 0, tagRelease.getKey());
                cell(tagsTable, row, 1, tagRelease.getValue());
                WPushButton remove = new WPushButton("Remove");
                remove.setHidden(manages == false);
                String tag = tagRelease.getKey();
                remove.clicked().addListener(this, () -> saveAssignments(tag, null));
                tagsTable.getElementAt(row, 2).addWidget(remove);
                row++;
            }

            clientsTable.clear();
            header(clientsTable, "Client", "Tags", "Pinned", "Should run", "Running", "Last update", "");
            row = 1;
            int behind = 0;
            for (String clientID : releaseService.listVisibleClients())
            {
                String release = releaseService.behind(clientID);
                if (release != null && restarting.containsKey(clientID) == false && security().actorMay(com.delcyon.capo.security.Permission.MANAGE_CLIENT_RELEASE, clientID))
                {
                    behind++;
                    WPushButton now = new WPushButton("Update now");
                    now.setToolTip("Restart " + clientID + " so it switches to " + release + " now, not at its next check-in");
                    now.clicked().addListener(this, () -> updateNow(List.of(clientID)));
                    clientsTable.getElementAt(row, 6).addWidget(now);
                }
                else if (restarting.containsKey(clientID) || updating.containsKey(clientID) && release != null)
                {
                    cell(clientsTable, row, 6, "updating...");
                }
                Resolution resolution = releaseService.resolve(clientID);
                Element update = releaseService.getLastUpdate(clientID);
                cell(clientsTable, row, 0, clientID);
                cell(clientsTable, row, 1, String.join(", ", releaseService.getTags(clientID)));
                cell(clientsTable, row, 2, releaseService.getPinnedRelease(clientID));
                cell(clientsTable, row, 3, resolution.toString());
                cell(clientsTable, row, 4, update == null ? "" : update.getAttribute("running").isEmpty() ? "(none)" : update.getAttribute("running"));
                cell(clientsTable, row, 5, update == null ? "" : when(update.getAttribute("time")) + " - " + update.getAttribute("result"));
                row++;
            }
            updateAll.setText("Update all now (" + behind + " behind)");
            updateAll.setDisabled(behind == 0);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load releases", exception);
            message.setText("Couldn't load releases: " + exception.getMessage());
        }
    }

    private void updateAllNow()
    {
        try
        {
            List<String> behind = new java.util.ArrayList<String>();
            for (String clientID : releaseService().listVisibleClients())
            {
                if (releaseService().behind(clientID) != null && restarting.containsKey(clientID) == false && security().actorMay(com.delcyon.capo.security.Permission.MANAGE_CLIENT_RELEASE, clientID))
                {
                    behind.add(clientID);
                }
            }
            updateNow(behind);
        }
        catch (Exception exception)
        {
            message.setText("Couldn't: " + exception.getMessage());
        }
    }

    /** restarts the clients (each in the background, at once) so they switch to their release now */
    private void updateNow(List<String> clientIDs)
    {
        results.clearLines();
        com.delcyon.capo.server.OnDemandService onDemand = ((CapoServer) CapoApplication.getApplication()).getOnDemandService();
        for (String clientID : clientIDs)
        {
            restarting.put(clientID, java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try
                {
                    return releaseService().updateNow(clientID, onDemand);
                }
                catch (Exception exception)
                {
                    throw new java.util.concurrent.CompletionException(exception);
                }
            }, security().carrying()));
        }
        timer.start();
        load();
    }

    /** the restarts' answers as lines; the table read again every few seconds until they've switched */
    private void tick()
    {
        boolean changed = false;
        for (java.util.Iterator<Map.Entry<String, java.util.concurrent.CompletableFuture<String>>> each = restarting.entrySet().iterator(); each.hasNext();)
        {
            Map.Entry<String, java.util.concurrent.CompletableFuture<String>> entry = each.next();
            if (entry.getValue().isDone() == false)
            {
                continue;
            }
            try
            {
                results.add(true, entry.getKey(), "restarting onto " + entry.getValue().join(), null);
                updating.put(entry.getKey(), System.currentTimeMillis());
            }
            catch (Exception exception)
            {
                Throwable cause = exception.getCause() == null ? exception : exception.getCause();
                results.add(false, entry.getKey(), "couldn't restart", cause.getMessage() == null ? cause.toString() : cause.getMessage());
            }
            each.remove();
            changed = true;
        }
        long now = System.currentTimeMillis();
        try
        {
            for (java.util.Iterator<Map.Entry<String, Long>> each = updating.entrySet().iterator(); each.hasNext();)
            {
                Map.Entry<String, Long> entry = each.next();
                if (releaseService().behind(entry.getKey()) == null)
                {
                    results.add(true, entry.getKey(), "on its release now", null);
                    each.remove();
                    changed = true;
                }
                else if (now - entry.getValue() > WATCH_MILLIS)
                {
                    results.add(false, entry.getKey(), "hasn't switched yet", "Not on its release " + WATCH_MILLIS / 60000 + " minutes after its restart - see its Last update");
                    each.remove();
                    changed = true;
                }
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't check the clients' releases", exception);
        }
        if (changed || now / 1000 % 5 == 0)
        {
            load();
        }
        if (restarting.isEmpty() && updating.isEmpty())
        {
            timer.stop();
        }
    }

    private void publish()
    {
        String name = publishName.getText().trim();
        try
        {
            releaseService().publish(name);
            message.setText("Published release " + name);
            publishName.setText("");
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't publish release " + name, exception);
            message.setText("Couldn't publish " + name + ": " + exception.getMessage());
        }
        load();
    }

    /**
     * Saves the default release and the tag assignments; a tag with a release is assigned it, a tag with null is
     * removed, and no tag leaves them as they are.
     */
    private void saveAssignments(String tag, String release)
    {
        try
        {
            Map<String, String> tagReleases = new TreeMap<String, String>(releaseService().getTagReleases());
            if (tag != null && tag.isEmpty() == false)
            {
                if (release == null || NONE.equals(release))
                {
                    tagReleases.remove(tag);
                }
                else
                {
                    tagReleases.put(tag, release);
                }
            }
            String defaultName = defaultRelease.getCurrentText().toString();
            releaseService().setAssignments(NONE.equals(defaultName) ? "" : defaultName, tagReleases);
            message.setText("Saved. Clients pick it up at their next check-in.");
            choosingDefault = false;
            choosingTagRelease = false;
            newTag.setText("");
        }
        catch (Exception exception)
        {
            message.setText("Couldn't save: " + exception.getMessage());
        }
        load();
    }

    /** each new release made the default when it's published, or not */
    private void setNewestIsDefault(boolean on)
    {
        try
        {
            releaseService().setNewestTheDefault(on);
            message.setText(on ? "Each new release becomes the default when it's published." : "Publishing a release leaves the default as it is.");
        }
        catch (Exception exception)
        {
            message.setText("Couldn't save it: " + exception.getMessage());
        }
    }

    /** 0.1.18.10 after 0.1.18.9; a name that isn't a version before every version */
    private int compareVersions(String one, String other)
    {
        boolean oneIs = one.matches("[0-9]+(\\.[0-9]+)*");
        boolean otherIs = other.matches("[0-9]+(\\.[0-9]+)*");
        if (oneIs != otherIs)
        {
            return oneIs ? 1 : -1;
        }
        if (oneIs == false)
        {
            return one.compareTo(other);
        }
        String[] oneParts = one.split("\\.");
        String[] otherParts = other.split("\\.");
        for (int index = 0; index < Math.max(oneParts.length, otherParts.length); index++)
        {
            long a = index < oneParts.length ? Long.parseLong(oneParts[index]) : 0;
            long b = index < otherParts.length ? Long.parseLong(otherParts[index]) : 0;
            if (a != b)
            {
                return Long.compare(a, b);
            }
        }
        return 0;
    }

    private String escape(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void fill(WComboBox comboBox, List<String> releases, String selected)
    {
        comboBox.clear();
        comboBox.addItem(NONE);
        for (String release : releases)
        {
            comboBox.addItem(release);
        }
        comboBox.setCurrentIndex(selected == null || selected.isEmpty() ? 0 : Math.max(0, releases.indexOf(selected) + 1));
    }

    private void header(WTable table, String... titles)
    {
        for (int column = 0; column < titles.length; column++)
        {
            cell(table, 0, column, titles[column]);
        }
    }

    private void cell(WTable table, int row, int column, String text)
    {
        table.getElementAt(row, column).addWidget(new WText(text == null ? "" : text, TextFormat.Plain));
    }

    private String when(String milliseconds)
    {
        try
        {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(Long.parseLong(milliseconds)));
        }
        catch (NumberFormatException numberFormatException)
        {
            return "";
        }
    }
}
