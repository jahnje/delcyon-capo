package com.delcyon.capo.webapp.widgets;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.logging.Level;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.elements.ListElement;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.OnDemandService;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * Browses a client's own file system, live, through OnDemandService: type a path or click through directories, open
 * a file to see it, and import a text file into the client's resources in the repository (versioned). Everything goes
 * through the client, so its policy decides what can be seen - a never-read file shows as refused.
 */
public class WRemoteFileBrowser extends WContainerWidget
{
    /** how long the page waits for a client to answer (ms) */
    private static final long TIMEOUT = 20000;
    /** the most of a file shown in the preview (bytes) */
    private static final long PREVIEW_BYTES = 1024 * 1024;

    private String clientID;
    private ResourceDescriptor clientNode;
    private String currentPath = "/";
    private boolean loaded = false;
    private final WLineEdit pathEdit = new WLineEdit();
    private final WText statusText = new WText();
    private final WTable table = new WTable();
    private final WContainerWidget previewContainer = new WContainerWidget();

    public WRemoteFileBrowser()
    {
        WContainerWidget pathBar = new WContainerWidget();
        pathBar.setMargin(5);
        pathEdit.setWidth(new eu.webtoolkit.jwt.WLength(500));
        pathEdit.enterPressed().addListener(this, () -> browse(pathEdit.getText().trim()));
        WPushButton goButton = new WPushButton("Go");
        goButton.clicked().addListener(this, () -> browse(pathEdit.getText().trim()));
        WPushButton upButton = new WPushButton("Up");
        upButton.clicked().addListener(this, () -> browse(parentOf(currentPath)));
        pathBar.addWidget(pathEdit);
        pathBar.addWidget(goButton);
        pathBar.addWidget(upButton);
        addWidget(pathBar);
        statusText.setMargin(5);
        addWidget(statusText);
        table.addStyleClass("table table-condensed");
        table.setHeaderCount(1);
        addWidget(table);
        previewContainer.setMargin(5);
        addWidget(previewContainer);
    }

    /** which client this browses; its node in the repository is where imports go */
    public void setClient(String clientID, ResourceDescriptor clientNode)
    {
        if (clientID.equals(this.clientID) == false)
        {
            currentPath = "/";
            loaded = false;
            table.clear();
            previewContainer.clear();
        }
        this.clientID = clientID;
        this.clientNode = clientNode;
    }

    /** lists the current directory the first time the browser is shown for a client */
    public void loadIfNeeded()
    {
        if (loaded == false && clientID != null)
        {
            browse(currentPath);
        }
    }

    private OnDemandService onDemandService()
    {
        return ((CapoServer) CapoApplication.getApplication()).getOnDemandService();
    }

