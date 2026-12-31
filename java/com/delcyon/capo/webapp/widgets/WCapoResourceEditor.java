package com.delcyon.capo.webapp.widgets;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.datastream.StreamUtil;
import com.delcyon.capo.datastream.stream_attribute_filter.MimeTypeFilterInputStream;
import com.delcyon.capo.resourcemanager.ContentFormatType;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.resourcemanager.ResourceDescriptor.Action;
import com.delcyon.capo.resourcemanager.ResourceDescriptor.State;
import com.delcyon.capo.resourcemanager.types.ContentMetaData;
import com.delcyon.capo.resourcemanager.types.Versionable;
import com.delcyon.capo.util.HexUtil;
import com.delcyon.capo.util.diff.Diff;
import com.delcyon.capo.util.diff.InputStreamTokenizer.TokenList;
import com.delcyon.capo.webapp.models.DomItemModel;
import com.delcyon.capo.webapp.models.DomItemModel.DomUse;
import com.delcyon.capo.webapp.models.ResourceDescriptorItemModel;
import com.delcyon.capo.webapp.models.WContentMetaDataItemModel;
import com.delcyon.capo.webapp.servlets.CapoWebApplication;
import com.delcyon.capo.webapp.servlets.resource.WResourceDescriptor;
import com.delcyon.capo.webapp.widgets.WAceEditor.Theme;
import com.delcyon.capo.webapp.widgets.WDiffWidget.DiffFormat;
import com.delcyon.capo.xml.XMLDiff;
import com.delcyon.capo.xml.XPath;

import eu.webtoolkit.jwt.AlignmentFlag;
import eu.webtoolkit.jwt.LinkTarget;
import eu.webtoolkit.jwt.SelectionMode;
import eu.webtoolkit.jwt.Signal;
import eu.webtoolkit.jwt.WAbstractItemView;
import eu.webtoolkit.jwt.WAnchor;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WFileUpload;
import eu.webtoolkit.jwt.WImage;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLink;
import eu.webtoolkit.jwt.WModelIndex;
import eu.webtoolkit.jwt.WMouseEvent;
import eu.webtoolkit.jwt.WProgressBar;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTabWidget;
import eu.webtoolkit.jwt.WTableView;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import eu.webtoolkit.jwt.WVBoxLayout;
import eu.webtoolkit.jwt.WWidget;
import eu.webtoolkit.jwt.servlet.UploadedFile;

public class WCapoResourceEditor extends WTabWidget implements ClientNames, Located
{
    private static final String XML_CONTENT_TYPE = "xml";
    private static final String HEX_CONTENT_TYPE = "hex";
    private static final String SHELL_CONTENT_TYPE = "sh";
    private static final String MIMETYPE_IMAGE_PREFIX = "image/";
    private static final String APPLICATION_X_SHELLSCRIPT = "application/x-shellscript";
    private static final String EXTENTION_DELIMITER = ".";
    private static final String EMPTY_STRING = "";
    private ResourceDescriptor model = null;
    private WTableView attributeTableView;
    private WContainerWidget detailsContainerWidget;
    private String content = null;
    private String contentType = null;
    private ContentFormatType contentFormatType = null;
    private String mimeType = null;
    private long length = 0l;
    private WLink downloadLink;
    private WPushButton createContentPushButton;
    private WAceEditor aceEditor;
    private WAceEditor formattedContentDisplay;
    private WFileUpload upload;
    private WContainerWidget historyContainerWidget;
    private WTableView historyTableView;
    private Signal modelChanged = new Signal();
    private WDiffWidget diffWidget;
    private String currentVersionName = "";
	private WXMLEditor xmlEditor;
    private WContainerWidget contentContainerWidget;
    private WContainerWidget editContainerWidget;
    private WVBoxLayout contentLayout;
    private WVBoxLayout editLayout;
    /** what the Edit tab shows for the current content, put in when the tab is shown */
    private WWidget pendingEditWidget;
    /** for a file with a schema: the text, beside the structure the Edit tab shows (the same editor, moved between them) */
    private WContainerWidget rawContainerWidget;
    private WVBoxLayout rawLayout;
    private WSchemaEditor schemaEditor;
    private WContainerWidget structureContainerWidget;
    private WVBoxLayout structureLayout;
    /** the XML element tree for the Structure tab, put in when the tab is shown */
    private WWidget pendingStructureWidget;
    private final WRemoteFileBrowser remoteFileBrowser = new WRemoteFileBrowser();
    private final WClientReleasePanel clientReleasePanel = new WClientReleasePanel();
    private final WReleasesPanel releasesPanel = new WReleasesPanel();
    private final WPublicFilesPanel publicFilesPanel = new WPublicFilesPanel();
    private final WIntegrityPanel integrityPanel = new WIntegrityPanel();
    private final WClientIntegrityPanel clientIntegrityPanel = new WClientIntegrityPanel();
    private final WClientCopyPanel clientCopyPanel = new WClientCopyPanel();
    private final WComparePanel comparePanel = new WComparePanel();
    private final WPackagesPanel packagesPanel = new WPackagesPanel();
    private final WServicesPanel servicesPanel = new WServicesPanel();
    private final WSelinuxPanel selinuxPanel = new WSelinuxPanel();
    private final WClientSettingsPanel settingsPanel = new WClientSettingsPanel();
    /** tickets: all of them on /tickets, a client's or a tag's */
    private final WTicketsPanel ticketsPanel = new WTicketsPanel();
    private static final Pattern TICKETS_NODE = Pattern.compile("repo:/+tickets/?$");
    private final WConfigurationPanel configurationPanel = new WConfigurationPanel();
    /** tests and policies (/conformance), or a client's results */
    private final WConformancePanel conformancePanel = new WConformancePanel();
    private static final Pattern CONFORMANCE_NODE = Pattern.compile("repo:/+compliance/?$");
    private static final Pattern CONFORMANCE_FILE = Pattern.compile("repo:/+compliance/+(tests|policies)/+[^/]+\\.xml$");
    /** the task library (/tasks), or running tasks on a client */
    private final WTasksPanel tasksPanel = new WTasksPanel();
    private static final Pattern TASKS_NODE = Pattern.compile("repo:/+tasks/?$");
    private static final Pattern TASKS_FILE = Pattern.compile("repo:/+tasks/+[^/]+\\.xml$");
    /** a task's file: making records of its output, rules, baselines */
    private final WTaskWorkbench taskWorkbench = new WTaskWorkbench();
    private static final Pattern TASK_FILE_NAME = Pattern.compile("repo:/+tasks/+([A-Za-z0-9._\\-]+)\\.xml$");

    /** a repository path opened in the tree (its node selected) */
    public void setOpenPath(java.util.function.Consumer<String> openPath)
    {
        conformancePanel.setOpenPath(openPath);
        tasksPanel.setOpenPath(openPath);
        taskWorkbench.setOpenPath(openPath);
        clientIntegrityPanel.setOpenPath(openPath);
    }
    /** a client named on a page opened in the tree (its node selected) */
    public void setOpenClient(java.util.function.Consumer<String> openClient)
    {
        statusPanel.setOpenClient(openClient);
        conformancePanel.setOpenClient(openClient);
    }

    /** a client opened on one of its tabs, from a figure on the status page */
    public void setOpenClientTab(java.util.function.BiConsumer<String, String> openClientTab)
    {
        statusPanel.setOpenClientTab(openClientTab);
    }

