
package com.delcyon.capo.webapp.servlets;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.EnumSet;
import java.util.logging.Level;

import javax.jcr.Session;

import org.w3c.dom.Document;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.resourcemanager.ResourceDescriptor.Action;
import com.delcyon.capo.resourcemanager.ResourceDescriptor.State;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.jackrabbit.CapoJcrServer;
import com.delcyon.capo.webapp.widgets.WCapoResourceExplorer;
import com.delcyon.capo.webapp.widgets.WCapoSearchControl;
import com.delcyon.capo.webapp.widgets.WConsoleWidget;
import com.delcyon.capo.webapp.widgets.WXmlNavigationBar;
import com.delcyon.capo.xml.dom.ResourceDocument;

import eu.webtoolkit.jwt.AlignmentFlag;
import eu.webtoolkit.jwt.LinkType;
import eu.webtoolkit.jwt.PositionScheme;
import eu.webtoolkit.jwt.Signal1.Listener;
import eu.webtoolkit.jwt.StandardButton;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WBootstrapTheme;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WEnvironment;
import eu.webtoolkit.jwt.WGridLayout;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLink;
import eu.webtoolkit.jwt.WMessageBox;

public class CapoWebApplication extends WApplication {
	
	
	    
    private WContainerWidget rootContainerWidget;
	private WGridLayout rootLayout;
	private WCapoResourceExplorer capoResourceExplorer;	
	private ResourceDocument document;
    private Session jcrSession;
    private WCapoSearchControl capoSearchControl;
    private WXmlNavigationBar navigation;
    private WConsoleWidget consoleWidget;
    private Listener<String> consoleListener;
    /** stops this page hearing about repository changes */
    private Runnable stopHearingChanges;
    
	public CapoWebApplication(WEnvironment env, boolean embedded) {
        super(env);
        WBootstrapTheme bootstrapTheme = new WBootstrapTheme();
        setTheme(bootstrapTheme);
        useStyleSheet(new WLink("/wr/css/local.css"));
        //setCssTheme("polished");
        setTitle("Capo");
        require("/wr/ace/ace.js");
        WApplication.getInstance().enableUpdates(true);
        try
        {
            jcrSession = CapoJcrServer.createSession();
            //this page's own saves are tagged with its session: it doesn't tell itself something changed elsewhere
            jcrSession.getWorkspace().getObservationManager().setUserData(getSessionId());
            createUI();
            hearChanges();
        }
        catch (Exception exception)
        {        
            CapoWebApplication.exception(Level.SEVERE, "error creating UI", exception);
        }
    }

	public Session getJcrSession()
    {
        return this.jcrSession;
    }
	
    private void createUI() throws Exception
    {
        rootContainerWidget = getRoot();
        rootContainerWidget.setPadding(new WLength(0));
        rootContainerWidget.setLayout(getRootLayout());
       
        //WApplication.getInstance().internalPathChanged().addListener(this, this::processInternalPathChanged);
        
        
        getRootLayout().addWidget(getNavigationContainer(),0,0);              
        getRootLayout().addWidget(getCapoResourceExplorer(),1,0);
        getNavigationContainer().setLayoutItem(getRootLayout().getItemAt(1));
        //getRootLayout().addWidget(getConsoleWidget(),2,0);

        //FileResourceType fileResourceType = new FileResourceType();
        //ResourceDescriptor resourceDescriptor = fileResourceType.getResourceDescriptor("file:/");
        //the whole tree, with the place the address names (where the person was) opened in it
        String startingPath = WApplication.getInstance().getInternalPath();
        ResourceDescriptor resourceDescriptor = CapoApplication.getDataManager().getResourceDescriptor(null, "repo:/");
        //ResourceDescriptor resourceDescriptor2 = CapoApplication.getDataManager().getResourceDirectory("CLIENTS_DIR");
        //ResourceDocumentBuilder documentBuilder = new ResourceDocumentBuilder();
        //document = (ResourceDocument) documentBuilder.buildDocument(resourceDescriptor2);

        getCapoResourceExplorer().setRootResourceDescriptor(resourceDescriptor);
        //a page's address (Documentation > Installing a client, Admin > Console...) isn't a place in the repository
        if (CapoApplication.getDataManager().getResourceDescriptor(null, "repo:" + startingPath).getResourceMetaData(null).exists())
        {
            String tab = getEnvironment().getCookie(com.delcyon.capo.webapp.widgets.WCapoResourceEditor.TAB_COOKIE);
            getCapoResourceExplorer().restore(startingPath, tab == null ? null : java.net.URLDecoder.decode(tab, java.nio.charset.StandardCharsets.UTF_8));
        }
    }
   

	private WCapoResourceExplorer getCapoResourceExplorer() {
    	if (capoResourceExplorer == null)
    	{
    		capoResourceExplorer = new WCapoResourceExplorer();
    	}
    	return capoResourceExplorer;
	}

	/** Admin > Client registration: the one-time password new clients register with */
	private eu.webtoolkit.jwt.WContainerWidget getClientRegistration()
	{
		eu.webtoolkit.jwt.WContainerWidget page = new eu.webtoolkit.jwt.WContainerWidget();
		page.setMargin(14);
		page.addWidget(new com.delcyon.capo.webapp.widgets.WClientRegistration(null));
		eu.webtoolkit.jwt.WText more = new eu.webtoolkit.jwt.WText("The command that installs a client with it is under Documentation > Installing a client.", eu.webtoolkit.jwt.TextFormat.Plain);
		more.setInline(false);
		page.addWidget(more);
		return page;
	}

