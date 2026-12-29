package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.elements.SelinuxElement;
import com.delcyon.capo.resources.SelinuxService;
import com.delcyon.capo.resources.SelinuxService.Denial;
import com.delcyon.capo.resources.SelinuxService.Module;
import com.delcyon.capo.resources.SelinuxService.SeBoolean;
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
 * A client's SELinux, its views as sub-tabs: whether it's enforcing now and at boot (Status), its booleans, the denials in its audit log -
 * ticked ones put through audit2allow (the rules that would allow them) or audit2why (why, and whether a boolean would)
 * - and its policy modules. Each view is read from the machine when it's shown.
 */
public class WSelinuxPanel extends WContainerWidget implements ClientNames, HeadedTables, NavLinks, Located
{
    private static final String[] VIEWS = { "Status", "Booleans", "Denials", "Modules", "Library", "Trace" };
    /** Trace's index: it has its own widget, not the shared body */
    private static final int TRACE = 5;
    private static final String[] BOOLEAN_SHOWS = { "Everything", "Changed from default", "On", "Off" };
    private static final String[] MODULE_SHOWS = { "Added here", "Everything", "Disabled" };
    private static final String[] SINCE_LABELS = { "since boot", "in the last 10 minutes", "today", "since yesterday", "this week", "this month" };

    private String clientID;
    private int view;
    /** what a change said, shown once the read after it is back (reading clears the last notice) */
    private String[] sayAfterRead;
    /** what its configuration policies say about its SELinux, by kind:name, beside how it was last read */
    private java.util.Map<String, SelinuxService.SettingStatus> policy = new java.util.HashMap<String, SelinuxService.SettingStatus>();
    private final WPushButton applyPolicy = new WPushButton("Apply policy");
    /** Status's: with the mode's own buttons */
    private final WPushButton applyMode = new WPushButton("Apply policy");
    private final WPushButton importSelinux = new WPushButton("Import SELinux");
    /** what each view was filtered by */
    private final java.util.Map<Integer, String> filters = new java.util.HashMap<Integer, String>();
    /** the new module editor is showing (Modules) */
    private boolean editorOpen;
    /** the module as what it says - the text areas stay its source; Edit as text shows them */
    private WPolicyEditor policyEditor;
    private final WContainerWidget textView = new WContainerWidget();
    private final WText viewToggle = new WText("", TextFormat.Plain);
    private boolean asText;
    private SelinuxService.Status status;
    private List<SeBoolean> booleans;
    private List<Denial> denials;
    private List<Module> modules;
    /** the server's library of module sources (selinux/&lt;name&gt;.te in the configuration library) */
    private List<SelinuxService.LibraryModule> library;
    private final Set<String> checkedLibrary = new LinkedHashSet<String>();
    private final java.util.Map<String, String> doneLibrary = new java.util.concurrent.ConcurrentHashMap<String, String>();
    /** the denials ticked, by key */
    private final Set<String> checked = new LinkedHashSet<String>();
    /** the booleans and modules ticked, by name */
    private final Set<String> checkedBooleans = new LinkedHashSet<String>();
    private final Set<String> checkedModules = new LinkedHashSet<String>();
    /** what was last done to each boolean and module, shown on its row */
    private final java.util.Map<String, String> doneBooleans = new java.util.concurrent.ConcurrentHashMap<String, String>();
    private final java.util.Map<String, String> doneModules = new java.util.concurrent.ConcurrentHashMap<String, String>();

    /** the views, as sub-tabs (as Configuration's); the one body - its bar, table and output - moves into the one showing */
    private final eu.webtoolkit.jwt.WTabWidget views = new eu.webtoolkit.jwt.WTabWidget();
    private final List<WContainerWidget> viewBoxes = new ArrayList<WContainerWidget>();
    private final WContainerWidget body = new WContainerWidget();
    private final WText statusLine = new WText("", TextFormat.Plain);
    private final WPushButton readNow = new WPushButton("Read now");
    private final WText message = new WText("", TextFormat.Plain);
    private final WText heading = new WText("", TextFormat.Plain);
    private final WContainerWidget toolBar = new WContainerWidget();
    private final WComboBox show = new WComboBox();
    private final WComboBox since = new WComboBox();
    private final WLineEdit filter = new WLineEdit();
    private final WLineEdit moduleName = new WLineEdit();
    private final WPushButton audit2allow = new WPushButton("audit2allow");
    private final WPushButton audit2why = new WPushButton("audit2why");
    /** Status: setting it now (setenforce) and at boot (/etc/selinux/config), each on its own */
    private final WContainerWidget statusActions = new WContainerWidget();
    private final WComboBox nowMode = new WComboBox();
    private final WPushButton setNow = new WPushButton("Set now");
    private final WComboBox bootMode = new WComboBox();
    private final WPushButton setBoot = new WPushButton("Set at boot");
    /** Booleans: the ticked ones on or off, now and (persist) at boot */
    private final WPushButton turnOn = new WPushButton("Turn on");
    private final WPushButton turnOff = new WPushButton("Turn off");
    private final WCheckBox persist = new WCheckBox("and at boot (-P)");
    /** Modules: the ticked ones enabled, disabled or removed; a new one built from its .te */
    private final WPushButton enableModules = new WPushButton("Enable");
    private final WPushButton disableModules = new WPushButton("Disable");
    private final WPushButton removeModules = new WPushButton("Remove");
    private final WContainerWidget newModuleLink = new WContainerWidget();
    private final WContainerWidget moduleEditor = new WContainerWidget();
    private final WLineEdit newModuleName = new WLineEdit();
    /** New module, or which one's being changed */
    private final WText editorTitle = new WText("New module");
    private final eu.webtoolkit.jwt.WTextArea newModuleSource = new eu.webtoolkit.jwt.WTextArea();
    /** in the reference policy's style: its interfaces (.if) and file contexts (.fc) - optional */
    private final eu.webtoolkit.jwt.WTextArea newModuleInterface = new eu.webtoolkit.jwt.WTextArea();
    private final eu.webtoolkit.jwt.WTextArea newModuleContexts = new eu.webtoolkit.jwt.WTextArea();
    private final WPushButton checkBuild = new WPushButton("Check it builds");
    private final WPushButton install = new WPushButton("Install");
    private final WPushButton saveToLibrary = new WPushButton("Save to library");
    /** Library: the ticked ones installed here; .te files taken in from the machine */
    private final WPushButton installHere = new WPushButton("Install here");
    private final WPushButton deleteFromLibrary = new WPushButton("Delete from library");
    private final WLineEdit importPath = new WLineEdit();
    private final WPushButton importModules = new WPushButton("Import from the machine");
    /** command output: sestatus, audit2allow, audit2why */
    private final WContainerWidget detail = new WContainerWidget();
    private final WTable table = headed();
    /** Trace: how a service or domain got the domain it runs in */
    private final WSelinuxTrace trace = new WSelinuxTrace(this::denialsFor);
    private final BusyButtons busy = new BusyButtons(text -> {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; color: #8a6d3b;");
    });

