package com.delcyon.capo.webapp.widgets;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.integrity.ScanEntry;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.util.diff.Diff;
import com.delcyon.capo.util.diff.InputStreamTokenizer.TokenList;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/**
 * A client's file kept in the repository (clients/&lt;client&gt;/resources/&lt;path&gt;, where the file browser's Import
 * puts it): push this version to the client, or compare it with the client's copy. A push writes only where the
 * client's own policy allows, keeps the old copy there, and - for a client whose integrity is tracked - goes into its
 * baseline as an approval that can be undone.
 */
public class WClientCopyPanel extends WContainerWidget implements ClientNames
{
    private static final long TIMEOUT = 30000;

    private String clientID;
    private String path;
    private ResourceDescriptor file;
    private final WText heading = new WText("", TextFormat.Plain);
    private final WText result = new WText("", TextFormat.Plain);
    private final WContainerWidget comparison = new WContainerWidget();
    private final WPushButton push = new WPushButton("Push to the client");
    private final WPushButton compare = new WPushButton("Compare with the client");

    public WClientCopyPanel()
    {
        setMargin(10);
        heading.setInline(false);
        heading.setAttributeValue("style", "margin-bottom: 8px;");
        addWidget(heading);
        addWidget(new WText("Pushes the saved version (save your edits first). The client writes it only where its own policy allows, and keeps the copy it replaces in its capo directory's backups.", TextFormat.Plain));
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(8, Side.Top);
        push.addStyleClass("btn-primary");
        push.clicked().addListener(this, this::push);
        compare.setMargin(6, Side.Left);
        compare.clicked().addListener(this, this::compare);
        buttons.addWidget(push);
        buttons.addWidget(compare);
        addWidget(buttons);
        result.setInline(false);
        result.setMargin(8, Side.Top);
        addWidget(result);
        comparison.setMargin(8, Side.Top);
        addWidget(comparison);
    }

    /** the repository file, and the client and path it's a copy of */
    public void setFile(String clientID, String path, ResourceDescriptor file)
    {
        if (clientID.equals(this.clientID) == false || path.equals(this.path) == false)
        {
            result.setText("");
            comparison.clear();
        }
        this.clientID = clientID;
        this.path = path;
        this.file = file;
        OnDemandService onDemand = onDemand();
        //between two standby sessions a connected client isn't standing by for a moment
        Long lastStandby = onDemand.getLastStandby(clientID);
        boolean connected = onDemand.isStandingBy(clientID) || (lastStandby != null && System.currentTimeMillis() - lastStandby < 120000);
        heading.setText("The repository's copy of " + path + " on " + nameOf(clientID) + (connected ? "" : " (not connected right now - it's asked when it next checks in)") + ".");
        push.setText("Push to " + nameOf(clientID));
    }

    private OnDemandService onDemand()
    {
        return ((CapoServer) CapoApplication.getApplication()).getOnDemandService();
    }

    private byte[] saved() throws Exception
    {
        byte[] content = file.readBlock(null);
        file.close(null);
        return content == null ? new byte[0] : content;
    }

    private void push()
    {
        comparison.clear();
        try
        {
            byte[] content = saved();
            Element answer = onDemand().write(clientID, path, content, TIMEOUT);
            ScanEntry written = new ScanEntry(answer.getAttribute("entry"));
            String baselined = ((CapoServer) CapoApplication.getApplication()).getIntegrityService().recordPush(clientID, written, content);
            result.setText("Written to " + nameOf(clientID) + ":" + path + " (" + content.length + " bytes, " + written.mode + " " + written.owner + ":" + written.group + ")"
                    + (answer.getAttribute("backup").isEmpty() ? " - it's new there" : " - the old copy is at " + answer.getAttribute("backup")) + (answer.getAttribute("created").isEmpty() ? "" : " (its folder made: " + answer.getAttribute("created") + ")") + (baselined.isEmpty() ? "" : "; " + baselined) + ".");
            result.setAttributeValue("style", "color: #3c763d; font-weight: bold; white-space: pre-wrap;");
        }
        catch (Exception exception)
        {
            if (exception instanceof SecurityException == false && exception instanceof IllegalArgumentException == false)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't push " + path + " to " + clientID, exception);
            }
            result.setText((exception instanceof SecurityException ? "Refused: " : "Not written: ") + exception.getMessage());
            result.setAttributeValue("style", "color: #a94442; font-weight: bold; white-space: pre-wrap;");
        }
    }

    /** the repository's saved version beside the client's copy, as a diff */
    private void compare()
    {
        comparison.clear();
        try
        {
            byte[] repository = saved();
            byte[] client;
            try
            {
                client = onDemand().read(clientID, path, OnDemandService.MAXIMUM_PUSH_BYTES, TIMEOUT);
            }
            catch (java.io.FileNotFoundException | IllegalArgumentException missing)
            {
                result.setText("The client hasn't got it: " + missing.getMessage());
                result.setAttributeValue("style", "font-weight: bold;");
                return;
            }
            if (Arrays.equals(repository, client))
            {
                result.setText("The client's copy is the same as the repository's.");
                result.setAttributeValue("style", "color: #3c763d; font-weight: bold;");
                return;
            }
            result.setText("They differ:");
            result.setAttributeValue("style", "font-weight: bold;");
            if (onDemand().isText(repository) && onDemand().isText(client))
            {
                WDiffWidget diff = new WDiffWidget();
                diff.setHeaders("On " + nameOf(clientID), "In the repository");
                diff.setDiff(new Diff(new ByteArrayInputStream(client), new ByteArrayInputStream(repository), TokenList.NEW_LINE).getDifferences(), WDiffWidget.DiffFormat.CAPO);
                comparison.addWidget(diff);
            }
            else
            {
                comparison.addWidget(new WText(client.length + " bytes on the client, " + repository.length + " in the repository (not text, so no diff)", TextFormat.Plain));
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't compare " + path + " on " + clientID, exception);
            result.setText("Couldn't compare: " + exception.getMessage());
            result.setAttributeValue("style", "color: #a94442; font-weight: bold;");
        }
    }
}