    /** how clients are doing: every client's (the root, clients, by-tag), a tag's, or one client's */
    private final WStatusPanel statusPanel = new WStatusPanel();
    /** the nodes that show every client's status */
    private static final Pattern ALL_CLIENTS_NODE = Pattern.compile("repo:/*(clients/*(by-tag/*)?)?$");
    /** several clients: a tag's (clients/by-tag/<tag>) */
    private final WClientGroupPanel groupPanel = new WClientGroupPanel();
    /** a tag's node, its clients under it: repo:/clients/by-tag/<tag> */
    private static final Pattern TAG_NODE = Pattern.compile(".*/clients/by-tag/([^/]+)/?$");
    /** a client under a tag: repo:/clients/by-tag/<tag>/<client> - it opens as the client */
    private static final Pattern TAGGED_CLIENT = Pattern.compile(".*/clients/by-tag/[^/]+/([^/]+)/?$");
    /** repo:/configuration: every copy rule on every client */
    private static final Pattern CONFIGURATION_NODE = Pattern.compile("repo:/+configuration/?$");
    private static final Pattern CONFIGURATION_FILE = Pattern.compile("repo:/+configuration/+configuration\\.xml$");
    /** a client's policy kept in the library (any variant): .../config/policy.xml, policy.xml@el10 */
    private static final Pattern CLIENT_POLICY_FILE = Pattern.compile("repo:/+(configuration/+library/.*/config|clients/+[^/]+)/+policy\\.xml(@[^/]*)?$");
    /** a client's own policy, kept to edit: repo:/clients/<client>/policy.xml - saved, it's sent to the client */
    private static final Pattern CLIENT_OWN_POLICY = Pattern.compile("repo:/+clients/+([^/]+)/+policy\\.xml$");
    /** a client's file kept in the repository: repo:/clients/<client>/resources/<path on the client> */
    private static final Pattern CLIENT_FILE = Pattern.compile("repo:/+clients/+([^/]+)/+resources(/.+)$");
    /** a client's kept package lists: repo:/clients/<client>/packages - opens as its Packages tab */
    private static final Pattern CLIENT_PACKAGES = Pattern.compile("repo:/+clients/+([^/]+)/+packages/?$");
    /** the releases node: repo:/releases */
    private static final Pattern RELEASES_NODE = Pattern.compile("repo:/+releases/?$");
    private static final Pattern INTEGRITY_NODE = Pattern.compile("repo:/+integrity/?$");
    /** integrity base policies and modifications, edited with the integrity policy schema */
    private static final Pattern INTEGRITY_POLICY_FILE = Pattern.compile("repo:/+integrity/+policies/+([^/]+)\\.xml$");
    private static final Pattern INTEGRITY_MODIFICATION_FILE = Pattern.compile("repo:/+integrity/+modifications/+(tags|clients)/+([^/]+)\\.xml$");
    /** a client's node: repo:/clients/<client> */
    private static final Pattern CLIENT_NODE = Pattern.compile(".*/clients/([^/]+)/?$");

    /**
     * Actually loads the data into the editor. This is the only place tabs and what not should be added since it's the main controller method for this class
     * 
     * @param content
     *            - actual data to display
     * @param contentType
     *            - ace mode to use when displaying data
     * @param contentFormatType
     *            - Capo Content format type
     * @param mimeType
     *            - standard mime type
     * @param length
     *            - length of data
     */
    public void setContent(String content, String contentType, ContentFormatType contentFormatType, String mimeType, Long length)
    {
        settingUp++;
        try
        {
            fillContent(content, contentType, contentFormatType, mimeType, length);
        }
        finally
        {
            settingUp--;
        }
    }

