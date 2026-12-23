package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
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
 * One client's release, on its node: its tags and pin (editable), the release it should run and why, the one it's
 * running, and its last update.
 */
public class WClientReleasePanel extends WContainerWidget implements ClientNames, QuietRefresh
{
    /** someone has changed the tags, the clean tick or the pin and not saved: reading again leaves them be */
    private boolean editing;

    /** its release, update record or tags changed: read again, leaving what's being edited */
    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        if (clientID != null && (changes.touchesClient(clientID) || changes.touches("/releases")))
        {
            load();
        }
    }

    private static final String NONE = "(none)";

    private String clientID;
    private final WText message = new WText();
    private final WTable statusTable = new WTable();
    private final WLineEdit tags = new WLineEdit();
    /** the clean tag, as a tick: a clean copy is the reference others are compared with */
    private final eu.webtoolkit.jwt.WCheckBox clean = new eu.webtoolkit.jwt.WCheckBox("Clean copy - the reference other clients are compared with (it's tagged " + WClientGroupPanel.CLEAN + ")");
    private final WComboBox pinned = new WComboBox();

    /** shown when it isn't on the release it should run: restarts it so it switches now */
    private final WPushButton updateNow = new WPushButton();
    private final eu.webtoolkit.jwt.WTimer watch = new eu.webtoolkit.jwt.WTimer();
    /** when it was told to update (0: it wasn't), and to what */
    private long updatingSince;
    private String updatingTo;

    public WClientReleasePanel()
    {
        setMargin(10);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-bottom: 10px;");
        addWidget(message);
        statusTable.addStyleClass("table table-condensed capo-keyvalue");
        addWidget(statusTable);
        updateNow.setMargin(10, Side.Bottom);
        updateNow.clicked().addListener(this, this::updateNow);
        addWidget(updateNow);
        watch.setInterval(java.time.Duration.ofSeconds(5));
        watch.timeout().addListener(this, this::watch);
        WContainerWidget tagBar = new WContainerWidget();
        tagBar.addWidget(new WText("Tags (comma separated): "));
        tags.setWidth(new eu.webtoolkit.jwt.WLength(300));
        tagBar.addWidget(tags);
        addWidget(tagBar);
        clean.setInline(false);
        clean.setMargin(5, Side.Top);
        //the tick and the tags field say the same thing
        tags.textInput().addListener(this, () -> editing = true);
        pinned.changed().addListener(this, () -> editing = true);
        clean.changed().addListener(this, () -> {
            editing = true;
            java.util.List<String> given = new java.util.ArrayList<String>();
            for (String tag : tags.getText().split(","))
            {
                if (tag.trim().isEmpty() == false && tag.trim().equals(WClientGroupPanel.CLEAN) == false)
                {
                    given.add(tag.trim());
                }
            }
            if (clean.isChecked())
            {
                given.add(WClientGroupPanel.CLEAN);
            }
            tags.setText(String.join(", ", given));
        });
        addWidget(clean);
        WContainerWidget pinBar = new WContainerWidget();
        pinBar.setMargin(5, Side.Top);
        pinBar.addWidget(new WText("Pinned to release (beats its tags and the default): "));
        pinBar.addWidget(pinned);
        addWidget(pinBar);
        WPushButton save = new WPushButton("Save");
        save.setMargin(5, Side.Top);
        save.clicked().addListener(this, this::save);
        addWidget(save);
        //a restart, now: it comes back on the release it's running and checks in again
        WContainerWidget restartBar = new WContainerWidget();
        restartBar.setMargin(15, Side.Top);
        WPushButton restart = new WPushButton("Restart client");
        restart.setToolTip("The client restarts (through its launcher or service) and checks in again, on the same release - after changing its policy.xml, say");
        restart.clicked().addListener(this, () -> {
            if (restart.getText().toString().equals("Restart client"))
            {
                restart.setText("Really restart " + nameOf(clientID) + "?");
                restart.addStyleClass("btn-danger");
                return;
            }
            restart.setText("Restart client");
            restart.removeStyleClass("btn-danger");
            try
            {
                ((CapoServer) CapoApplication.getApplication()).getOnDemandService().restart(clientID, 30000);
                message.setText(nameOf(clientID) + " is restarting; it checks in again within a minute or so.");
            }
            catch (Exception exception)
            {
                message.setText("Couldn't restart " + nameOf(clientID) + ": " + exception.getMessage());
            }
        });
        restartBar.addWidget(restart);
        addWidget(restartBar);
    }

    /** restarts it: a client checks its release as it starts, so it switches now rather than at its next check-in */
    private void updateNow()
    {
        try
        {
            updatingTo = releaseService().updateNow(clientID, ((CapoServer) CapoApplication.getApplication()).getOnDemandService());
            updatingSince = System.currentTimeMillis();
            message.setText("\u2714 restarting onto " + updatingTo);
            updateNow.setHidden(true);
            watch.start();
        }
        catch (Exception exception)
        {
            message.setText("\u2718 couldn't update " + nameOf(clientID) + ": " + exception.getMessage());
        }
    }

    /** reads it again until it's on its release, or a few minutes have gone */
    private void watch()
    {
        load();
        try
        {
            if (releaseService().behind(clientID) == null)
            {
                message.setText("\u2714 on " + updatingTo + " now");
                stopWatching();
            }
            else if (System.currentTimeMillis() - updatingSince > 5 * 60 * 1000)
            {
                message.setText("\u2718 not on " + updatingTo + " 5 minutes after its restart - see Last update");
                stopWatching();
            }
        }
        catch (Exception exception)
        {
            stopWatching();
        }
    }

    private void stopWatching()
    {
        watch.stop();
        updatingSince = 0;
        load();
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID) == false)
        {
            message.setText("");
            editing = false;
            watch.stop();
            updatingSince = 0;
        }
        this.clientID = clientID;
    }

    private ReleaseService releaseService()
    {
        return ((CapoServer) CapoApplication.getApplication()).getReleaseService();
    }

    public void load()
    {
        try
        {
            ReleaseService releaseService = releaseService();
            Resolution resolution = releaseService.resolve(clientID);
            Element update = releaseService.getLastUpdate(clientID);
            statusTable.clear();
            row(0, "Should run", resolution.toString());
            row(1, "Running", update == null ? "(hasn't checked its release yet)" : update.getAttribute("running").isEmpty() ? "(none - not started from a release)" : update.getAttribute("running"));
            row(2, "Capo build", update == null ? "" : update.getAttribute("capoVersion"));
            row(3, "Last update", update == null ? "" : when(update.getAttribute("time")) + " - " + update.getAttribute("result"));
            String behind = releaseService.behind(clientID);
            updateNow.setText("Update now to " + behind);
            updateNow.setToolTip("Restart " + nameOf(clientID) + " so it switches to " + behind + " now, not at its next check-in");
            updateNow.setHidden(behind == null || updatingSince != 0);
            List<String> osTags = releaseService.getOSTags(clientID);
            row(4, "OS tag", osTags.isEmpty() ? "(none yet - it's set from the client's /etc/os-release when it checks in)" : String.join(", ", osTags) + " (from its /etc/os-release; it has it as well as the tags below)");
            List<String> releases = releaseService.listReleases();
            if (editing)
            {
                return;
            }
            tags.setText(String.join(", ", releaseService.getGivenTags(clientID)));
            clean.setChecked(releaseService.getGivenTags(clientID).contains(WClientGroupPanel.CLEAN));
            pinned.clear();
            pinned.addItem(NONE);
            for (String release : releases)
            {
                pinned.addItem(release);
            }
            String pin = releaseService.getPinnedRelease(clientID);
            pinned.setCurrentIndex(pin.isEmpty() ? 0 : Math.max(0, releases.indexOf(pin) + 1));
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load the release of " + clientID, exception);
            message.setText("Couldn't load: " + exception.getMessage());
        }
    }

    private void save()
    {
        try
        {
            String pin = pinned.getCurrentText().toString();
            releaseService().setClientRelease(clientID, Arrays.asList(tags.getText().split(",")), NONE.equals(pin) ? "" : pin);
            editing = false;
            message.setText("Saved. " + nameOf(clientID) + " picks it up at its next check-in.");
        }
        catch (Exception exception)
        {
            message.setText("Couldn't save: " + exception.getMessage());
        }
        load();
    }

    private void row(int row, String label, String value)
    {
        WText labelText = new WText(label, TextFormat.Plain);
        labelText.setAttributeValue("style", "font-weight: bold;");
        statusTable.getElementAt(row, 0).addWidget(labelText);
        statusTable.getElementAt(row, 1).addWidget(new WText(value == null ? "" : value, TextFormat.Plain));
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
