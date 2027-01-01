package com.delcyon.capo.webapp.widgets;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.configuration.ConfigurationService.Rule;
import com.delcyon.capo.configuration.ConfigurationService.Status;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.util.diff.Diff;
import com.delcyon.capo.util.diff.InputStreamTokenizer.TokenList;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * Copy rules and their files on clients: one client's rules (its Configuration tab), or every rule on every client it
 * applies to (the configuration node). Each row is a rule on a client - its status checked by reading the client's
 * copy now - and selecting one shows the difference, the values filled in, and Push / Take into the library.
 */
public class WConfigurationPanel extends WContainerWidget implements ClientNames, QuietRefresh, HeadedTables, NavLinks, Located
{
    /**
     * Rules, library files or tags changed: the rules read again, keeping what's been found and ticked - except for the
     * files whose library copy changed, which are checked again (on one client's page) or shown as not checked.
     * Nothing's reloaded under a check or push that's running; it catches up with the next change.
     */
    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        boolean clientsChanged = clientID == null ? changes.touches("/clients") : changes.touchesClient(clientID);
        if ((changes.touches("/configuration") == false && clientsChanged == false) || busy.isBusy() || isVisible() == false)
        {
            return;
        }
        loadRules();
        List<Pair> stale = new ArrayList<Pair>();
        for (Pair pair : pairs)
        {
            if (pair.status != null && (pair.rule.isImported() ? changes.touches(pair.rule.imported.replaceFirst("^repo:", "")) : changes.touches("/configuration/library/" + pair.rule.file)))
            {
                pair.status = null;
                stale.add(pair);
            }
        }
        if (stale.isEmpty() == false)
        {
            showTable();
            if (clientID != null)
            {
                check(stale, "");
            }
        }
    }

    /** a rule on a client, and what was found there */
    private static class Pair
    {
        final Rule rule;
        final String clientID;
        /** the variants for its path this rule wins over (or ties with) on the client */
        final ConfigurationService.Applied applied;
        Status status;

        Pair(ConfigurationService.Applied applied, String clientID)
        {
            this.rule = applied.rule;
            this.applied = applied;
            this.clientID = clientID;
        }

        String key()
        {
            return rule.name + "@" + clientID;
        }
    }

    /** null: every client */
    private String clientID;
    private final List<Pair> pairs = new ArrayList<Pair>();
    private final Set<String> checked = new LinkedHashSet<String>();
    private String selected;
    private final WText title = new WText("", TextFormat.Plain);
    private final WText introduction = new WText("", TextFormat.Plain);
    private final WText message = new WText("", TextFormat.Plain);
    private final WPushButton checkAll = new WPushButton("Check");
    private final WPushButton pushChecked = new WPushButton("Push checked (0)");
    private final WTable table = headed();
    private final WContainerWidget detail = new WContainerWidget();
    /** the library file shown as kept, its @@NAME@@ placeholders, rather than filled in */
    private boolean showPlaceholders;
    /** the pair whose library file is being edited (its key), the working copy, and whether it's edited as text */
    private String editing;
    private byte[] working;
    private boolean editAsText;
    private WCodeArea textEditor;
    private final WContainerWidget values = new WContainerWidget();
    private final BusyButtons busy = new BusyButtons(this::notice);
    private final WPushButton newRule = new WPushButton("New rule\u2026");
    private final WContainerWidget ruleForm = new WContainerWidget();
    /** show only these (none ticked: all) */
    private final WCheckBox showNotInPlace = new WCheckBox("Not in place");
    private final WCheckBox showChangedOnClient = new WCheckBox("Changed on the client");
    private final WCheckBox showHeld = new WCheckBox("Held");
    private final WCheckBox showAutomatic = new WCheckBox("Updated automatically");
    private final WCheckBox showImported = new WCheckBox("Imported (this client only)");
    /** the default update mode (on the every-client view) */
    private final WContainerWidget defaultMode = new WContainerWidget();
    /** Files (managed files, as before), Packages and Policies */
    private final eu.webtoolkit.jwt.WTabWidget kindTabs = new eu.webtoolkit.jwt.WTabWidget();
    private final WContainerWidget filesTab = new WContainerWidget();
    private final WConfigurationPackages packagesView = new WConfigurationPackages();
    private final WConfigurationServices servicesView = new WConfigurationServices();
    private final WConfigurationSelinux selinuxView = new WConfigurationSelinux();
    /** files no policy manages any more, under the files */
    private final WConfigurationLeftBehind leftBehind = new WConfigurationLeftBehind();
    private final WConfigurationPolicies policiesView = new WConfigurationPolicies();

    public WConfigurationPanel()
    {
        setMargin(10);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 17px; font-weight: bold;");
        addWidget(title);
        introduction.setInline(false);
        addWidget(introduction);
        WContainerWidget bar = new WContainerWidget();
        bar.setMargin(8, Side.Top);
        checkAll.setToolTip("Read each file from its client now and compare it with the library's, filled in for that client");
        checkAll.clicked().addListener(this, this::checkAll);
        pushChecked.addStyleClass("btn-primary");
        pushChecked.setMargin(6, Side.Left);
        pushChecked.setDisabled(true);
        pushChecked.setToolTip("Write the library's version (filled in) to each checked client, with the rule's owner, group and mode, and approve it in its integrity baseline");
        pushChecked.clicked().addListener(this, this::pushChecked);
        newRule.setMargin(6, Side.Left);
        newRule.setToolTip("Copy a library file to a path on clients");
        newRule.clicked().addListener(this, this::showRuleForm);
        bar.addWidget(checkAll);
        bar.addWidget(pushChecked);
        bar.addWidget(newRule);
        filesTab.addWidget(bar);
        WContainerWidget filters = new WContainerWidget();
        filters.setMargin(6, Side.Top);
        filters.addWidget(new WText("Show only: ", TextFormat.Plain));
        for (WCheckBox filter : List.of(showNotInPlace, showChangedOnClient, showHeld, showAutomatic, showImported))
        {
            filter.setMargin(12, Side.Right);
            filter.checked().addListener(this, this::showTable);
            filter.unChecked().addListener(this, this::showTable);
            filters.addWidget(filter);
        }
        defaultMode.setMargin(6, Side.Top);
        filesTab.addWidget(defaultMode);
        ruleForm.setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 8px 12px; margin: 6px 0;");
        ruleForm.setHidden(true);
        filesTab.addWidget(ruleForm);
        message.setInline(false);
        filesTab.addWidget(message);
        //the filter sits on the table it filters
        filesTab.addWidget(filters);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: 420px; overflow: auto; border: 1px solid #ddd; margin-top: 6px;");
        table.setAttributeValue("style", "border-collapse: collapse; width: 100%; font-size: 13px;");
        tableBox.addWidget(table);
        filesTab.addWidget(tableBox);
        filesTab.addWidget(leftBehind);
        detail.setAttributeValue("style", "margin-top: 10px;");
        filesTab.addWidget(detail);
        values.setAttributeValue("style", "margin-top: 14px;");
        filesTab.addWidget(values);
        //a shared policy is edited on the configuration node, not from one client
        policiesView.setOpenShared(name -> {
            ((com.delcyon.capo.webapp.servlets.CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).openInTree("repo:/configuration");
            showPolicy(name);
        });
        //the files, the packages, the policies
        kindTabs.addStyleClass("capo-subtabs");
        kindTabs.addTab(filesTab, "Files", eu.webtoolkit.jwt.ContentLoading.Eager);
        kindTabs.addTab(packagesView, "Packages", eu.webtoolkit.jwt.ContentLoading.Eager);
        kindTabs.addTab(servicesView, "Services", eu.webtoolkit.jwt.ContentLoading.Eager);
        kindTabs.addTab(selinuxView, "SELinux", eu.webtoolkit.jwt.ContentLoading.Eager);
        kindTabs.addTab(policiesView, "Policies", eu.webtoolkit.jwt.ContentLoading.Eager);
        kindTabs.currentChanged().addListener(this, (Integer index) -> {
            reportLocation();
            if (index == 1)
            {
                packagesView.load();
            }
            else if (index == 2)
            {
                servicesView.load();
            }
            else if (index == 3)
            {
                selinuxView.load();
            }
            else if (index == 4)
            {
                policiesView.load();
            }
        });
        addWidget(kindTabs);
    }

    /** one client's rules; null for every rule on every client */
    public void setClient(String clientID)
    {
        if (java.util.Objects.equals(clientID, this.clientID) == false)
        {
            pairs.clear();
            checked.clear();
            selected = null;
            detail.clear();
            message.setText("");
        }
        this.clientID = clientID;
        packagesView.setClient(clientID);
        servicesView.setClient(clientID);
        selinuxView.setClient(clientID);
        leftBehind.setClient(clientID);
        policiesView.setClient(clientID);
    }

    /** the Policies view, with this policy open (on the configuration node: the policy editor) */
    public void showPolicy(String name)
    {
        kindTabs.setCurrentIndex(4);
        policiesView.select(name);
    }

    private ConfigurationService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getConfigurationService();
    }

    /** the address's item for a file: its path (on every client's view, and which client) */
    private String item(Pair pair)
    {
        return clientID == null ? pair.rule.path + " on " + pair.clientID : pair.rule.path;
    }

    private static final String[] VIEWS = { "Files", "Packages", "Services", "SELinux", "Policies" };

    @Override
    public void reportLocation()
    {
        located("view", VIEWS[Math.max(0, kindTabs.getCurrentIndex())]);
        if (kindTabs.getCurrentIndex() == 0 && selected != null)
        {
            pairs.stream().filter(pair -> pair.key().equals(selected)).findFirst().ifPresent(pair -> located("item", item(pair)));
        }
        else if (kindTabs.getCurrentIndex() == 4)
        {
            policiesView.reportLocation();
        }
    }

    public void load()
    {
        //the address can ask for a view and a file or policy (?tab=Configuration&view=Policies&item=tag-el6)
        String view = requested("Configuration", "view");
        if (view != null && java.util.Arrays.asList(VIEWS).contains(view))
        {
            kindTabs.setCurrentIndex(java.util.Arrays.asList(VIEWS).indexOf(view));
        }
        loadRules();
        if (kindTabs.getCurrentIndex() == 0)
        {
            String item = requested("Configuration", "item");
            if (item != null)
            {
                pairs.stream().filter(pair -> item(pair).equals(item)).findFirst().ifPresent(pair -> {
                    selected = pair.key();
                    showTable();
                    showDetail();
                });
            }
        }
        if (kindTabs.getCurrentIndex() == 1)
        {
            packagesView.load();
        }
        else if (kindTabs.getCurrentIndex() == 2)
        {
            servicesView.load();
        }
        else if (kindTabs.getCurrentIndex() == 3)
        {
            selinuxView.load();
        }
        else if (kindTabs.getCurrentIndex() == 4)
        {
            policiesView.load();
        }
        //one client's few files: check the ones not checked yet straight away (all of them the first time)
        List<Pair> notChecked = pairs.stream().filter(pair -> pair.status == null).toList();
        if (clientID != null && notChecked.isEmpty() == false && busy.isBusy() == false)
        {
            check(new ArrayList<Pair>(notChecked), "");
        }
    }

    /** the rules (and, for every client, the clients they apply to) as they are now, keeping what's been found */
    private void loadRules()
    {
        title.setText(clientID == null ? "Configuration" : "Configuration of " + nameOf(clientID));
        introduction.setText(clientID == null
                ? "What configuration policies put on every client: files (copy rules: a library file for every client, a tag or some clients, and files imported from a client, for it alone), packages, services and SELinux. A client gets everything from every policy it's in; where two disagree, the one aimed more closely at it wins, then the higher priority. Policies and values are in configuration.xml (its Edit tab); the files are under library. From a client's Files tab: Import (this client only) or Add to library (a tag, everyone)."
                : "What " + nameOf(clientID) + "'s configuration policies put on it: files (copy rules from the library, and the files imported from it - its own policy, ahead of any other), packages, services (whether each is enabled) and SELinux (its mode, booleans and modules from the library). From the Files tab: Import (this client only) or Add to library (a tag, everyone). Each has an update mode; Hold leaves a file alone here, as a local override.");
        showDefaultMode();
        Map<String, Status> known = new java.util.HashMap<String, Status>();
        for (Pair pair : pairs)
        {
            known.put(pair.key(), pair.status);
        }
        pairs.clear();
        try
        {
            //each client gets one rule a path: the one aimed most closely at it
            List<String> clients = clientID != null ? List.of(clientID) : ((CapoServer) CapoApplication.getApplication()).getReleaseService().listVisibleClients();
            for (String client : clients)
            {
                for (ConfigurationService.Applied applied : service().appliedFor(client))
                {
                    pairs.add(new Pair(applied, client));
                }
            }
            //a path's variants together
            pairs.sort(java.util.Comparator.comparing((Pair pair) -> pair.rule.path).thenComparing(pair -> pair.rule.name).thenComparing(pair -> pair.clientID));
        }
        catch (Exception exception)
        {
            fail("Couldn't read the rules", exception);
        }
        try
        {
            //what was found stays; its mode and hold are as they are now
            Map<String, ConfigurationService.Hold> holds = service().activeHolds();
            for (Pair pair : pairs)
            {
                pair.status = known.get(pair.key());
                if (pair.status != null)
                {
                    pair.status.update = service().updateFor(pair.rule);
                    pair.status.hold = holds.get(pair.clientID + "|" + pair.rule.path);
                }
            }
        }
        catch (Exception exception)
        {
            fail("Couldn't read the update modes and holds", exception);
        }
        checked.retainAll(pairs.stream().map(Pair::key).toList());
        showTable();
        leftBehind.load();
        showValues();
    }

    // ===================================== a new rule =====================================

    /** whom the new rule's for (made with the form) */
    private WAudienceChooser forWhomChooser;

    private void showRuleForm()
    {
        ruleForm.clear();
        ruleForm.setHidden(false);
        WText heading = new WText("New copy rule", TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold;");
        ruleForm.addWidget(heading);
        eu.webtoolkit.jwt.WLineEdit name = new eu.webtoolkit.jwt.WLineEdit();
        eu.webtoolkit.jwt.WComboBox file = new eu.webtoolkit.jwt.WComboBox();
        eu.webtoolkit.jwt.WLineEdit path = new eu.webtoolkit.jwt.WLineEdit();
        eu.webtoolkit.jwt.WLineEdit owner = new eu.webtoolkit.jwt.WLineEdit();
        eu.webtoolkit.jwt.WLineEdit group = new eu.webtoolkit.jwt.WLineEdit();
        eu.webtoolkit.jwt.WLineEdit mode = new eu.webtoolkit.jwt.WLineEdit();
        name.setPlaceholderText("sshd-config");
        path.setPlaceholderText("/etc/ssh/sshd_config");
        path.setWidth(new eu.webtoolkit.jwt.WLength(320));
        owner.setPlaceholderText("keep");
        group.setPlaceholderText("keep");
        mode.setPlaceholderText("keep");
        owner.setWidth(new eu.webtoolkit.jwt.WLength(100));
        group.setWidth(new eu.webtoolkit.jwt.WLength(100));
        mode.setWidth(new eu.webtoolkit.jwt.WLength(70));
        try
        {
            List<String> library = service().listLibrary();
            for (String entry : library)
            {
                file.addItem(entry);
            }
            if (library.isEmpty())
            {
                ruleForm.addWidget(line("The library is empty: add a file from a client's Files tab (Add to library) first.", "color: #a94442;"));
                return;
            }
            com.delcyon.capo.server.ReleaseService releases = ((CapoServer) CapoApplication.getApplication()).getReleaseService();
            //this client first (on its page), then the others
            List<String> clients = new ArrayList<String>(releases.listVisibleClients());
            if (clientID != null)
            {
                clients.remove(clientID);
                clients.add(0, clientID);
            }
            forWhomChooser = new WAudienceChooser(clients, releases.listTags(), clientID == null ? List.of() : releases.getOSTags(clientID));
        }
        catch (Exception exception)
        {
            fail("Couldn't list the library", exception);
            return;
        }
        //a path for the file: where it came from, when it's named after one
        file.changed().addListener(this, () -> {
            if (path.getText().isEmpty() && file.getCurrentText().toString().contains("/"))
            {
                path.setText("/" + file.getCurrentText());
            }
        });
        ruleForm.addWidget(formRow("Name ", name));
        ruleForm.addWidget(formRow("Library file ", file));
        ruleForm.addWidget(formRow("To path ", path));
        WContainerWidget ownership = formRow("Owner ", owner);
        ownership.addWidget(new WText(" group ", TextFormat.Plain));
        ownership.addWidget(group);
        ownership.addWidget(new WText(" mode ", TextFormat.Plain));
        ownership.addWidget(mode);
        ruleForm.addWidget(ownership);
        WAudienceChooser forWhom = forWhomChooser;
        ruleForm.addWidget(formRow("For ", forWhom));
        WPushButton save = new WPushButton("Save rule");
        save.addStyleClass("btn-primary");
        WPushButton cancel = new WPushButton("Cancel");
        cancel.setMargin(6, Side.Left);
        cancel.clicked().addListener(this, () -> ruleForm.setHidden(true));
        save.clicked().addListener(this, () -> {
            Rule rule = new Rule();
            rule.name = name.getText().trim();
            rule.file = file.getCurrentText().toString();
            rule.path = path.getText().trim();
            rule.owner = owner.getText().trim();
            rule.group = group.getText().trim();
            rule.mode = mode.getText().trim();
            try
            {
                forWhom.applyTo(rule);
                service().saveRule(rule);
                ruleForm.setHidden(true);
                loadRules();
                //what it was before doesn't hold for what it is now
                List<Pair> changed = new ArrayList<Pair>();
                for (Pair pair : pairs)
                {
                    if (pair.rule.name.equals(rule.name))
                    {
                        pair.status = null;
                        changed.add(pair);
                    }
                }
                selected = changed.isEmpty() ? selected : changed.get(0).key();
                showTable();
                showDetail();
                check(changed, "Saved copy rule " + rule.name + ": " + rule.file + " to " + rule.path + " for " + named(rule.appliesTo()) + ". ");
            }
            catch (Exception exception)
            {
                fail("Couldn't save the rule", exception);
            }
        });
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(8, Side.Top);
        buttons.addWidget(save);
        buttons.addWidget(cancel);
        ruleForm.addWidget(buttons);
    }

    private WContainerWidget formRow(String label, eu.webtoolkit.jwt.WWidget field)
    {
        WContainerWidget row = new WContainerWidget();
        row.setMargin(4, Side.Top);
        WText text = new WText(label, TextFormat.Plain);
        text.setAttributeValue("style", "display: inline-block; min-width: 90px;");
        row.addWidget(text);
        row.addWidget(field);
        return row;
    }

    // ===================================== checking and pushing =====================================

    private void checkAll()
    {
        check(new ArrayList<Pair>(pairs), "");
    }

    /** reads each pair's file from its client now; the message starts with before */
    private void check(List<Pair> toCheck, String before)
    {
        if (toCheck.isEmpty())
        {
            notice(before);
            return;
        }
        busy.run(checkAll, "Checking " + toCheck.size() + (toCheck.size() == 1 ? " file" : " files"), () -> {
            List<Status> statuses = new ArrayList<Status>();
            for (Pair pair : toCheck)
            {
                statuses.add(service().status(pair.clientID, pair.rule));
            }
            return statuses;
        }, (List<Status> statuses) -> {
            //onto the rows as they are now: they may have been read again (a reload) while it checked
            Map<String, Status> found = new java.util.HashMap<String, Status>();
            for (int index = 0; index < toCheck.size(); index++)
            {
                toCheck.get(index).status = statuses.get(index);
                found.put(toCheck.get(index).key(), statuses.get(index));
            }
            for (Pair pair : pairs)
            {
                if (found.containsKey(pair.key()))
                {
                    pair.status = found.get(pair.key());
                }
            }
            long notSame = statuses.stream().filter(status -> status.state != Status.State.same).count();
            message.setText(before + (notSame == 0 ? (statuses.size() == 1 ? "It's in place." : "Every file is in place.") : notSame + " of " + statuses.size() + " aren't in place."));
            message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: " + (notSame == 0 ? "#3c763d" : "#8a6d3b") + ";");
            showTable();
            showDetail();
        }, exception -> fail("Couldn't check", exception));
    }

    private void pushChecked()
    {
        List<Pair> toPush = new ArrayList<Pair>();
        for (Pair pair : pairs)
        {
            if (checked.contains(pair.key()))
            {
                toPush.add(pair);
            }
        }
        if (toPush.isEmpty())
        {
            return;
        }
        if (pushChecked.getText().toString().startsWith("Push"))
        {
            pushChecked.setText("Really write " + toPush.size() + (toPush.size() == 1 ? " file?" : " files?"));
            pushChecked.addStyleClass("btn-danger");
            return;
        }
        pushChecked.removeStyleClass("btn-danger");
        busy.run(pushChecked, "Pushing " + toPush.size(), () -> push(toPush), (List<String> results) -> {
            //what each is now, onto the rows as they are now (they may have been read again meanwhile)
            for (Pair pushed : toPush)
            {
                pairs.stream().filter(pair -> pair.key().equals(pushed.key())).forEach(pair -> pair.status = pushed.status);
            }
            checked.clear();
            message.setText(String.join("\n", results));
            message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; white-space: pre-wrap;");
            showTable();
            showDetail();
        }, exception -> fail("Couldn't push", exception));
    }

    /** pushes each, then checks it again; one line each */
    private List<String> push(List<Pair> toPush)
    {
        List<String> results = new ArrayList<String>();
        for (Pair pair : toPush)
        {
            try
            {
                results.add(service().push(pair.clientID, pair.rule));
            }
            catch (Exception exception)
            {
                results.add(pair.rule.name + " on " + nameOf(pair.clientID) + ": " + (exception instanceof SecurityException ? "refused - " : "not written - ") + exception.getMessage());
            }
            pair.status = service().status(pair.clientID, pair.rule);
        }
        return results;
    }

    // ===================================== showing =====================================

    private void showTable()
    {
        table.clear();
        String[] headers = clientID == null ? new String[] { "", "Path", "Client", "Rule", "Policy (for)", "Library file", "Owner, mode", "Updates", "Status" } : new String[] { "", "Path", "Rule", "Policy (for)", "Library file", "Owner, mode", "Updates", "Status" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; z-index: 1;");
        }
        if (pairs.isEmpty())
        {
            table.getElementAt(1, 1).addWidget(new WText(clientID == null ? "No copy rules yet." : "No copy rules apply to " + nameOf(clientID) + " yet.", TextFormat.Plain));
            table.getElementAt(1, 1).setAttributeValue("style", "padding: 6px 8px; color: #6c757d;");
        }
        int row = 1;
        for (Pair pair : pairs)
        {
            if (shown(pair) == false)
            {
                continue;
            }
            WCheckBox check = new WCheckBox();
            check.setChecked(checked.contains(pair.key()));
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (check.isChecked())
                {
                    checked.add(pair.key());
                }
                else
                {
                    checked.remove(pair.key());
                }
                updatePushButton();
            };
            check.checked().addListener(this, toggled);
            check.unChecked().addListener(this, toggled);
            List<String> texts = new ArrayList<String>();
            texts.add(pair.rule.path);
            if (clientID == null)
            {
                texts.add(nameOf(pair.clientID));
            }
            texts.add(pair.rule.isImported() ? "imported" : named(pair.rule.name));
            texts.add(named(pair.rule.policy) + " (" + named(pair.rule.appliesTo()) + ")" + (pair.applied.tied.isEmpty() ? "" : " \u26a0 ties with " + pair.applied.tied.get(0).name + " in " + pair.applied.tied.get(0).policy + " - same priority"));
            texts.add(pair.rule.isImported() ? "its own copy" : named(pair.rule.file));
            texts.add(pair.rule.ownership().isEmpty() ? "as it is" : pair.rule.ownership());
            texts.add(updateText(pair.rule));
            texts.add(pair.status == null ? "not checked" : pair.status.describe() + (pair.status.state == Status.State.details ? " (" + String.join(", ", pair.status.differences) + ")" : ""));
            boolean isSelected = pair.key().equals(selected);
            String background = isSelected ? "#d9edf7" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            table.getElementAt(row, 0).addWidget(check);
            table.getElementAt(row, 0).setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + background + ";");
            for (int column = 0; column < texts.size(); column++)
            {
                WText text = new WText(texts.get(column), TextFormat.Plain);
                boolean statusColumn = column == texts.size() - 1;
                table.getElementAt(row, column + 1).addWidget(text);
                table.getElementAt(row, column + 1).setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee; cursor: pointer; white-space: nowrap; background: " + background + ";" + (statusColumn ? " font-weight: bold; color: " + color(pair.status) + ";" : ""));
                table.getElementAt(row, column + 1).clicked().addListener(this, () -> {
                    selected = pair.key();
                    showTable();
                    showDetail();
                    located("item", item(pair));
                });
            }
            row++;
        }
        updatePushButton();
    }

    /** whether a row passes the ticked filters (any of them) */
    private boolean shown(Pair pair)
    {
        List<WCheckBox> filters = List.of(showNotInPlace, showChangedOnClient, showHeld, showAutomatic, showImported);
        if (filters.stream().noneMatch(WCheckBox::isChecked))
        {
            return true;
        }
        Status status = pair.status;
        boolean notInPlace = status != null && status.state != Status.State.same;
        boolean changedOnClient = notInPlace && (status.side == ConfigurationService.Side.client || status.side == ConfigurationService.Side.both);
        boolean automatic = false;
        try
        {
            automatic = service().updateFor(pair.rule) != ConfigurationService.Update.manual;
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't read " + pair.rule.name + "'s update mode", exception);
        }
        return (showNotInPlace.isChecked() && notInPlace) || (showChangedOnClient.isChecked() && changedOnClient) || (showHeld.isChecked() && status != null && status.hold != null)
                || (showAutomatic.isChecked() && automatic) || (showImported.isChecked() && pair.rule.isImported());
    }

    /** "Manual (default)", "Server always wins" */
    private String updateText(Rule rule)
    {
        try
        {
            return service().updateFor(rule).label + (ConfigurationService.Update.of(rule.update) != null ? "" : ConfigurationService.Update.of(rule.policyUpdate) != null ? " (its policy's)" : " (default)");
        }
        catch (Exception exception)
        {
            return "?";
        }
    }

    /** on the every-client view: the default update mode, changeable */
    private void showDefaultMode()
    {
        defaultMode.clear();
        if (clientID != null)
        {
            return;
        }
        try
        {
            defaultMode.addWidget(new WText("Update mode of every rule and imported file without its own: ", TextFormat.Plain));
            defaultMode.addWidget(updateChooser(service().getDefaultUpdate(), false, chosen -> {
                service().setDefaultUpdate(chosen);
                return "The default update mode is now " + chosen.label + ".";
            }));
        }
        catch (Exception exception)
        {
            defaultMode.addWidget(line("Couldn't read the default update mode: " + exception.getMessage(), "color: #a94442;"));
        }
    }

    /** what a mode chooser does with a choice (null: the default); returns what to say */
    private interface UpdateChoice
    {
        String choose(ConfigurationService.Update update) throws Exception;
    }

    /** the modes, with "the default" first when offered; choosing one saves it */
    private eu.webtoolkit.jwt.WComboBox updateChooser(ConfigurationService.Update current, boolean offerDefault, UpdateChoice choice) throws Exception
    {
        eu.webtoolkit.jwt.WComboBox chooser = new eu.webtoolkit.jwt.WComboBox();
        List<ConfigurationService.Update> options = new ArrayList<ConfigurationService.Update>();
        if (offerDefault)
        {
            chooser.addItem("The default (" + service().getDefaultUpdate().label + ")");
            options.add(null);
        }
        List<String> about = new ArrayList<String>();
        for (ConfigurationService.Update update : ConfigurationService.Update.values())
        {
            chooser.addItem(update.label);
            options.add(update);
            about.add(update.label + ": " + update.about + ".");
        }
        chooser.setToolTip(String.join("\n", about));
        chooser.setCurrentIndex(options.indexOf(current));
        chooser.changed().addListener(this, () -> {
            ConfigurationService.Update chosen = options.get(chooser.getCurrentIndex());
            try
            {
                String said = choice.choose(chosen);
                message.setText(said);
                message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: #3c763d;");
                loadRules();
                showDetail();
            }
            catch (Exception exception)
            {
                fail("Couldn't change the update mode", exception);
            }
        });
        return chooser;
    }

    private String color(Status status)
    {
        if (status == null)
        {
            return "#6c757d";
        }
        if (status.hold != null)
        {
            return "#31708f";
        }
        switch (status.state)
        {
            case same:
                return "#3c763d";
            case unknown:
            case unfilled:
                return "#a94442";
            default:
                return "#8a6d3b";
        }
    }

    private void updatePushButton()
    {
        pushChecked.setText("Push checked (" + checked.size() + ")");
        pushChecked.removeStyleClass("btn-danger");
        pushChecked.setDisabled(checked.isEmpty());
    }

    private Pair selectedPair()
    {
        for (Pair pair : pairs)
        {
            if (pair.key().equals(selected))
            {
                return pair;
            }
        }
        return null;
    }

    private void showDetail()
    {
        detail.clear();
        Pair pair = selectedPair();
        if (pair == null)
        {
            return;
        }
        Rule rule = pair.rule;
        Status status = pair.status;
        WText heading = new WText(rule.isImported() ? nameOf(pair.clientID) + ":" + rule.path + " (imported, managed for it alone)" : rule.name + ": " + rule.file + " \u2192 " + nameOf(pair.clientID) + ":" + rule.path, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; font-size: 15px; font-family: monospace;");
        detail.addWidget(heading);
        detail.addWidget(line("Policy " + named(rule.policy) + (rule.priority == 0 ? "" : " (priority " + rule.priority + ")") + ", for " + named(rule.appliesTo()) + (rule.ownership().isEmpty() ? "" : "; " + rule.ownership()), "color: #6c757d;"));
        showUpdateAndHold(pair);
        if (pair.applied.tied.isEmpty() == false)
        {
            List<String> tied = new ArrayList<String>();
            for (Rule other : pair.applied.tied)
            {
                tied.add(other.name + " (policy " + named(other.policy) + ", " + named(other.appliesTo()) + ")");
            }
            detail.addWidget(line("\u26a0 " + String.join(", ", tied) + " also puts " + rule.path + " on " + nameOf(pair.clientID) + ", aimed at it as closely - the two fight. Aim one more closely (at the client itself), or change one.", "font-weight: bold; color: #a94442;"));
        }
        if (pair.applied.overridden.isEmpty() == false)
        {
            List<String> overridden = new ArrayList<String>();
            for (Rule other : pair.applied.overridden)
            {
                overridden.add(other.name + " (" + other.file + ", policy " + named(other.policy) + ", for " + named(other.appliesTo()) + ")");
            }
            detail.addWidget(line("On " + nameOf(pair.clientID) + " this overrides " + String.join(", ", overridden) + ".", "color: #31708f;"));
        }
        showCompareLinks(pair);
        try
        {
            List<Rule> variants = service().rulesForPath(rule.path);
            if (variants.size() > 1)
            {
                List<String> others = new ArrayList<String>();
                for (Rule variant : variants)
                {
                    others.add(variant.name + ": " + variant.file + " for " + named(variant.appliesTo()));
                }
                detail.addWidget(line("Variants of " + rule.path + " (the one aimed most closely at a client wins): " + String.join("; ", others), "color: #6c757d; font-size: 12px;"));
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't list the variants of " + rule.path, exception);
        }
        if (status == null)
        {
            detail.addWidget(line("Not checked yet.", "color: #6c757d;"));
        }
        else
        {
            detail.addWidget(line(status.describe() + (status.problem.isEmpty() ? "" : " - " + status.problem) + (status.differences.isEmpty() ? "" : " - " + String.join(", ", status.differences)), "font-weight: bold; color: " + color(status) + ";"));
        }
        if (status != null && status.followed.isEmpty() == false)
        {
            detail.addWidget(line(rule.path + " is a symlink on " + nameOf(pair.clientID) + ": the rule follows it to " + status.followed + ", which is what's checked and written (the link stays).", "color: #31708f;"));
        }
        WText feedback = new WText("", TextFormat.Plain);
        feedback.setInline(false);
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(6, Side.Top);
        WPushButton push = new WPushButton("Push to " + nameOf(pair.clientID));
        push.addStyleClass("btn-primary");
        push.setToolTip(rule.isImported() ? "Write the imported copy back to " + rule.path + " on " + nameOf(pair.clientID) + " with its owner, group and mode; the old copy is kept in the client's backups" : "Write the library's version, filled in for " + nameOf(pair.clientID) + ", to " + rule.path + " with the rule's owner, group and mode; the old copy is kept in the client's backups");
        push.clicked().addListener(this, () -> {
            if (push.getText().toString().startsWith("Push"))
            {
                push.setText("Really write " + rule.path + " on " + nameOf(pair.clientID) + "?");
                push.addStyleClass("btn-danger");
                return;
            }
            busy.run(push, "Pushing", () -> push(List.of(pair)), (List<String> results) -> {
                message.setText(String.join("\n", results));
                message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; white-space: pre-wrap;");
                showTable();
                showDetail();
            }, exception -> fail("Couldn't push", exception));
        });
        buttons.addWidget(push);
        if (status != null && status.onClient != null && status.state != Status.State.same && rule.isImported())
        {
            WPushButton takeIn = new WPushButton("Take " + nameOf(pair.clientID) + "'s copy");
            takeIn.setMargin(6, Side.Left);
            takeIn.setToolTip("Import the client's file again, as the kept copy's new version: what's there now becomes what's managed");
            takeIn.clicked().addListener(this, () -> busy.run(takeIn, "Taking it", () -> {
                service().takeIntoLibrary(pair.clientID, rule);
                pair.status = service().status(pair.clientID, rule);
                return "Took " + nameOf(pair.clientID) + "'s " + rule.path + " as its kept copy's new version.";
            }, (String result) -> {
                message.setText(result);
                message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: #3c763d;");
                showTable();
                showDetail();
            }, exception -> fail("Couldn't take it", exception)));
            buttons.addWidget(takeIn);
        }
        else if (status != null && status.onClient != null && status.state != Status.State.same && (status.filled == null || status.filled.used.isEmpty()))
        {
            //(a library file with placeholders can't take a filled-in copy: Edit the library file takes its lines instead)
            WPushButton takeIn = new WPushButton("Take " + nameOf(pair.clientID) + "'s copy into the library");
            takeIn.setMargin(6, Side.Left);
            takeIn.setToolTip("Make the client's file the library's new version of " + rule.file + " - every client the rule applies to gets it on its next push");
            takeIn.clicked().addListener(this, () -> busy.run(takeIn, "Taking it in", () -> {
                service().takeIntoLibrary(pair.clientID, rule);
                //the others that use the file are out of date until checked again
                for (Pair other : pairs)
                {
                    if (other.rule.file.equals(rule.file))
                    {
                        other.status = other == pair ? service().status(pair.clientID, rule) : null;
                    }
                }
                return "Took " + nameOf(pair.clientID) + "'s " + rule.path + " into the library as " + rule.file + ".";
            }, (String result) -> {
                message.setText(result);
                message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: #3c763d;");
                showTable();
                showDetail();
            }, exception -> fail("Couldn't take it in", exception)));
            buttons.addWidget(takeIn);
        }
        if (rule.isImported() == false && pair.key().equals(editing) == false)
        {
            WPushButton edit = new WPushButton("Edit the library file");
            edit.setMargin(6, Side.Left);
            edit.setToolTip("Edit " + rule.file + " beside " + nameOf(pair.clientID) + "'s copy: take its changed lines in block by block, or edit it as text - its placeholders stay. Saved as a new version; nothing goes to a client until it's pushed");
            edit.clicked().addListener(this, () -> {
                try
                {
                    byte[] kept = service().getLibraryFile(rule.file);
                    working = kept == null ? new byte[0] : kept;
                    editing = pair.key();
                    editAsText = false;
                    showDetail();
                }
                catch (Exception exception)
                {
                    fail("Couldn't read " + rule.file, exception);
                }
            });
            buttons.addWidget(edit);
        }
        if (rule.isImported() == false && status != null && status.onClient != null)
        {
            WPushButton importIt = new WPushButton("Import " + nameOf(pair.clientID) + "'s copy (this client only)");
            importIt.setMargin(6, Side.Left);
            importIt.setToolTip("Keep " + nameOf(pair.clientID) + "'s " + rule.path + " as its own managed copy: it wins over " + rule.name + " on " + nameOf(pair.clientID) + " alone; every other client the rule applies to still gets " + rule.file);
            importIt.clicked().addListener(this, () -> {
                if (importIt.getText().toString().startsWith("Import"))
                {
                    importIt.setText("Really keep " + nameOf(pair.clientID) + "'s own " + rule.path + " instead of " + rule.file + "?");
                    importIt.addStyleClass("btn-warning");
                    return;
                }
                busy.run(importIt, "Importing", () -> {
                    service().importForClient(pair.clientID, rule.path);
                    return "Imported " + nameOf(pair.clientID) + "'s " + rule.path + ": it's managed for " + nameOf(pair.clientID) + " alone now, ahead of " + rule.name + ".";
                }, (String result) -> {
                    selected = null;
                    editing = null;
                    loadRules();
                    message.setText(result);
                    message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: #3c763d;");
                    showDetail();
                }, exception -> fail("Couldn't import it", exception));
            });
            buttons.addWidget(importIt);
        }
        //where it's kept, in the tree
        String keptURI = rule.isImported() ? rule.imported : service().libraryURI(rule.file);
        WText open = navLink(rule.isImported() ? "Open the imported copy" : "Open the library file", "In the tree: " + keptURI.replaceFirst("^repo:", "") + " - edit it there, then push", () -> ((com.delcyon.capo.webapp.servlets.CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).openInTree(keptURI));
        open.setMargin(10, Side.Left);
        buttons.addWidget(open);
        WContainerWidget libraryForm = new WContainerWidget();
        if (rule.isImported())
        {
            WPushButton toLibrary = new WPushButton("Add to library\u2026");
            toLibrary.setMargin(6, Side.Left);
            toLibrary.setToolTip("Make it a library file with a copy rule, for a tag or every client; this client's own copy still wins here until you stop managing it");
            toLibrary.clicked().addListener(this, () -> {
                libraryForm.clear();
                libraryForm.addWidget(new WAddToLibraryForm(pair.clientID, rule.path));
            });
            buttons.addWidget(toLibrary);
            WPushButton stop = new WPushButton("Stop managing");
            stop.setMargin(6, Side.Left);
            stop.setToolTip("Forget the kept copy (and its versions), its settings and any hold; the file on " + nameOf(pair.clientID) + " stays as it is");
            stop.clicked().addListener(this, () -> {
                if (stop.getText().toString().startsWith("Stop"))
                {
                    stop.setText("Really forget the kept copy of " + rule.path + "?");
                    stop.addStyleClass("btn-danger");
                    return;
                }
                try
                {
                    service().stopManaging(pair.clientID, rule.path);
                    selected = null;
                    message.setText("No longer managing " + rule.path + " on " + nameOf(pair.clientID) + "; the file there is as it was.");
                    message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: #3c763d;");
                    loadRules();
                    showDetail();
                }
                catch (Exception exception)
                {
                    fail("Couldn't stop managing it", exception);
                }
            });
            buttons.addWidget(stop);
        }
        detail.addWidget(buttons);
        detail.addWidget(libraryForm);
        detail.addWidget(feedback);
        if (status != null && status.filled != null)
        {
            if (status.filled.used.isEmpty() == false)
            {
                List<String> used = new ArrayList<String>();
                try
                {
                    Map<String, String> clientValues = service().valuesFor(pair.clientID);
                    for (String name : status.filled.used)
                    {
                        used.add("@@" + name + "@@ = " + (clientValues.containsKey(name) ? clientValues.get(name) : "(no value)"));
                    }
                }
                catch (Exception exception)
                {
                    used.add(exception.getMessage());
                }
                detail.addWidget(line("Filled in with: " + String.join("; ", used), "margin-top: 6px; font-family: monospace; font-size: 12px;"));
            }
            if (pair.key().equals(editing))
            {
                showEditor(pair, status);
            }
            else
            {
                showDifference(pair, status);
            }
        }
    }

    /** its update mode (changeable), what auto-update does with it now, and its hold here */
    private void showUpdateAndHold(Pair pair)
    {
        Rule rule = pair.rule;
        Status status = pair.status;
        try
        {
            WContainerWidget modeRow = new WContainerWidget();
            modeRow.setMargin(6, Side.Top);
            modeRow.addWidget(new WText("Updates: ", TextFormat.Plain));
            modeRow.addWidget(updateChooser(ConfigurationService.Update.of(rule.update), true, chosen -> {
                service().setUpdate(pair.clientID, rule, chosen);
                return (rule.isImported() ? rule.path + " on " + nameOf(pair.clientID) : "Rule " + rule.name) + ": " + service().updateFor(rule).label + (chosen == null ? " (the default)" : "") + ".";
            }));
            if (rule.isImported() == false)
            {
                modeRow.addWidget(new WText(" - for every client the rule applies to", TextFormat.Plain));
            }
            detail.addWidget(modeRow);
            //a task run on the client once it's written (newaliases after /etc/aliases)
            WContainerWidget afterRow = new WContainerWidget();
            afterRow.setMargin(4, Side.Top);
            afterRow.addWidget(new WText("After it's written, run: ", TextFormat.Plain));
            WAfterTask after = new WAfterTask(rule.after);
            after.setAttributeValue("style", "display: inline-block; width: auto; min-width: 14em;");
            afterRow.addWidget(after);
            WText afterSaid = new WText("", TextFormat.Plain);
            afterSaid.setMargin(8, Side.Left);
            afterRow.addWidget(afterSaid);
            if (rule.isImported() == false)
            {
                afterRow.addWidget(new WText(" - on every client the rule applies to", TextFormat.Plain));
            }
            after.changed().addListener(this, () -> {
                try
                {
                    service().setAfter(pair.clientID, rule, after.getTask());
                    afterSaid.setText(rule.after.isEmpty() ? "Nothing runs after it's written." : rule.after + " runs after each push of it, by hand or by auto-update.");
                    afterSaid.setAttributeValue("style", "color: #3c763d;");
                }
                catch (Exception exception)
                {
                    after.setTask(rule.after);
                    afterSaid.setText((exception instanceof SecurityException ? "Refused: " : "Couldn't: ") + exception.getMessage());
                    afterSaid.setAttributeValue("style", "color: #a94442;");
                }
            });
            detail.addWidget(afterRow);
            if (status != null && service().updateFor(rule) != ConfigurationService.Update.manual)
            {
                String why = service().whyNotPushed(status);
                detail.addWidget(line(why == null ? "Auto-update writes it on its next pass." : "Auto-update leaves it: " + why + ".", "color: " + (why == null ? "#8a6d3b" : "#6c757d") + ";"));
            }
        }
        catch (Exception exception)
        {
            detail.addWidget(line("Couldn't read its update mode: " + exception.getMessage(), "color: #a94442;"));
        }
        WContainerWidget holdRow = new WContainerWidget();
        holdRow.setMargin(4, Side.Top);
        try
        {
            ConfigurationService.Hold hold = status != null ? status.hold : service().holdOn(pair.clientID, rule.path);
            if (hold != null)
            {
                holdRow.addWidget(new WText("\u23f8 " + hold.describe().substring(0, 1).toUpperCase() + hold.describe().substring(1) + " on " + nameOf(pair.clientID) + " - a local override auto-update leaves alone. ", TextFormat.Plain));
                WPushButton lift = new WPushButton("Lift the hold");
                lift.clicked().addListener(this, () -> holdChanged(pair, () -> service().release(pair.clientID, rule.path), "Lifted the hold on " + rule.path + " on " + nameOf(pair.clientID) + "."));
                holdRow.addWidget(lift);
            }
            else
            {
                WCheckBox holdIt = new WCheckBox("Hold on " + nameOf(pair.clientID) + " (a local override: auto-update leaves it alone)");
                WContainerWidget form = new WContainerWidget();
                form.setHidden(true);
                form.setMargin(20, Side.Left);
                eu.webtoolkit.jwt.WLineEdit until = new eu.webtoolkit.jwt.WLineEdit();
                until.setPlaceholderText("yyyy-mm-dd, or empty");
                until.setWidth(new eu.webtoolkit.jwt.WLength(130));
                eu.webtoolkit.jwt.WLineEdit note = new eu.webtoolkit.jwt.WLineEdit();
                note.setPlaceholderText("why (optional)");
                note.setWidth(new eu.webtoolkit.jwt.WLength(300));
                WPushButton save = new WPushButton("Hold it");
                save.setMargin(6, Side.Left);
                form.addWidget(new WText("Until ", TextFormat.Plain));
                form.addWidget(until);
                form.addWidget(new WText(" (the last day; empty: until lifted) ", TextFormat.Plain));
                form.addWidget(note);
                form.addWidget(save);
                holdIt.checked().addListener(this, () -> form.setHidden(false));
                holdIt.unChecked().addListener(this, () -> form.setHidden(true));
                save.clicked().addListener(this, () -> {
                    java.time.LocalDate day;
                    try
                    {
                        day = until.getText().isBlank() ? null : java.time.LocalDate.parse(until.getText().trim());
                    }
                    catch (java.time.format.DateTimeParseException exception)
                    {
                        fail("Not a day", new IllegalArgumentException(until.getText() + " - write it as yyyy-mm-dd"));
                        return;
                    }
                    holdChanged(pair, () -> service().hold(pair.clientID, rule.path, day, note.getText()), "Holding " + rule.path + " on " + nameOf(pair.clientID) + (day == null ? " until it's lifted." : " until " + day + "."));
                });
                holdRow.addWidget(holdIt);
                holdRow.addWidget(form);
            }
        }
        catch (Exception exception)
        {
            holdRow.addWidget(line("Couldn't read its hold: " + exception.getMessage(), "color: #a94442;"));
        }
        detail.addWidget(holdRow);
    }

    private interface Change
    {
        void make() throws Exception;
    }

    /** holds or lifts, then the row's status as it is now */
    private void holdChanged(Pair pair, Change change, String said)
    {
        busy.run(checkAll, "Saving", () -> {
            change.make();
            return service().status(pair.clientID, pair.rule);
        }, (Status status) -> {
            pair.status = status;
            message.setText(said);
            message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: #3c763d;");
            showTable();
            showDetail();
        }, exception -> fail("Couldn't change the hold", exception));
    }

    /** the client's copy beside the library's (filled in) */
    /**
     * a link for each other rule for this path on the client - one this overrides (a tag's or everyone's library file
     * under its own imported copy) or fights with - showing the two side by side, each as the client would get it
     */
    private void showCompareLinks(Pair pair)
    {
        List<Rule> others = new ArrayList<Rule>(pair.applied.overridden);
        others.addAll(pair.applied.tied);
        if (others.isEmpty())
        {
            return;
        }
        WContainerWidget links = new WContainerWidget();
        links.setMargin(4, Side.Top);
        links.addWidget(new WText("Compare with: ", TextFormat.Plain));
        WContainerWidget comparison = new WContainerWidget();
        for (Rule other : others)
        {
            String label = other.name + " (" + other.file + ", for " + named(other.appliesTo()) + ")";
            WText link = navLink(label, "Show " + pair.rule.path + " as this gives it beside as " + other.name + " would, both filled in for " + nameOf(pair.clientID), () -> compare(pair, other, comparison));
            link.setMargin(8, Side.Right);
            links.addWidget(link);
        }
        detail.addWidget(links);
        detail.addWidget(comparison);
    }

    private void compare(Pair pair, Rule other, WContainerWidget comparison)
    {
        comparison.clear();
        try
        {
            byte[] mine = service().fill(pair.rule, pair.clientID).content;
            ConfigurationService.Filled theirs = service().fill(other, pair.clientID);
            WText hide = navLink("Hide the comparison", "", comparison::clear);
            hide.setMargin(6, Side.Top);
            comparison.addWidget(hide);
            if (java.util.Arrays.equals(mine, theirs.content))
            {
                comparison.addWidget(line("The same: " + other.name + " would put exactly this on " + nameOf(pair.clientID) + ".", "color: #3c763d; font-weight: bold;"));
                return;
            }
            if (theirs.missing.isEmpty() == false)
            {
                comparison.addWidget(line(other.name + "'s file uses " + String.join(", ", theirs.missing) + ", with no value for " + nameOf(pair.clientID) + ".", "color: #8a6d3b;"));
            }
            WDiffWidget diff = new WDiffWidget();
            diff.setHeaders(pair.rule.isImported() ? "The imported copy (what " + nameOf(pair.clientID) + " gets)" : pair.rule.name + " (what " + nameOf(pair.clientID) + " gets)", other.name + ": " + other.file + ", filled in for " + nameOf(pair.clientID));
            diff.setDiff(new Diff(new ByteArrayInputStream(mine), new ByteArrayInputStream(theirs.content), TokenList.NEW_LINE).getDifferences(), WDiffWidget.DiffFormat.CAPO);
            diff.setPath(pair.rule.path);
            diff.setMargin(6, Side.Top);
            comparison.addWidget(diff);
        }
        catch (Exception exception)
        {
            comparison.addWidget(line("Couldn't compare them: " + exception.getMessage(), "color: #a94442;"));
        }
    }

    private void showDifference(Pair pair, Status status)
    {
        if (status.state != Status.State.differs || status.onClient == null)
        {
            return;
        }
        if (status.clientContent == null)
        {
            detail.addWidget(line("The client's copy wasn't kept to compare line by line (not text, or over 256 KB): " + status.onClient.size + " bytes there, " + status.filled.content.length + " in the library.", "margin-top: 6px;"));
            return;
        }
        try
        {
            byte[] kept = pair.rule.isImported() || status.filled.used.isEmpty() ? status.filled.content : service().getLibraryFile(pair.rule.file);
            if (status.filled.used.isEmpty() == false)
            {
                WCheckBox placeholders = new WCheckBox("show placeholders");
                placeholders.setChecked(showPlaceholders);
                placeholders.setToolTip("The library file as it's kept, its @@NAME@@ placeholders marked, rather than filled in for " + nameOf(pair.clientID) + " - still compared filled in, so a placeholder whose value matches isn't a difference");
                placeholders.setMargin(6, Side.Top);
                placeholders.changed().addListener(this, () -> {
                    showPlaceholders = placeholders.isChecked();
                    showDetail();
                });
                detail.addWidget(placeholders);
            }
            boolean asKept = showPlaceholders && status.filled.used.isEmpty() == false;
            com.delcyon.capo.configuration.LibraryMerge merge = new com.delcyon.capo.configuration.LibraryMerge(status.clientContent, kept, status.filled.content);
            if (asKept && merge.lineForLine == false)
            {
                //a value spans lines: compared with the file as kept
                merge = new com.delcyon.capo.configuration.LibraryMerge(status.clientContent, kept, kept);
            }
            WDiffWidget diff = new WDiffWidget();
            diff.setHeaders("On " + nameOf(pair.clientID), pair.rule.isImported() ? "The imported copy" : asKept ? "The library's, as kept (placeholders marked)" : "The library's, filled in");
            if (asKept)
            {
                diff.setModLines(merge.kept);
            }
            diff.setDiff(merge.capoDiff(), WDiffWidget.DiffFormat.CAPO);
            diff.setPath(pair.rule.path);
            diff.setMargin(6, Side.Top);
            detail.addWidget(diff);
        }
        catch (Exception exception)
        {
            detail.addWidget(line("Couldn't show the difference: " + exception.getMessage(), "color: #a94442;"));
        }
    }

    /**
     * the library file being edited beside the client's copy: each block where they differ (the working copy filled in
     * for the client) with a button taking the client's lines in - placeholders kept - or the working copy as text; Save
     * writes it to the library as a new version, Cancel drops it
     */
    private void showEditor(Pair pair, Status status)
    {
        Rule rule = pair.rule;
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "margin-top: 8px; padding: 6px 8px; border: 1px solid #bce8f1; background: #f7fbfd;");
        detail.addWidget(box);
        String usedBy = "";
        try
        {
            List<String> rules = new ArrayList<String>();
            for (Rule using : service().rulesUsing(rule.file))
            {
                rules.add(using.name + " (for " + named(using.appliesTo()) + ")");
            }
            usedBy = " It's the library's copy for " + String.join(", ", rules) + ".";
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't list the rules using " + rule.file, exception);
        }
        WText about = new WText("Editing " + rule.file + " beside " + nameOf(pair.clientID) + "'s " + rule.path + "." + usedBy + " Save keeps it as the library's new version; nothing goes to a client until it's pushed.", TextFormat.Plain);
        about.setInline(false);
        about.setAttributeValue("style", "font-weight: bold;");
        box.addWidget(about);
        byte[] kept;
        try
        {
            kept = service().getLibraryFile(rule.file);
        }
        catch (Exception exception)
        {
            fail("Couldn't read " + rule.file, exception);
            return;
        }
        boolean changed = java.util.Arrays.equals(kept == null ? new byte[0] : kept, working) == false;
        WContainerWidget actions = new WContainerWidget();
        actions.setMargin(6, Side.Top);
        WPushButton save = new WPushButton("Save to the library");
        save.addStyleClass("btn-primary");
        save.setToolTip("Keep the working copy as " + rule.file + "'s new version (its old versions are kept)");
        save.clicked().addListener(this, () -> {
            if (editAsText && textEditor != null)
            {
                working = textEditor.getText().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            if (save.getText().toString().startsWith("Save"))
            {
                save.setText("Really save " + rule.file + "?");
                save.addStyleClass("btn-danger");
                return;
            }
            busy.run(save, "Saving", () -> {
                service().saveLibraryFile(rule.file, working);
                //the others that use the file are out of date until checked again
                for (Pair other : pairs)
                {
                    if (other.rule.file.equals(rule.file))
                    {
                        other.status = other == pair ? service().status(pair.clientID, rule) : null;
                    }
                }
                return "Saved " + rule.file + " as the library's new version; push it to the clients that need it.";
            }, (String result) -> {
                editing = null;
                working = null;
                message.setText(result);
                message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: #3c763d;");
                showTable();
                showDetail();
            }, exception -> fail("Couldn't save " + rule.file, exception));
        });
        save.setEnabled(changed || editAsText);
        actions.addWidget(save);
        WPushButton mode = new WPushButton(editAsText ? "Back to the changes" : "Edit as text");
        mode.setMargin(6, Side.Left);
        mode.clicked().addListener(this, () -> {
            if (editAsText && textEditor != null)
            {
                working = textEditor.getText().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            editAsText = editAsText == false;
            showDetail();
        });
        actions.addWidget(mode);
        WPushButton revert = new WPushButton("Start over");
        revert.setMargin(6, Side.Left);
        revert.setToolTip("Back to the library's copy as it's kept");
        revert.setEnabled(changed);
        revert.clicked().addListener(this, () -> {
            working = kept == null ? new byte[0] : kept;
            showDetail();
        });
        actions.addWidget(revert);
        WPushButton cancel = new WPushButton("Cancel");
        cancel.setMargin(6, Side.Left);
        cancel.setToolTip("Stop editing; the library file stays as it is");
        cancel.clicked().addListener(this, () -> {
            editing = null;
            working = null;
            textEditor = null;
            showDetail();
        });
        actions.addWidget(cancel);
        box.addWidget(actions);
        if (editAsText)
        {
            textEditor = new WCodeArea(new String(working, java.nio.charset.StandardCharsets.UTF_8), "text", 480);
            textEditor.setMargin(6, Side.Top);
            box.addWidget(textEditor);
            return;
        }
        textEditor = null;
        if (status.clientContent == null)
        {
            box.addWidget(line("The client's copy wasn't kept to compare line by line (not text, or over 256 KB): edit it as text.", "margin-top: 6px;"));
            return;
        }
        try
        {
            com.delcyon.capo.configuration.LibraryMerge merge = new com.delcyon.capo.configuration.LibraryMerge(status.clientContent, working, service().fill(working, service().valuesFor(pair.clientID)).content);
            if (merge.blocks.isEmpty())
            {
                box.addWidget(line("The working copy, filled in for " + nameOf(pair.clientID) + ", is what's on it." + (changed ? " Save to keep it." : ""), "margin-top: 6px; color: #3c763d;"));
            }
            else if (merge.lineForLine == false)
            {
                box.addWidget(line("A value fills a placeholder with more than one line, so its changes can't be taken block by block: edit it as text.", "margin-top: 6px; color: #8a6d3b;"));
            }
            WDiffWidget diff = new WDiffWidget();
            diff.setHeaders("On " + nameOf(pair.clientID), rule.file + (changed ? " (working copy)" : "") + ", as kept");
            if (merge.lineForLine)
            {
                diff.setModLines(merge.kept);
                diff.setBlockControl(index -> {
                    com.delcyon.capo.configuration.LibraryMerge.Block block = merge.blocks.get(index);
                    String replaces = block.placeholders().isEmpty() ? "" : " (replaces " + String.join(", ", block.placeholders().stream().map(name -> "@@" + name + "@@").toList()) + ")";
                    WPushButton take = new WPushButton("\u2192 use " + nameOf(pair.clientID) + "'s" + replaces);
                    take.addStyleClass(replaces.isEmpty() ? "btn-mini" : "btn-mini btn-warning");
                    take.setToolTip(block.clientTo() == block.clientFrom() ? "Take these lines out of the working copy, as on " + nameOf(pair.clientID)
                            : "Put " + nameOf(pair.clientID) + "'s lines " + (block.clientFrom() + 1) + (block.clientTo() - block.clientFrom() > 1 ? "-" + block.clientTo() : "") + " in the working copy" + (replaces.isEmpty() ? "" : " - its value in place of the placeholder"));
                    take.clicked().addListener(this, () -> {
                        working = merge.take(block);
                        showDetail();
                    });
                    return take;
                });
            }
            diff.setDiff(merge.capoDiff(), WDiffWidget.DiffFormat.CAPO);
            diff.setPath(rule.path);
            diff.setMargin(6, Side.Top);
            box.addWidget(diff);
        }
        catch (Exception exception)
        {
            box.addWidget(line("Couldn't compare them: " + exception.getMessage(), "color: #a94442;"));
        }
    }

    /** the values a client's placeholders get */
    private void showValues()
    {
        values.clear();
        if (clientID == null)
        {
            try
            {
                List<String> library = service().listLibrary();
                WText heading = new WText("Library: " + library.size() + (library.size() == 1 ? " file" : " files"), TextFormat.Plain);
                heading.setInline(false);
                heading.setAttributeValue("style", "font-weight: bold;");
                values.addWidget(heading);
                WText files = new WText(library.isEmpty() ? "Nothing yet - add a file from a client's Files tab." : String.join("\n", library), TextFormat.Plain);
                files.setInline(false);
                files.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; color: #444;");
                values.addWidget(files);
            }
            catch (Exception exception)
            {
                values.addWidget(line("Couldn't list the library: " + exception.getMessage(), "color: #a94442;"));
            }
            return;
        }
        try
        {
            Map<String, String> clientValues = service().valuesFor(clientID);
            WText heading = new WText("Values for " + nameOf(clientID) + " (@@NAME@@ in a library file)", TextFormat.Plain);
            heading.setInline(false);
            heading.setAttributeValue("style", "font-weight: bold;");
            values.addWidget(heading);
            WText list = new WText(clientValues.entrySet().stream().map(entry -> "@@" + entry.getKey() + "@@ = " + entry.getValue()).reduce((left, right) -> left + "\n" + right).orElse(""), TextFormat.Plain);
            list.setInline(false);
            list.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; color: #444;");
            values.addWidget(list);
            values.addWidget(line("Set more in configuration/configuration.xml under <values>: everyone's, a tag's, or <client name=\"" + nameOf(clientID) + "\">.", "color: #6c757d; font-size: 12px;"));
        }
        catch (Exception exception)
        {
            values.addWidget(line("Couldn't work out its values: " + exception.getMessage(), "color: #a94442;"));
        }
    }

    private WText line(String text, String style)
    {
        WText line = new WText(text, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", "margin: 2px 0; " + style);
        return line;
    }

    private void notice(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: #8a6d3b;");
    }

    private void fail(String what, Exception exception)
    {
        if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false && exception instanceof SecurityException == false)
        {
            CapoApplication.logger.log(Level.WARNING, what, exception);
        }
        message.setText(what + ": " + exception.getMessage());
        message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; white-space: pre-wrap; color: #a94442;");
    }
}
