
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
        showingClientIds = "1".equals(env.getCookie(CLIENT_IDS_COOKIE));
        WBootstrapTheme bootstrapTheme = new WBootstrapTheme();
        setTheme(bootstrapTheme);
        useStyleSheet(new WLink("/wr/css/local.css"));
        //setCssTheme("polished");
        setTitle("Capo");
        require("/wr/ace/ace.js");
        //every data table sortable, its columns movable, resizable and hideable
        require("/wr/js/capo-tables.js");
        //files' text and diffs colored by Ace, as FeatureBase's code blocks are
        require("/wr/js/capo-highlight.js");
        WApplication.getInstance().enableUpdates(true);
        try
        {
            //logged in already (kept logged in by its cookie), or the login page first
            String token = env.getCookie(LOGIN_COOKIE);
            com.delcyon.capo.security.SecurityService.User user = token == null ? null : getSecurityService().remembered(token, env.getClientAddress());
            if (user != null)
            {
                //the browser keeps it a year or so at most: each visit starts the time again, so it lasts until they log out
                setLoginCookie(token);
                start(user.name);
            }
            else
            {
                getRoot().addWidget(new com.delcyon.capo.webapp.widgets.WLogin(this::loggedIn));
            }
        }
        catch (Exception exception)
        {        
            CapoWebApplication.exception(Level.SEVERE, "error creating UI", exception);
        }
    }

	/** the cookie that keeps someone logged in in a browser: a token only the server's hash of it can match */
	public static final String LOGIN_COOKIE = "capo-login";
	/** "until they log out": ten years */
	private static final int KEEP_SECONDS = 10 * 365 * 24 * 60 * 60;
	private String userName;

	/** the user logged in on this page */
	public String getUserName()
	{
		return userName;
	}

	/** who did something from this page, for what's recorded: "jeremiah (web 10.10.8.74)" */
	public String actor(String how)
	{
		return userName + " (" + how + " " + getEnvironment().getClientAddress() + ")";
	}

	/**
	 * Whether a repository path shows for this page's user: an admin sees it all; anyone else their servers (by View,
	 * under /clients and /clients/by-tag), the library and releases, but not the repository's insides (controller,
	 * modules, jcr:system...).
	 */
	public boolean mayViewPath(String path)
	{
		try
		{
			com.delcyon.capo.security.SecurityService security = getSecurityService();
			if (userName == null)
			{
				return false;
			}
			if (security.isAdmin(userName))
			{
				return true;
			}
			String[] parts = java.util.Arrays.stream(path.split("/")).filter(part -> part.isEmpty() == false).toArray(String[]::new);
			if (parts.length == 0)
			{
				return true;
			}
			switch (parts[0])
			{
				case "clients":
					if (parts.length == 1)
					{
						return true;
					}
					if (parts[1].equals("by-tag"))
					{
						if (parts.length == 2)
						{
							return true;
						}
						if (parts.length == 3)
						{
							//a tag shows when one of its servers does
							for (String clientID : ((CapoServer) CapoApplication.getApplication()).getReleaseService().clientsTagged(parts[2]))
							{
								if (security.may(userName, com.delcyon.capo.security.Permission.VIEW, clientID))
								{
									return true;
								}
							}
							return false;
						}
						return security.may(userName, com.delcyon.capo.security.Permission.VIEW, parts[3]);
					}
					return security.may(userName, com.delcyon.capo.security.Permission.VIEW, parts[1]);
				case "tasks", "configuration", "compliance", "integrity", "documentation", "releases", "public":
					return true;
				case "tickets":
					return security.may(userName, com.delcyon.capo.security.Permission.TICKETS_VIEW, null);
				default:
					return false;
			}
		}
		catch (Exception exception)
		{
			CapoApplication.logger.log(Level.WARNING, "Couldn't tell whether " + userName + " may see " + path, exception);
			return false;
		}
	}

	/**
	 * Whether this page's user may change a repository node from the tree or its editor (save, upload, versions, a node
	 * made or deleted): the library's folders take Edit the library; a server's managed files (/clients/id/resources),
	 * Manage configuration there; anything else is for admins.
	 */
	public boolean mayEditPath(String path)
	{
		try
		{
			com.delcyon.capo.security.SecurityService security = getSecurityService();
			if (userName == null)
			{
				return false;
			}
			if (security.isAdmin(userName))
			{
				return true;
			}
			String[] parts = java.util.Arrays.stream(path.split("/")).filter(part -> part.isEmpty() == false).toArray(String[]::new);
			if (parts.length >= 2 && parts[0].equals("clients") && parts[1].equals("by-tag") == false && (parts.length == 2 || parts[2].equals("resources")))
			{
				return parts.length > 2 && security.may(userName, com.delcyon.capo.security.Permission.CONFIGURATION_PUSH, parts[1]);
			}
			com.delcyon.capo.security.Permission library = parts.length >= 1 ? LIBRARY_FOLDERS.get(parts[0]) : null;
			if (library != null)
			{
				return security.may(userName, library, null);
			}
			return false;
		}
		catch (Exception exception)
		{
			CapoApplication.logger.log(Level.WARNING, "Couldn't tell whether " + userName + " may change " + path, exception);
			return false;
		}
	}

	/** the library's folders in the tree, and the permission each takes to change */
	private static final java.util.Map<String, com.delcyon.capo.security.Permission> LIBRARY_FOLDERS = java.util.Map.of(
			"tasks", com.delcyon.capo.security.Permission.LIBRARY_TASKS,
			"configuration", com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION,
			"compliance", com.delcyon.capo.security.Permission.LIBRARY_COMPLIANCE,
			"integrity", com.delcyon.capo.security.Permission.LIBRARY_INTEGRITY,
			"documentation", com.delcyon.capo.security.Permission.LIBRARY_DOCUMENTATION,
			"public", com.delcyon.capo.security.Permission.LIBRARY_PUBLIC);

	/** refused (SecurityException) unless this page's user may change the node at this repository URI or path */
	public void requireEditPath(String uri)
	{
		String path = uri.replaceFirst("^[a-z]+:", "");
		if (mayEditPath(path) == false)
		{
			String folder = path.replaceFirst("^/+", "").replaceFirst("/.*", "");
			throw new SecurityException(userName + " isn't allowed to change " + path + (LIBRARY_FOLDERS.containsKey(folder) ? ": it takes Library > " + LIBRARY_FOLDERS.get(folder).getLabel() : path.matches("/?clients/[^/]+/resources(/.*)?") ? ": it takes Configuration > Push files on that server" : ": only an admin may"));
		}
	}

	public com.delcyon.capo.security.SecurityService getSecurityService() throws Exception
	{
		return ((CapoServer) CapoApplication.getApplication()).getSecurityService();
	}

	/** the login page's answer: in, and kept logged in in this browser if they asked */
	private void loggedIn(String name, Boolean keep)
	{
		try
		{
			if (keep)
			{
				keepLoggedIn(name);
			}
			getRoot().clear();
			start(name);
		}
		catch (Exception exception)
		{
			CapoWebApplication.exception(Level.SEVERE, "Couldn't start after logging in", exception);
		}
	}

	/** a cookie that keeps this browser logged in as name until they log out (only its hash is kept on the server) */
	private void keepLoggedIn(String name) throws Exception
	{
		setLoginCookie(getSecurityService().remember(name, getEnvironment().getClientAddress()));
	}

	private void setLoginCookie(String token)
	{
		javax.servlet.http.Cookie cookie = new javax.servlet.http.Cookie(LOGIN_COOKIE, token);
		cookie.setMaxAge(KEEP_SECONDS);
		cookie.setPath("/");
		cookie.setSecure(true);
		cookie.setHttpOnly(true);
		setCookie(cookie);
	}

	/**
	 * Changes the logged in user's own password, given the one they have now. Every browser kept logged in as them is
	 * logged out - this one is kept logged in again if it was.
	 */
	public void changePassword(String current, String password) throws Exception
	{
		com.delcyon.capo.security.SecurityService securityService = getSecurityService();
		if (securityService.matches(current, securityService.getUser(userName).passwordHash) == false)
		{
			throw new IllegalArgumentException("That isn't your password now");
		}
		boolean kept = getEnvironment().getCookie(LOGIN_COOKIE) != null;
		securityService.setPassword(userName, password, ((CapoServer) CapoApplication.getApplication()).getAdminPasswordFile());
		CapoApplication.logger.log(Level.INFO, actor("web") + " changed their password");
		if (kept)
		{
			keepLoggedIn(userName);
		}
	}

	/** the page itself, for a logged in user */
	private void start(String name) throws Exception
	{
		userName = name;
		jcrSession = CapoJcrServer.createSession();
		//this page's own saves are tagged with its session: it doesn't tell itself something changed elsewhere
		jcrSession.getWorkspace().getObservationManager().setUserData(getSessionId());
		createUI();
		hearChanges();
	}

	/** logs out: this browser's cookie no longer logs anyone in, and the page starts again at the login */
	public void logout()
	{
		try
		{
			getSecurityService().forget(getEnvironment().getCookie(LOGIN_COOKIE));
		}
		catch (Exception exception)
		{
			CapoApplication.logger.log(Level.WARNING, "Couldn't forget " + userName + "'s login", exception);
		}
		CapoApplication.logger.log(Level.INFO, userName + " logged out");
		//gone from the browser too: the same cookie, expired
		javax.servlet.http.Cookie expired = new javax.servlet.http.Cookie(LOGIN_COOKIE, "");
		expired.setMaxAge(0);
		expired.setPath("/");
		expired.setSecure(true);
		expired.setHttpOnly(true);
		setCookie(expired);
		redirect("/");
		quit();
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
        if (mayViewPath(startingPath) && CapoApplication.getDataManager().getResourceDescriptor(null, "repo:" + startingPath).getResourceMetaData(null).exists())
        {
            //the address's view of it (?tab=&view=&item=&with=), else the tab last looked at
            for (String key : LOCATION_KEYS)
            {
                String value = getEnvironment().getParameter(key);
                if (value != null && value.isEmpty() == false)
                {
                    requested.put(key, value);
                }
            }
            String tab = requested.containsKey("tab") ? requested.get("tab") : getEnvironment().getCookie(com.delcyon.capo.webapp.widgets.WCapoResourceEditor.TAB_COOKIE);
            getCapoResourceExplorer().restore(startingPath, tab == null ? null : requested.containsKey("tab") ? tab : java.net.URLDecoder.decode(tab, java.nio.charset.StandardCharsets.UTF_8));
        }
    }
   

    /** User > Show client ids: names read "gateway.gal (capo.client.10)", not just the hostname */
    private boolean showingClientIds = false;
    public static final String CLIENT_IDS_COOKIE = "capoClientIds";

    public boolean isShowingClientIds()
    {
        return showingClientIds;
    }

    /** the levels of where a page is, after its path, in order: saying one clears those after it */
    public static final java.util.List<String> LOCATION_KEYS = java.util.List.of("tab", "view", "item", "with");
    /** where the page is now, below its path */
    private final java.util.LinkedHashMap<String, String> location = new java.util.LinkedHashMap<String, String>();
    /** what the address opened with asked for, below its path: taken once by the page it's for */
    private final java.util.Map<String, String> requested = new java.util.HashMap<String, String>();

    /** where the page is now below its path (tab, view, item, with), a copy */
    public java.util.Map<String, String> location()
    {
        return new java.util.LinkedHashMap<String, String>(location);
    }

    /** Chores > New ticket…: a ticket about where the page is, from a dialog over it */
    public void newTicket()
    {
        new com.delcyon.capo.webapp.widgets.WQuickTicket(this).show();
    }

    /** says one level of where the page is (clearing those below it), and puts it in the address */
    public void setLocation(String key, String value)
    {
        int level = LOCATION_KEYS.indexOf(key);
        if (level < 0)
        {
            throw new IllegalArgumentException("Not a location level: " + key);
        }
        for (String below : LOCATION_KEYS.subList(level, LOCATION_KEYS.size()))
        {
            location.remove(below);
        }
        if (value != null && value.isEmpty() == false)
        {
            location.put(key, value);
        }
        StringBuilder query = new StringBuilder();
        for (String one : LOCATION_KEYS)
        {
            if (location.containsKey(one))
            {
                query.append(query.length() == 0 ? "" : "&").append(one).append("=").append(java.net.URLEncoder.encode(location.get(one), java.nio.charset.StandardCharsets.UTF_8).replace("%2F", "/"));
            }
        }
        shownQuery = query.toString();
        //after this response's own address change (a new node's path), so the path is the new one
        String quoted = eu.webtoolkit.jwt.WWebWidget.jsStringLiteral(query.toString());
        doJavaScript("setTimeout(function () { var q = " + quoted + "; history.replaceState(history.state, document.title, location.pathname + (q ? '?' + q : '')); }, 0);");
    }

    // ===================================== what people do =====================================

    /** the address's query as last set (tab=...&item=...), and the address last logged */
    private String shownQuery = "";
    private String loggedAddress = "";

    /** where the page is: its path and what's looked at there (/clients/capo.client.10?tab=Compare&view=...) */
    public String address()
    {
        String path = getInternalPath();
        return (path == null || path.isEmpty() ? "/" : path) + (shownQuery.isEmpty() ? "" : "?" + shownQuery);
    }

    /**
     * Logs one thing someone did on the page - a push, an import, an approval, a task started - and how it came out,
     * with who and where they were, so the server's log says who did what (like FeatureBase's action log).
     */
    public void logAction(String what)
    {
        if (userName != null && what != null && what.isBlank() == false)
        {
            CapoApplication.logger.log(Level.INFO, "Web action: " + actor("web") + " at " + address() + ": " + what.replace('\n', ' '));
        }
    }

    /** each request, then where the page went, once - however many levels of its address it changed */
    @Override
    protected void notify(eu.webtoolkit.jwt.WEvent event) throws java.io.IOException
    {
        super.notify(event);
        if (userName != null)
        {
            String address = address();
            if (address.equals(loggedAddress) == false)
            {
                loggedAddress = address;
                CapoApplication.logger.log(Level.INFO, "Web view: " + actor("web") + " at " + address);
            }
        }
    }

    /** what the address opened with asked for at this level, if the tab it asked for is this one - once */
    public String takeRequested(String tab, String key)
    {
        if (requested.containsKey(key) && (tab == null || tab.equals(requested.get("tab"))))
        {
            return requested.remove(key);
        }
        return null;
    }

	private WCapoResourceExplorer getCapoResourceExplorer() {
    	if (capoResourceExplorer == null)
    	{
    		capoResourceExplorer = new WCapoResourceExplorer();
    	}
    	return capoResourceExplorer;
	}

	/** Admin > Client registration: the one-time password new clients register with */
	private eu.webtoolkit.jwt.WContainerWidget getClientRegistration() throws Exception
	{
		eu.webtoolkit.jwt.WContainerWidget page = new eu.webtoolkit.jwt.WContainerWidget();
		if (getSecurityService().isAdmin(userName) == false)
		{
			page.addWidget(new eu.webtoolkit.jwt.WText("Only an admin sees and sets the one-time password."));
			return page;
		}
		page.setMargin(14);
		page.addWidget(new com.delcyon.capo.webapp.widgets.WClientRegistration(null));
		eu.webtoolkit.jwt.WText more = new eu.webtoolkit.jwt.WText("The command that installs a client with it is under Documentation > Installing a client.", eu.webtoolkit.jwt.TextFormat.Plain);
		more.setInline(false);
		page.addWidget(more);
		return page;
	}

	/** Admin > Users */
	private eu.webtoolkit.jwt.WWidget getUsers() throws Exception
	{
		if (getSecurityService().isAdmin(userName) == false)
		{
			return new eu.webtoolkit.jwt.WText("Only an admin manages users.");
		}
		return new com.delcyon.capo.webapp.widgets.WUsersPanel(userName);
	}

	/** Admin > Roles */
	private eu.webtoolkit.jwt.WWidget getRoles() throws Exception
	{
		if (getSecurityService().isAdmin(userName) == false)
		{
			return new eu.webtoolkit.jwt.WText("Only an admin manages roles.");
		}
		return new com.delcyon.capo.webapp.widgets.WRolesPanel();
	}

	/** Admin > Vault: secrets set and never shown again */
	private eu.webtoolkit.jwt.WWidget getVault() throws Exception
	{
		if (getSecurityService().isAdmin(userName) == false)
		{
			return new eu.webtoolkit.jwt.WText("Only an admin sees the vault here (a role with Library > Vault can set entries through the API).");
		}
		return new com.delcyon.capo.webapp.widgets.WVaultPanel();
	}

	/** selects a repository node in the tree (repo:/... or /...) and opens it, as if it were clicked there */
	public void openInTree(String uri)
	{
		String path = uri.replaceFirst("^repo:", "");
		setInternalPath(path, true);
		getCapoResourceExplorer().openPath(path);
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
	        //who's logged in: their password, and logging out
	        eu.webtoolkit.jwt.WPushButton userButton = new eu.webtoolkit.jwt.WPushButton("User: " + userName);
	        userButton.setToolTip("Logged in as " + userName);
	        userButton.setStyleClass("btn btn-mini");
	        userButton.setMargin(new WLength(6), eu.webtoolkit.jwt.Side.Left);
	        eu.webtoolkit.jwt.WPopupMenu userMenu = new eu.webtoolkit.jwt.WPopupMenu();
	        userMenu.addItem("Change my password").triggered().addListener(this, item -> new com.delcyon.capo.webapp.widgets.WChangePassword(userName).show());
	        //client ids beside hostnames, for whoever needs them (support, the API)
	        eu.webtoolkit.jwt.WMenuItem ids = userMenu.addItem("Show client ids");
	        ids.setCheckable(true);
	        ids.setChecked(showingClientIds);
	        ids.triggered().addListener(this, item -> {
	            showingClientIds = item.isChecked();
	            setCookie(CLIENT_IDS_COOKIE, showingClientIds ? "1" : "0", 365 * 24 * 3600);
	            //every name shown again
	            getCapoResourceExplorer().reshow();
	        });
	        userMenu.addItem("Log out").triggered().addListener(this, item -> logout());
	        userButton.setMenu(userMenu);
	        navigation.addWidget(userButton, AlignmentFlag.Right);
	        //the Admin menu: admins only
	        navigation.setPermission("admin", getSecurityService().isAdmin(userName));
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
    	//a refusal isn't a fault: said plainly, without a stack trace
    	if (exception instanceof SecurityException && WApplication.getInstance() != null)
    	{
    		CapoApplication.logger.log(Level.INFO, message + ": " + exception.getMessage());
    		WMessageBox refused = new WMessageBox("Not allowed", eu.webtoolkit.jwt.WWebWidget.escapeText(exception.getMessage(), true), eu.webtoolkit.jwt.Icon.Warning, EnumSet.of(StandardButton.Ok));
    		refused.buttonClicked().addListener(refused, (StandardButton button) -> refused.remove());
    		refused.show();
    		return;
    	}
    	    	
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
