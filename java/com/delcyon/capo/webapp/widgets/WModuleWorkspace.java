package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resources.PolicyModule;
import com.delcyon.capo.resources.SelinuxService;
import com.delcyon.capo.resources.ServicesService;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;
import eu.webtoolkit.jwt.WTextArea;

/**
 * A library module's page, on the machine it's for: its header - how it stands there, the services it runs as, and
 * build, save, install, compare - and its sub-tabs: Policy (what it says, edited), Trace (how its services get their
 * domain and what they're denied: pick one, its details and what to do show below), Denials (its domains' denials) and
 * History (the library's versions, its installs, where it's installed).
 */
public class WModuleWorkspace extends WContainerWidget implements ClientNames, NavLinks, PressTwice, Chips
{
    private static final SimpleDateFormat AT = new SimpleDateFormat("yyyy-MM-dd HH:mm");
    public static final int POLICY = 0;
    public static final int TRACE = 1;
    public static final int DENIALS = 2;
    public static final int HISTORY = 3;

    private String clientID;
    private boolean open;
    private boolean asText;
    private final WText title = new WText("New module", TextFormat.Plain);
    private final WLineEdit name = new WLineEdit();
    private final WTextArea source = new WTextArea();
    private final WTextArea interfaceSource = new WTextArea();
    private final WTextArea contexts = new WTextArea();
    private final WPushButton checkBuild = new WPushButton("Check it builds");
    private final WPushButton install = new WPushButton("Install");
    private final WPushButton save = new WPushButton("Save to library");
    private final WPushButton compare = new WPushButton("Compare with installed");
    private final WText unsaved = new WText("", TextFormat.Plain);
    private final WText seeChanges = new WText("what's changed", TextFormat.Plain);
    private final WPushButton undo = new WPushButton("Undo all");
    private final WText viewToggle = new WText("", TextFormat.Plain);
    private final WText state = new WText("", TextFormat.Plain);
    private final WContainerWidget runsAs = new WContainerWidget();
    private final WPushButton restart = new WPushButton("Restart its services");
    private final WContainerWidget compared = new WContainerWidget();
    private final WContainerWidget textView = new WContainerWidget();
    /** a start domain or a label to add, opened on Policy */
    private final WContainerWidget forms = new WContainerWidget();
    private final WPolicyEditor editor;
    private final WContainerWidget where = new WContainerWidget();
    private final WContainerWidget history = new WContainerWidget();
    private final WText message = new WText("", TextFormat.Plain);
    private final WText output = new WText("", TextFormat.Plain);
    private final eu.webtoolkit.jwt.WTabWidget tabs = new eu.webtoolkit.jwt.WTabWidget();
    /** what's known of its denials: Trace's and Denials' */
    private final DenialFacts facts = new DenialFacts();
    private final WSelinuxTrace trace;
    private final WModuleDenials denials;
    private final BusyButtons busy = new BusyButtons(text -> say(text, "#8a6d3b"));
    /** after an install or a save: the panel's lists read again */
    private final Runnable changedLibraryOrMachine;
    /** closed: back to the library */
    private final Runnable closed;