    private void fillContent(String content, String contentType, ContentFormatType contentFormatType, String mimeType, Long length)
    {
        this.content = content;
        //the tab last chosen: the next node opens on it too when it has it (one client's Compliance, then another's)
        String wasShowing = chosenTab;
        openedOnItsOwnTab = false;
        createTabs();

        // what the Content and Edit tabs hold depends on the content, so empty them and put back what fits
        // (the tabs themselves stay, and load when first shown: JWt 4.13 left a removed tab's page elements behind, so
        // taking every tab out and putting them back showed the details of an earlier node and piled up hidden copies)
        emptyLayout(contentLayout);
        emptyLayout(editLayout);
        emptyLayout(rawLayout);
        emptyLayout(structureLayout);
        pendingEditWidget = null;
        schemaEditor = null;
        pendingStructureWidget = null;

        // null content is ok
        if (content != null)
        {

            // we can also work with empty content, we just don't want to show it if there's nothing there
            if (length != null && length > 0l)
            {
                getFormattedContentDisplay().setText(content);
                getFormattedContentDisplay().setMode(contentType);
                contentLayout.addWidget(getFormattedContentDisplay(), 1);
            }

            // XML is edited as text, like everything else: the element tree can't change anything, so it's on its own tab to look at
            if(contentFormatType == ContentFormatType.XML)
            {
            	try
            	{
            		getXmlEditor().setXml(content);
            		pendingStructureWidget = getXmlEditor();
            	}
            	catch (Exception exception)
            	{
            		CapoWebApplication.exception(Level.SEVERE, "Error adding xml editor", exception);
            	}
            }
            
            // a file with a schema: the structure on Edit, the text on Raw
            com.delcyon.capo.schema.SchemaModel schema = contentFormatType == ContentFormatType.XML ? schemaFor(this.model) : null;
            if (schema != null)
            {
                schemaEditor = new WSchemaEditor(schema);
                schemaEditor.setTabsHidden(true);
                schemaEditor.onSave(this::saveWithSchema);
                schemaEditor.setText(content);
                pendingEditWidget = schemaEditor;
            }
            // don't allow binary content to be edited
            else if (contentFormatType != ContentFormatType.BINARY)
            {
                getAceEditor().setText(content);
                getAceEditor().setMode(contentType);
                pendingEditWidget = getAceEditor();
            }
        }// treat images a little differently, since we know what to do with them to showup
        else if (mimeType != null && mimeType.startsWith(MIMETYPE_IMAGE_PREFIX))
        {
            WResourceDescriptor wResourceDescriptor = new WResourceDescriptor((ResourceDescriptor) this.model);
            
            contentLayout.addWidget(new WImage(new WLink(wResourceDescriptor.generateUrl()), "Content"), 1);
        }
        //a group of clients (showGroup) hides everything else: one node always has its details
        setTabHidden(getIndexOf(getDetailsContainerWidget()), false);
        setTabHidden(getIndexOf(contentContainerWidget), contentLayout.getCount() == 0);
        setTabHidden(getIndexOf(editContainerWidget), pendingEditWidget == null);
        setTabHidden(getIndexOf(rawContainerWidget), schemaEditor == null);
        setTabHidden(getIndexOf(structureContainerWidget), pendingStructureWidget == null);
        showPendingWidget(getCurrentIndex());

        // update the download link with the new mode data
        getDownloadLink().setResource(new WResourceDescriptor((ResourceDescriptor) this.model));

        // version history, shown only when the model is versioned; the diff only when a version is picked to compare
        boolean versioned = false;
        if (this.model instanceof Versionable)
        {
            try
            {
                versioned = ((Versionable) this.model).isVersioned();
            }
            catch (Exception e)
            {
            	CapoWebApplication.exception(Level.SEVERE, "Error checking version history", e);
            }
        }
        setTabHidden(getIndexOf(getHistoryContainerWidget()), versioned == false);
        setTabHidden(getIndexOf(getDiffWidget()), true);

        // a client's node (clients/<client>) can browse that client's files
        String clientID = clientIDOf(this.model);
        setTabHidden(getIndexOf(remoteFileBrowser), clientID == null);
        setTabHidden(getIndexOf(clientReleasePanel), clientID == null);
        setTabHidden(getIndexOf(clientIntegrityPanel), clientID == null);
        setTabHidden(getIndexOf(comparePanel), clientID == null);
        Matcher packagesNode = this.model instanceof ResourceDescriptor ? CLIENT_PACKAGES.matcher(((ResourceDescriptor) this.model).getResourceURI().getResourceURIString()) : null;
        boolean isPackagesNode = packagesNode != null && packagesNode.matches();
        setTabHidden(getIndexOf(packagesPanel), clientID == null && isPackagesNode == false);
        setTabHidden(getIndexOf(servicesPanel), clientID == null);
        setTabHidden(getIndexOf(selinuxPanel), clientID == null);
        setTabHidden(getIndexOf(settingsPanel), clientID == null);
        boolean isConfigurationNode = this.model instanceof ResourceDescriptor && CONFIGURATION_NODE.matcher(((ResourceDescriptor) this.model).getResourceURI().getResourceURIString()).matches();
        setTabHidden(getIndexOf(configurationPanel), clientID == null && isConfigurationNode == false);
        if (isConfigurationNode)
        {
            configurationPanel.setClient(null);
        }
        boolean isConformanceNode = this.model instanceof ResourceDescriptor && CONFORMANCE_NODE.matcher(((ResourceDescriptor) this.model).getResourceURI().getResourceURIString()).matches();
        setTabHidden(getIndexOf(conformancePanel), clientID == null && isConformanceNode == false);
        if (isConformanceNode || clientID != null)
        {
            conformancePanel.setClient(clientID);
        }
        boolean isTasksNode = this.model instanceof ResourceDescriptor && TASKS_NODE.matcher(((ResourceDescriptor) this.model).getResourceURI().getResourceURIString()).matches();
        setTabHidden(getIndexOf(tasksPanel), clientID == null && isTasksNode == false);
        //on a client it's where tasks are run; on /tasks it's the library
        setTabText(getIndexOf(tasksPanel), clientID != null ? "Run" : "Tasks");
        if (isTasksNode || clientID != null)
        {
            tasksPanel.setClient(clientID);
        }
        if (isPackagesNode)
        {
            packagesPanel.setClient(packagesNode.group(1));
        }
        Matcher taskFile = this.model instanceof ResourceDescriptor ? TASK_FILE_NAME.matcher(((ResourceDescriptor) this.model).getResourceURI().getResourceURIString()) : null;
        boolean isTaskFile = taskFile != null && taskFile.matches();
        setTabHidden(getIndexOf(taskWorkbench), isTaskFile == false);
        if (isTaskFile)
        {
            taskWorkbench.setTask(taskFile.group(1));
        }
        if (clientID != null)
        {
            remoteFileBrowser.setClient(clientID, (ResourceDescriptor) this.model);
            comparePanel.setClient(clientID);
            packagesPanel.setClient(clientID);
            servicesPanel.setClient(clientID);
            selinuxPanel.setClient(clientID);
            settingsPanel.setClient(clientID);
            configurationPanel.setClient(clientID);
            remoteFileBrowser.setCompareWith(path -> {
                setCurrentIndex(getIndexOf(comparePanel));
                comparePanel.compareFrom(clientID, path);
            });
            remoteFileBrowser.setOpenInIntegrity(path -> {
                setCurrentIndex(getIndexOf(clientIntegrityPanel));
                clientIntegrityPanel.showPath(path);
            });
            clientReleasePanel.setClient(clientID);
            clientIntegrityPanel.setClient(clientID);
        }
        Matcher tagNode = this.model instanceof ResourceDescriptor ? TAG_NODE.matcher(((ResourceDescriptor) this.model).getResourceURI().getResourceURIString()) : null;
        boolean isTagNode = tagNode != null && tagNode.matches();
        setTabHidden(getIndexOf(groupPanel), isTagNode == false);
        boolean isAllClientsNode = this.model instanceof ResourceDescriptor && ALL_CLIENTS_NODE.matcher(((ResourceDescriptor) this.model).getResourceURI().getResourceURIString()).matches();
        boolean showsStatus = isAllClientsNode || isTagNode || clientID != null;
        setTabHidden(getIndexOf(statusPanel), showsStatus == false);
        if (isAllClientsNode)
        {
            statusPanel.showAll();
        }
        else if (isTagNode)
        {
            statusPanel.showTag(tagNode.group(1));
        }
        else if (clientID != null)
        {
            statusPanel.showClient(clientID);
        }
        if (isTagNode)
        {
            groupPanel.setTag(tagNode.group(1));
        }
        setTabHidden(getIndexOf(releasesPanel), isReleasesNode(this.model) == false);
        boolean isTicketsNode = this.model instanceof ResourceDescriptor && TICKETS_NODE.matcher(((ResourceDescriptor) this.model).getResourceURI().getResourceURIString()).matches();
        boolean seesTickets = ticketsPanel.maySee();
        boolean showsTickets = seesTickets && (isTicketsNode || isTagNode || clientID != null);
        setTabHidden(getIndexOf(ticketsPanel), showsTickets == false);
        if (showsTickets)
        {
            ticketsPanel.setScope(clientID, isTagNode ? tagNode.group(1) : null);
            int open = isTicketsNode ? 0 : ticketsPanel.openCount();
            setTabText(getIndexOf(ticketsPanel), open == 0 ? "Tickets" : "Tickets (" + open + ")");
        }
        String nodeURI = this.model instanceof ResourceDescriptor ? ((ResourceDescriptor) this.model).getResourceURI().getResourceURIString() : "";
        boolean isPublicFolder = publicFilesPanel.isPublicFolder(nodeURI);
        setTabHidden(getIndexOf(publicFilesPanel), isPublicFolder == false);
        if (isPublicFolder)
        {
            publicFilesPanel.setFolderURI(nodeURI);
        }
        setTabHidden(getIndexOf(integrityPanel), isIntegrityNode(this.model) == false);
        //a client's file in the repository can go back to the client
        Matcher clientFile = this.model instanceof ResourceDescriptor ? CLIENT_FILE.matcher(((ResourceDescriptor) this.model).getResourceURI().getResourceURIString()) : null;
        boolean isClientFile = clientFile != null && clientFile.matches() && contentFormatType != ContentFormatType.BINARY && length != null;
        setTabHidden(getIndexOf(clientCopyPanel), isClientFile == false);
        if (isClientFile)
        {
            clientCopyPanel.setFile(clientFile.group(1), clientFile.group(2), (ResourceDescriptor) this.model);
        }

        Matcher packagesNodeNow = this.model instanceof ResourceDescriptor ? CLIENT_PACKAGES.matcher(((ResourceDescriptor) this.model).getResourceURI().getResourceURIString()) : null;
        if (packagesNodeNow != null && packagesNodeNow.matches() && getCurrentIndex() != getIndexOf(packagesPanel))
        {
            //the packages node is its client's packages
            setCurrentIndex(getIndexOf(packagesPanel));
            openedOnItsOwnTab = true;
        }
        else if ((isTagNode || isAllClientsNode) && getCurrentIndex() != getIndexOf(statusPanel) && getCurrentIndex() != getIndexOf(groupPanel))
        {
            //clients, by-tag and a tag open on how their clients are doing
            setCurrentIndex(getIndexOf(statusPanel));
            openedOnItsOwnTab = true;
        }
        else if (clientID != null && getCurrentIndex() == getIndexOf(getDetailsContainerWidget()) && (wasShowing == null || wasShowing.equals("Details") || hasTab(wasShowing) == false))
        {
            //a client opens on how it's doing, rather than its node's details (unless it was on another tab a client has)
            setCurrentIndex(getIndexOf(statusPanel));
            openedOnItsOwnTab = true;
        }
        else if (isPublicFolder && getCurrentIndex() != getIndexOf(publicFilesPanel))
        {
            //public and its folders open on what's in them
            setCurrentIndex(getIndexOf(publicFilesPanel));
            openedOnItsOwnTab = true;
        }
        else if (isConfigurationNode && getCurrentIndex() != getIndexOf(configurationPanel))
        {
            setCurrentIndex(getIndexOf(configurationPanel));
            openedOnItsOwnTab = true;
        }
        else if (isConformanceNode && getCurrentIndex() != getIndexOf(conformancePanel))
        {
            setCurrentIndex(getIndexOf(conformancePanel));
            openedOnItsOwnTab = true;
        }
        else if (isTicketsNode && getCurrentIndex() != getIndexOf(ticketsPanel))
        {
            setCurrentIndex(getIndexOf(ticketsPanel));
            openedOnItsOwnTab = true;
        }
        else if (isTasksNode && getCurrentIndex() != getIndexOf(tasksPanel))
        {
            setCurrentIndex(getIndexOf(tasksPanel));
            openedOnItsOwnTab = true;
        }
        else if (schemaEditor != null && this.model instanceof ResourceDescriptor && CLIENT_OWN_POLICY.matcher(((ResourceDescriptor) this.model).getResourceURI().getResourceURIString()).matches() && getCurrentIndex() != getIndexOf(editContainerWidget) && (wasShowing == null || hasTab(wasShowing) == false))
        {
            //a client's own policy is there to be edited (and sent when saved)
            setCurrentIndex(getIndexOf(editContainerWidget));
            openedOnItsOwnTab = true;
        }
        else if (wasShowing != null && wasShowing.equals(tabName(getCurrentIndex())) == false && hasTab(wasShowing))
        {
            selectTab(wasShowing);
        }
        else if (isTabHidden(getCurrentIndex()))
        {
            showFirstTab();
        }
        //a panel that's already the current tab gets no tab change to load it
        else if (getCurrentIndex() == getIndexOf(releasesPanel) || getCurrentIndex() == getIndexOf(publicFilesPanel) || getCurrentIndex() == getIndexOf(integrityPanel) || getCurrentIndex() == getIndexOf(clientIntegrityPanel) || getCurrentIndex() == getIndexOf(clientReleasePanel) || getCurrentIndex() == getIndexOf(packagesPanel) || getCurrentIndex() == getIndexOf(servicesPanel) || getCurrentIndex() == getIndexOf(selinuxPanel) || getCurrentIndex() == getIndexOf(settingsPanel) || getCurrentIndex() == getIndexOf(configurationPanel) || getCurrentIndex() == getIndexOf(conformancePanel) || getCurrentIndex() == getIndexOf(tasksPanel) || getCurrentIndex() == getIndexOf(taskWorkbench) || getCurrentIndex() == getIndexOf(ticketsPanel))
        {
            showPendingWidget(getCurrentIndex());
        }
    }

