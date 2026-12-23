package com.delcyon.capo.webapp.widgets;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.TreeSet;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.integrity.IntegrityPolicy;
import com.delcyon.capo.integrity.IntegrityPolicy.Decision;
import com.delcyon.capo.integrity.IntegrityPolicyService;
import com.delcyon.capo.integrity.IntegrityPolicyService.Target;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.xml.XPath;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTabWidget;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * File integrity, on the /integrity node: the base policies, the tags' and clients' modifications of them, and any
 * client's effective policy - where each piece came from, any conflicts, and what it does with a given path.
 */
public class WIntegrityPanel extends WContainerWidget implements ClientNames, QuietRefresh, Located
{
    /** the default policy has been chosen and not saved: reading the policies again leaves the choice */
    private boolean choosingDefaultPolicy;

    /**
     * Clients' scans or tracking changed: the clients table read again. Policies or modifications changed: their lists
     * read again, keeping what's chosen in them. An open policy editor is left as it is.
     */
    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        if (changes.touches("/integrity/clients", "/clients"))
        {
            loadClientsTable();
            loadClients();
        }
        java.util.Set<String> others = new java.util.HashSet<String>();
        for (String path : changes.getPaths())
        {
            if (path.startsWith("/integrity/") && path.startsWith("/integrity/clients") == false)
            {
                others.add(path);
            }
        }
        if (others.isEmpty() == false || changes.touches("/clients"))
        {
            String chosenDefault = defaultPolicy.getCount() == 0 ? null : defaultPolicy.getCurrentText().toString();
            String chosenCopy = copyFrom.getCount() == 0 ? null : copyFrom.getCurrentText().toString();
            String chosenTarget = modificationTarget.getCount() == 0 ? null : modificationTarget.getCurrentText().toString();
            loadPolicies();
            loadModificationTargets();
            reselect(copyFrom, chosenCopy);
            reselect(modificationTarget, chosenTarget);
            if (choosingDefaultPolicy)
            {
                reselect(defaultPolicy, chosenDefault);
            }
        }
    }

    private void reselect(eu.webtoolkit.jwt.WComboBox comboBox, String text)
    {
        for (int index = 0; text != null && index < comboBox.getCount(); index++)
        {
            if (comboBox.getItemText(index).toString().equals(text))
            {
                comboBox.setCurrentIndex(index);
                return;
            }
        }
    }

    private static final String MODIFICATION_TEMPLATE = "<modification>\n"
            + "    <!-- base=\"name\" on <modification> to start from another base policy. Then any of:\n"
            + "         <rule start=\"/opt/app\" criteria=\"Content\" severity=\"8000\" archive=\"text\"/>   adds, or replaces the rule with that start\n"
            + "         <removeRule start=\"/home\"/>\n"
            + "         <stop path=\"/opt/app/cache\"/>   <removeStop path=\"/etc/mtab\"/>\n"
            + "         <override path=\"/etc/resolv.conf\" criteria=\"Dynamic\" severity=\"1000\" autoApprove=\"true\"/>   <removeOverride path=\"...\"/>\n"
            + "         <exclude glob=\"*.bak\"/> (everywhere) or <exclude glob=\"*.bak\" rule=\"/opt\"/>   <removeExclude glob=\"...\"/>\n"
            + "         <include glob=\"*.conf\" rule=\"/opt\"/>   <removeInclude glob=\"...\"/>\n"
            + "         <secret path=\"/opt/app/prefs.xml\"/>   <removeSecret path=\"...\"/>\n"
            + "         <criteria name=\"Mine\" attributes=\"type mode owner sha256\"/>\n"
            + "    -->\n"
            + "</modification>\n";

    private final WTabWidget tabs = new WTabWidget();

    //policies
    private final WText policiesMessage = message();
    private final WTable policiesTable = new WTable();
    private final WComboBox defaultPolicy = new WComboBox();
    private final WLineEdit newPolicyName = new WLineEdit();
    private final WComboBox copyFrom = new WComboBox();
    private final WText policyHeading = new WText();
    private final WSchemaEditor policyEditor = schemaEditor();
    private final WPushButton deletePolicy = new WPushButton("Delete this policy");
    private String editingPolicy;

    //modifications
    private final WText modificationsMessage = message();
    private final WComboBox modificationTarget = new WComboBox();
    /** what each of modificationTarget's items opens ("client capo.client.3"), by its place: the items name clients by hostname */
    private final List<String> modificationChoices = new java.util.ArrayList<String>();
    private final WLineEdit newTag = new WLineEdit();
    private final WText modificationHeading = new WText();
    private final WSchemaEditor modificationEditor = schemaEditor();
    private Target editingTarget;
    private String editingName;

    //effective
    private final WText effectiveMessage = message();
    private final WClientCombo effectiveClient = new WClientCombo();
    private final WContainerWidget effectiveNotes = new WContainerWidget();
    private final WText effectiveXML = new WText("", TextFormat.Plain);
    private final WLineEdit testPath = new WLineEdit();
    private final WCheckBox testDirectory = new WCheckBox("directory");
    private final WText testResult = new WText("", TextFormat.Plain);

    public WIntegrityPanel()
    {
        defaultPolicy.changed().addListener(this, () -> choosingDefaultPolicy = true);
        setMargin(10);
        addWidget(tabs);
        tabs.addTab(clientsTab(), "Clients", eu.webtoolkit.jwt.ContentLoading.Eager);
        tabs.addTab(policiesTab(), "Policies", eu.webtoolkit.jwt.ContentLoading.Eager);
        tabs.addTab(modificationsTab(), "Modifications", eu.webtoolkit.jwt.ContentLoading.Eager);
        tabs.addTab(effectiveTab(), "Effective policy", eu.webtoolkit.jwt.ContentLoading.Eager);
        tabs.addTab(packageKeys, "Package keys", eu.webtoolkit.jwt.ContentLoading.Eager);
        tabs.addStyleClass("capo-subtabs");
        tabs.currentChanged().addListener(this, (Integer index) -> reportLocation());
    }

    /** its views, as the address names them (?tab=Integrity&view=Policies) */
    private static final String[] VIEWS = { "Clients", "Policies", "Modifications", "Effective policy", "Package keys" };

    @Override
    public void reportLocation()
    {
        located("view", VIEWS[Math.max(0, tabs.getCurrentIndex())]);
    }

    private final WPackageKeys packageKeys = new WPackageKeys();

    private IntegrityPolicyService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getIntegrityPolicyService();
    }

    public void load()
    {
        String view = requested("Integrity", "view");
        if (view != null && java.util.Arrays.asList(VIEWS).contains(view))
        {
            tabs.setCurrentIndex(java.util.Arrays.asList(VIEWS).indexOf(view));
        }
        loadClientsTable();
        loadPolicies();
        loadModificationTargets();
        loadClients();
        packageKeys.load();
    }

    // ===================================== clients =====================================

    private final WText clientsMessage = message();
    private final WTable clientsTable = new WTable();
    private final eu.webtoolkit.jwt.WTimer clientsTimer = new eu.webtoolkit.jwt.WTimer();

    private com.delcyon.capo.integrity.IntegrityService integrityService()
    {
        return ((CapoServer) CapoApplication.getApplication()).getIntegrityService();
    }

    private WContainerWidget clientsTab()
    {
        WContainerWidget tab = new WContainerWidget();
        tab.setMargin(10, Side.Top);
        tab.addWidget(clientsMessage);
        tab.addWidget(new WText("Start tracking scans a client with its effective policy and makes that scan its baseline; tracked clients are then scanned every day "
                + "and compared with it. A client's own Integrity tab shows its changes.", TextFormat.Plain));
        clientsTable.addStyleClass("table table-condensed");
        clientsTable.setHeaderCount(1);
        clientsTable.setMargin(10, Side.Top);
        tab.addWidget(clientsTable);
        clientsTimer.setInterval(java.time.Duration.ofSeconds(3));
        clientsTimer.timeout().addListener(this, this::loadClientsTable);
        return tab;
    }

    private void loadClientsTable()
    {
        try
        {
            com.delcyon.capo.integrity.IntegrityService integrity = integrityService();
            clientsTable.clear();
            String[] headers = { "Client", "Tags", "Tracked", "Baseline", "Last scan", "Now", "" };
            for (int column = 0; column < headers.length; column++)
            {
                clientsTable.getElementAt(0, column).addWidget(new WText(headers[column]));
            }
            boolean anyRunning = false;
            int row = 1;
            for (String clientID : ((com.delcyon.capo.server.CapoServer) com.delcyon.capo.CapoApplication.getApplication()).getReleaseService().visibleOnly(service().listClients()))
            {
                org.w3c.dom.Element tracking = integrity.getTracking(clientID);
                com.delcyon.capo.integrity.IntegrityService.Progress progress = integrity.getProgress(clientID);
                boolean running = progress != null && progress.running;
                anyRunning |= running;
                boolean tracked = "true".equals(tracking.getAttribute("tracked"));
                clientsTable.getElementAt(row, 0).addWidget(new WText(nameOf(clientID), TextFormat.Plain));
                clientsTable.getElementAt(row, 1).addWidget(new WText(String.join(", ", service().getTags(clientID)), TextFormat.Plain));
                clientsTable.getElementAt(row, 2).addWidget(new WText(tracked ? "yes" : "no", TextFormat.Plain));
                clientsTable.getElementAt(row, 3).addWidget(new WText(tracking.getAttribute("baseline"), TextFormat.Plain));
                clientsTable.getElementAt(row, 4).addWidget(new WText(tracking.getAttribute("lastScan").isEmpty() ? "" : tracking.getAttribute("lastScan") + " - " + tracking.getAttribute("lastResult"), TextFormat.Plain));
                String now = "";
                if (running)
                {
                    now = progress.getPercent() + "% " + progress.stage + (progress.stage.equals("scanning") && progress.rule.isEmpty() == false ? " " + progress.rule + " (" + progress.ruleIndex + "/" + progress.ruleCount + ")" : "");
                    long remaining = progress.getRemaining();
                    now += remaining >= 0 ? ", ~" + (remaining / 1000) + " s left" : "";
                }
                else if (progress != null && progress.failed)
                {
                    now = "last scan failed: " + progress.message;
                }
                clientsTable.getElementAt(row, 5).addWidget(new WText(now, TextFormat.Plain));
                if (running == false)
                {
                    WPushButton action = new WPushButton(tracked ? "Scan now" : "Start tracking");
                    action.clicked().addListener(this, () -> startOrScan(clientID, tracked));
                    clientsTable.getElementAt(row, 6).addWidget(action);
                }
                row++;
            }
            if (anyRunning && clientsTimer.isActive() == false)
            {
                clientsTimer.start();
            }
            else if (anyRunning == false && clientsTimer.isActive())
            {
                clientsTimer.stop();
            }
        }
        catch (Exception exception)
        {
            clientsTimer.stop();
            fail(clientsMessage, "Couldn't load the clients", exception);
        }
    }

    private void startOrScan(String clientID, boolean tracked)
    {
        try
        {
            if (tracked)
            {
                integrityService().scanNow(clientID);
                clientsMessage.setText("Scanning " + nameOf(clientID) + ".");
            }
            else
            {
                integrityService().startTracking(clientID);
                clientsMessage.setText("Bringing " + nameOf(clientID) + " in: scanning it now for its baseline.");
            }
        }
        catch (Exception exception)
        {
            fail(clientsMessage, "Couldn't", exception);
        }
        loadClientsTable();
    }

    // ===================================== policies =====================================

    private WContainerWidget policiesTab()
    {
        WContainerWidget tab = new WContainerWidget();
        tab.setMargin(10, Side.Top);
        tab.addWidget(policiesMessage);
        tab.addWidget(new WText("Base policies: complete rule sets. Tags and clients change them with modifications rather than copies.", TextFormat.Plain));
        policiesTable.addStyleClass("table table-condensed");
        policiesTable.setHeaderCount(1);
        tab.addWidget(policiesTable);

        WContainerWidget defaultBar = new WContainerWidget();
        defaultBar.addWidget(new WText("Default base policy (for clients whose tags and own modification don't name one): "));
        defaultBar.addWidget(defaultPolicy);
        WPushButton saveDefault = new WPushButton("Save");
        saveDefault.setMargin(5, Side.Left);
        saveDefault.clicked().addListener(this, this::saveDefault);
        defaultBar.addWidget(saveDefault);
        tab.addWidget(defaultBar);

        WContainerWidget newBar = new WContainerWidget();
        newBar.setMargin(5, Side.Top);
        newBar.addWidget(new WText("New base policy "));
        newBar.addWidget(newPolicyName);
        newBar.addWidget(new WText(" copied from "));
        newBar.addWidget(copyFrom);
        WPushButton newButton = new WPushButton("Start it");
        newButton.setMargin(5, Side.Left);
        newButton.clicked().addListener(this, this::newPolicy);
        newBar.addWidget(newButton);
        tab.addWidget(newBar);

        policyHeading.setInline(false);
        policyHeading.setMargin(10, Side.Top);
        policyHeading.setAttributeValue("style", "font-weight: bold;");
        tab.addWidget(policyHeading);
        policyEditor.onSave(this::savePolicy);
        tab.addWidget(policyEditor);
        deletePolicy.setMargin(5, Side.Top);
        deletePolicy.clicked().addListener(this, this::deletePolicy);
        tab.addWidget(deletePolicy);
        policyEditor.setHidden(true);
        deletePolicy.setHidden(true);
        return tab;
    }

    private void loadPolicies()
    {
        try
        {
            IntegrityPolicyService service = service();
            List<String> policies = service.listPolicies();
            String defaultName = service.getDefaultPolicy();
            policiesTable.clear();
            String[] headers = { "Policy", "Description", "Rules", "" };
            for (int column = 0; column < headers.length; column++)
            {
                policiesTable.getElementAt(0, column).addWidget(new WText(headers[column]));
            }
            defaultPolicy.clear();
            copyFrom.clear();
            int row = 1;
            for (String name : policies)
            {
                defaultPolicy.addItem(name);
                copyFrom.addItem(name);
                try
                {
                    IntegrityPolicy policy = service.getPolicy(name);
                    policiesTable.getElementAt(row, 0).addWidget(new WText(name + (name.equals(defaultName) ? " (default)" : ""), TextFormat.Plain));
                    policiesTable.getElementAt(row, 1).addWidget(new WText(policy.getDescription(), TextFormat.Plain));
                    policiesTable.getElementAt(row, 2).addWidget(new WText(policy.getRules().size() + "", TextFormat.Plain));
                }
                catch (IllegalArgumentException illegalArgumentException)
                {
                    policiesTable.getElementAt(row, 0).addWidget(new WText(name, TextFormat.Plain));
                    policiesTable.getElementAt(row, 1).addWidget(new WText("doesn't read: " + illegalArgumentException.getMessage(), TextFormat.Plain));
                }
                WPushButton edit = new WPushButton("Edit");
                edit.clicked().addListener(this, () -> editPolicy(name));
                policiesTable.getElementAt(row, 3).addWidget(edit);
                row++;
            }
            defaultPolicy.setCurrentIndex(Math.max(0, policies.indexOf(defaultName)));
        }
        catch (Exception exception)
        {
            fail(policiesMessage, "Couldn't load the policies", exception);
        }
    }

    private void editPolicy(String name)
    {
        try
        {
            show(policyHeading, policyEditor, "Policy " + name + " - Save checks it, and that every modification built on it still applies", service().getPolicyText(name));
            editingPolicy = name;
            deletePolicy.setHidden(false);
            policiesMessage.setText("");
        }
        catch (Exception exception)
        {
            fail(policiesMessage, "Couldn't open " + name, exception);
        }
    }

    private void newPolicy()
    {
        try
        {
            String name = newPolicyName.getText().trim();
            if (name.matches("[A-Za-z0-9._-]+") == false)
            {
                policiesMessage.setText("A policy's name is letters, digits, '.', '-' and '_'");
                return;
            }
            String text = service().getPolicyText(copyFrom.getCurrentText().toString()).replaceFirst("(<policy[^>]*\\sname=\")[^\"]*\"", "$1" + name + "\"");
            show(policyHeading, policyEditor, "New policy " + name + " - not saved yet", text);
            editingPolicy = null;
            deletePolicy.setHidden(true);
            policiesMessage.setText("");
        }
        catch (Exception exception)
        {
            fail(policiesMessage, "Couldn't start the policy", exception);
        }
    }

    private void savePolicy(String text)
    {
        try
        {
            String name = service().savePolicy(text);
            policiesMessage.setText("Saved policy " + name + ".");
            policyEditor.setStatus("Saved policy " + name + ".", false);
            editingPolicy = name;
            deletePolicy.setHidden(false);
            policyHeading.setText("Policy " + name);
            loadPolicies();
        }
        catch (Exception exception)
        {
            fail(policiesMessage, "Not saved", exception);
            policyEditor.setStatus(policiesMessage.getText().toString(), true);
        }
    }

    private void deletePolicy()
    {
        try
        {
            service().deletePolicy(editingPolicy);
            policiesMessage.setText("Deleted policy " + editingPolicy + ".");
            policyEditor.setHidden(true);
            deletePolicy.setHidden(true);
            policyHeading.setText("");
            loadPolicies();
        }
        catch (Exception exception)
        {
            fail(policiesMessage, "Not deleted", exception);
        }
    }

    private void saveDefault()
    {
        try
        {
            service().setDefaultPolicy(defaultPolicy.getCurrentText().toString());
            choosingDefaultPolicy = false;
            policiesMessage.setText("The default base policy is " + defaultPolicy.getCurrentText() + ".");
            loadPolicies();
        }
        catch (Exception exception)
        {
            fail(policiesMessage, "Not saved", exception);
        }
    }

    // ===================================== modifications =====================================

    private WContainerWidget modificationsTab()
    {
        WContainerWidget tab = new WContainerWidget();
        tab.setMargin(10, Side.Top);
        tab.addWidget(modificationsMessage);
        tab.addWidget(new WText("A tag's modification applies to every client with that tag (tags in name order), then a client's own; "
                + "a client's tags are set on its Release tab.", TextFormat.Plain));
        WContainerWidget pickBar = new WContainerWidget();
        pickBar.setMargin(5, Side.Top);
        pickBar.addWidget(new WText("Modification for "));
        pickBar.addWidget(modificationTarget);
        WPushButton open = new WPushButton("Open");
        open.setMargin(5, Side.Left);
        open.clicked().addListener(this, () -> {
            int index = modificationTarget.getCurrentIndex();
            openModification(index >= 0 && index < modificationChoices.size() ? modificationChoices.get(index) : "");
        });
        pickBar.addWidget(open);
        pickBar.addWidget(new WText("  or a new tag "));
        pickBar.addWidget(newTag);
        WPushButton openTag = new WPushButton("Open");
        openTag.setMargin(5, Side.Left);
        openTag.clicked().addListener(this, () -> openModification("tag " + newTag.getText().trim()));
        pickBar.addWidget(openTag);
        tab.addWidget(pickBar);
        modificationHeading.setInline(false);
        modificationHeading.setMargin(10, Side.Top);
        modificationHeading.setAttributeValue("style", "font-weight: bold;");
        tab.addWidget(modificationHeading);
        modificationEditor.onSave(this::saveModification);
        modificationEditor.setHidden(true);
        tab.addWidget(modificationEditor);
        return tab;
    }

    private void loadModificationTargets()
    {
        try
        {
            IntegrityPolicyService service = service();
            modificationTarget.clear();
            modificationChoices.clear();
            for (Target target : Target.values())
            {
                TreeSet<String> names = new TreeSet<String>(target == Target.tag ? service.listTags() : ((com.delcyon.capo.server.CapoServer) com.delcyon.capo.CapoApplication.getApplication()).getReleaseService().visibleOnly(service.listClients()));
                List<String> existing = service.listModifications(target);
                names.addAll(existing);
                for (String name : names)
                {
                    modificationChoices.add(target + " " + name);
                    modificationTarget.addItem(target + " " + (target == Target.client ? nameOf(name) : name) + (existing.contains(name) ? " *" : ""));
                }
            }
        }
        catch (Exception exception)
        {
            fail(modificationsMessage, "Couldn't load the tags and clients", exception);
        }
    }

    /** "tag judici-web" or "client capo.client.3" (a trailing " *" marks one that has a modification) */
    private void openModification(String choice)
    {
        try
        {
            String[] parts = choice.replace(" *", "").trim().split(" ", 2);
            if (parts.length < 2 || parts[1].isBlank())
            {
                modificationsMessage.setText("Pick a tag or client, or type a tag");
                return;
            }
            editingTarget = Target.valueOf(parts[0]);
            editingName = parts[1].trim();
            String text = service().getModificationText(editingTarget, editingName);
            String heading = editingTarget + " " + (editingTarget == Target.client ? nameOf(editingName) : editingName) + "'s modification - Save checks it against its base; save it empty to remove it";
            if (editingTarget == Target.client)
            {
                heading += " (tags: " + String.join(", ", service().getTags(editingName)) + ")";
            }
            show(modificationHeading, modificationEditor, heading, text.isBlank() ? MODIFICATION_TEMPLATE : text);
            modificationsMessage.setText(text.isBlank() ? "None yet - this is a template." : "");
        }
        catch (Exception exception)
        {
            fail(modificationsMessage, "Couldn't open it", exception);
        }
    }

    private void saveModification(String text)
    {
        try
        {
            //the untouched template is no modification at all
            String saved = text.replaceAll("(?s)<!--.*?-->", "").replaceAll("\\s", "").equals("<modification></modification>") ? "" : text;
            service().saveModification(editingTarget, editingName, saved);
            modificationsMessage.setText(saved.isEmpty() ? "No modification for " + editingTarget + " " + editingName + "." : "Saved " + editingTarget + " " + editingName + "'s modification.");
            modificationEditor.setStatus(modificationsMessage.getText().toString(), false);
            loadModificationTargets();
        }
        catch (Exception exception)
        {
            fail(modificationsMessage, "Not saved", exception);
            modificationEditor.setStatus(modificationsMessage.getText().toString(), true);
        }
    }

    // ===================================== effective =====================================

    private WContainerWidget effectiveTab()
    {
        WContainerWidget tab = new WContainerWidget();
        tab.setMargin(10, Side.Top);
        tab.addWidget(effectiveMessage);
        WContainerWidget pickBar = new WContainerWidget();
        pickBar.addWidget(new WText("Client "));
        pickBar.addWidget(effectiveClient);
        WPushButton show = new WPushButton("Show");
        show.setMargin(5, Side.Left);
        show.clicked().addListener(this, this::showEffective);
        pickBar.addWidget(show);
        tab.addWidget(pickBar);

        WContainerWidget testBar = new WContainerWidget();
        testBar.setMargin(5, Side.Top);
        testBar.addWidget(new WText("What does it do with "));
        testPath.setWidth(new WLength(400));
        testPath.enterPressed().addListener(this, this::testPath);
        testBar.addWidget(testPath);
        testBar.addWidget(testDirectory);
        WPushButton test = new WPushButton("Check");
        test.setMargin(5, Side.Left);
        test.clicked().addListener(this, this::testPath);
        testBar.addWidget(test);
        tab.addWidget(testBar);
        testResult.setInline(false);
        testResult.setMargin(5, Side.Top);
        tab.addWidget(testResult);

        effectiveNotes.setMargin(10, Side.Top);
        tab.addWidget(effectiveNotes);
        effectiveXML.setInline(false);
        effectiveXML.setAttributeValue("style", "white-space: pre; font-family: monospace; overflow: auto; max-height: 600px; border: 1px solid #ddd; padding: 5px; margin-top: 5px;");
        tab.addWidget(effectiveXML);
        return tab;
    }

    private void loadClients()
    {
        try
        {
            effectiveClient.setClients(((com.delcyon.capo.server.CapoServer) com.delcyon.capo.CapoApplication.getApplication()).getReleaseService().visibleOnly(service().listClients()));
        }
        catch (Exception exception)
        {
            fail(effectiveMessage, "Couldn't load the clients", exception);
        }
    }

    private void showEffective()
    {
        effectiveNotes.clear();
        effectiveXML.setText("");
        try
        {
            String clientID = effectiveClient.getClientID();
            IntegrityPolicy policy = service().getEffectivePolicy(clientID);
            effectiveMessage.setText(nameOf(clientID) + " (tags: " + String.join(", ", service().getTags(clientID)) + ")");
            for (String note : policy.getNotes())
            {
                WText noteText = new WText(note, TextFormat.Plain);
                noteText.setInline(false);
                if (note.startsWith("CONFLICT"))
                {
                    noteText.setAttributeValue("style", "color: #a94442; font-weight: bold;");
                }
                effectiveNotes.addWidget(noteText);
            }
            ByteArrayOutputStream xml = new ByteArrayOutputStream();
            XPath.dumpNode(service().getEffectivePolicyDocument(clientID), xml);
            effectiveXML.setText(xml.toString("UTF-8"));
        }
        catch (Exception exception)
        {
            fail(effectiveMessage, "Couldn't work out the effective policy", exception);
        }
    }

    private void testPath()
    {
        try
        {
            String path = testPath.getText().trim();
            if (path.startsWith("/") == false)
            {
                testResult.setText("Give an absolute path");
                return;
            }
            Decision decision = service().getEffectivePolicy(effectiveClient.getClientID()).decide(path, testDirectory.isChecked());
            testResult.setText(path + ": " + decision + (testDirectory.isChecked() ? (decision.descend ? "; a scan goes into it" : "; a scan doesn't go into it") : ""));
        }
        catch (Exception exception)
        {
            testResult.setText("Couldn't check it: " + exception.getMessage());
        }
    }

    // ===================================== widgets =====================================

    private WText message()
    {
        WText message = new WText("", TextFormat.Plain);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-bottom: 10px; white-space: pre-wrap;");
        return message;
    }

    private void show(WText heading, WSchemaEditor editor, String headingText, String text)
    {
        heading.setText(headingText);
        editor.setHidden(false);
        editor.setText(text);
    }

    private void fail(WText message, String what, Exception exception)
    {
        if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false)
        {
            CapoApplication.logger.log(Level.WARNING, what, exception);
        }
        message.setText(what + ": " + exception.getMessage());
    }

    /** the editor for policies and modifications, laid out and checked by the integrity policy schema */
    private WSchemaEditor schemaEditor()
    {
        try
        {
            IntegrityPolicyService policyService = ((CapoServer) CapoApplication.getApplication()).getIntegrityPolicyService();
            WSchemaEditor editor = new WSchemaEditor(policyService.getSchema());
            //a modification's base is one of the base policies
            editor.addSuggestions("modification", "base", () -> {
                try
                {
                    return policyService.listPolicies();
                }
                catch (Exception exception)
                {
                    return java.util.List.of();
                }
            });
            return editor;
        }
        catch (Exception exception)
        {
            throw new IllegalStateException("Couldn't load the integrity policy schema: " + exception.getMessage(), exception);
        }
    }
}