    public WModuleWorkspace(Runnable changedLibraryOrMachine, Runnable closed)
    {
        this.changedLibraryOrMachine = changedLibraryOrMachine;
        this.closed = closed;
        setHidden(true);
        //the header: which module, how it stands here, what it runs as, what can be done
        WContainerWidget header = new WContainerWidget();
        header.setAttributeValue("style", "border: 1px solid #ddd; padding: 6px 10px; background: #fafbfc;");
        WText back = navLink("\u2190 the library", "Back to the library's modules (what's written stays for next time)", this::close);
        back.setAttributeValue("style", "font-size: 13px;");
        header.addWidget(back);
        title.setInline(false);
        title.setAttributeValue("style", "font-weight: bold; font-size: 17px; margin: 2px 0 4px 0;");
        header.addWidget(title);
        name.setPlaceholderText("module name");
        name.setAttributeValue("style", "width: 200px; display: inline-block; margin-right: 6px;");
        header.addWidget(name);
        checkBuild.setToolTip("Build it on the machine (checkmodule, or the devel Makefile) - nothing's installed");
        checkBuild.clicked().addListener(this, () -> build(false));
        install.addStyleClass("btn-primary");
        install.setToolTip("Build it on the machine and install it (semodule -i, then restorecon on what its .fc labels) - press it twice");
        install.clicked().addListener(this, () -> build(true));
        save.setToolTip("Keep it in the server's library: a new version (its version raised when it changed)");
        save.clicked().addListener(this, this::save);
        compare.setToolTip("The library's version built on the machine as semodule -i would, compared with what's installed there (semodule -E): shows whether it's really that one - one changed or installed by hand shows too. Nothing's installed");
        compare.clicked().addListener(this, this::compareNow);
        for (WPushButton button : List.of(checkBuild, save, install, compare))
        {
            button.setMargin(6, Side.Right);
            header.addWidget(button);
        }
        unsaved.setToolTip("What's written here isn't the library's: Policy, What's changed from the library's, shows how - Save to library keeps it");
        header.addWidget(unsaved);
        seeChanges.setToolTip("Policy: what's changed from the library's, line by line");
        seeChanges.clicked().addListener(this, this::seeChanges);
        header.addWidget(seeChanges);
        undo.setToolTip("Back to the library's version: everything added since it was saved is dropped - press it twice");
        undo.clicked().addListener(this, this::undoAll);
        header.addWidget(undo);
        state.setInline(false);
        state.setAttributeValue("style", "margin-top: 6px;");
        header.addWidget(state);
        compared.setHidden(true);
        compared.setAttributeValue("style", "font-family: monospace; font-size: 12px; white-space: pre; background: white; border: 1px solid #e3e3e3; padding: 4px 8px; max-height: 220px; overflow: auto; margin-top: 4px;");
        header.addWidget(compared);
        restart.clicked().addListener(this, this::restartServices);
        runsAs.setMargin(6, Side.Top);
        header.addWidget(runsAs);
        message.setInline(false);
        header.addWidget(message);
        output.setInline(false);
        output.setHidden(true);
        output.setAttributeValue("style", "white-space: pre-wrap; overflow-wrap: anywhere; font-family: monospace; font-size: 12px; max-height: 240px; overflow: auto; margin-top: 4px; background: white; border: 1px solid #e3e3e3; padding: 4px;");
        header.addWidget(output);
        addWidget(header);
        //Policy: what it says
        WContainerWidget policy = new WContainerWidget();
        viewToggle.setAttributeValue("style", "color: #337ab7; cursor: pointer; font-size: 13px;");
        viewToggle.clicked().addListener(this, () -> {
            asText = asText == false;
            showEditorView();
        });
        policy.addWidget(viewToggle);
        policy.addWidget(forms);
        editor = new WPolicyEditor(source::getText, contexts::getText, (te, fc) -> {
            source.setText(te);
            contexts.setText(fc);
            showUnsaved();
        }, () -> clientID, this::libraryVersion);
        policy.addWidget(editor);
        source.setPlaceholderText("module mymodule 1.0;\n\nrequire {\n\ttype ...;\n}\n\nallow ...;");
        source.setAttributeValue("style", "width: 100%; height: 260px; font-family: monospace; font-size: 12px; margin-top: 6px;");
        source.changed().addListener(this, this::showUnsaved);
        textView.addWidget(source);
        for (Object[] part : new Object[][] { { ".if - its interfaces (optional)", interfaceSource }, { ".fc - its file contexts (optional)", contexts } })
        {
            WText label = new WText((String) part[0], TextFormat.Plain);
            label.setInline(false);
            label.setAttributeValue("style", "font-weight: bold; margin-top: 6px;");
            textView.addWidget(label);
            WTextArea area = (WTextArea) part[1];
            area.setAttributeValue("style", "width: 100%; height: 90px; font-family: monospace; font-size: 12px;");
            textView.addWidget(area);
        }
        policy.addWidget(textView);
        //Trace, Denials: its services and domains on the machine
        trace = new WSelinuxTrace(this, facts, () -> showTab(DENIALS));
        denials = new WModuleDenials(this, facts, this::denialDomains);
        //History: the library's versions, its installs, where it's installed
        WContainerWidget past = new WContainerWidget();
        WText whereTitle = new WText("Where it's installed", TextFormat.Plain);
        whereTitle.setInline(false);
        whereTitle.setAttributeValue("style", "font-weight: bold; margin-top: 4px;");
        past.addWidget(whereTitle);
        where.setAttributeValue("style", "margin: 2px 0 10px 0; font-size: 13px;");
        past.addWidget(where);
        history.setAttributeValue("style", "font-size: 13px;");
        past.addWidget(history);
        tabs.setMargin(8, Side.Top);
        tabs.addStyleClass("capo-subtabs");
        for (Object[] tab : new Object[][] { { policy, "Policy" }, { trace, "Trace" }, { denials, "Denials" }, { past, "History" } })
        {
            WContainerWidget box = new WContainerWidget();
            box.setAttributeValue("style", "padding-top: 8px;");
            box.addWidget((eu.webtoolkit.jwt.WWidget) tab[0]);
            tabs.addTab(box, (String) tab[1], eu.webtoolkit.jwt.ContentLoading.Eager);
        }
        tabs.currentChanged().addListener(this, (Integer index) -> shown(index));
        addWidget(tabs);
    }

    /** a sub-tab shown */
    public void showTab(int index)
    {
        if (tabs.getCurrentIndex() != index)
        {
            tabs.setCurrentIndex(index);
        }
        shown(index);
    }

    private void shown(int index)
    {
        switch (index)
        {
            case TRACE -> {
                try
                {
                    trace.traceIfNot(libraryVersion()[0] == null ? List.of() : service().moduleServices(name.getText().trim()), moduleDomains().stream().findFirst().orElse(null));
                }
                catch (Exception exception)
                {
                    say("Couldn't read which services it's for: " + exception.getMessage(), "#a94442");
                }
            }
            case DENIALS -> denials.shown();
            case HISTORY -> {
                showWhere();
                showHistory();
            }
            default -> {
                //Policy: as it is
            }
        }
    }

    /** its services traced (Trace) */
    public void traceService(String unit)
    {
        showTab(TRACE);
        trace.traceService(unit);
    }

    /** a domain traced (Trace) */
    public void traceDomain(String domain)
    {
        tabs.setCurrentIndex(TRACE);
        trace.traceDomain(domain);
    }

    /** when capo last installed it on the machine, or 0 */
    public long lastInstalled()
    {
        try
        {
            List<SelinuxService.Install> installs = open && clientID != null ? service().installs(clientID, name.getText().trim()) : List.of();
            return installs.stream().filter(one -> one.what.contains("install")).mapToLong(one -> one.at).max().orElse(0);
        }
        catch (Exception exception)
        {
            return 0;
        }
    }