    /**
     * The editor's tabs, made once: Content, Edit, Structure, Details, History and Diff. setContent fills them and hides the ones
     * that don't apply.
     */
    private void createTabs()
    {
        if (contentContainerWidget != null)
        {
            return;
        }
        // the editors sit in a box layout so they fill the tab, as they did when they were the tabs themselves
        this.addTab(statusPanel, "Status");
        //the releases node opens on its own panel
        this.addTab(releasesPanel, "Releases");
        this.addTab(publicFilesPanel, "Public files");
        //and /integrity on its own
        this.addTab(integrityPanel, "Integrity");
        contentContainerWidget = new WContainerWidget();
        contentLayout = new WVBoxLayout();
        contentLayout.setContentsMargins(0, 0, 0, 0);
        contentContainerWidget.setLayout(contentLayout);
        editContainerWidget = new WContainerWidget();
        editLayout = new WVBoxLayout();
        editLayout.setContentsMargins(0, 0, 0, 0);
        editContainerWidget.setLayout(editLayout);
        rawContainerWidget = new WContainerWidget();
        rawLayout = new WVBoxLayout();
        rawLayout.setContentsMargins(0, 0, 0, 0);
        rawContainerWidget.setLayout(rawLayout);
        structureContainerWidget = new WContainerWidget();
        structureLayout = new WVBoxLayout();
        structureLayout.setContentsMargins(0, 0, 0, 0);
        structureContainerWidget.setLayout(structureLayout);
        this.addTab(contentContainerWidget, "Content");
        this.addTab(editContainerWidget, "Edit");
        this.addTab(rawContainerWidget, "Raw");
        this.addTab(structureContainerWidget, "Structure");
        //a client's release: tags, pin and what it runs
        this.addTab(clientReleasePanel, "Release");
        //a client's own file system, live; after Details, so picking a client never waits on the client
        //the client's files: where looking at, comparing, importing and watching start
        this.addTab(remoteFileBrowser, "Files");
        //its file integrity: tracking, scans and changes
        this.addTab(clientIntegrityPanel, "Integrity");
        //a file or directory on two sides
        this.addTab(comparePanel, "Compare");
        //its installed packages: read, compared, and (next) made to match another client's
        this.addTab(packagesPanel, "Packages");
        //its services: started, stopped, restarted here; enabled only by its configuration policies
        this.addTab(servicesPanel, "Services");
        this.addTab(selinuxPanel, "SELinux");
        this.addTab(configurationPanel, "Configuration");
        this.addTab(settingsPanel, "Settings");
        //its policies' tests, or on /conformance the library
        this.addTab(conformancePanel, "Compliance");
        //running tasks from the library on it ("Run"), or on /tasks the library ("Tasks")
        this.addTab(tasksPanel, "Run");
        this.addTab(taskWorkbench, "Workbench");
        this.addTab(ticketsPanel, "Tickets");
        //a client's file kept here: push it back, compare it
        this.addTab(clientCopyPanel, "Client copy");
        //a tag's clients together
        this.addTab(groupPanel, "Group");
        //the node itself, as the repository keeps it: last, after whatever a node of its kind shows (Status, Configuration...)
        this.addTab(getDetailsContainerWidget(), "Details");
        this.addTab(getHistoryContainerWidget(), "History");
        this.addTab(getDiffWidget(), "Diff");
        // this might be able to be removed, but was put there when we we're using a background image
        contentContainerWidget.setAttributeValue("style", "background-color: rgba(255, 255, 255, 0.55);");
        currentChanged().addListener(this, (Integer index) -> showPendingWidget(index));
        currentChanged().addListener(this, (Integer index) -> rememberTab(index));
        //what changed while another tab showed - a policy's schedule, say - is shown on coming back
        currentChanged().addListener(this, (Integer index) -> {
            if (index == getIndexOf(statusPanel))
            {
                statusPanel.load();
            }
            //what changed while it wasn't showing (Check them all now, say, while on Status): it catches up
            if (index >= 0 && getWidget(index) instanceof QuietRefresh panel)
            {
                java.util.List<com.delcyon.capo.server.RepositoryChanges.Changes> kept = missed.remove(panel);
                if (kept != null)
                {
                    kept.forEach(panel::changed);
                }
            }
        });
    }

    /**
     * Puts the current content's editor (Edit) or element tree (Structure) into its tab - only when that tab is showing.
     * A widget put into a tab that isn't showing is measured there, so the XML element tree opened 2px wide.
     */
    private void showPendingWidget(int index)
    {
        if (schemaEditor != null && (index == getIndexOf(editContainerWidget) || index == getIndexOf(rawContainerWidget)))
        {
            //one editor, moved to whichever of the two is showing
            boolean raw = index == getIndexOf(rawContainerWidget);
            emptyLayout(raw ? editLayout : rawLayout);
            if ((raw ? rawLayout : editLayout).getCount() == 0)
            {
                (raw ? rawLayout : editLayout).addWidget(schemaEditor, 1);
            }
            if (raw)
            {
                schemaEditor.showText();
            }
            else
            {
                schemaEditor.showStructure();
            }
        }
        else if (index == getIndexOf(editContainerWidget) && pendingEditWidget != null && editLayout.getCount() == 0)
        {
            editLayout.addWidget(pendingEditWidget, 1);
        }
        else if (index == getIndexOf(structureContainerWidget) && pendingStructureWidget != null && structureLayout.getCount() == 0)
        {
            structureLayout.addWidget(pendingStructureWidget, 1);
        }
        else if (index == getIndexOf(remoteFileBrowser))
        {
            remoteFileBrowser.loadIfNeeded();
        }
        else if (index == getIndexOf(clientReleasePanel))
        {
            clientReleasePanel.load();
        }
        else if (index == getIndexOf(releasesPanel))
        {
            releasesPanel.load();
        }
        else if (index == getIndexOf(publicFilesPanel))
        {
            publicFilesPanel.load();
        }
        else if (index == getIndexOf(integrityPanel))
        {
            integrityPanel.load();
        }
        else if (index == getIndexOf(packagesPanel))
        {
            packagesPanel.load();
        }
        else if (index == getIndexOf(servicesPanel))
        {
            servicesPanel.load();
        }
        else if (index == getIndexOf(selinuxPanel))
        {
            selinuxPanel.load();
        }
        else if (index == getIndexOf(settingsPanel))
        {
            settingsPanel.load();
        }
        else if (index == getIndexOf(conformancePanel))
        {
            conformancePanel.load();
        }
        else if (index == getIndexOf(taskWorkbench))
        {
            taskWorkbench.load();
        }
        else if (index == getIndexOf(ticketsPanel))
        {
            ticketsPanel.load();
        }
        else if (index == getIndexOf(tasksPanel))
        {
            tasksPanel.load();
        }
        else if (index == getIndexOf(configurationPanel))
        {
            configurationPanel.load();
        }
        else if (index == getIndexOf(clientIntegrityPanel))
        {
            clientIntegrityPanel.load();
        }
    }

    /** a tab's name, without the count some show ("Tickets (2)" is Tickets): what's remembered and in the address */
    private String tabName(int index)
    {
        return getTabText(index).toString().replaceFirst(" \\(\\d+\\)$", "");
    }

    /** takes out a tab's widgets without deleting them - they're reused for the next node */
    private void emptyLayout(WVBoxLayout layout)
    {
        while (layout.getCount() > 0)
        {
            layout.removeWidget(layout.getItemAt(0).getWidget());
        }
    }

    /**
     * Several nodes picked in the tree: the clients among them - a client's node, a client under a tag, or a tag (all its
     * clients) - on the Group page together; nothing else is shown. Nodes that aren't clients are left out.
     */
    /** several clients are on the Group page (showGroup), not the model */
    private boolean showingGroup;