    public WSelinuxPanel()
    {
        setMargin(10);
        WText title = new WText("SELinux", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 17px; font-weight: bold;");
        addWidget(title);
        addWidget(new WText("The machine's SELinux: whether it's enforcing now and at boot, its booleans, what it has denied (and audit2allow / audit2why on those), its policy modules, and - Trace - how a service got the domain it runs in.", TextFormat.Plain));
        views.setMargin(8, Side.Top);
        views.addStyleClass("capo-subtabs");
        for (String name : VIEWS)
        {
            WContainerWidget box = new WContainerWidget();
            viewBoxes.add(box);
            views.addTab(box, name, eu.webtoolkit.jwt.ContentLoading.Eager);
        }
        viewBoxes.get(0).addWidget(body);
        viewBoxes.get(TRACE).addWidget(trace);
        views.currentChanged().addListener(this, (Integer index) -> {
            if (index != view)
            {
                switchTo(index);
            }
        });
        addWidget(views);
        WContainerWidget statusBar = new WContainerWidget();
        statusBar.setMargin(8, Side.Top);
        statusLine.setMargin(8, Side.Right);
        statusBar.addWidget(statusLine);
        readNow.clicked().addListener(this, this::readNow);
        statusBar.addWidget(readNow);
        importSelinux.setMargin(6, Side.Left);
        importSelinux.setToolTip("Into its own configuration policy, as it is now: its mode at boot, the booleans set on it, and the modules added on it that are in the library - those a policy already says, or a shared one says otherwise, left as they are");
        importSelinux.clicked().addListener(this, this::importSelinux);
        statusBar.addWidget(importSelinux);
        body.addWidget(statusBar);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        body.addWidget(message);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 12px; font-size: 15px;");
        body.addWidget(heading);
        toolBar.setMargin(4, Side.Bottom);
        show.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        show.changed().addListener(this, this::showView);
        toolBar.addWidget(show);
        for (String label : SINCE_LABELS)
        {
            since.addItem(label);
        }
        since.setCurrentIndex(2);
        since.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        since.setToolTip("How far back to look in its audit log");
        since.changed().addListener(this, this::readNow);
        toolBar.addWidget(since);
        filter.setAttributeValue("style", "width: 260px; display: inline-block; margin-right: 12px;");
        filter.keyWentUp().addListener(this, this::showView);
        toolBar.addWidget(filter);
        moduleName.setPlaceholderText("module name (optional)");
        moduleName.setToolTip("With a name, audit2allow writes a whole module (.te): letters, digits and _");
        moduleName.setAttributeValue("style", "width: 180px; display: inline-block; margin-right: 6px;");
        toolBar.addWidget(moduleName);
        audit2allow.setToolTip("The rules that would allow the ticked denials - only shown, nothing's installed");
        audit2allow.setMargin(6, Side.Right);
        audit2allow.clicked().addListener(this, () -> explain(true));
        toolBar.addWidget(audit2allow);
        audit2why.setToolTip("Why each ticked denial happened, and whether a boolean would allow it");
        audit2why.clicked().addListener(this, () -> explain(false));
        toolBar.addWidget(audit2why);
        //Booleans
        persist.setChecked(true);
        persist.setToolTip("Ticked: setsebool -P - now and at every boot (it rebuilds the policy: a minute or so). Unticked: only until the next boot");
        persist.setMargin(6, Side.Left);
        turnOn.addStyleClass("btn-primary");
        turnOn.setToolTip("Turn the ticked booleans on");
        turnOn.clicked().addListener(this, () -> setBooleans(true));
        turnOff.setToolTip("Turn the ticked booleans off");
        turnOff.clicked().addListener(this, () -> setBooleans(false));
        //Modules
        enableModules.setToolTip("Enable the ticked modules (semodule -e)");
        enableModules.clicked().addListener(this, () -> changeModules("enable", enableModules));
        disableModules.setToolTip("Disable the ticked modules: kept, but not in the policy (semodule -d) - press it twice");
        disableModules.clicked().addListener(this, () -> changeModules("disable", disableModules));
        removeModules.setToolTip("Remove the ticked modules (semodule -r) - press it twice");
        removeModules.clicked().addListener(this, () -> changeModules("remove", removeModules));
        for (WPushButton button : List.of(turnOn, turnOff, enableModules, disableModules, removeModules))
        {
            button.setMargin(6, Side.Right);
            toolBar.addWidget(button);
        }
        toolBar.addWidget(persist);
        applyPolicy.setToolTip("Put the ticked ones as its configuration policies say (Policy says)");
        applyPolicy.setMargin(12, Side.Left);
        applyPolicy.clicked().addListener(this, this::applyPolicy);
        toolBar.addWidget(applyPolicy);
        //Library
        installHere.addStyleClass("btn-primary");
        installHere.setToolTip("Build the ticked library modules on this machine and install them (semodule -i) - press it twice");
        installHere.setMargin(6, Side.Right);
        installHere.clicked().addListener(this, this::installHere);
        toolBar.addWidget(installHere);
        deleteFromLibrary.setToolTip("Take the ticked modules' sources out of the library, with their versions (machines they're installed on keep them) - press it twice");
        deleteFromLibrary.setMargin(6, Side.Right);
        deleteFromLibrary.clicked().addListener(this, this::deleteFromLibrary);
        toolBar.addWidget(deleteFromLibrary);
        importPath.setPlaceholderText("/root, or /root/mymodule.te");
        importPath.setToolTip("A .te on this machine, or a directory: every .te in it is saved in the library (a new version where it's changed)");
        importPath.setAttributeValue("style", "width: 220px; display: inline-block; margin-right: 6px; margin-left: 12px;");
        toolBar.addWidget(importPath);
        importModules.setToolTip("Read the .te (or every .te in the directory) from this machine into the library");
        importModules.clicked().addListener(this, this::importModules);
        toolBar.addWidget(importModules);
        body.addWidget(toolBar);
        //Status: now and at boot, each on its own
        statusActions.setMargin(10, Side.Top);
        for (String mode : List.of("enforcing", "permissive"))
        {
            nowMode.addItem(mode);
        }
        for (String mode : List.of("enforcing", "permissive", "disabled"))
        {
            bootMode.addItem(mode);
        }
        WText nowLabel = new WText("Now: ", TextFormat.Plain);
        nowMode.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        setNow.setToolTip("setenforce: until the next boot - press it twice");
        setNow.clicked().addListener(this, this::setNow);
        WText bootLabel = new WText("At boot: ", TextFormat.Plain);
        bootLabel.setMargin(24, Side.Left);
        bootMode.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        setBoot.setToolTip("SELINUX= in /etc/selinux/config: from the next boot - press it twice");
        setBoot.clicked().addListener(this, this::setBoot);
        applyMode.setToolTip("Put its mode as its configuration policies say (Policy says, below)");
        applyMode.setMargin(12, Side.Left);
        applyMode.clicked().addListener(this, this::applyPolicy);
        for (eu.webtoolkit.jwt.WWidget widget : List.of(nowLabel, nowMode, setNow, bootLabel, bootMode, setBoot, applyMode))
        {
            statusActions.addWidget(widget);
        }
        body.addWidget(statusActions);
        //Modules: a new one, from its .te
        newModuleLink.setMargin(4, Side.Bottom);
        body.addWidget(newModuleLink);
        moduleEditor.setHidden(true);
        moduleEditor.setAttributeValue("style", "border: 1px solid #ddd; padding: 6px 10px; margin-bottom: 6px; background: #fafbfc;");
        WContainerWidget editorBar = new WContainerWidget();
        editorTitle.setTextFormat(TextFormat.Plain);
        editorTitle.setAttributeValue("style", "font-weight: bold; margin-right: 8px;");
        editorBar.addWidget(closeLink("Close (what's written stays for next time)", () -> {
            editorOpen = false;
            moduleEditor.setHidden(true);
            showView();
        }));
        editorBar.addWidget(editorTitle);
        editorBar.setMargin(4, Side.Bottom);
        moduleEditor.addWidget(editorBar);
        newModuleName.setPlaceholderText("module name");
        newModuleName.setAttributeValue("style", "width: 220px; display: inline-block; margin-right: 6px;");
        moduleEditor.addWidget(newModuleName);
        checkBuild.setToolTip("Build it on the machine (checkmodule, semodule_package) - nothing's installed");
        checkBuild.setMargin(6, Side.Right);
        checkBuild.clicked().addListener(this, () -> buildModule(false));
        moduleEditor.addWidget(checkBuild);
        install.addStyleClass("btn-primary");
        install.setToolTip("Build it on the machine and install it (semodule -i) - press it twice");
        install.clicked().addListener(this, () -> buildModule(true));
        moduleEditor.addWidget(install);
        saveToLibrary.setToolTip("Keep it in the server's library (a new version if it's changed) - then Install here puts it on any machine");
        saveToLibrary.setMargin(6, Side.Left);
        saveToLibrary.clicked().addListener(this, this::saveToLibrary);
        moduleEditor.addWidget(saveToLibrary);
        viewToggle.setAttributeValue("style", "color: #337ab7; cursor: pointer; margin-left: 14px; font-size: 13px;");
        viewToggle.clicked().addListener(this, () -> {
            asText = asText == false;
            showEditorView();
        });
        moduleEditor.addWidget(viewToggle);
        policyEditor = new WPolicyEditor(newModuleSource::getText, newModuleContexts::getText, (te, fc) -> {
            newModuleSource.setText(te);
            newModuleContexts.setText(fc);
        }, () -> clientID, this::libraryVersion);
        moduleEditor.addWidget(policyEditor);
        moduleEditor.addWidget(textView);
        newModuleSource.setPlaceholderText("module mymodule 1.0;\n\nrequire {\n\ttype ...;\n}\n\nallow ...;");
        newModuleSource.setAttributeValue("style", "width: 100%; height: 220px; font-family: monospace; font-size: 12px; margin-top: 6px;");
        textView.addWidget(newModuleSource);
        //a module in the reference policy's style (policy_module, as sepolicy generate makes) has these too
        for (Object[] part : new Object[][] { { ".if - its interfaces (optional)", newModuleInterface, "For a module in the reference policy's style (policy_module(...)): built with the devel Makefile (selinux-policy-devel)" }, { ".fc - its file contexts (optional)", newModuleContexts, "What it labels: installing it runs restorecon on those paths" } })
        {
            WText label = new WText((String) part[0], TextFormat.Plain);
            label.setInline(false);
            label.setToolTip((String) part[2]);
            label.setAttributeValue("style", "font-weight: bold; margin-top: 6px;");
            textView.addWidget(label);
            eu.webtoolkit.jwt.WTextArea area = (eu.webtoolkit.jwt.WTextArea) part[1];
            area.setAttributeValue("style", "width: 100%; height: 90px; font-family: monospace; font-size: 12px;");
            textView.addWidget(area);
        }
        body.addWidget(moduleEditor);
        detail.setHidden(true);
        detail.setAttributeValue("style", "border: 1px solid #ddd; padding: 6px 10px; margin-bottom: 6px; background: #fafbfc;");
        body.addWidget(detail);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: max(320px, calc(100vh - 380px)); overflow: auto; border: 1px solid #ddd;");
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        tableBox.addWidget(table);
        body.addWidget(tableBox);
    }

    private SelinuxService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getSelinuxService();
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID) == false)
        {
            status = null;
            booleans = null;
            denials = null;
            modules = null;
            checked.clear();
            checkedBooleans.clear();
            checkedModules.clear();
            checkedLibrary.clear();
            doneLibrary.clear();
            policy.clear();
            doneBooleans.clear();
            doneModules.clear();
            editorOpen = false;
            detail.clear();
            detail.setHidden(true);
            message.setText("");
        }
        this.clientID = clientID;
        trace.setClient(clientID);
    }

    /** Denials, filtered to a domain (from Trace) */
    private void denialsFor(String domain)
    {
        filters.put(2, domain);
        switchTo(2);
    }

    /** the view asked for (or Status), read from the machine */
    public void load()
    {
        String asked = requested("SELinux", "view");
        view = asked != null && java.util.Arrays.asList(VIEWS).contains(asked) ? java.util.Arrays.asList(VIEWS).indexOf(asked) : view;
        switchTo(view);
    }

    @Override
    public void reportLocation()
    {
        located("view", view == 0 ? null : VIEWS[view]);
    }

    private void switchTo(int to)
    {
        //each view keeps its own filter
        filters.put(view, filter.getText());
        filter.setText(filters.getOrDefault(to, ""));
        view = to;
        reportLocation();
        if (views.getCurrentIndex() != view)
        {
            views.setCurrentIndex(view);
        }
        if (view == TRACE)
        {
            //Trace has its own widget
            if (body.getParent() instanceof WContainerWidget old)
            {
                old.removeWidget(body);
            }
            return;
        }
        //the body into the tab showing
        if (body.getParent() != viewBoxes.get(view))
        {
            if (body.getParent() instanceof WContainerWidget old)
            {
                old.removeWidget(body);
            }
            viewBoxes.get(view).addWidget(body);
        }
        detail.clear();
        detail.setHidden(true);
        show.clear();
        for (String one : view == 1 ? BOOLEAN_SHOWS : view == 3 ? MODULE_SHOWS : new String[0])
        {
            show.addItem(one);
        }
        show.setHidden(view != 1 && view != 3);
        since.setHidden(view != 2);
        moduleName.setHidden(view != 2);
        audit2allow.setHidden(view != 2);
        audit2why.setHidden(view != 2);
        for (WPushButton button : List.of(turnOn, turnOff))
        {
            button.setHidden(view != 1);
        }
        persist.setHidden(view != 1);
        for (WPushButton button : List.of(enableModules, disableModules, removeModules))
        {
            button.setHidden(view != 3);
        }
        statusActions.setHidden(view != 0);
        installHere.setHidden(view != 4);
        applyPolicy.setHidden(view == 0 || view == 2);
        deleteFromLibrary.setHidden(view != 4);
        importPath.setHidden(view != 4);
        importModules.setHidden(view != 4);
        newModuleLink.setHidden(view != 4);
        moduleEditor.setHidden(view != 4 || editorOpen == false);
        filter.setHidden(view == 0);
        filter.setPlaceholderText(view == 1 ? "filter: name or description" : view == 2 ? "filter: command, type, class, permission or path" : "filter: name");
        readNow.setText(view == 0 ? "Read now" : view == 1 ? "List booleans" : view == 2 ? "Search the audit log" : view == 3 ? "List modules" : "List the library");
        boolean have = view == 0 ? status != null : view == 1 ? booleans != null : view == 2 ? denials != null : view == 3 ? modules != null : library != null && modules != null;
        showView();
        if (have == false)
        {
            readNow();
        }
    }

    private void readNow()
    {
        String client = clientID;
        int reading = view;
        String sinceWhen = SelinuxElement.SINCE.get(Math.max(0, since.getCurrentIndex()));
        String doing = reading == 0 ? "Reading " + nameOf(client) + "'s SELinux status" : reading == 1 ? "Listing " + nameOf(client) + "'s booleans" : reading == 2 ? "Searching " + nameOf(client) + "'s audit log" : reading == 3 ? "Listing " + nameOf(client) + "'s modules" : "Listing the library, and " + nameOf(client) + "'s modules";
        busy.run(readNow, doing, () -> switch (reading)
        {
            case 0 -> service().status(client);
            case 1 -> service().booleans(client);
            case 2 -> service().denials(client, sinceWhen);
            case 3 -> service().modules(client);
            //the library, and what's installed here to set beside it
            default -> List.of(service().library(), service().modules(client));
        }, (Object read) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            message.setText("");
            if (sayAfterRead != null)
            {
                say(sayAfterRead[0], sayAfterRead[1]);
                sayAfterRead = null;
            }
            switch (reading)
            {
                case 0 -> status = (SelinuxService.Status) read;
                case 1 -> booleans = castList(read);
                case 2 -> {
                    denials = castList(read);
                    checked.retainAll(denials.stream().map(Denial::key).toList());
                }
                case 3 -> modules = castList(read);
                default -> {
                    List<Object> both = castList(read);
                    library = castList(both.get(0));
                    if (editorOpen && asText == false)
                    {
                        policyEditor.refresh();
                    }
                    modules = castList(both.get(1));
                    checkedLibrary.retainAll(library.stream().map(one -> one.name).toList());
                }
            }
            if (reading == view)
            {
                showView();
            }
        }, exception -> fail("Couldn't read it", exception));
    }

    @SuppressWarnings("unchecked")
    private <T> List<T> castList(Object read)
    {
        return (List<T>) read;
    }

    private void showView()
    {
        table.clear();
        if (clientID != null && view != 2 && view != TRACE)
        {
            //beside what was just read or changed
            readPolicy();
        }
        switch (view)
        {
            case 0 -> showStatus();
            case 1 -> showBooleans();
            case 2 -> showDenials();
            case 3 -> showModules();
            case TRACE -> {
            }
            default -> showLibrary();
        }
    }

    // ===================================== status =====================================

    private void showStatus()
    {
        statusLine.setText(nameOf(clientID) + ":");
        if (status == null)
        {
            heading.setText("");
            return;
        }
        nowMode.setCurrentIndex(status.mode.equals("permissive") ? 1 : 0);
        bootMode.setCurrentIndex(status.bootMode.equals("permissive") ? 1 : status.bootMode.equals("disabled") ? 2 : 0);
        nowMode.setDisabled(status.enabled == false);
        setNow.setDisabled(status.enabled == false);
        setNow.setToolTip(status.enabled ? "setenforce: until the next boot - press it twice" : "SELinux is disabled: it can only be turned on at boot (then a reboot, and a relabel)");
        heading.setText(status.enabled == false ? "SELinux is disabled" : "SELinux is " + status.mode + (status.bootMode.isEmpty() || status.bootMode.equals(status.mode) ? "" : " now, " + status.bootMode + " at boot"));
        List<String[]> rows = new ArrayList<String[]>();
        rows.add(new String[] { "Now", status.mode, status.mode.equals("enforcing") ? "#3c763d" : "#a94442" });
        rows.add(new String[] { "At boot (/etc/selinux/config)", status.bootMode.isEmpty() ? "(not set)" : status.bootMode, status.bootMode.equals("enforcing") ? "#3c763d" : "#a94442" });
        SelinuxService.SettingStatus said = policy.get(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODE + ":mode");
        rows.add(new String[] { "Policy says", said == null ? "nothing (Import SELinux, or Set at boot, says it in its own policy)" : said.applied.wanted.describe() + " (" + said.applied.wanted.policy + ")" + (said.inPlace ? "" : said.problem.isEmpty() ? " - it isn't: Apply policy" : " - " + said.problem), said == null ? "#6c757d" : said.inPlace ? "#3c763d" : "#a94442" });
        rows.add(new String[] { "Policy", status.policyType, "#333" });
        rows.add(new String[] { "Relabel at next boot", status.relabel ? "waiting (/.autorelabel)" : "no", status.relabel ? "#8a6d3b" : "#333" });
        List<String> missing = new ArrayList<String>();
        for (String tool : List.of("semanage", "audit2allow", "checkmodule", "semodule_package", "ausearch"))
        {
            if (status.has(tool) == false)
            {
                missing.add(tool);
            }
        }
        rows.add(new String[] { "Tools missing", missing.isEmpty() ? "none" : String.join(", ", missing) + " - " + packagesFor(missing), missing.isEmpty() ? "#333" : "#8a6d3b" });
        headers("Setting", "Value");
        int row = 1;
        for (String[] one : rows)
        {
            table.getElementAt(row, 0).addWidget(colored(one[0], "#333"));
            table.getElementAt(row, 1).addWidget(colored(one[1], one[2]));
            style(row, 2);
            row++;
        }
        if (status.sestatus.isBlank() == false)
        {
            output("sestatus").setText(status.sestatus);
        }
        updateChangeButtons();
    }

    private String packagesFor(List<String> missing)
    {
        Set<String> packages = new LinkedHashSet<String>();
        for (String tool : missing)
        {
            packages.add(List.of("checkmodule", "semodule_package").contains(tool) ? "checkpolicy" : tool.equals("ausearch") ? "audit" : "policycoreutils-python-utils");
        }
        return "in " + String.join(", ", packages);
    }

    // ===================================== booleans =====================================

    private void showBooleans()
    {
        if (booleans == null)
        {
            statusLine.setText(nameOf(clientID) + ": booleans not listed yet.");
            heading.setText("");
            updateChangeButtons();
            return;
        }
        statusLine.setText(nameOf(clientID) + ":");
        long on = booleans.stream().filter(one -> one.on).count();
        long changed = booleans.stream().filter(SeBoolean::isChanged).count();
        heading.setText(booleans.size() + " booleans  \u00b7  " + on + " on  \u00b7  " + changed + " changed from default");
        int kind = Math.max(0, show.getCurrentIndex());
        String find = filter.getText().trim().toLowerCase();
        List<String> shown = new ArrayList<String>();
        List<SeBoolean> rows = new ArrayList<SeBoolean>();
        for (SeBoolean one : booleans)
        {
            boolean fits = switch (kind)
            {
                case 1 -> one.isChanged();
                case 2 -> one.on;
                case 3 -> one.on == false;
                default -> true;
            };
            if (fits && (find.isEmpty() || (one.name + " " + one.description).toLowerCase().contains(find)))
            {
                rows.add(one);
                shown.add(one.name);
            }
        }
        headers("", "Boolean", "Now", "Default", "Policy says", "Description");
        tickAll(checkedBooleans, shown);
        int row = 1;
        for (SeBoolean one : rows)
        {
            table.getElementAt(row, 0).addWidget(tick(checkedBooleans, one.name));
            table.getElementAt(row, 1).addWidget(colored(one.name, "#333"));
            String done = doneBooleans.get(one.name);
            table.getElementAt(row, 2).addWidget(colored((one.on ? "on" : "off") + (done == null ? "" : done.startsWith("couldn't") ? " - " + done : " (" + done + ")"), done != null && done.startsWith("couldn't") ? "#a94442" : one.isChanged() ? "#8a6d3b" : one.on ? "#3c763d" : "#6c757d"));
            table.getElementAt(row, 3).addWidget(colored(one.byDefault.isEmpty() ? "?" : one.byDefault, "#6c757d"));
            table.getElementAt(row, 4).addWidget(policySays(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.BOOLEAN + ":" + one.name));
            table.getElementAt(row, 5).addWidget(colored(one.description, "#333"));
            style(row, 6);
            row++;
        }
        updateChangeButtons();
    }

    // ===================================== denials =====================================

    private void showDenials()
    {
        String when = SINCE_LABELS[Math.max(0, since.getCurrentIndex())];
        if (denials == null)
        {
            statusLine.setText(nameOf(clientID) + ": its audit log not searched yet.");
            heading.setText("");
            updateButtons();
            return;
        }
        statusLine.setText(nameOf(clientID) + ":");
        int times = denials.stream().mapToInt(one -> one.count).sum();
        heading.setText(denials.isEmpty() ? "Nothing denied " + when : denials.size() + " kinds of denial " + when + ", " + times + " times");
        String find = filter.getText().trim().toLowerCase();
        List<Denial> shown = new ArrayList<Denial>();
        for (Denial one : denials)
        {
            if (find.isEmpty() || (one.command + " " + one.describe() + " " + one.path).toLowerCase().contains(find))
            {
                shown.add(one);
            }
        }
        headers("", "Last", "Times", "Command", "Source \u2192 target", "Class", "Permissions", "Path or name");
        List<String> keys = shown.stream().map(Denial::key).toList();
        checked.retainAll(keys);
        WCheckBox all = new WCheckBox();
        all.setToolTip("Tick every row shown");
        all.setChecked(keys.isEmpty() == false && checked.containsAll(keys));
        eu.webtoolkit.jwt.Signal.Listener allToggled = () -> {
            if (all.isChecked())
            {
                checked.addAll(keys);
            }
            else
            {
                checked.removeAll(keys);
            }
            showView();
        };
        all.checked().addListener(this, allToggled);
        all.unChecked().addListener(this, allToggled);
        table.getElementAt(0, 0).addWidget(all);
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        int row = 1;
        for (Denial one : shown)
        {
            WCheckBox check = new WCheckBox();
            check.setChecked(checked.contains(one.key()));
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (check.isChecked())
                {
                    checked.add(one.key());
                }
                else
                {
                    checked.remove(one.key());
                }
                updateButtons();
            };
            check.checked().addListener(this, toggled);
            check.unChecked().addListener(this, toggled);
            table.getElementAt(row, 0).addWidget(check);
            table.getElementAt(row, 1).addWidget(colored(one.last > 0 ? format.format(new Date(one.last)) : "", "#333"));
            table.getElementAt(row, 2).addWidget(colored(one.count + "", "#333"));
            table.getElementAt(row, 3).addWidget(colored(one.command, "#333"));
            //the source domain traces where it came from
            String domain = one.source;
            table.getElementAt(row, 4).addWidget(navLink(domain, "Trace " + domain + ": how its processes got it, from systemd on", () -> {
                switchTo(TRACE);
                trace.traceDomain(domain);
            }));
            table.getElementAt(row, 4).addWidget(colored(" \u2192 " + one.target, "#333"));
            table.getElementAt(row, 5).addWidget(colored(one.targetClass, "#333"));
            WText permissions = colored(one.permissions + (one.permissive ? " (logged)" : ""), one.permissive ? "#8a6d3b" : "#a94442");
            permissions.setToolTip(one.permissive ? "Only logged, not blocked: its domain (or the machine) is permissive" : "Blocked");
            table.getElementAt(row, 6).addWidget(permissions);
            table.getElementAt(row, 7).addWidget(colored(one.path, "#333"));
            style(row, 8);
            //the short ones on one line
            for (int column : new int[] { 1, 2, 3, 5 })
            {
                table.getElementAt(row, column).setAttributeValue("style", table.getElementAt(row, column).getAttributeValue("style") + " white-space: nowrap;");
            }
            row++;
        }
        updateButtons();
    }

    private void updateButtons()
    {
        int count = ticked().size();
        audit2allow.setText("audit2allow (" + count + ")");
        audit2why.setText("audit2why (" + count + ")");
        audit2allow.setDisabled(count == 0);
        audit2why.setDisabled(count == 0);
    }

    private List<Denial> ticked()
    {
        List<Denial> ticked = new ArrayList<Denial>();
        if (denials != null)
        {
            for (Denial one : denials)
            {
                if (checked.contains(one.key()))
                {
                    ticked.add(one);
                }
            }
        }
        return ticked;
    }

    /** audit2allow (allow true) or audit2why on the ticked denials, shown above the table */
    private void explain(boolean allow)
    {
        List<Denial> chosen = ticked();
        String client = clientID;
        String name = moduleName.getText().trim();
        WPushButton button = allow ? audit2allow : audit2why;
        busy.run(button, (allow ? "Running audit2allow" : "Running audit2why") + " on " + nameOf(client), () -> allow ? service().audit2allow(client, chosen, name) : service().audit2why(client, chosen), (String said) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            message.setText("");
            output((allow ? "audit2allow" + (name.isEmpty() ? "" : " -m " + name) : "audit2why") + " - " + chosen.size() + " kind" + (chosen.size() == 1 ? "" : "s") + " of denial (nothing's installed)").setText(said.isBlank() ? "(it said nothing)" : said);
            if (allow && name.isEmpty() == false && said.contains("module " + name))
            {
                //the module audit2allow wrote, to edit and install
                WPushButton edit = new WPushButton("Open as module " + name + " in the Library\u2026");
                edit.setToolTip("Open it in Library's editor: change it, check it builds, install it here, save it in the library");
                edit.setMargin(6, Side.Top);
                edit.clicked().addListener(this, () -> {
                    openEditor(name, said, "", "");
                    switchTo(4);
                });
                detail.addWidget(edit);
            }
            updateButtons();
        }, exception -> {
            fail(allow ? "audit2allow couldn't" : "audit2why couldn't", exception);
            updateButtons();
        });
    }

    // ===================================== modules =====================================

    private void showModules()
    {
        if (modules == null)
        {
            statusLine.setText(nameOf(clientID) + ": modules not listed yet.");
            heading.setText("");
            updateChangeButtons();
            return;
        }
        statusLine.setText(nameOf(clientID) + ":");
        long local = modules.stream().filter(Module::isLocal).count();
        long disabled = modules.stream().filter(one -> one.enabled == false).count();
        heading.setText(modules.size() + " modules  \u00b7  " + local + " added here  \u00b7  " + disabled + " disabled");
        int kind = Math.max(0, show.getCurrentIndex());
        String find = filter.getText().trim().toLowerCase();
        List<Module> rows = new ArrayList<Module>();
        List<String> shown = new ArrayList<String>();
        for (Module one : modules)
        {
            boolean fits = switch (kind)
            {
                case 0 -> one.isLocal();
                case 2 -> one.enabled == false;
                default -> true;
            };
            if (fits && (find.isEmpty() || one.name.toLowerCase().contains(find)))
            {
                rows.add(one);
                shown.add(one.name);
            }
        }
        headers("", "Module", "Priority", "Kind", "State", "Policy says");
        tickAll(checkedModules, shown);
        int row = 1;
        for (Module one : rows)
        {
            table.getElementAt(row, 0).addWidget(tick(checkedModules, one.name));
            table.getElementAt(row, 1).addWidget(colored(one.name, "#333"));
            WText priority = colored(one.priority, "#333");
            priority.setToolTip(one.isLocal() ? "Added on this machine (priority " + one.priority + ")" : "The distribution's (priority " + one.priority + ")");
            table.getElementAt(row, 2).addWidget(priority);
            table.getElementAt(row, 3).addWidget(colored(one.kind, "#333"));
            String done = doneModules.get(one.name);
            table.getElementAt(row, 4).addWidget(colored((one.enabled ? "enabled" : "disabled") + (done == null ? "" : done.startsWith("couldn't") ? " - " + done : " (" + done + ")"), done != null && done.startsWith("couldn't") ? "#a94442" : one.enabled ? "#3c763d" : "#a94442"));
            table.getElementAt(row, 5).addWidget(policySays(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODULE + ":" + one.name));
            style(row, 6);
            row++;
        }
        if (row == 1 && kind == 0)
        {
            table.getElementAt(1, 1).addWidget(colored("No modules added on this machine - Show Everything for the distribution's", "#6c757d"));
            style(1, 6);
        }
        updateChangeButtons();
    }

    // ===================================== library =====================================

    private void showLibrary()
    {
        newModuleLink.clear();
        if (editorOpen == false)
        {
            newModuleLink.addWidget(navLink("+ New module", "Write or paste a module's .te: check it builds, install it here, save it in the library", () -> openEditor("", "", "", "")));
        }
        if (library == null)
        {
            statusLine.setText(nameOf(clientID) + ": the library not listed yet.");
            heading.setText("");
            updateChangeButtons();
            return;
        }
        statusLine.setText(nameOf(clientID) + ":");
        java.util.Map<String, Module> here = new java.util.HashMap<String, Module>();
        if (modules != null)
        {
            modules.forEach(one -> here.put(one.name, one));
        }
        long installed = library.stream().filter(one -> here.containsKey(one.name)).count();
        heading.setText(library.size() + " module" + (library.size() == 1 ? "" : "s") + " in the library  \u00b7  " + installed + " installed on " + nameOf(clientID));
        String find = filter.getText().trim().toLowerCase();
        List<SelinuxService.LibraryModule> rows = library.stream().filter(one -> find.isEmpty() || one.name.toLowerCase().contains(find)).toList();
        headers("", "Module", "Version", "Files", "On " + nameOf(clientID), "Policy says", "Versions");
        tickAll(checkedLibrary, rows.stream().map(one -> one.name).toList());
        int row = 1;
        for (SelinuxService.LibraryModule one : rows)
        {
            table.getElementAt(row, 0).addWidget(tick(checkedLibrary, one.name));
            //its name opens it in the editor
            table.getElementAt(row, 1).addWidget(navLink(one.name, "Open its source: change it, check it builds, install it here, save it as a new version", () -> openEditor(one.name, one.source, one.interfaceSource, one.fileContexts)));
            table.getElementAt(row, 2).addWidget(colored(one.version, "#333"));
            WText files = colored(one.files(), "#333");
            files.setToolTip(one.isReferenceStyle() ? "In the reference policy's style: built with the devel Makefile (the machine needs selinux-policy-devel)" : "A plain .te: built with checkmodule and semodule_package");
            table.getElementAt(row, 3).addWidget(files);
            Module installedHere = here.get(one.name);
            String done = doneLibrary.get(one.name);
            String state = installedHere == null ? "not installed" : installedHere.enabled ? "installed" : "installed, disabled";
            boolean failed = done != null && done.startsWith("couldn't");
            table.getElementAt(row, 4).addWidget(colored(state + (done == null ? "" : failed ? " - " + done : " (" + done + ")"), failed ? "#a94442" : installedHere == null ? "#6c757d" : installedHere.enabled ? "#3c763d" : "#8a6d3b"));
            String path = "/configuration/library/" + one.file();
            table.getElementAt(row, 5).addWidget(policySays(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODULE + ":" + one.name));
            table.getElementAt(row, 6).addWidget(navLink("history", "Its versions in the library (" + path + ")", () -> eu.webtoolkit.jwt.WApplication.getInstance().setInternalPath(path, true)));
            style(row, 7);
            row++;
        }
        if (row == 1)
        {
            table.getElementAt(1, 1).addWidget(colored(library.isEmpty() ? "None yet - + New module, Save to library on audit2allow's module, or Import from the machine" : "None match the filter", "#6c757d"));
            style(1, 7);
        }
        updateChangeButtons();
    }

    /** the editor's module kept in the library */
    private void saveToLibrary()
    {
        String name = newModuleName.getText().trim();
        String source = newModuleSource.getText();
        try
        {
            SelinuxService.LibraryModule saved = service().saveToLibrary(name, source, newModuleInterface.getText(), newModuleContexts.getText());
            newModuleName.setText(saved.name);
            //as it was saved: its version raised when it changed
            newModuleSource.setText(saved.source);
            newModuleContexts.setText(saved.fileContexts == null ? "" : saved.fileContexts);
            library = null;
            doneLibrary.clear();
            doneLibrary.put(saved.name, "saved just now");
            sayAfterRead = new String[] { saved.name + " " + saved.version + " is in the library (" + saved.file() + ").", "#3c763d" };
            readNow();
        }
        catch (Exception exception)
        {
            fail("Couldn't save it", exception);
        }
    }

    /** the ticked library modules built and installed here, one after another; pressed twice */
    private void installHere()
    {
        List<String> names = new ArrayList<String>(checkedLibrary);
        if (names.isEmpty())
        {
            return;
        }
        String which = names.size() == 1 ? names.get(0) : names.size() + " modules";
        if (confirmed(installHere, "Really install " + which + " on " + nameOf(clientID) + "?") == false)
        {
            return;
        }
        installHere.setText("Install here (" + names.size() + ")");
        String client = clientID;
        doneLibrary.clear();
        StringBuffer log = new StringBuffer();
        busy.run(installHere, "Installing " + which + " on " + nameOf(client), () -> {
            for (String name : names)
            {
                doneLibrary.put(name, "installing\u2026");
                try
                {
                    SelinuxService.Changed changed = service().installFromLibrary(client, name);
                    doneLibrary.put(name, changed.worked() ? "installed just now - in its own policy" : "couldn't install (exit " + changed.exit + ") - see below");
                    if (changed.worked())
                    {
                        service().sayInOwnPolicy(client, new com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODULE, name, "installed"));
                    }
                    log.append("== ").append(name).append("\n").append(changed.output).append("\n");
                }
                catch (Exception exception)
                {
                    doneLibrary.put(name, "couldn't install: " + exception.getMessage());
                }
            }
            return service().modules(client);
        }, (List<Module> listed) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            modules = listed;
            long failed = names.stream().filter(name -> doneLibrary.getOrDefault(name, "").startsWith("couldn't")).count();
            say("Installed " + (names.size() - failed) + " of " + names.size() + (failed > 0 ? " - see their rows" : "") + ".", failed > 0 ? "#a94442" : "#3c763d");
            showView();
            output("Installing " + which + " on " + nameOf(client)).setText(log.toString());
        }, exception -> {
            fail("Couldn't list its modules again", exception);
            showView();
        }, () -> showView());
    }

    /** the ticked modules' sources out of the library; pressed twice */
    private void deleteFromLibrary()
    {
        List<String> names = new ArrayList<String>(checkedLibrary);
        if (names.isEmpty())
        {
            return;
        }
        String which = names.size() == 1 ? names.get(0) : names.size() + " modules";
        if (confirmed(deleteFromLibrary, "Really delete " + which + " from the library?") == false)
        {
            return;
        }
        List<String> said = new ArrayList<String>();
        for (String name : names)
        {
            try
            {
                service().deleteFromLibrary(name);
                said.add(name + ": deleted");
            }
            catch (Exception exception)
            {
                said.add(name + ": couldn't - " + exception.getMessage());
            }
        }
        checkedLibrary.clear();
        doneLibrary.clear();
        boolean failed = said.stream().anyMatch(line -> line.contains("couldn't"));
        library = null;
        sayAfterRead = new String[] { String.join("\n", said), failed ? "#a94442" : "#3c763d" };
        readNow();
    }

    /** a .te, or every .te in a directory, read from this machine into the library */
    private void importModules()
    {
        String path = importPath.getText().trim();
        if (path.isEmpty())
        {
            say("Give the path of a .te on " + nameOf(clientID) + ", or a directory of them.", "#a94442");
            return;
        }
        String client = clientID;
        busy.run(importModules, "Importing " + path + " from " + nameOf(client), () -> service().importToLibrary(client, path), (List<String> said) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            doneLibrary.clear();
            for (String line : said)
            {
                if (line.contains(": saved"))
                {
                    doneLibrary.put(line.substring(0, line.indexOf(' ')), "imported just now");
                }
                else if (line.contains(": unchanged"))
                {
                    doneLibrary.put(line.substring(0, line.indexOf(' ')), "imported, unchanged");
                }
            }
            boolean failed = said.stream().anyMatch(line -> line.contains("couldn't"));
            library = null;
            sayAfterRead = new String[] { "Imported from " + path + ":\n" + String.join("\n", said), failed ? "#a94442" : "#3c763d" };
            readNow();
        }, exception -> fail("Couldn't import " + path, exception));
    }

    // ===================================== as its policies say =====================================

    /** what its policies say, beside how it was last read (no asking it again) */
    private void readPolicy()
    {
        try
        {
            java.util.Map<String, SelinuxService.SettingStatus> read = new java.util.HashMap<String, SelinuxService.SettingStatus>();
            for (SelinuxService.SettingStatus one : service().policyStatus(clientID, false))
            {
                read.put(one.applied.wanted.key(), one);
            }
            policy = read;
        }
        catch (Exception exception)
        {
            fail("Couldn't read its configuration policies", exception);
        }
    }

    /** a row's Policy says: what (and from which policy), and whether it's so */
    private WText policySays(String key)
    {
        SelinuxService.SettingStatus said = policy.get(key);
        if (said == null)
        {
            return colored("", "#6c757d");
        }
        String text = said.applied.wanted.describe() + (said.inPlace ? "" : " - it isn't");
        WText widget = colored(text, said.inPlace ? "#3c763d" : said.problem.isEmpty() ? "#a94442" : "#8a6d3b");
        widget.setToolTip(said.applied.wanted.label() + " " + said.applied.wanted.describe() + " in " + said.applied.wanted.policy + ", " + said.update.label + (said.inPlace ? " - and it is" : said.problem.isEmpty() ? " - it isn't: tick it and Apply policy, or its configuration check (by its mode)" : " - " + said.problem) + (said.applied.tied.isEmpty() ? "" : "; CONFLICT with " + said.applied.tied.stream().map(other -> other.policy).toList() + " at the same priority"));
        return widget;
    }

    /** the settings Apply policy would put as their policies say, in this view: ticked ones (the mode on Status) */
    private List<String> applicableKeys()
    {
        List<String> keys = new ArrayList<String>();
        java.util.function.BiConsumer<Set<String>, String> from = (ticked, kind) -> ticked.forEach(name -> {
            SelinuxService.SettingStatus said = policy.get(kind + ":" + name);
            if (said != null && said.isApplicable())
            {
                keys.add(said.applied.wanted.key());
            }
        });
        switch (view)
        {
            case 0 -> {
                SelinuxService.SettingStatus said = policy.get(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODE + ":mode");
                if (said != null && said.isApplicable())
                {
                    keys.add(said.applied.wanted.key());
                }
            }
            case 1 -> from.accept(checkedBooleans, com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.BOOLEAN);
            case 3 -> from.accept(checkedModules, com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODULE);
            case 4 -> from.accept(checkedLibrary, com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODULE);
            default -> {
            }
        }
        return keys;
    }

    private void applyPolicy()
    {
        List<String> keys = applicableKeys();
        if (keys.isEmpty())
        {
            return;
        }
        String client = clientID;
        busy.run(view == 0 ? applyMode : applyPolicy, "Putting " + keys.size() + " as its policies say on " + nameOf(client), () -> service().applyPolicy(client, keys), (List<String> said) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            boolean failed = said.stream().anyMatch(line -> line.contains("couldn't"));
            //what was read after applying: shown again
            status = null;
            booleans = null;
            modules = null;
            sayAfterRead = new String[] { said.isEmpty() ? "Nothing to change." : String.join("\n", said), failed ? "#a94442" : "#3c763d" };
            readNow();
        }, exception -> fail("Couldn't apply its policies", exception));
    }

    private void importSelinux()
    {
        String client = clientID;
        busy.run(importSelinux, "Importing " + nameOf(client) + "'s SELinux into its own policy", () -> service().importToPolicy(client), (SelinuxService.SelinuxImport imported) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            sayAfterRead = new String[] { "Imported: " + imported.describe(), "#3c763d" };
            readNow();
        }, exception -> fail("Couldn't import its SELinux", exception));
    }

    /** a change that lasts said in its own policy too (as Services' Enable / Disable): what it gets from now on */
    private void sayInOwnPolicy(String kind, String name, String value)
    {
        try
        {
            service().sayInOwnPolicy(clientID, new com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted(kind, name, value));
        }
        catch (Exception exception)
        {
            fail("Done, but couldn't say so in its own policy", exception);
        }
    }

    // ===================================== changing =====================================

    /** a button that changes things asks first: its text becomes "Really ...?" for a few seconds; true on the second press */
    private boolean confirmed(WPushButton button, String really)
    {
        if (button.getText().toString().startsWith("Really"))
        {
            button.removeStyleClass("btn-danger");
            return true;
        }
        String was = button.getText().toString();
        button.setText(really);
        button.addStyleClass("btn-danger");
        eu.webtoolkit.jwt.WTimer timer = new eu.webtoolkit.jwt.WTimer();
        timer.setSingleShot(true);
        timer.setInterval(java.time.Duration.ofSeconds(8));
        timer.timeout().addListener(this, () -> {
            if (button.getText().toString().startsWith("Really"))
            {
                button.setText(was);
                button.removeStyleClass("btn-danger");
            }
        });
        timer.start();
        return false;
    }

    private void setNow()
    {
        String mode = nowMode.getCurrentText().toString();
        if (confirmed(setNow, "Really make " + nameOf(clientID) + " " + mode + " now?") == false)
        {
            return;
        }
        setNow.setText("Set now");
        String client = clientID;
        busy.run(setNow, "Setting " + nameOf(client) + " " + mode + " now", () -> service().enforce(client, mode), (SelinuxService.Changed changed) -> afterStatusChange(client, "setenforce", changed), exception -> fail("Couldn't set it", exception));
    }

    private void setBoot()
    {
        String mode = bootMode.getCurrentText().toString();
        if (confirmed(setBoot, "Really make " + nameOf(clientID) + " " + mode + " at boot?") == false)
        {
            return;
        }
        setBoot.setText("Set at boot");
        String client = clientID;
        busy.run(setBoot, "Setting " + nameOf(client) + " " + mode + " at boot", () -> {
            SelinuxService.Changed changed = service().boot(client, mode);
            if (changed.worked())
            {
                //what it gets from now on: its own policy says so
                service().sayInOwnPolicy(client, new com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODE, "mode", mode));
            }
            return changed;
        }, (SelinuxService.Changed changed) -> afterStatusChange(client, "/etc/selinux/config", changed), exception -> fail("Couldn't set it", exception));
    }

    /** what a change said, then the status read again */
    private void afterStatusChange(String client, String what, SelinuxService.Changed changed)
    {
        if (client.equals(clientID) == false)
        {
            return;
        }
        status = null;
        sayAfterRead = new String[] { changed.worked() ? "Done." : what + " stopped with an error (exit " + changed.exit + ").", changed.worked() ? "#3c763d" : "#a94442" };
        readNow();
        output(what).setText(changed.output);
    }

    /** the ticked booleans on (or off), one after another, each one's result on its row; then listed again */
    private void setBooleans(boolean on)
    {
        List<String> names = new ArrayList<String>(checkedBooleans);
        if (names.isEmpty())
        {
            return;
        }
        boolean atBoot = persist.isChecked();
        String client = clientID;
        doneBooleans.clear();
        WPushButton button = on ? turnOn : turnOff;
        busy.run(button, "Turning " + names.size() + " boolean" + (names.size() == 1 ? "" : "s") + (on ? " on" : " off") + " on " + nameOf(client), () -> {
            for (String name : names)
            {
                doneBooleans.put(name, "turning " + (on ? "on" : "off") + "\u2026");
                try
                {
                    SelinuxService.Changed changed = service().setBoolean(client, name, on, atBoot);
                    doneBooleans.put(name, changed.worked() ? (atBoot ? "just now, and at boot - in its own policy" : "just now, until boot") : "couldn't: " + changed.output.trim());
                    if (changed.worked() && atBoot)
                    {
                        //lasting: its own policy says so, as Services' Enable / Disable
                        service().sayInOwnPolicy(client, new com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.BOOLEAN, name, on ? "on" : "off"));
                    }
                }
                catch (Exception exception)
                {
                    doneBooleans.put(name, "couldn't: " + exception.getMessage());
                }
            }
            return service().booleans(client);
        }, (List<SeBoolean> listed) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            booleans = listed;
            message.setText("");
            showView();
        }, exception -> {
            fail("Couldn't list them again", exception);
            showView();
        }, () -> showView());
    }

    /** the ticked modules enabled, disabled or removed (the last two pressed twice) */
    private void changeModules(String action, WPushButton button)
    {
        List<String> names = new ArrayList<String>(checkedModules);
        if (names.isEmpty())
        {
            return;
        }
        if (action.equals("enable") == false && confirmed(button, "Really " + action + " " + (names.size() == 1 ? names.get(0) : names.size() + " modules") + "?") == false)
        {
            return;
        }
        //its own label back (the busy button returns to the label it started with)
        button.setText((action.equals("enable") ? "Enable" : action.equals("disable") ? "Disable" : "Remove") + " (" + names.size() + ")");
        String client = clientID;
        doneModules.clear();
        //what Library said about them is old now
        names.forEach(doneLibrary::remove);
        busy.run(button, (action.equals("remove") ? "Removing" : action.equals("enable") ? "Enabling" : "Disabling") + " " + (names.size() == 1 ? names.get(0) : names.size() + " modules") + " on " + nameOf(client), () -> {
            for (String name : names)
            {
                try
                {
                    SelinuxService.Changed changed = service().module(client, action, name);
                    doneModules.put(name, changed.worked() ? "just now" : "couldn't " + action + ": " + changed.output.trim());
                    //removed where a policy wants it: its own policy says removed, or the next check puts it back
                    SelinuxService.SettingStatus said = policy.get(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODULE + ":" + name);
                    if (changed.worked() && action.equals("remove") && said != null && said.applied.wanted.value.equals("installed"))
                    {
                        service().sayInOwnPolicy(client, new com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODULE, name, "removed"));
                        doneModules.put(name, "just now - removed in its own policy");
                    }
                }
                catch (Exception exception)
                {
                    doneModules.put(name, "couldn't " + action + ": " + exception.getMessage());
                }
            }
            return service().modules(client);
        }, (List<Module> listed) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            modules = listed;
            checkedModules.retainAll(listed.stream().map(one -> one.name).toList());
            message.setText("");
            showView();
        }, exception -> {
            fail("Couldn't list them again", exception);
            showView();
        }, () -> showView());
    }

    /** the new module editor, filled */
    private void openEditor(String name, String source, String interfaceSource, String fileContexts)
    {
        editorOpen = true;
        newModuleName.setText(name);
        newModuleSource.setText(source);
        newModuleInterface.setText(interfaceSource == null ? "" : interfaceSource);
        newModuleContexts.setText(fileContexts == null ? "" : fileContexts);
        boolean inLibrary = library != null && library.stream().anyMatch(one -> one.name.equals(name));
        editorTitle.setText(name.isEmpty() ? "New module" : inLibrary ? "Module " + name + " (from the library: Save to library keeps your changes as a new version)" : "Module " + name);
        //a new one starts as text: there's nothing yet to show by what it says
        asText = source.isBlank();
        moduleEditor.setHidden(false);
        showEditorView();
        showView();
    }

    /** the editor by what the module says, or as its text */
    private void showEditorView()
    {
        textView.setHidden(asText == false);
        policyEditor.setHidden(asText);
        viewToggle.setText(asText ? "Edit by what it says" : "Edit as text");
        viewToggle.setToolTip(asText ? "Its types, rules, calls and labels, each taken out with × and added by picking from the machine's policy" : "Its .te, .if and .fc as they're written");
        if (asText == false)
        {
            if (newModuleSource.getText().isBlank())
            {
                asText = true;
                showEditorView();
                say("Write or paste its .te first (a module line at least): then it can be edited by what it says.", "#8a6d3b");
                return;
            }
            policyEditor.refresh();
        }
    }

    /** the library's .te and .fc of the module in the editor ({null, null}: it isn't there) */
    private String[] libraryVersion()
    {
        String name = newModuleName.getText().trim();
        if (library != null)
        {
            for (SelinuxService.LibraryModule one : library)
            {
                if (one.name.equals(name))
                {
                    return new String[] { one.source, one.fileContexts };
                }
            }
        }
        return new String[] { null, null };
    }

    /** the editor's module built on the machine (install: and installed, pressed twice) */
    private void buildModule(boolean installIt)
    {
        String name = newModuleName.getText().trim();
        String source = newModuleSource.getText();
        String interfaceSource = newModuleInterface.getText();
        String fileContexts = newModuleContexts.getText();
        if (name.isEmpty() || source.isBlank())
        {
            say("Give the module a name and its source (.te).", "#a94442");
            return;
        }
        if (installIt && confirmed(install, "Really install " + name + " on " + nameOf(clientID) + "?") == false)
        {
            return;
        }
        install.setText("Install");
        String client = clientID;
        WPushButton button = installIt ? install : checkBuild;
        busy.run(button, (installIt ? "Building and installing " : "Building ") + name + " on " + nameOf(client), () -> service().buildModule(client, name, source, interfaceSource, fileContexts, installIt), (SelinuxService.Changed changed) -> {
            if (client.equals(clientID) == false)
            {
                return;
            }
            String said = changed.worked() ? (installIt ? name + " is installed." : name + " builds - nothing's installed.") : (installIt ? "Couldn't install " : "Couldn't build ") + name + " (exit " + changed.exit + ").";
            String color = changed.worked() ? "#3c763d" : "#a94442";
            say(said, color);
            if (installIt && changed.worked())
            {
                doneModules.clear();
                doneModules.put(name, "installed just now");
                doneLibrary.put(name, "installed just now");
                modules = null;
                sayAfterRead = new String[] { said, color };
                readNow();
            }
            output((installIt ? "Installing " : "Building ") + name).setText(changed.output);
            policyEditor.showBuild(changed.output, changed.worked());
        }, exception -> fail("Couldn't", exception));
    }

    /** the turn on/off, enable/disable/remove buttons: how many are ticked */
    private void updateChangeButtons()
    {
        int booleansTicked = checkedBooleans.size();
        for (WPushButton button : List.of(turnOn, turnOff))
        {
            if (button.getText().toString().startsWith("Really") == false && busy.isBusy() == false)
            {
                button.setText((button == turnOn ? "Turn on" : "Turn off") + " (" + booleansTicked + ")");
            }
            button.setDisabled(booleansTicked == 0 || busy.isBusy());
        }
        if (installHere.getText().toString().startsWith("Really") == false && busy.isBusy() == false)
        {
            installHere.setText("Install here (" + checkedLibrary.size() + ")");
        }
        installHere.setDisabled(checkedLibrary.isEmpty() || busy.isBusy());
        if (deleteFromLibrary.getText().toString().startsWith("Really") == false && busy.isBusy() == false)
        {
            deleteFromLibrary.setText("Delete from library (" + checkedLibrary.size() + ")");
        }
        deleteFromLibrary.setDisabled(checkedLibrary.isEmpty() || busy.isBusy());
        int applicable = applicableKeys().size();
        if (busy.isBusy() == false)
        {
            applyPolicy.setText("Apply policy (" + applicable + ")");
        }
        applyPolicy.setDisabled(applicable == 0 || busy.isBusy());
        if (busy.isBusy() == false)
        {
            applyMode.setText("Apply policy (" + applicable + ")");
        }
        applyMode.setDisabled(applicable == 0 || busy.isBusy());
        int modulesTicked = checkedModules.size();
        for (WPushButton button : List.of(enableModules, disableModules, removeModules))
        {
            if (button.getText().toString().startsWith("Really") == false && busy.isBusy() == false)
            {
                button.setText((button == enableModules ? "Enable" : button == disableModules ? "Disable" : "Remove") + " (" + modulesTicked + ")");
            }
            button.setDisabled(modulesTicked == 0 || busy.isBusy());
        }
    }

    /** the header's box ticking every row shown (in the ticks' column, 0) */
    private void tickAll(Set<String> ticked, List<String> shown)
    {
        //what's ticked is what's shown: a row the filter or Show hides isn't acted on (nor counted)
        ticked.retainAll(shown);
        WCheckBox all = new WCheckBox();
        all.setToolTip("Tick every row shown");
        all.setChecked(shown.isEmpty() == false && ticked.containsAll(shown));
        eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
            if (all.isChecked())
            {
                ticked.addAll(shown);
            }
            else
            {
                ticked.removeAll(shown);
            }
            showView();
        };
        all.checked().addListener(this, toggled);
        all.unChecked().addListener(this, toggled);
        table.getElementAt(0, 0).addWidget(all);
    }

    private WCheckBox tick(Set<String> ticked, String name)
    {
        WCheckBox check = new WCheckBox();
        check.setChecked(ticked.contains(name));
        eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
            if (check.isChecked())
            {
                ticked.add(name);
            }
            else
            {
                ticked.remove(name);
            }
            updateChangeButtons();
        };
        check.checked().addListener(this, toggled);
        check.unChecked().addListener(this, toggled);
        return check;
    }

    private void say(String text, String color)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: " + color + ";");
    }

    // ===================================== drawing =====================================

    /** the header row; an empty title is the ticks' column (Denials) */
    private void headers(String... headers)
    {
        for (int column = 0; column < headers.length; column++)
        {
            if (headers[column].isEmpty() == false)
            {
                table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            }
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; z-index: 1; white-space: nowrap;" + (headers[column].isEmpty() ? " width: 30px;" : ""));
        }
    }

    private void style(int row, int columns)
    {
        String cell = "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + (row % 2 == 0 ? "#f4f6f8" : "#ffffff") + "; vertical-align: top;";
        for (int column = 0; column < columns; column++)
        {
            table.getElementAt(row, column).setAttributeValue("style", cell);
        }
    }

    private WText colored(String text, String color)
    {
        WText widget = new WText(text, TextFormat.Plain);
        widget.setAttributeValue("style", "color: " + color + ";");
        return widget;
    }

    /** a box above the table for a command's output, with a close link */
    private WText output(String title)
    {
        detail.clear();
        detail.setHidden(false);
        WContainerWidget bar = new WContainerWidget();
        WText heading = new WText(title, TextFormat.Plain);
        heading.setAttributeValue("style", "font-weight: bold; margin-right: 8px;");
        bar.addWidget(closeLink("Close", () -> {
            detail.clear();
            detail.setHidden(true);
        }));
        bar.addWidget(heading);
        detail.addWidget(bar);
        WText output = new WText("", TextFormat.Plain);
        output.setInline(false);
        output.setAttributeValue("style", "white-space: pre-wrap; overflow-wrap: anywhere; font-family: monospace; font-size: 12px; max-height: 320px; overflow: auto; margin-top: 4px;");
        detail.addWidget(output);
        return output;
    }

    private void fail(String what, Exception exception)
    {
        message.setText(what + ": " + exception.getMessage());
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #a94442;");
    }
}
