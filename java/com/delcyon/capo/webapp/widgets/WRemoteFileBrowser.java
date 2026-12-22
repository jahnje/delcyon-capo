package com.delcyon.capo.webapp.widgets;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.logging.Level;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.elements.ListElement;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.OnDemandService;

import eu.webtoolkit.jwt.Side;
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
    /** how the client's integrity policy treats the path being looked at, and what to do about it */
    private final WContainerWidget integrityBar = new WContainerWidget();
    /** opens a path in the client's Integrity tab (set by the editor holding both) */
    private java.util.function.Consumer<String> openInIntegrity;
    /** compares a path with another side (set by the editor holding both) */
    private java.util.function.Consumer<String> compareWith;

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
        integrityBar.setAttributeValue("style", "margin: 0 5px 8px 5px; padding: 6px 8px; background: #f8f9fa; border: 1px solid #e3e3e3;");
        integrityBar.setHidden(true);
        addWidget(integrityBar);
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

    /** what Compare with... does with a path */
    public void setCompareWith(java.util.function.Consumer<String> compareWith)
    {
        this.compareWith = compareWith;
    }

    /** what Open in Integrity does with a path */
    public void setOpenInIntegrity(java.util.function.Consumer<String> openInIntegrity)
    {
        this.openInIntegrity = openInIntegrity;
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
            showIntegrity(path, true);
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
        showIntegrity(path, false);
        try
        {
            byte[] content = onDemandService().read(clientID, path, PREVIEW_BYTES, TIMEOUT);
            WText heading = new WText(path + " (" + content.length + " bytes)", TextFormat.Plain);
            heading.setAttributeValue("style", "font-weight: bold;");
            previewContainer.addWidget(heading);
            previewContainer.addWidget(whereItsKept(path));
            if (onDemandService().isText(content))
            {
                WPushButton importButton = new WPushButton("Import");
                importButton.setMargin(10, eu.webtoolkit.jwt.Side.Left);
                WText importResult = new WText();
                importResult.setMargin(10, eu.webtoolkit.jwt.Side.Left);
                importButton.clicked().addListener(this, () -> importFile(path, importResult));
                WPushButton libraryButton = new WPushButton("Add to library\u2026");
                libraryButton.setMargin(6, eu.webtoolkit.jwt.Side.Left);
                libraryButton.setToolTip("Keep it once on the server (the configuration library) and copy it to this or other clients with a copy rule");
                WContainerWidget libraryForm = new WContainerWidget();
                libraryButton.clicked().addListener(this, () -> {
                    libraryForm.clear();
                    libraryForm.addWidget(new WAddToLibraryForm(clientID, path));
                });
                previewContainer.addWidget(importButton);
                previewContainer.addWidget(libraryButton);
                previewContainer.addWidget(importResult);
                previewContainer.addWidget(libraryForm);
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

    // ===================================== integrity =====================================

    /**
     * What the client's effective integrity policy does with a path - watched (by which rule, compared how) or not
     * (and why) - with Watch &amp; baseline (a rule for it, a scan, and what it finds there into the baseline) and Ignore.
     */
    private void showIntegrity(String path, boolean directory)
    {
        integrityBar.clear();
        integrityBar.setHidden(false);
        CapoServer server = (CapoServer) CapoApplication.getApplication();
        try
        {
            com.delcyon.capo.integrity.IntegrityPolicy policy = server.getIntegrityPolicyService().getEffectivePolicy(clientID);
            com.delcyon.capo.integrity.IntegrityPolicy.Decision decision = policy.decide(path, directory);
            WText status = new WText("Integrity: " + (decision.watched ? "watched by " : "not watched - ") + decision.reason.replace("not watched: ", "")
                    + (decision.watched ? ", compared as " + decision.criteria.name + ", severity " + decision.severity + (decision.autoApprove ? ", auto-approved" : "") + (decision.secret ? ", a secret" : "") : ""), TextFormat.Plain);
            status.setInline(false);
            status.setAttributeValue("style", decision.watched ? "color: #3c763d;" : "color: #6c757d;");
            integrityBar.addWidget(status);

            WContainerWidget actions = new WContainerWidget();
            actions.setMargin(4, Side.Top);
            eu.webtoolkit.jwt.WComboBox criteria = new eu.webtoolkit.jwt.WComboBox();
            List<String> criteriaNames = new java.util.ArrayList<String>(policy.getCriteria().keySet());
            for (String name : criteriaNames)
            {
                criteria.addItem(name);
            }
            criteria.setCurrentIndex(Math.max(0, criteriaNames.indexOf(decision.watched ? decision.criteria.name : "Content")));
            criteria.setToolTip("How it's compared: ReadOnly everything, Content no times, Dynamic permissions and owner only, Growing may only grow, Existence just that it's there");
            eu.webtoolkit.jwt.WComboBox target = new eu.webtoolkit.jwt.WComboBox();
            target.addItem("for this client");
            for (String tag : server.getReleaseService().getTags(clientID))
            {
                target.addItem("for every client tagged " + tag);
            }
            WText result = new WText("", TextFormat.Plain);
            result.setInline(false);
            WPushButton watch = new WPushButton("Watch & baseline" + (directory ? " this directory" : " this file"));
            watch.setToolTip("Watch " + path + (directory ? " and everything in it" : "") + " from now on, and take it as it is now as its baseline (a rule for it if the policy doesn't watch it, then a scan)");
            watch.clicked().addListener(this, () -> {
                try
                {
                    com.delcyon.capo.integrity.IntegrityPolicyService.Target forWhom = target.getCurrentIndex() == 0 ? com.delcyon.capo.integrity.IntegrityPolicyService.Target.client : com.delcyon.capo.integrity.IntegrityPolicyService.Target.tag;
                    String name = target.getCurrentIndex() == 0 ? clientID : target.getCurrentText().toString().substring("for every client tagged ".length());
                    result.setText(server.getIntegrityService().watchAndBaseline(clientID, path, criteria.getCurrentText().toString(), forWhom, name));
                    result.setAttributeValue("style", "color: #3c763d; font-weight: bold;");
                }
                catch (Exception exception)
                {
                    result.setText("Couldn't: " + exception.getMessage());
                    result.setAttributeValue("style", "color: #a94442; font-weight: bold; white-space: pre-wrap;");
                }
            });
            WPushButton ignore = new WPushButton("Ignore");
            ignore.setToolTip("A stop point: " + path + (directory ? " and everything in it" : "") + " isn't watched");
            ignore.setMargin(4, Side.Left);
            ignore.setDisabled(decision.watched == false);
            ignore.clicked().addListener(this, () -> {
                try
                {
                    boolean forClient = target.getCurrentIndex() == 0;
                    server.getIntegrityPolicyService().addToModification(forClient ? com.delcyon.capo.integrity.IntegrityPolicyService.Target.client : com.delcyon.capo.integrity.IntegrityPolicyService.Target.tag,
                            forClient ? clientID : target.getCurrentText().toString().substring("for every client tagged ".length()), "stop", java.util.Map.of("path", path));
                    String reconsidered;
                    try
                    {
                        reconsidered = "; " + server.getIntegrityService().reconsider(clientID);
                    }
                    catch (IllegalStateException notTrackedYet)
                    {
                        reconsidered = "";
                    }
                    result.setText("Ignored " + path + reconsidered);
                    result.setAttributeValue("style", "color: #3c763d; font-weight: bold;");
                }
                catch (Exception exception)
                {
                    result.setText("Couldn't: " + exception.getMessage());
                    result.setAttributeValue("style", "color: #a94442; font-weight: bold; white-space: pre-wrap;");
                }
            });
            if (compareWith != null)
            {
                WPushButton compare = new WPushButton("Compare with\u2026");
                compare.setToolTip("This " + (directory ? "directory" : "file") + " now beside the same path on another client - its settings and contents side by side; change either side on the Compare tab");
                compare.setMargin(8, Side.Right);
                compare.clicked().addListener(this, () -> compareWith.accept(path));
                actions.addWidget(compare);
            }
            if (openInIntegrity != null)
            {
                WPushButton open = new WPushButton("Open in Integrity");
                open.setToolTip("Its baseline, its last scan, any change waiting, its approvals - on the Integrity tab");
                open.setMargin(8, Side.Right);
                open.clicked().addListener(this, () -> openInIntegrity.accept(path));
                actions.addWidget(open);
            }
            actions.addWidget(watch);
            actions.addWidget(new WText(" compared as ", TextFormat.Plain));
            actions.addWidget(criteria);
            actions.addWidget(new WText(" ", TextFormat.Plain));
            actions.addWidget(target);
            actions.addWidget(ignore);
            integrityBar.addWidget(actions);
            integrityBar.addWidget(result);
        }
        catch (Exception exception)
        {
            integrityBar.addWidget(new WText("Integrity: couldn't work out the policy - " + exception.getMessage(), TextFormat.Plain));
        }
    }

    private void importFile(String path, WText result)
    {
        try
        {
            ResourceDescriptor stored = onDemandService().importFile(clientID, path, clientNode, TIMEOUT);
            result.setText("Imported to " + stored.getResourceURI().getResourceURIString() + " as a new version");
            //and the way to it, now it's there
            preview(path);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't import " + path + " from " + clientID, exception);
            result.setText("Couldn't import: " + exception.getMessage());
        }
    }

    /**
     * Where this file is kept on the server, with a button to go to each in the tree: its imported copy (the client's
     * resources/, by its path) and the library file a copy rule puts there. Nothing if it's neither.
     */
    private WContainerWidget whereItsKept(String path)
    {
        WContainerWidget kept = new WContainerWidget();
        kept.setAttributeValue("style", "display: inline-flex; gap: 6px; margin-left: 10px; vertical-align: middle;");
        com.delcyon.capo.webapp.servlets.CapoWebApplication application = (com.delcyon.capo.webapp.servlets.CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance();
        try
        {
            if (clientNode != null)
            {
                String importedURI = clientNode.getResourceURI().getResourceURIString().replaceFirst("/+$", "") + "/" + CapoApplication.getConfiguration().getValue(com.delcyon.capo.Configuration.PREFERENCE.RESOURCE_DIR) + (path.startsWith("/") ? path : "/" + path);
                if (CapoApplication.getDataManager().getResourceDescriptor(null, importedURI).getResourceMetaData(null).exists())
                {
                    WPushButton imported = new WPushButton("Open the imported copy");
                    imported.setToolTip("The copy imported from " + clientID + ", in the tree: " + importedURI.replaceFirst("^repo:", ""));
                    imported.clicked().addListener(this, () -> application.openInTree(importedURI));
                    kept.addWidget(imported);
                }
            }
            com.delcyon.capo.configuration.ConfigurationService configuration = ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getConfigurationService();
            com.delcyon.capo.configuration.ConfigurationService.Rule rule = configuration.ruleForPath(clientID, path);
            if (rule != null)
            {
                String libraryURI = configuration.libraryURI(rule.file);
                WPushButton library = new WPushButton("Open the library file");
                library.setToolTip("Managed: copy rule " + rule.name + " puts the library's " + rule.file + " here. Open it in the tree: " + libraryURI.replaceFirst("^repo:", ""));
                library.clicked().addListener(this, () -> application.openInTree(libraryURI));
                kept.addWidget(library);
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't tell where " + path + " on " + clientID + " is kept", exception);
        }
        return kept;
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