    private void browse(String path)
    {
        if (path == null || path.isEmpty())
        {
            path = "/";
        }
        pathEdit.setText(path);
        table.clear();
        previewContainer.clear();
        if (onDemandService().isStandingBy(clientID) == false)
        {
            statusText.setText(clientID + " isn't connected right now; asking anyway - it answers when it next checks in.");
        }
        try
        {
            Element listing = onDemandService().list(clientID, path, TIMEOUT);
            loaded = true;
            if (listing.hasAttribute(ListElement.Attributes.refused.toString()))
            {
                statusText.setText(path + ": refused - " + listing.getAttribute(ListElement.Attributes.refused.toString()));
                return;
            }
            if ("false".equals(listing.getAttribute(ListElement.Attributes.exists.toString())))
            {
                statusText.setText(path + " doesn't exist on " + clientID);
                return;
            }
            if ("directory".equals(listing.getAttribute(ListElement.Attributes.type.toString())) == false)
            {
                currentPath = parentOf(path);
                statusText.setText("");
                preview(path);
                return;
            }
            currentPath = path;
            NodeList entries = listing.getElementsByTagName(ListElement.ENTRY);
            statusText.setText(clientID + ": " + path + " - " + entries.getLength() + " entries" + ("true".equals(listing.getAttribute(ListElement.Attributes.truncated.toString())) ? " (only the first " + ListElement.MAXIMUM_ENTRIES + ")" : ""));
            String[] headers = {"Name", "Type", "Size", "Modified", "Readable"};
            for (int column = 0; column < headers.length; column++)
            {
                table.getElementAt(0, column).addWidget(new WText(headers[column]));
            }
            for (int index = 0; index < entries.getLength(); index++)
            {
                Element entry = (Element) entries.item(index);
                int row = index + 1;
                String name = entry.getAttribute(ListElement.Attributes.name.toString());
                String type = entry.getAttribute(ListElement.Attributes.type.toString());
                String childPath = path.endsWith("/") ? path + name : path + "/" + name;
                WText nameText = new WText(name + ("directory".equals(type) ? "/" : ""), TextFormat.Plain);
                if ("directory".equals(type) || "file".equals(type))
                {
                    nameText.setAttributeValue("style", "cursor: pointer; color: #0b62a4;");
                    nameText.clicked().addListener(this, () -> browse(childPath));
                }
                table.getElementAt(row, 0).addWidget(nameText);
                table.getElementAt(row, 1).addWidget(new WText(type, TextFormat.Plain));
                table.getElementAt(row, 2).addWidget(new WText("directory".equals(type) ? "" : entry.getAttribute(ListElement.Attributes.size.toString()), TextFormat.Plain));
                table.getElementAt(row, 3).addWidget(new WText(when(entry.getAttribute(ListElement.Attributes.lastModified.toString())), TextFormat.Plain));
                String readable = entry.hasAttribute(ListElement.Attributes.refused.toString()) ? "never read" : entry.getAttribute(ListElement.Attributes.readable.toString());
                table.getElementAt(row, 4).addWidget(new WText(readable, TextFormat.Plain));
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't list " + path + " on " + clientID, exception);
            statusText.setText("Couldn't list " + path + " on " + clientID + ": " + exception.getMessage());
        }
    }

    /** shows a file's content, with Import for a text file */
    private void preview(String path)
    {
        previewContainer.clear();
        pathEdit.setText(path);
        try
        {
            byte[] content = onDemandService().read(clientID, path, PREVIEW_BYTES, TIMEOUT);
            WText heading = new WText(path + " (" + content.length + " bytes)", TextFormat.Plain);
            heading.setAttributeValue("style", "font-weight: bold;");
            previewContainer.addWidget(heading);
            if (onDemandService().isText(content))
            {
                WPushButton importButton = new WPushButton("Import");
                importButton.setMargin(10, eu.webtoolkit.jwt.Side.Left);
                WText importResult = new WText();
                importResult.setMargin(10, eu.webtoolkit.jwt.Side.Left);
                importButton.clicked().addListener(this, () -> importFile(path, importResult));
                previewContainer.addWidget(importButton);
                previewContainer.addWidget(importResult);
                WText text = new WText(new String(content, StandardCharsets.UTF_8), TextFormat.Plain);
                text.setInline(false);
                text.setAttributeValue("style", "white-space: pre; font-family: monospace; overflow: auto; max-height: 500px; border: 1px solid #ddd; padding: 5px; margin-top: 5px;");
                previewContainer.addWidget(text);
            }
            else
            {
                previewContainer.addWidget(new WText(" - not text, so it can't be imported", TextFormat.Plain));
            }
        }
        catch (Exception exception)
        {
            previewContainer.addWidget(new WText("Couldn't read " + path + ": " + exception.getMessage(), TextFormat.Plain));
        }
    }

    private void importFile(String path, WText result)
    {
        try
        {
            ResourceDescriptor stored = onDemandService().importFile(clientID, path, clientNode, TIMEOUT);
            result.setText("Imported to " + stored.getResourceURI().getResourceURIString() + " as a new version");
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't import " + path + " from " + clientID, exception);
            result.setText("Couldn't import: " + exception.getMessage());
        }
    }

    private String parentOf(String path)
    {
        if (path == null || path.equals("/") || path.lastIndexOf('/') <= 0)
        {
            return "/";
        }
        return path.substring(0, path.lastIndexOf('/'));
    }

    private String when(String milliseconds)
    {
        try
        {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(Long.parseLong(milliseconds)));
        }
        catch (NumberFormatException numberFormatException)
        {
            return "";
        }
    }
}