	/** Documentation > Manual: the original Capo site's pages, and the element reference */
	private com.delcyon.capo.webapp.widgets.WDocumentation getDocumentation()
	{
		com.delcyon.capo.webapp.widgets.WDocumentation documentation = new com.delcyon.capo.webapp.widgets.WDocumentation();
		//a capo:/path link goes back to the tree, opened there
		documentation.setOpenInTree(path -> {
			setInternalPath(path, true);
			getCapoResourceExplorer().openPath(path);
		});
		return documentation;
	}

	/** Documentation > Installing a client */
	private com.delcyon.capo.webapp.widgets.WInstallDocumentation getInstallDocumentation()
	{
		return new com.delcyon.capo.webapp.widgets.WInstallDocumentation();
	}

	private WConsoleWidget getConsoleWidget()
	{
	    if(consoleWidget == null)
	    {
	        consoleWidget = new WConsoleWidget();	        
	        consoleListener = (input) -> {
	        	if(input.startsWith("["))
	        	{
	        		input = input.replaceFirst("(\\[.+\\]) ([a-zA-Z0-9]+) ([a-zA-Z0-9\\.]+) - (.*)", "<span class='console-msg-tsrc'>$1</span> <span class='console-msg-level'>$2</span> <span class='console-msg-jsrc'>$3</span> - $4");
	        		getConsoleWidget().append(input,TextFormat.XHTML);
	        	}
	        	else
	        	{
	        	    getConsoleWidget().append(input,TextFormat.Plain);
	        	}
            };
            CapoServer.errConsole.output().addListener(this, consoleListener);
            CapoServer.outConsole.output().addListener(this, consoleListener);
	    }
	    
	    return consoleWidget;
	}
	
	

	private WGridLayout getRootLayout() {
    	if (rootLayout == null)
    	{
    		rootLayout = new WGridLayout();
    		rootLayout.setContentsMargins(0,0,0,0);
    		getRootLayout().setRowStretch(1, 1);
    	}
    	return rootLayout;
	}

    
	private WXmlNavigationBar getNavigationContainer() throws Exception
	{
	    if(navigation == null)
	    {
	        //create and make nav container and nav bar widget
	        Document menuDocument  = CapoApplication.getDocumentBuilder().parse(CapoWebApplication.class.getClassLoader().getResource("main_navigation_menu.xml").openStream());
	        navigation = new WXmlNavigationBar(menuDocument.getDocumentElement());
	        navigation.addWidget(getSearchControl(),AlignmentFlag.Right);
	        navigation.setResponsive(false);
	        navigation.setTitle("Capo",new WLink(LinkType.InternalPath,"/"));
	        navigation.setPopup(true);
	        navigation.setHeight(new WLength(5));
	        navigation.setMargin(0);
	        navigation.setOffsets(0);
	        navigation.setPositionScheme(PositionScheme.Relative);
	        navigation.setAttributeValue("style", "background-color: black;");

	    }

	    return navigation;

    }
    
    private WCapoSearchControl getSearchControl()
    {
        if(capoSearchControl == null)
        {
            capoSearchControl = new WCapoSearchControl();
        }
        return capoSearchControl;
    }
   
    
    public static void exception(Level level,String message, Exception exception)
    {
    	    	
    	CapoApplication.logger.log(level, message, exception);
    	ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
    	PrintStream printStream = new PrintStream(byteArrayOutputStream);
    	exception.printStackTrace(printStream);
    	//shown, not waited on: WMessageBox.show waits for the click in the request, and a page still being made (or a
    	//request that isn't the browser's) never gets one - the session hung there, every request after it waiting too
    	if (WApplication.getInstance() == null)
    	{
    	    return;
    	}
    	WMessageBox box = new WMessageBox(message, "<pre class='error_message'>"+eu.webtoolkit.jwt.WWebWidget.escapeText(new String(byteArrayOutputStream.toByteArray()), true)+"</pre>", eu.webtoolkit.jwt.Icon.Critical, EnumSet.of(StandardButton.Ok));
    	box.buttonClicked().addListener(box, (StandardButton button) -> box.remove());
    	box.show();
        
    }
    
    /** what others change in the repository shows on this page by itself: the tree and the panel showing it catch up */
    private void hearChanges()
    {
        if (CapoApplication.getApplication() instanceof CapoServer == false)
        {
            return;
        }
        stopHearingChanges = ((CapoServer) CapoApplication.getApplication()).getRepositoryChanges().subscribe(changes -> {
            UpdateLock lock = getUpdateLock();
            if (lock == null)
            {
                return; //the page has gone
            }
            try
            {
                getCapoResourceExplorer().changed(changes);
                triggerUpdate();
            }
            finally
            {
                lock.release();
            }
        });
    }

    /* (non-Javadoc)
     * @see eu.webtoolkit.jwt.WApplication#destroy()
     */
    @Override
    public void destroy()
    {  
        if (stopHearingChanges != null)
        {
            stopHearingChanges.run();
        }
        //a web session that ends (timed out or closed) has no running application here, so only clean up what it made:
        //getConsoleWidget() would build a new widget, which threw, and the JCR session below was then never closed
        if (consoleWidget != null)
        {
            consoleWidget.destroy();
        }
        if (consoleListener != null)
        {
            CapoServer.errConsole.output().removeListener(consoleListener);
            CapoServer.outConsole.output().removeListener(consoleListener);
        }
        if (jcrSession != null && jcrSession.isLive())
        {
            jcrSession.logout();
        }
        super.destroy();
    }
    
}