    /** the domains the module declares (types it gives rules as the source, or makes permissive) */
    public java.util.Set<String> moduleDomains()
    {
        java.util.Set<String> domains = new java.util.LinkedHashSet<String>();
        PolicyModule module = new PolicyModule(name.getText().trim(), source.getText(), contexts.getText());
        module.allows.stream().map(allow -> allow.source).filter(module.declaredTypes::contains).forEach(domains::add);
        for (PolicyModule.Statement statement : module.statements())
        {
            java.util.regex.Matcher permissive = java.util.regex.Pattern.compile("^\\s*permissive\\s+([A-Za-z0-9_]+)").matcher(statement.text);
            if (permissive.find())
            {
                domains.add(permissive.group(1));
            }
        }
        return domains;
    }

    /** Denials': the domains traced, or the module's */
    private java.util.Set<String> denialDomains()
    {
        java.util.Set<String> traced = trace.domains();
        return traced.isEmpty() ? moduleDomains() : traced;
    }

    /** Policy, with what's changed from the library's open */
    private void seeChanges()
    {
        showTab(POLICY);
        if (asText)
        {
            asText = false;
            showEditorView();
        }
        editor.openDiff();
    }

    /** the library's version again: what's been added since dropped */
    private void undoAll()
    {
        if (confirmed(undo, "Really drop the changes?") == false)
        {
            return;
        }
        undo.setText("Undo all");
        String[] inLibrary = libraryVersion();
        if (inLibrary[0] == null)
        {
            return;
        }
        try
        {
            SelinuxService.LibraryModule module = service().libraryModule(name.getText().trim());
            open(module.name, module.source, module.interfaceSource, module.fileContexts);
            facts.added.clear();
            say("Back to the library's " + module.version + ".", "#3c763d");
        }
        catch (Exception exception)
        {
            say("Couldn't read the library's: " + exception.getMessage(), "#a94442");
        }
    }

    /** not the library's: said in the header */
    private void showUnsaved()
    {
        String[] inLibrary = libraryVersion();
        boolean changed = open && (inLibrary[0] == null ? source.getText().isBlank() == false : source.getText().equals(inLibrary[0]) == false || contexts.getText().equals(inLibrary[1] == null ? "" : inLibrary[1]) == false);
        unsaved.setText(changed ? (inLibrary[0] == null ? "not in the library yet" : "changed - not saved") : "");
        seeChanges.setHidden(changed == false || inLibrary[0] == null);
        undo.setHidden(changed == false || inLibrary[0] == null);
        seeChanges.setAttributeValue("style", "color: #337ab7; cursor: pointer; font-size: 12px; margin: 0 10px;");
        undo.setAttributeValue("style", "font-size: 12px; padding: 1px 8px;");
        unsaved.setAttributeValue("style", changed ? "font-size: 12px; padding: 2px 8px; border-radius: 3px; background: #fcf8e3; color: #8a6d3b; font-weight: 600;" : "");
    }

