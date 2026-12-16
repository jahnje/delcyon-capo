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
public class WReleasesPanel extends WContainerWidget
{
    private static final String NONE = "(none)";

    private final WText message = new WText();
    private final WTable releasesTable = new WTable();
    private final WLineEdit publishName = new WLineEdit();
    private final WComboBox defaultRelease = new WComboBox();
    private final WTable tagsTable = new WTable();
    private final WLineEdit newTag = new WLineEdit();
    private final WComboBox newTagRelease = new WComboBox();
    private final WTable clientsTable = new WTable();

    public WReleasesPanel()
    {
        setMargin(10);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-bottom: 10px;");
        addWidget(message);

        addWidget(heading("Releases"));
        releasesTable.addStyleClass("table table-condensed");
        releasesTable.setHeaderCount(1);
        addWidget(releasesTable);
        WContainerWidget publishBar = new WContainerWidget();
        publishBar.addWidget(new WText("Publish this server's build as release "));
        publishBar.addWidget(publishName);
        WPushButton publishButton = new WPushButton("Publish");
        publishButton.setMargin(5, Side.Left);
        publishButton.clicked().addListener(this, this::publish);
        publishBar.addWidget(publishButton);
        addWidget(publishBar);

        addWidget(heading("Which release clients run"));
        WContainerWidget defaultBar = new WContainerWidget();
        defaultBar.addWidget(new WText("Default release (clients with no pin and no tag release): "));
        defaultBar.addWidget(defaultRelease);
        WPushButton defaultButton = new WPushButton("Save");
        defaultButton.setMargin(5, Side.Left);
        defaultButton.clicked().addListener(this, () -> saveAssignments(null, null));
        defaultBar.addWidget(defaultButton);
        addWidget(defaultBar);
        addWidget(new WText("By tag (a client's pin beats these; these beat the default):"));
        tagsTable.addStyleClass("table table-condensed");
        tagsTable.setHeaderCount(1);
        addWidget(tagsTable);
        WContainerWidget tagBar = new WContainerWidget();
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
            List<String> releases = releaseService.listReleases();
            releasesTable.clear();
            header(releasesTable, "Release", "Published", "Capo build", "Jars");
            int row = 1;
            for (String release : releases)
            {
                Element manifest = releaseService.getManifest(release);
                cell(releasesTable, row, 0, release);
                cell(releasesTable, row, 1, when(manifest.getAttribute("published")));
                cell(releasesTable, row, 2, manifest.getAttribute("capoVersion"));
                cell(releasesTable, row, 3, manifest.getElementsByTagName("file").getLength() + "");
                row++;
            }
            if (publishName.getText().isEmpty())
            {
                publishName.setText(CapoApplication.getApplication().getVersion());
            }

            fill(defaultRelease, releases, releaseService.getDefaultRelease());
            fill(newTagRelease, releases, null);
            tagsTable.clear();
            header(tagsTable, "Tag", "Release", "");
            row = 1;
            for (Map.Entry<String, String> tagRelease : releaseService.getTagReleases().entrySet())
            {
                cell(tagsTable, row, 0, tagRelease.getKey());
                cell(tagsTable, row, 1, tagRelease.getValue());
                WPushButton remove = new WPushButton("Remove");
                String tag = tagRelease.getKey();
                remove.clicked().addListener(this, () -> saveAssignments(tag, null));
                tagsTable.getElementAt(row, 2).addWidget(remove);
                row++;
            }

            clientsTable.clear();
            header(clientsTable, "Client", "Tags", "Pinned", "Should run", "Running", "Last update");
            row = 1;
            for (String clientID : releaseService.listClients())
            {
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
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load releases", exception);
            message.setText("Couldn't load releases: " + exception.getMessage());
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
            newTag.setText("");
        }
        catch (Exception exception)
        {
            message.setText("Couldn't save: " + exception.getMessage());
        }
        load();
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