    public void showGroup(java.util.List<ResourceDescriptor> nodes)
    {
        java.util.LinkedHashSet<String> clients = new java.util.LinkedHashSet<String>();
        java.util.List<String> tags = new java.util.ArrayList<String>();
        for (ResourceDescriptor node : nodes)
        {
            String clientID = clientIDOf(node);
            Matcher tagNode = TAG_NODE.matcher(node.getResourceURI().getResourceURIString());
            if (clientID != null)
            {
                clients.add(clientID);
            }
            else if (tagNode.matches())
            {
                tags.add(tagNode.group(1));
                try
                {
                    clients.addAll(((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getReleaseService().clientsTagged(tagNode.group(1)));
                }
                catch (Exception exception)
                {
                    CapoWebApplication.exception(Level.WARNING, "Couldn't read the clients tagged " + tagNode.group(1), exception);
                }
            }
        }
        for (int index = 0; index < getCount(); index++)
        {
            setTabHidden(index, index != getIndexOf(groupPanel));
        }
        showingGroup = true;
        groupPanel.setTagless();
        groupPanel.setClients(new java.util.ArrayList<String>(clients), clients.isEmpty() ? "No clients among the nodes picked - pick clients or tags" : tags.isEmpty() ? "Clients picked" : "Clients picked (tagged " + String.join(", ", tags) + ", and any picked)");
        setCurrentIndex(getIndexOf(groupPanel));
    }

    /** the client id when the model is a client's own node in the repository (clients/<client>), otherwise null */
    private String clientIDOf(Object model)
    {
        if (model instanceof ResourceDescriptor == false)
        {
            return null;
        }
        String uri = ((ResourceDescriptor) model).getResourceURI().getResourceURIString();
        Matcher tagged = TAGGED_CLIENT.matcher(uri);
        if (tagged.matches())
        {
            return tagged.group(1);
        }
        Matcher matcher = CLIENT_NODE.matcher(uri);
        //by-tag, by-MAC, by-hostname are ways to the clients, not clients
        return matcher.matches() && matcher.group(1).startsWith("by-") == false ? matcher.group(1) : null;
    }

    /** the repository's /releases node */
    /** the schema a file is edited with, by where it is; null for none */
    private com.delcyon.capo.schema.SchemaModel schemaFor(Object model)
    {
        if (model instanceof ResourceDescriptor == false)
        {
            return null;
        }
        String uri = ((ResourceDescriptor) model).getResourceURI().getResourceURIString();
        if (INTEGRITY_POLICY_FILE.matcher(uri).matches() || INTEGRITY_MODIFICATION_FILE.matcher(uri).matches())
        {
            try
            {
                return ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getIntegrityPolicyService().getSchema();
            }
            catch (Exception exception)
            {
                CapoWebApplication.exception(Level.WARNING, "Couldn't load the integrity policy schema", exception);
            }
        }
        if (CONFIGURATION_FILE.matcher(uri).matches())
        {
            try
            {
                return ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getConfigurationService().getSchema();
            }
            catch (Exception exception)
            {
                CapoWebApplication.exception(Level.WARNING, "Couldn't load the configuration schema", exception);
            }
        }
        if (TASKS_FILE.matcher(uri).matches())
        {
            try
            {
                return ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getTaskService().getSchema();
            }
            catch (Exception exception)
            {
                CapoWebApplication.exception(Level.WARNING, "Couldn't load the tasks schema", exception);
            }
        }
        if (CONFORMANCE_FILE.matcher(uri).matches())
        {
            try
            {
                return ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getConformanceService().getSchema();
            }
            catch (Exception exception)
            {
                CapoWebApplication.exception(Level.WARNING, "Couldn't load the compliance schema", exception);
            }
        }
        if (CLIENT_POLICY_FILE.matcher(uri).matches())
        {
            try
            {
                return ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getConfigurationService().getClientPolicySchema();
            }
            catch (Exception exception)
            {
                CapoWebApplication.exception(Level.WARNING, "Couldn't load the client policy schema", exception);
            }
        }
        return null;
    }

    /**
     * Saves a file with a schema: an integrity policy or modification through the integrity service (which checks it
     * against the schema and, for a modification, its base); anything else only once it fits its schema.
     */
    private void saveWithSchema(String text)
    {
        String uri = ((ResourceDescriptor) model).getResourceURI().getResourceURIString();
        try
        {
            com.delcyon.capo.integrity.IntegrityPolicyService policyService = ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getIntegrityPolicyService();
            Matcher policyFile = INTEGRITY_POLICY_FILE.matcher(uri);
            Matcher modificationFile = INTEGRITY_MODIFICATION_FILE.matcher(uri);
            if (policyFile.matches())
            {
                String name = policyService.savePolicy(text);
                schemaEditor.setStatus("Saved policy " + name + (name.equals(policyFile.group(1)) ? "." : " (a new policy: its name isn't this file's)."), false);
            }
            else if (modificationFile.matches())
            {
                policyService.saveModification(modificationFile.group(1).equals("tags") ? com.delcyon.capo.integrity.IntegrityPolicyService.Target.tag : com.delcyon.capo.integrity.IntegrityPolicyService.Target.client, modificationFile.group(2), text);
                schemaEditor.setStatus("Saved.", false);
            }
            else
            {
                List<String> problems = schemaFor(model).validate(text);
                if (problems.isEmpty() == false)
                {
                    schemaEditor.setStatus("Not saved - it doesn't fit its schema:\n" + String.join("\n", problems), true);
                    return;
                }
                save(text);
                Matcher clientPolicy = CLIENT_OWN_POLICY.matcher(uri);
                if (clientPolicy.matches())
                {
                    //a client's own policy: saved, it goes to the client - which can take a while, so it says so
                    String clientID = clientPolicy.group(1);
                    //save() refreshed the view: the editor showing now is a new one
                    WSchemaEditor editor = schemaEditor;
                    editor.afterSave("Saved here; sending it to " + nameOf(clientID), () -> ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getTaskService().sendPolicy(clientID, text, false),
                            (com.delcyon.capo.tasks.TaskService.Allowed sent) -> editor.setStatus(sent.written ? "Saved, and sent: " + sent.message
                                    : "Saved here, but not sent - the server can't write " + nameOf(clientID) + "'s policy (" + sent.message + "). On " + nameOf(clientID) + ", as root, take it with " + sent.path.replaceFirst("/config/policy\\.xml$", "") + "/bin/capo-client.sh policy update", sent.written == false),
                            exception -> editor.setStatus("Saved here, but couldn't send it to " + nameOf(clientID) + ": " + exception.getMessage(), true));
                }
                else
                {
                    schemaEditor.setStatus("Saved.", false);
                }
            }
            this.content = text;
        }
        catch (Exception exception)
        {
            schemaEditor.setStatus("Not saved: " + exception.getMessage(), true);
        }
    }

    private boolean isIntegrityNode(Object model)
    {
        return model instanceof ResourceDescriptor && INTEGRITY_NODE.matcher(((ResourceDescriptor) model).getResourceURI().getResourceURIString()).matches();
    }

    private boolean isReleasesNode(Object model)
    {
        return model instanceof ResourceDescriptor && RELEASES_NODE.matcher(((ResourceDescriptor) model).getResourceURI().getResourceURIString()).matches();
    }

    /** the browser keeps the tab last looked at, so a new session (the server restarted) opens it again */
    public static final String TAB_COOKIE = "capoTab";

    /** the tab last chosen by hand (or restored), which a newly selected node opens on when it has it */
    private String chosenTab;
    /** more than 0 while a node's tabs are being set up: the tab changes then aren't anyone's choice */
    private int settingUp;
    /** the node just set up opens on a tab of its own (the packages node on Packages, a tag on Status...) */
    private boolean openedOnItsOwnTab;

    private void rememberTab(int index)
    {
        if (index < 0 || index >= getCount())
        {
            return;
        }
        if (settingUp == 0)
        {
            chosenTab = tabName(index);
        }
        locateTab(index);
        try
        {
            eu.webtoolkit.jwt.WApplication.getInstance().setCookie(TAB_COOKIE, java.net.URLEncoder.encode(tabName(index), java.nio.charset.StandardCharsets.UTF_8), 365 * 24 * 3600);
        }
        catch (RuntimeException notNow)
        {
            //no request to set it on: the next change will
        }
    }

    /** shows the tab with this text, if the node has it showing (and other nodes open on it too); false if it doesn't */
    public boolean selectTab(String text)
    {
        for (int index = 0; index < getCount(); index++)
        {
            if (isTabHidden(index) == false && tabName(index).equals(text))
            {
                setCurrentIndex(index);
                chosenTab = text;
                return true;
            }
        }
        return false;
    }

    /** whether the node has a tab with this text showing */
    private boolean hasTab(String text)
    {
        for (int index = 0; index < getCount(); index++)
        {
            if (isTabHidden(index) == false && tabName(index).equals(text))
            {
                return true;
            }
        }
        return false;
    }

    private void showFirstTab()
    {
        for (int index = 0; index < getCount(); index++)
        {
            if (isTabHidden(index) == false)
            {
                setCurrentIndex(index);
                return;
            }
        }
    }

    /**
     * this widget is here to simply add comcolor codeing to the content to make it more readable, but is ALWAYS readonly.
     * 
     * @return
     */
    private WAceEditor getFormattedContentDisplay()
    {
        if (formattedContentDisplay == null)
        {
            formattedContentDisplay = new WAceEditor();
            formattedContentDisplay.setTheme(Theme.eclipse); // TODO set via user preference
            formattedContentDisplay.setReadOnly(true);
        }
        return formattedContentDisplay;
    }

    /**
     * This is the widget which actually edit's the content
     * 
     * @return
     */
    private WAceEditor getAceEditor()
    {
        if (aceEditor == null)
        {
            aceEditor = new WAceEditor();
            aceEditor.setTheme(Theme.tomorrow);
            // add a save listen to the editor
            aceEditor.save().addListener(this, this::save);
        }
        return aceEditor;
    }

    private WXMLEditor getXmlEditor()
    {
    	if(xmlEditor == null)
    	{
    		xmlEditor = new WXMLEditor();
    	}
    	return xmlEditor;
    }
    
    
    /**
     * this will save the 'content' to the 'model', then call refresh
     */
    private void save(String content)
    {
        try
        {
            ((CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).requireEditPath(((ResourceDescriptor) model).getResourceURI().getResourceURIString());

            // update content
            WCapoResourceEditor.this.content = content;

            Versionable versionableModel = null;
            if (model instanceof Versionable && ((Versionable) model).isVersioned())
            {
                versionableModel = (Versionable) model;
            }

            // checkout if we need too
            if (versionableModel != null)
            {
                versionableModel.checkout();
            }

            // then save
            ((ResourceDescriptor) model).writeBlock(null, content.getBytes());

            // checkin if we need too
            if (versionableModel != null)
            {
                versionableModel.checkin();
            }

            // refresh the view
            refresh();
        }
        catch (Exception exception)
        {
        	CapoWebApplication.exception(Level.SEVERE, "Error saving", exception);
        }

    };

    /**
     * @return the text content of this detail pane
     */
    public String getContent()
    {
        return content;
    }

    /**
     * @param model
     *            , can be either a resource descriptor or DOM element.
     */
    /** tells you a repository node being edited changed on the server, rather than reloading over the edit */
    private WChangedNotice changedNotice;

    /** what changed while a panel's tab wasn't showing, told it when it's shown */
    private final java.util.Map<QuietRefresh, java.util.List<com.delcyon.capo.server.RepositoryChanges.Changes>> missed = new java.util.IdentityHashMap<QuietRefresh, java.util.List<com.delcyon.capo.server.RepositoryChanges.Changes>>();

    /** the most kept for one panel: the latest */
    private static final int MISSED_KEPT = 40;

    /**
     * Brings the showing tab up to date with the repository: a panel keeps up by itself (QuietRefresh); a repository
     * node's own tabs reload it when someone else changed it - Content, Details and History quietly, Raw, Edit and
     * Structure (where it may be being edited) by a notice with Reload.
     */
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        eu.webtoolkit.jwt.WWidget showing = getCurrentIndex() < 0 ? null : getWidget(getCurrentIndex());
        //the panels on the other tabs are told when they're shown: none shows what's since been replaced
        for (int index = 0; index < getCount(); index++)
        {
            if (getWidget(index) != showing && getWidget(index) instanceof QuietRefresh panel)
            {
                java.util.List<com.delcyon.capo.server.RepositoryChanges.Changes> kept = missed.computeIfAbsent(panel, key -> new java.util.ArrayList<com.delcyon.capo.server.RepositoryChanges.Changes>());
                kept.add(changes);
                if (kept.size() > MISSED_KEPT)
                {
                    kept.remove(0);
                }
            }
        }
        if (showingGroup)
        {
            if (groupPanel instanceof QuietRefresh)
            {
                ((QuietRefresh) groupPanel).changed(changes);
            }
            return;
        }
        if (showing instanceof QuietRefresh)
        {
            ((QuietRefresh) showing).changed(changes);
            return;
        }
        if (model == null || model.getResourceURI() == null)
        {
            return;
        }
        String path = model.getResourceURI().getResourceURIString().replaceFirst("^[a-z]+:", "").replaceAll("/+", "/");
        if (path.length() > 1 && path.endsWith("/"))
        {
            path = path.substring(0, path.length() - 1);
        }
        if (changes.changedElsewhere(path, eu.webtoolkit.jwt.WApplication.getInstance().getSessionId()) == false)
        {
            return;
        }
        ResourceDescriptor changedModel = model;
        if (showing == rawContainerWidget || showing == editContainerWidget || showing == structureContainerWidget)
        {
            if (changedNotice == null)
            {
                changedNotice = new WChangedNotice();
            }
            changedNotice.show(model.getLocalName() + " changed on the server", () -> {
                if (model == changedModel)
                {
                    setModel(changedModel);
                }
            });
        }
        else
        {
            setModel(changedModel);
        }
    }

    public void setModel(ResourceDescriptor model)
    {
        if (changedNotice != null)
        {
            changedNotice.dismiss();
        }
        //back from a group: whatever it is, it's shown afresh
        boolean differentNode = this.model != model || showingGroup;
        showingGroup = false;
        this.model = model;

        // keep all of our variable as nulls, so we don't get weird on each model reset
        String content = null;
        String contentType = null;
        ContentFormatType contentFormatType = null;
        String mimeType = null;
        getCreateContentButton().setHidden(true);
        long length = 0l;

        if (this.model instanceof Element)
        {
            getAttributeTableView().setModel(new DomItemModel((Element) this.model, DomUse.ATTRIBUTES));
            // set some decent defaults for xml data
            content = ((Element) this.model).getTextContent();
            contentFormatType = ContentFormatType.XML;
            contentType = XML_CONTENT_TYPE;
        }
        else if (this.model instanceof ResourceDescriptor)
        {
            // go ahead a cast here so we can have some cleaner looking code
            ResourceDescriptor resourceDescriptor = (ResourceDescriptor) this.model;
            getAttributeTableView().setModel(new ResourceDescriptorItemModel(resourceDescriptor, DomUse.ATTRIBUTES));
            try
            {
                if (resourceDescriptor instanceof Versionable)
                {
                    List<ContentMetaData> versionHistory = ((Versionable) resourceDescriptor).getVersionHistory();
                    for (ContentMetaData contentMetaData : versionHistory)
                    {
                        if(contentMetaData.getValue("isBaseVersion").equals("true"))
                        {
                            this.currentVersionName  = contentMetaData.getValue("versionName");
                        }
                    }
                    getHistoryTableView().setModel(new WContentMetaDataItemModel(versionHistory, "isBaseVersion,Current", "versionTimeStamp,Date", "versionName,Version", "mimeType", "MD5", "size", "contentFormatType,Type"));
                }
            }
            catch (Exception e1)
            {

            	CapoWebApplication.exception(Level.SEVERE, "Error getting base version", e1);
            }
            try
            {
                // used to be a container check here, but doesn't make since when backing is JCR

                // start figuring out what kind of data we're dealing with
                contentFormatType = resourceDescriptor.getResourceMetaData(null).getContentFormatType();
                mimeType = resourceDescriptor.getResourceMetaData(null).getValue(MimeTypeFilterInputStream.MIME_TYPE_ATTRIBUTE);

                // default mimetype to empty string so we don't have to litter null checks every where
                if (mimeType == null)
                {
                    mimeType = EMPTY_STRING;
                }

                length = resourceDescriptor.getResourceMetaData(null).getLength();

                // figure out the contentType. Content type basically matches up to any available ACE mode in the ace editor
                if (contentFormatType == ContentFormatType.TEXT || contentFormatType == ContentFormatType.NO_CONTENT)
                {
                    if (contentFormatType == ContentFormatType.NO_CONTENT)
                    {
                        // no content? enable the create button
                        getCreateContentButton().setHidden(false);
                    }
                    else
                    {// other wise use the data we have in the model
                        resourceDescriptor.getResourceState();
                        content = new String(resourceDescriptor.readBlock(null));
                        resourceDescriptor.reset(State.OPEN);
                    }

                    // see if the node name has some sort of clue as to the editor mode to use
                    String localName = resourceDescriptor.getLocalName();
                    if (localName.indexOf(EXTENTION_DELIMITER) <= 0) // check for extension
                    {
                        // ok, well what about the mime type
                        if (mimeType.equalsIgnoreCase(APPLICATION_X_SHELLSCRIPT))
                        {
                            // to bad we only know one type.. :-(
                            contentType = SHELL_CONTENT_TYPE;
                        }
                    }
                    else
                    // use extension
                    {
                        // sure hope this matches up to some available ACE editor mode
                        contentType = localName.substring(localName.indexOf(EXTENTION_DELIMITER) + 1);
                    }
                }

                // ok, this is XML not text, so put the editor in XML mode
                // TODO once we become namespace aware, we should use somesort of scheme aware xml editor, for known XML schemas
                else if (contentFormatType == ContentFormatType.XML)
                {
                    resourceDescriptor.getResourceState();
                    content = new String(resourceDescriptor.readBlock(null));
                    resourceDescriptor.reset(State.OPEN);
                    contentType = XML_CONTENT_TYPE;
                }
                // looks like we have some binary content here, and it's not an image, lets dump it to a nice hex output
                // TODO this should probably not default to showing the binary, but present the user with the option to view binary content
                // unless it's a registered mimetype, that the user, or admin has set in their preferences or something.
                else if (contentFormatType == ContentFormatType.BINARY && length < 70000l && mimeType.startsWith(MIMETYPE_IMAGE_PREFIX) == false)
                {
                    byte[] bytes = resourceDescriptor.readBlock(null);
                    resourceDescriptor.reset(State.OPEN);
                    content = HexUtil.dump(bytes);
                    contentType = HEX_CONTENT_TYPE;

                }

            }
            catch (Exception e)
            {
            	CapoWebApplication.exception(Level.SEVERE, "Error setting model", e);
            }
        }

        setContent(content, contentType, contentFormatType, mimeType, length);
        if (differentNode && openedOnItsOwnTab == false)
        {
            //a node picked in the tree opens on the tab last chosen when it has it (one client's Compliance, then
            //another's), else on its first tab
            settingUp++;
            try
            {
                if (chosenTab == null || hasTab(chosenTab) == false || selectTab(chosenTab) == false)
                {
                    showFirstTab();
                }
            }
            finally
            {
                settingUp--;
            }
        }
        //the tab showing gets its content even when it was already the current one
        showPendingWidget(getCurrentIndex());
        //a new node: the address says its tab, and what that tab shows of it
        locateTab(getCurrentIndex());
        modelChanged.trigger();
    }

    /** the node shown again, on the same tab: how clients are named changed */
    public void reshow()
    {
        if (model != null)
        {
            setModel(model);
        }
    }

    /** puts the tab showing (and its panel's view, item...) in the address */
    private void locateTab(int index)
    {
        if (index < 0 || index >= getCount())
        {
            return;
        }
        located("tab", tabName(index));
        if (getWidget(index) instanceof Located panel)
        {
            panel.reportLocation();
        }
    }


    /**
     * This just empty out any content from the model, then refreshes the widget
     */
    public void clearContent()
    {
        try
        {
            ((CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).requireEditPath(((ResourceDescriptor) model).getResourceURI().getResourceURIString());
            ((ResourceDescriptor) WCapoResourceEditor.this.model).writeBlock(null, EMPTY_STRING.getBytes());
            refresh();
        }
        catch (Exception e)
        {
        	CapoWebApplication.exception(Level.SEVERE, "Error clearing content", e);
        }
    }

    private WContainerWidget getDetailsContainerWidget()
    {
        if (detailsContainerWidget == null)
        {
            detailsContainerWidget = new WContainerWidget();
            WAnchor anchor = new WAnchor(getDownloadLink(), "Download"); // this is a link so "save as" will work
            getDownloadLink().setTarget(LinkTarget.NewWindow);
            //anchor.setTarget(AnchorTarget.TargetNewWindow);
            upload = new WFileUpload();
            upload.setFileTextSize(10000); // needed to get a basic starting point on the progress apparently
            upload.setProgressBar(new WProgressBar());

            // fired when the user selects a file to upload, which we use to indicate that we'd like to start uploading
            upload.changed().addListener(this, upload::upload);

            // trigger that gets called once a file is done uploading
            upload.uploaded().addListener(this, this::fileUploaded);

            // TODO This upload error has to be processed. We really need an error dialog
            upload.fileTooLarge().addListener(this, () -> System.err.println("error, too large"));

            // clean content button.
            WPushButton clearContentPushButton = new WPushButton("Clear Content");
            clearContentPushButton.clicked().addListener(this, this::clearContent);

            // checkin version button
            WPushButton checkinVersionPushButton = new WPushButton("Track Versions");
            checkinVersionPushButton.clicked().addListener(this, this::makeVersionable);

            // //checkout version button
            // WPushButton checkoutVersionPushButton = new WPushButton("Check Out");
            // checkoutVersionPushButton.clicked().addListener(this, this::checkoutContent);

            detailsContainerWidget.addWidget(upload);
            detailsContainerWidget.addWidget(anchor);
            detailsContainerWidget.addWidget(clearContentPushButton);
            detailsContainerWidget.addWidget(getCreateContentButton());
            detailsContainerWidget.addWidget(checkinVersionPushButton);
            // detailsContainerWidget.addWidget(checkoutVersionPushButton);
            detailsContainerWidget.addWidget(getAttributeTableView());

        }
        return detailsContainerWidget;
    }

    private WContainerWidget getHistoryContainerWidget()
    {
        if (historyContainerWidget == null)
        {
            historyContainerWidget = new WContainerWidget();

            // checkin version button
            WPushButton checkinVersionPushButton = new WPushButton("Check In");
            checkinVersionPushButton.clicked().addListener(this, this::checkinContent);

            // checkout version button
            WPushButton checkoutVersionPushButton = new WPushButton("Check Out");
            checkoutVersionPushButton.clicked().addListener(this, this::checkoutContent);

            // checkout version button
            WPushButton restoreSelectedVersionPushButton = new WPushButton("Restore Selected");
            restoreSelectedVersionPushButton.disable();
            restoreSelectedVersionPushButton.clicked().addListener(this, this::restoreSelected);
            getHistoryTableView().selectionChanged().addListener(this, () -> processSelectionEvent(getHistoryTableView(), restoreSelectedVersionPushButton));
            modelChanged.addListener(this, restoreSelectedVersionPushButton::disable);

            // checkout version button
            WPushButton deleteSelectedVersionPushButton = new WPushButton("Delete Selected");
            deleteSelectedVersionPushButton.clicked().addListener(this, this::deleteSelected);
            getHistoryTableView().selectionChanged().addListener(this, () -> processSelectionEvent(getHistoryTableView(), deleteSelectedVersionPushButton));
            modelChanged.addListener(this, deleteSelectedVersionPushButton::disable);

            // diff version button
            WPushButton diffSelectedVersionPushButton = new WPushButton("Diff Selected");
            diffSelectedVersionPushButton.clicked().addListener(this, this::diffSelected);
            getHistoryTableView().selectionChanged().addListener(this, () -> processSelectionEvent(getHistoryTableView(), diffSelectedVersionPushButton));
            modelChanged.addListener(this, diffSelectedVersionPushButton::disable);

            historyContainerWidget.addWidget(checkinVersionPushButton);
            historyContainerWidget.addWidget(checkoutVersionPushButton);
            historyContainerWidget.addWidget(restoreSelectedVersionPushButton);
            historyContainerWidget.addWidget(deleteSelectedVersionPushButton);
            historyContainerWidget.addWidget(diffSelectedVersionPushButton);
            historyContainerWidget.addWidget(getHistoryTableView());

        }
        return historyContainerWidget;
    }

    private void processSelectionEvent(WAbstractItemView abstractItemView, WWidget widget)
    {
        if (abstractItemView.getSelectedIndexes() == null || abstractItemView.getSelectedIndexes().isEmpty())
        {
            widget.disable();
        }
        else
        {
            widget.enable();
        }
    }

    private void deleteSelected()
    {
        SortedSet<WModelIndex> selectedIndexes = getHistoryTableView().getSelectedIndexes();
        if (selectedIndexes != null && selectedIndexes.isEmpty() == false)
        {
            WModelIndex selectedIndex = selectedIndexes.first();
            try
            {
                ((Versionable) this.model).remove(((ContentMetaData) selectedIndex.getInternalPointer()).getResourceURI().getResourceURIString());
                refresh();
            }
            catch (Exception exception)
            {
            	CapoWebApplication.exception(Level.SEVERE, "Error deleting selected", exception);
            }
        }
    }

    private void restoreSelected()
    {
        SortedSet<WModelIndex> selectedIndexes = getHistoryTableView().getSelectedIndexes();
        if (selectedIndexes != null && selectedIndexes.isEmpty() == false)
        {
            WModelIndex selectedIndex = selectedIndexes.first();
            try
            {
                ((Versionable) this.model).restore(((ContentMetaData) selectedIndex.getInternalPointer()).getResourceURI().getResourceURIString());
                refresh();
            }
            catch (Exception exception)
            {
            	CapoWebApplication.exception(Level.SEVERE, "error restoring selected", exception);
            }
        }
    }

    /**
     * Generate a diff between the current version, and a selected version
     */
    private void diffSelected()
    {
        SortedSet<WModelIndex> selectedIndexes = getHistoryTableView().getSelectedIndexes();
        if (selectedIndexes != null && selectedIndexes.isEmpty() == false)
        {
            WModelIndex selectedIndex = selectedIndexes.first();
            try
            {
                String versionURI = ((Versionable) this.model).getVersion((((ContentMetaData) selectedIndex.getInternalPointer()).getResourceURI().getResourceURIString()));
                ResourceDescriptor versionResourceDescriptor = CapoApplication.getDataManager().getResourceDescriptor(null, versionURI);

                ContentFormatType contentFormatType = ((ResourceDescriptor) this.model).getResourceMetaData(null).getContentFormatType();
                ContentFormatType versionContentFormatType = versionResourceDescriptor.getResourceMetaData(null).getContentFormatType();
                if (versionContentFormatType.ordinal() > contentFormatType.ordinal())
                {
                    contentFormatType = versionContentFormatType;
                }

                if (contentFormatType == ContentFormatType.XML)
                {
                    XMLDiff xmlDiff = new XMLDiff();
                    Element diffelement = xmlDiff.getDifferences(versionResourceDescriptor.readXML(null), ((ResourceDescriptor) this.model).readXML(null));
                    XPath.dumpNode(diffelement, System.out);
                }
                else if (contentFormatType == ContentFormatType.TEXT)
                {
                    Diff diff = new Diff(versionResourceDescriptor.getInputStream(null), ((ResourceDescriptor) this.model).getInputStream(null), TokenList.NEW_LINE);
                    getDiffWidget().setHeaders(((ContentMetaData) selectedIndex.getInternalPointer()).getValue("versionName"),"Current ("+currentVersionName+")");
                    getDiffWidget().setDiff(diff.getDifferences(), DiffFormat.CAPO);
                }
//TODO do we really want to DISPLAY BINARY DIFFS, seems like a lot of work for not a lot of benefit.
//                {
//                    ByteArrayOutputStream baseByteArrayOutputStream = new ByteArrayOutputStream();
//                    StreamUtil.readInputStreamIntoOutputStream(versionResourceDescriptor.getInputStream(null), baseByteArrayOutputStream);
//                    ByteArrayOutputStream modByteArrayOutputStream = new ByteArrayOutputStream();
//                    StreamUtil.readInputStreamIntoOutputStream( ((ResourceDescriptor) this.model).getInputStream(null), modByteArrayOutputStream);
//                    Diff diff = new Diff(HexUtil.bytesToHex(baseByteArrayOutputStream.toByteArray()),HexUtil.bytesToHex(modByteArrayOutputStream.toByteArray()));
//                    //byte[] diffs = diff.getDifferencesAsBytes();
//                    getDiffWidget().setDiff(diff.getDifferences(), DiffFormat.CAPO);
//                    //System.out.println(new String(diffs));
//                }

                this.setTabHidden(this.getIndexOf(getDiffWidget()), false);
                this.setCurrentIndex(this.getIndexOf(getDiffWidget()));
            }
            catch (Exception e)
            {
            	CapoWebApplication.exception(Level.SEVERE, "Error diffing selected", e);
            }
        }
    }

    private WDiffWidget getDiffWidget()
    {
        if (diffWidget == null)
        {
            diffWidget = new WDiffWidget();
        }

        return diffWidget;
    }

    /**
     * This just create the attribute table for the model
     * 
     * @return
     */
    private WTableView getHistoryTableView()
    {
        if (historyTableView == null)
        {
            historyTableView = new WTableView();
            historyTableView.addStyleClass("bg-transparent");
            historyTableView.setItemDelegateForColumn(0, new WCSSItemDelegate("font-weight: bold;"));
            historyTableView.setSortingEnabled(true);
            historyTableView.setSelectable(true);
            historyTableView.setAlternatingRowColors(true);
            historyTableView.setColumnResizeEnabled(true);
            historyTableView.setColumnAlignment(0, AlignmentFlag.Right);
            historyTableView.setColumnWidth(1, new WLength(500));
            historyTableView.setSelectionMode(SelectionMode.Single);
            historyTableView.doubleClicked().addListener(this,this::historyDoubleClicked);
        }
        return historyTableView;
    }

    private void historyDoubleClicked(WModelIndex index,WMouseEvent event)
    {
        SortedSet<WModelIndex> indexes = new TreeSet<WModelIndex>();
        indexes.add(index);
        getHistoryTableView().setSelectedIndexes(indexes);        
        diffSelected();
    }
    
    private void makeVersionable()
    {
        try
        {
            ((CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).requireEditPath(((ResourceDescriptor) model).getResourceURI().getResourceURIString());
            int currentIndex = getCurrentIndex();
            ((ResourceDescriptor) model).performAction(null, Action.CHECKOUT);
            ((ResourceDescriptor) model).performAction(null, Action.CHECKIN);
            setTabHidden(getIndexOf(getHistoryContainerWidget()), false);
            refresh();
            setCurrentIndex(currentIndex);
        }
        catch (Exception exception)
        {           
            CapoWebApplication.exception(Level.SEVERE, "Error making versionale", exception);
        }
    }

    private void checkinContent()
    {

        try
        {
            ((CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).requireEditPath(((ResourceDescriptor) model).getResourceURI().getResourceURIString());
            if (model != null)
            {
                ((ResourceDescriptor) model).performAction(null, Action.CHECKIN);
                refresh();
            }
        }
        catch (Exception e)
        {
        	CapoWebApplication.exception(Level.SEVERE, "Error checkin content", e);
        }

    }

    private void checkoutContent()
    {

        try
        {
            ((CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).requireEditPath(((ResourceDescriptor) model).getResourceURI().getResourceURIString());
            if (model != null)
            {
                ((ResourceDescriptor) model).performAction(null, Action.CHECKOUT);
            }
        }
        catch (Exception e)
        {
        	CapoWebApplication.exception(Level.SEVERE, "Error checking out content", e);
        }

    }

    /**
     * Handles file upload event
     */
    private void fileUploaded()
    {
        try
        {
            ((CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).requireEditPath(((ResourceDescriptor) model).getResourceURI().getResourceURIString());
            Versionable versionableModel = null;
            if (model instanceof Versionable && ((Versionable) model).isVersioned())
            {
                versionableModel = (Versionable) model;
            }

            // checkout if we need too
            if (versionableModel != null)
            {
                versionableModel.checkout();
            }

            // we always get the first uploaded file, as we don't allow multiple files here
            List<UploadedFile> uploadedFiles = upload.getUploadedFiles();
            String tempFileName = uploadedFiles.get(0).getSpoolFileName();
            File tempFile = new File(tempFileName);
            // once we have a handle on the file, stream it into our resource descriptor
            // This is a little crazy, i'd rather pass a pointer around, but we're dealing with streams and jcr and all sorts of stuff
            OutputStream outputStream = ((ResourceDescriptor) WCapoResourceEditor.this.model).getOutputStream(null);
            StreamUtil.readInputStreamIntoOutputStream(new FileInputStream(tempFile), outputStream);
            outputStream.close();

            // checkin if we need too
            if (versionableModel != null)
            {
                versionableModel.checkin();
            }

            refresh();
        }
        catch (Exception e)
        {
        	CapoWebApplication.exception(Level.SEVERE, "Uploaded file couldn't be saved ", e);
        }

    }

    /**
     * Exposed download link so that we can change the backing model when needed.
     * 
     * @return
     */
    private WLink getDownloadLink()
    {
        if (downloadLink == null)
        {
            downloadLink = new WLink();
        }
        return downloadLink;
    }

    /**
     * just creates the create content button, privately exposed, so it can be enabled and disabled accordingly
     * 
     * @return
     */
    private WWidget getCreateContentButton()
    {
        if (createContentPushButton == null)
        {
            createContentPushButton = new WPushButton("Create Content");
            createContentPushButton.clicked().addListener(this, this::createContent);
        }
        return createContentPushButton;
    }

    /**
     * This will create an empty place holder for some text content on an empty node
     */
    private void createContent()
    {
        setContent(EMPTY_STRING, contentType, contentFormatType, mimeType, length);
    }

    /**
     * This just create the attribute table for the model
     * 
     * @return
     */
    private WTableView getAttributeTableView()
    {
        if (attributeTableView == null)
        {
            attributeTableView = new WTableView();
            attributeTableView.addStyleClass("bg-transparent");
            attributeTableView.setItemDelegateForColumn(0, new WCSSItemDelegate("font-weight: bold;"));
            attributeTableView.setSortingEnabled(true);
            attributeTableView.setSelectable(true);
            attributeTableView.setAlternatingRowColors(true);
            attributeTableView.setColumnResizeEnabled(true);
            attributeTableView.setColumnAlignment(0, AlignmentFlag.Right);
            attributeTableView.setColumnWidth(1, new WLength(500));
            attributeTableView.setSelectionMode(SelectionMode.Single);
        }
        return attributeTableView;
    }

    /**
     * Will refresh all of the data from the model.
     */
    @Override
    public void refresh()
    {
        try
        {
        	//a group of clients is showing: the last single node isn't
        	if(model != null && showingGroup == false)
        	{
        		model.getResourceMetaData(null).refresh();
        		model.advanceState(State.CLOSED, null);
        		model.reset(State.OPEN);
        		((ResourceDescriptorItemModel) getAttributeTableView().getModel()).reload();
        		setModel(model);
        	}
        }
        catch (Exception e)
        {
        	CapoWebApplication.exception(Level.SEVERE, "Error refreshing", e);
        }

        super.refresh();
    }

}