    private SelinuxService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getSelinuxService();
    }

    private ServicesService services()
    {
        return ((CapoServer) CapoApplication.getApplication()).getServicesService();
    }

    public void setClient(String clientID)
    {
        if (java.util.Objects.equals(clientID, this.clientID) == false)
        {
            compared.setHidden(true);
            output.setHidden(true);
            message.setText("");
            facts.clear();
        }
        this.clientID = clientID;
        trace.setClient(clientID);
        denials.setClient(clientID);
        if (open)
        {
            refresh();
        }
    }

    public boolean isOpen()
    {
        return open;
    }

    /** the module open, if one is */
    public String moduleName()
    {
        return open ? name.getText().trim() : "";
    }

    /** a module opened: from the library, a new one, or what audit2allow wrote */
    public void open(String moduleName, String te, String interfaceText, String fileContexts)
    {
        if (moduleName.equals(name.getText().trim()) == false)
        {
            facts.added.clear();
            denials.reset();
        }
        open = true;
        name.setText(moduleName);
        source.setText(te);
        interfaceSource.setText(interfaceText == null ? "" : interfaceText);
        contexts.setText(fileContexts == null ? "" : fileContexts);
        asText = te.isBlank();
        compared.setHidden(true);
        output.setHidden(true);
        message.setText("");
        setHidden(false);
        showEditorView();
        refresh();
        showUnsaved();
    }

    /** the library's module open (its newest version), unless it's open already */
    public void openFromLibrary(String moduleName) throws Exception
    {
        if (open && moduleName.equals(name.getText().trim()))
        {
            setHidden(false);
            return;
        }
        SelinuxService.LibraryModule module = service().libraryModule(moduleName);
        if (module == null)
        {
            throw new IllegalArgumentException("There's no " + moduleName + " in the library");
        }
        open(module.name, module.source, module.interfaceSource, module.fileContexts);
    }

    private void close()
    {
        open = false;
        setHidden(true);
        closed.run();
    }

    /** the editor: a change made to the module (from Trace's ticks) */
    public PolicyModule.Changed apply(PolicyModule.Change change)
    {
        if (asText)
        {
            asText = false;
            showEditorView();
        }
        PolicyModule.Changed changed = editor.apply(change);
        showUnsaved();
        return changed;
    }

    /** the module as it's written now, or null when none is open */
    public PolicyModule module()
    {
        return open ? editor.module() : null;
    }

    /** the rules the library's module has that the one being written hasn't: what's been taken out */
    public List<PolicyModule.Allow> removedAllows()
    {
        return open ? editor.removedAllows() : List.of();
    }

    public void showDefinition(String interfaceName)
    {
        try
        {
            output.setText(service().interfaceDefinition(clientID, interfaceName));
            output.setHidden(false);
        }
        catch (Exception exception)
        {
            say("Couldn't read " + interfaceName + ": " + exception.getMessage(), "#a94442");
        }
    }

    /** the domain a program starts in, to add to the module: from Trace (a program, or one a domain runs) */
    public void openStart(String program, String domain, String execType, String startedBy, boolean newDomain, String labeledNow, WContainerWidget into)
    {
        if (open == false)
        {
            throw new IllegalStateException("Open a module first (Library)");
        }
        into.clear();
        WContainerWidget form = form(into, "Start " + program + " in a domain" + (startedBy.isEmpty() ? " (systemd starts it)" : " when " + startedBy + " runs it"));
        WLineEdit domainEdit = edit(domain, "its domain: myapp_t");
        WLineEdit execEdit = edit(execType.isEmpty() ? domain.replaceAll("_t$", "") + "_exec_t" : execType, "its entry type: myapp_exec_t");
        eu.webtoolkit.jwt.WCheckBox declare = new eu.webtoolkit.jwt.WCheckBox("a new domain (the module declares it; it starts permissive)");
        declare.setChecked(newDomain);
        form.addWidget(new WText("domain ", TextFormat.Plain));
        form.addWidget(domainEdit);
        form.addWidget(new WText(" entry type ", TextFormat.Plain));
        form.addWidget(execEdit);
        form.addWidget(declare);
        form.addWidget(addButton(into, () -> {
            PolicyModule.StartDomain start = new PolicyModule.StartDomain();
            start.program = program;
            start.domain = domainEdit.getText().trim();
            start.execType = execEdit.getText().trim();
            start.startedBy = startedBy;
            start.newDomain = declare.isChecked();
            start.labeledNow = labeledNow == null ? "" : labeledNow;
            PolicyModule.Change change = new PolicyModule.Change();
            change.domains.add(start);
            return change;
        }));
        into.addWidget(form);
    }

    /** a path given a type of its own (an .fc line), in place of a catch-all type: from Trace */
    public void openLabel(String pattern, String kind, String type, String replaces, WContainerWidget into)
    {
        if (open == false)
        {
            throw new IllegalStateException("Open a module first (Library)");
        }
        into.clear();
        WContainerWidget form = form(into, "Label a path" + (replaces == null || replaces.isEmpty() ? "" : " in place of " + replaces + " (rules on " + replaces + " move to it)"));
        WLineEdit path = edit(pattern, "/var/myapp(/.*)?");
        path.setWidth(new WLength(260));
        WLineEdit typeEdit = edit(type, "its type: myapp_var_t");
        eu.webtoolkit.jwt.WCheckBox declare = new eu.webtoolkit.jwt.WCheckBox("a new file type (the module declares it)");
        declare.setChecked(new PolicyModule(name.getText().trim(), source.getText(), contexts.getText()).declaredTypes.contains(type) == false);
        form.addWidget(path);
        form.addWidget(new WText(" labeled ", TextFormat.Plain));
        form.addWidget(typeEdit);
        form.addWidget(declare);
        form.addWidget(addButton(into, () -> {
            PolicyModule.FileContext label = new PolicyModule.FileContext(path.getText().trim(), kind == null ? "" : kind, typeEdit.getText().trim(), declare.isChecked());
            label.replaces = replaces == null ? "" : replaces;
            PolicyModule.Change change = new PolicyModule.Change();
            change.labels.add(label);
            return change;
        }));
        into.addWidget(form);
    }

    private WContainerWidget form(WContainerWidget into, String heading)
    {
        WContainerWidget form = new WContainerWidget();
        form.setAttributeValue("style", "margin: 6px 0; padding: 6px 8px; background: #f8f9fa; border: 1px solid #e3e3e3;");
        form.addWidget(closeLink("Close", into::clear));
        WText text = new WText(heading, TextFormat.Plain);
        text.setAttributeValue("style", "font-weight: bold; margin-right: 8px;");
        form.addWidget(text);
        form.addWidget(new WText("<br/>", TextFormat.XHTML));
        return form;
    }

    private WLineEdit edit(String value, String placeholder)
    {
        WLineEdit edit = new WLineEdit(value == null ? "" : value);
        edit.setPlaceholderText(placeholder);
        edit.setWidth(new WLength(200));
        return edit;
    }

    private WPushButton addButton(WContainerWidget into, java.util.function.Supplier<PolicyModule.Change> change)
    {
        WPushButton add = new WPushButton("Add to the module");
        add.setMargin(6, Side.Left);
        add.clicked().addListener(this, () -> {
            try
            {
                PolicyModule.Changed changed = apply(change.get());
                say("Added" + (changed.moved.isEmpty() ? "" : ": " + String.join("; ", changed.moved)) + ". Not saved yet: Save to library keeps it; then install it, restart and trace again.", "#3c763d");
                into.clear();
            }
            catch (Exception exception)
            {
                say(exception.getMessage(), "#a94442");
            }
        });
        return add;
    }

    private void showEditorView()
    {
        if (asText == false && source.getText().isBlank())
        {
            asText = true;
        }
        textView.setHidden(asText == false);
        editor.setHidden(asText);
        viewToggle.setText(asText ? "Edit by what it says" : "Edit as text");
        if (asText == false)
        {
            editor.refresh();
        }
    }

    private String[] libraryVersion()
    {
        try
        {
            SelinuxService.LibraryModule module = service().libraryModule(name.getText().trim());
            return module == null ? new String[] { null, null } : new String[] { module.source, module.fileContexts };
        }
        catch (Exception exception)
        {
            return new String[] { null, null };
        }
    }

    // ===================================== how it stands on this machine =====================================

    /** its title, state here, services - from what's known, asking the machine nothing */
    public void refresh()
    {
        String moduleName = name.getText().trim();
        String[] inLibrary = libraryVersion();
        title.setText(moduleName.isEmpty() ? "New module" : "Module " + moduleName + (inLibrary[0] == null ? " (not in the library yet)" : ""));
        showState();
        showRunsAs();
        if (asText == false)
        {
            editor.refresh();
        }
        if (where.isHidden() == false)
        {
            showWhere();
        }
        if (history.isHidden() == false)
        {
            showHistory();
        }
    }

    private void showState()
    {
        String moduleName = name.getText().trim();
        if (clientID == null || moduleName.isEmpty())
        {
            state.setText("");
            return;
        }
        try
        {
            List<SelinuxService.Placement> here = service().placements(moduleName, List.of(clientID));
            SelinuxService.Placement placement = here.isEmpty() ? null : here.get(0);
            List<SelinuxService.Install> installs = service().installs(clientID, moduleName);
            StringBuilder text = new StringBuilder("On " + nameOf(clientID) + ": ");
            String color = "#6c757d";
            if (placement == null || placement.installed == false)
            {
                text.append("not installed (as last listed)");
            }
            else
            {
                text.append("installed").append(placement.installedAt > 0 ? " " + AT.format(new Date(placement.installedAt)) : "");
                color = "#3c763d";
            }
            if (installs.isEmpty() == false)
            {
                SelinuxService.Install last = installs.get(0);
                text.append("  \u00b7  capo ").append(last.what).append(last.version.isEmpty() ? "" : " " + last.version).append(" ").append(AT.format(new Date(last.at))).append(" (").append(last.by).append(")");
            }
            SelinuxService.Comparison comparison = placement == null ? null : placement.comparison;
            if (comparison != null)
            {
                text.append("  \u00b7  compared ").append(AT.format(new Date(comparison.at))).append(": ").append(comparison.describe());
                if (installs.isEmpty() == false && installs.get(0).at > comparison.at)
                {
                    text.append(" - before the last install: Compare again");
                }
                if (comparison.state.equals("different") || comparison.state.equals("build-failed"))
                {
                    color = "#a94442";
                }
                else if (comparison.state.equals("same") && comparison.version.equals(new PolicyModule(moduleName, libraryVersion()[0] == null ? "" : libraryVersion()[0], "").version()) == false)
                {
                    text.append(" - the library has changed since");
                    color = "#8a6d3b";
                }
            }
            else if (placement != null && placement.installed)
            {
                text.append(placement.libraryVersion ? "  \u00b7  capo installed the library's version" : "  \u00b7  not known to be the library's: Compare with installed");
                if (placement.libraryVersion == false)
                {
                    color = "#8a6d3b";
                }
            }
            state.setText(text.toString());
            state.setAttributeValue("style", "margin-top: 6px; color: " + color + ";");
        }
        catch (Exception exception)
        {
            state.setText("Couldn't say how it stands on " + nameOf(clientID) + ": " + exception.getMessage());
        }
    }

    private void compareNow()
    {
        String moduleName = name.getText().trim();
        String client = clientID;
        if (moduleName.isEmpty() || client == null)
        {
            return;
        }
        busy.run(compare, "Comparing " + moduleName + " with what's installed on " + nameOf(client), () -> service().compare(client, moduleName), (SelinuxService.Comparison comparison) -> {
            say(nameOf(client) + ": " + comparison.describe(), comparison.state.equals("same") ? "#3c763d" : comparison.state.equals("not-installed") ? "#6c757d" : "#a94442");
            compared.clear();
            if (comparison.state.equals("different"))
            {
                compared.setHidden(false);
                line(compared, "CIL only installed (-) and only in the library's " + comparison.version + " (+):", "");
                comparison.onlyInstalled.forEach(one -> line(compared, "-" + one, "background: #f2dede;"));
                comparison.onlyLibrary.forEach(one -> line(compared, "+" + one, "background: #dff0d8;"));
            }
            else if (comparison.state.equals("build-failed"))
            {
                compared.setHidden(false);
                line(compared, comparison.output, "");
            }
            else
            {
                compared.setHidden(true);
            }
            showState();
            if (where.isHidden() == false)
            {
                showWhere();
            }
        }, exception -> say("Couldn't compare: " + exception.getMessage(), "#a94442"));
    }

    private void line(WContainerWidget box, String text, String style)
    {
        WText one = new WText(text.isEmpty() ? " " : text, TextFormat.Plain);
        one.setInline(false);
        one.setAttributeValue("style", style);
        box.addWidget(one);
    }

    // ===================================== the services it's for =====================================

    private void showRunsAs()
    {
        runsAs.clear();
        String moduleName = name.getText().trim();
        if (libraryVersion()[0] == null)
        {
            runsAs.addWidget(grey("Runs as: save it to the library first, then say which services it's for."));
            return;
        }
        List<String> listed;
        try
        {
            listed = service().moduleServices(moduleName);
        }
        catch (Exception exception)
        {
            runsAs.addWidget(grey("Couldn't read which services it's for: " + exception.getMessage()));
            return;
        }
        WText label = new WText("Runs as - the services it's for: ", TextFormat.Plain);
        label.setAttributeValue("style", "font-weight: bold;");
        runsAs.addWidget(label);
        if (listed.isEmpty())
        {
            runsAs.addWidget(grey("none yet "));
        }
        for (String service : listed)
        {
            WContainerWidget chip = new WContainerWidget();
            chip.setInline(true);
            chip.setAttributeValue("style", "display: inline-block; margin-right: 10px; padding: 1px 6px; background: #e8f0fe; border-radius: 3px;");
            WText traced = navLink(service, "Trace it (Trace): how it gets its domain, and what it's denied since it started", () -> traceService(service));
            chip.addWidget(traced);
            WText x = new WText(" \u00d7", TextFormat.Plain);
            x.setAttributeValue("style", "color: #a94442; cursor: pointer;");
            x.setToolTip("It isn't for " + service + " (the module isn't changed)");
            x.clicked().addListener(this, () -> setServices(listed.stream().filter(one -> one.equals(service) == false).toList()));
            chip.addWidget(x);
            runsAs.addWidget(chip);
        }
        WComboBox pick = new WComboBox();
        pick.setAttributeValue("style", "width: auto; display: inline-block; margin: 0 6px;");
        pick.addItem("(a service on " + (clientID == null ? "the machine" : nameOf(clientID)) + ")");
        try
        {
            if (clientID != null)
            {
                services().latestOrList(clientID).services.stream().map(one -> one.name).filter(one -> one.matches(".*\\.(timer|socket|mount|path|target|slice|swap|device|automount|scope)") == false && listed.contains(one) == false).sorted().forEach(pick::addItem);
            }
        }
        catch (Exception exception)
        {
            //the services can't be listed: only those named already
        }
        runsAs.addWidget(pick);
        WPushButton add = new WPushButton("It's for this one");
        add.setToolTip("The module is for this service: Restart its services restarts it, and it's traced from here. Its domain isn't changed: for that, Start it in a domain");
        add.clicked().addListener(this, () -> {
            if (pick.getCurrentIndex() > 0)
            {
                List<String> more = new ArrayList<String>(listed);
                more.add(pick.getCurrentText().toString());
                setServices(more);
            }
        });
        runsAs.addWidget(add);
        WPushButton start = new WPushButton("Start it in a domain\u2026");
        start.setMargin(6, Side.Left);
        start.setToolTip("The picked service starts in a domain of the module's: the program its unit starts is labeled with the domain's entry type, and systemd starts it there (init_daemon_domain)");
        start.clicked().addListener(this, () -> {
            if (pick.getCurrentIndex() > 0)
            {
                startForm(pick.getCurrentText().toString(), listed);
            }
        });
        runsAs.addWidget(start);
        restart.setMargin(10, Side.Left);
        restart.setDisabled(listed.isEmpty());
        restart.setToolTip("systemctl restart each, so what the module allows now shows: then trace them - press it twice");
        if (restart.getText().toString().startsWith("Really") == false)
        {
            restart.setText("Restart its services (" + listed.size() + ")");
        }
        runsAs.addWidget(restart);
    }

    private void setServices(List<String> services)
    {
        try
        {
            service().setModuleServices(name.getText().trim(), services);
            showRunsAs();
        }
        catch (Exception exception)
        {
            say("Couldn't save which services it's for: " + exception.getMessage(), "#a94442");
        }
    }

    /** a service started in one of the module's domains: its program's label, and init_daemon_domain */
    private void startForm(String unitName, List<String> listed)
    {
        String client = clientID;
        busy.run(install, "Reading " + unitName + " on " + nameOf(client), () -> service().unit(client, unitName), (com.delcyon.capo.resources.SelinuxTrace.Unit unit) -> {
            if (unit.programs.isEmpty())
            {
                say(unitName + " starts no program capo can see (ExecStart)", "#a94442");
                return;
            }
            com.delcyon.capo.resources.SelinuxTrace.Program program = unit.programs.get(0);
            WContainerWidget form = new WContainerWidget();
            form.setAttributeValue("style", "margin: 4px 0; padding: 6px 8px; background: #f8f9fa; border: 1px solid #e3e3e3;");
            String base = unitName.replaceAll("\\.service$", "").replaceAll("[^A-Za-z0-9_]", "_");
            WLineEdit domain = new WLineEdit(base + "_t");
            WLineEdit exec = new WLineEdit(program.labelType().endsWith("_exec_t") && program.labelType().startsWith(base) ? program.labelType() : base + "_exec_t");
            domain.setWidth(new WLength(200));
            exec.setWidth(new WLength(200));
            form.addWidget(new WText(unitName + " runs " + program.path + " (labeled " + program.labelType() + "). Start it in ", TextFormat.Plain));
            form.addWidget(domain);
            form.addWidget(new WText(" by its entry type ", TextFormat.Plain));
            form.addWidget(exec);
            WPushButton add = new WPushButton("Add to the module");
            add.setMargin(6, Side.Left);
            add.clicked().addListener(this, () -> {
                PolicyModule.StartDomain start = new PolicyModule.StartDomain();
                start.program = program.path;
                start.domain = domain.getText().trim();
                start.execType = exec.getText().trim();
                start.labeledNow = program.labelType();
                PolicyModule module = new PolicyModule(name.getText().trim(), source.getText(), contexts.getText());
                start.newDomain = module.declaredTypes.contains(start.domain) == false;
                PolicyModule.Change change = new PolicyModule.Change();
                change.domains.add(start);
                try
                {
                    apply(change);
                    if (listed.contains(unitName) == false)
                    {
                        List<String> more = new ArrayList<String>(listed);
                        more.add(unitName);
                        setServices(more);
                    }
                    say("Added: " + unitName + " starts in " + start.domain + (start.newDomain ? " (declared, permissive at first)" : "") + " - build, install, restart it, then trace it", "#3c763d");
                    form.removeFromParent();
                }
                catch (Exception exception)
                {
                    say(exception.getMessage(), "#a94442");
                }
            });
            form.addWidget(add);
            runsAs.addWidget(form);
        }, exception -> say("Couldn't read " + unitName + ": " + exception.getMessage(), "#a94442"));
    }

    private void restartServices()
    {
        String moduleName = name.getText().trim();
        String client = clientID;
        if (confirmed(restart, "Really restart them on " + nameOf(client) + "?") == false)
        {
            return;
        }
        busy.run(restart, "Restarting " + moduleName + "'s services on " + nameOf(client), () -> service().restartServices(client, moduleName, services()), (List<String> said) -> {
            boolean failed = said.stream().anyMatch(one -> one.contains("couldn't"));
            say(String.join("\n", said) + (failed ? "" : "\nTrace them for what's still denied since they started."), failed ? "#a94442" : "#3c763d");
            showRunsAs();
        }, exception -> say("Couldn't restart: " + exception.getMessage(), "#a94442"));
    }

    // ===================================== building, installing, saving =====================================

    private void build(boolean installIt)
    {
        String moduleName = name.getText().trim();
        String te = source.getText();
        String ifText = interfaceSource.getText();
        String fc = contexts.getText();
        String client = clientID;
        if (moduleName.isEmpty() || te.isBlank())
        {
            say("Give the module a name and its source (.te).", "#a94442");
            return;
        }
        if (installIt && confirmed(install, "Really install " + moduleName + " on " + nameOf(client) + "?") == false)
        {
            return;
        }
        WPushButton button = installIt ? install : checkBuild;
        busy.run(button, (installIt ? "Building and installing " : "Building ") + moduleName + " on " + nameOf(client), () -> service().buildModule(client, moduleName, te, ifText, fc, installIt), (SelinuxService.Changed changed) -> {
            install.setText("Install");
            String said = changed.worked() ? (installIt ? moduleName + " is installed on " + nameOf(client) + (te.equals(libraryVersion()[0]) ? "" : " - not the library's version: Save to library keeps it") + ". Restart its services, then trace them." : moduleName + " builds - nothing's installed.") : (installIt ? "Couldn't install " : "Couldn't build ") + moduleName + " (exit " + changed.exit + ").";
            say(said, changed.worked() ? "#3c763d" : "#a94442");
            output.setText(changed.output);
            output.setHidden(false);
            editor.showBuild(changed.output, changed.worked());
            if (installIt && changed.worked())
            {
                changedLibraryOrMachine.run();
            }
            refresh();
        }, exception -> say("Couldn't: " + exception.getMessage(), "#a94442"));
    }

    private void save()
    {
        try
        {
            SelinuxService.LibraryModule saved = service().saveToLibrary(name.getText().trim(), source.getText(), interfaceSource.getText(), contexts.getText());
            name.setText(saved.name);
            source.setText(saved.source);
            contexts.setText(saved.fileContexts == null ? "" : saved.fileContexts);
            say(saved.name + " " + saved.version + " is in the library (" + saved.file() + ").", "#3c763d");
            changedLibraryOrMachine.run();
            refresh();
            showUnsaved();
        }
        catch (Exception exception)
        {
            say("Couldn't save it: " + exception.getMessage(), "#a94442");
        }
    }

    // ===================================== where, and its history =====================================

    /** a +/- heading over a box filled when it's opened */
    private WContainerWidget section(String heading, WContainerWidget body, Runnable fill)
    {
        WContainerWidget box = new WContainerWidget();
        box.setMargin(6, Side.Top);
        WText toggle = new WText("+ " + heading, TextFormat.Plain);
        toggle.setAttributeValue("style", "color: #337ab7; cursor: pointer; font-size: 13px;");
        body.setHidden(true);
        body.setAttributeValue("style", "margin: 4px 0 0 16px; max-height: 300px; overflow: auto; font-size: 12px;");
        toggle.clicked().addListener(this, () -> {
            body.setHidden(body.isHidden() == false);
            toggle.setText((body.isHidden() ? "+ " : "\u2013 ") + heading);
            if (body.isHidden() == false)
            {
                fill.run();
            }
        });
        box.addWidget(toggle);
        box.addWidget(body);
        return box;
    }

    private void showWhere()
    {
        where.clear();
        String moduleName = name.getText().trim();
        try
        {
            List<SelinuxService.Placement> placements = service().placements(moduleName, ((CapoServer) CapoApplication.getApplication()).getReleaseService().listVisibleClients());
            if (placements.isEmpty())
            {
                where.addWidget(grey("Not installed on any client, as their modules were last listed."));
            }
            for (SelinuxService.Placement placement : placements)
            {
                String text = nameOf(placement.clientID) + ": " + (placement.installed ? "installed" + (placement.installedAt > 0 ? " " + AT.format(new Date(placement.installedAt)) : "") : "not installed") + (placement.comparison != null ? " - compared " + AT.format(new Date(placement.comparison.at)) + ": " + placement.comparison.describe() : placement.libraryVersion ? " - capo installed the library's version" : placement.installed ? " - not compared" : "");
                WText one = new WText(text, TextFormat.Plain);
                one.setInline(false);
                one.setAttributeValue("style", "color: " + (placement.comparison != null && placement.comparison.state.equals("different") ? "#a94442" : "#333") + ";");
                where.addWidget(one);
            }
            where.addWidget(grey("Installed means as the client's modules were last listed (Modules); Compare with installed on each client says whether it's really the library's."));
        }
        catch (Exception exception)
        {
            where.addWidget(grey("Couldn't say: " + exception.getMessage()));
        }
    }

    private void showHistory()
    {
        history.clear();
        String moduleName = name.getText().trim();
        WText versions = new WText("The library's versions", TextFormat.Plain);
        versions.setInline(false);
        versions.setAttributeValue("style", "font-weight: bold;");
        history.addWidget(versions);
        WContainerWidget shown = new WContainerWidget();
        shown.setHidden(true);
        shown.setAttributeValue("style", "font-family: monospace; white-space: pre; background: white; border: 1px solid #e3e3e3; padding: 4px 8px; max-height: 240px; overflow: auto;");
        try
        {
            List<SelinuxService.Saved> saves = service().history(moduleName);
            if (saves.isEmpty())
            {
                history.addWidget(grey("none: it isn't in the library"));
            }
            for (SelinuxService.Saved saved : saves)
            {
                WContainerWidget row = new WContainerWidget();
                row.addWidget(new WText((saved.at > 0 ? AT.format(new Date(saved.at)) : "?") + "  " + saved.version + (saved.by.isEmpty() ? "" : "  by " + saved.by) + (saved.what.equals("current") ? "  (the library's now)" : "") + "  ", TextFormat.Plain));
                if (saved.what.equals("current") == false)
                {
                    WText diff = navLink("what's changed since", "This version beside the library's now", () -> {
                        try
                        {
                            SelinuxService.LibraryModule then = service().libraryModuleAt(moduleName, saved.repositoryVersion);
                            SelinuxService.LibraryModule now = service().libraryModule(moduleName);
                            PolicyModule module = new PolicyModule(moduleName, now.source, now.fileContexts);
                            shown.clear();
                            shown.setHidden(false);
                            line(shown, saved.version + " (-) and the library's " + now.version + " (+):", "font-weight: bold;");
                            for (String one : module.diff(then.source, now.source, 2))
                            {
                                line(shown, one, one.startsWith("+") ? "background: #dff0d8;" : one.startsWith("-") ? "background: #f2dede;" : "");
                            }
                            for (String one : module.diff(then.fileContexts == null ? "" : then.fileContexts, now.fileContexts == null ? "" : now.fileContexts, 1))
                            {
                                if (one.startsWith("+") || one.startsWith("-"))
                                {
                                    line(shown, ".fc " + one, one.startsWith("+") ? "background: #dff0d8;" : "background: #f2dede;");
                                }
                            }
                        }
                        catch (Exception exception)
                        {
                            say("Couldn't read that version: " + exception.getMessage(), "#a94442");
                        }
                    });
                    diff.setMargin(10, Side.Right);
                    row.addWidget(diff);
                    WText back = navLink("open this version", "Open it here to look at, build or install - Save to library makes it the library's again", () -> {
                        try
                        {
                            SelinuxService.LibraryModule then = service().libraryModuleAt(moduleName, saved.repositoryVersion);
                            open(moduleName, then.source, then.interfaceSource, then.fileContexts);
                            say("Opened " + moduleName + " " + then.version + " from " + AT.format(new Date(saved.at)) + ": Save to library puts it back as the library's.", "#8a6d3b");
                        }
                        catch (Exception exception)
                        {
                            say("Couldn't read that version: " + exception.getMessage(), "#a94442");
                        }
                    });
                    row.addWidget(back);
                }
                history.addWidget(row);
            }
        }
        catch (Exception exception)
        {
            history.addWidget(grey("Couldn't read its versions: " + exception.getMessage()));
        }
        history.addWidget(shown);
        if (clientID != null)
        {
            WText installed = new WText("Installs on " + nameOf(clientID) + " through capo", TextFormat.Plain);
            installed.setInline(false);
            installed.setAttributeValue("style", "font-weight: bold; margin-top: 6px;");
            history.addWidget(installed);
            try
            {
                List<SelinuxService.Install> installs = service().installs(clientID, moduleName);
                if (installs.isEmpty())
                {
                    history.addWidget(grey("none logged (installs are logged from now on)"));
                }
                for (SelinuxService.Install one : installs)
                {
                    WText row = new WText(AT.format(new Date(one.at)) + "  " + one.what + (one.version.isEmpty() ? "" : " " + one.version) + "  by " + one.by, TextFormat.Plain);
                    row.setInline(false);
                    history.addWidget(row);
                }
            }
            catch (Exception exception)
            {
                history.addWidget(grey("Couldn't read its installs: " + exception.getMessage()));
            }
        }
    }

    private WText grey(String text)
    {
        WText shown = new WText(text, TextFormat.Plain);
        shown.setAttributeValue("style", "color: #6c757d;");
        return shown;
    }

    private void say(String text, String color)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 6px; white-space: pre-wrap; color: " + color + ";");
    }
}
