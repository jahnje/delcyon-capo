package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.configuration.ConfigurationService.PackageWanted;
import com.delcyon.capo.configuration.ConfigurationService.Policy;
import com.delcyon.capo.configuration.ConfigurationService.Rule;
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
 * Configuration policies: files (copy rules) and packages, each for every client, some tags or some clients. On the
 * configuration node, every policy; on a client, the policies it's in - most closely aimed first - with its own,
 * client-&lt;id&gt;, always there. Click one to change whom it's for, its priority, its schedule and update mode, and
 * its packages; its files are made from a client's Files tab (Add to library) or the Files view's New rule.
 */
public class WConfigurationPolicies extends WContainerWidget implements HeadedTables, NavLinks
{
    private String clientID;
    private String selected;
    private final WText introduction = new WText("", TextFormat.Plain);
    private final WText message = new WText("", TextFormat.Plain);
    private final WTable table = headed();
    private final WContainerWidget detail = new WContainerWidget();
    private final WLineEdit newName = new WLineEdit();
    private final WContainerWidget newBar = new WContainerWidget();
    /** opens a shared policy in the policy editor (the configuration node) */
    private java.util.function.Consumer<String> openShared = name -> {};

    public WConfigurationPolicies()
    {
        introduction.setInline(false);
        introduction.setAttributeValue("style", "margin: 6px 0;");
        addWidget(introduction);
        WContainerWidget bar = newBar;
        newName.setPlaceholderText("new policy's name: web-servers, el6");
        newName.setWidth(new eu.webtoolkit.jwt.WLength(260));
        bar.addWidget(newName);
        WPushButton make = new WPushButton("New policy");
        make.setMargin(6, Side.Left);
        make.setToolTip("Make a policy for nobody yet; then say whom it's for, and give it packages and files");
        make.clicked().addListener(this, this::make);
        bar.addWidget(make);
        addWidget(bar);
        message.setInline(false);
        addWidget(message);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: 360px; overflow: auto; border: 1px solid #ddd; margin-top: 6px;");
        table.setAttributeValue("style", "border-collapse: collapse; width: 100%; font-size: 13px;");
        tableBox.addWidget(table);
        addWidget(tableBox);
        detail.setAttributeValue("style", "margin-top: 10px;");
        addWidget(detail);
    }

    /** one client's policies; null for every policy */
    public void setClient(String clientID)
    {
        if (java.util.Objects.equals(clientID, this.clientID) == false)
        {
            selected = null;
            detail.clear();
            message.setText("");
        }
        this.clientID = clientID;
    }

    private ConfigurationService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getConfigurationService();
    }

    private com.delcyon.capo.server.ReleaseService releases()
    {
        return ((CapoServer) CapoApplication.getApplication()).getReleaseService();
    }

    public void load()
    {
        introduction.setText(clientID == null
                ? "Each policy has files (copy rules) and packages for every client, some tags or some clients. A client gets everything from every policy it's in; where two say different things about one path or package, the one aimed more closely at it wins - a client's own (client-<id>, with its imported files), then a policy naming it, then a tag it has, then every client - and, as closely aimed, the higher priority. A policy can set how often its clients' configuration is checked (every, minutes) and its update mode."
                : "The policies " + clientID + " is in, most closely aimed first: what each says about a path or package beats those below it. Its own, " + service().clientPolicyName(clientID) + ", is for it alone - with the files imported from it - and is edited here; a shared one (\u2197) opens in the policy editor.");
        newBar.setHidden(clientID != null);
        table.clear();
        String[] headers = { "Policy", "For", "Priority", "Check every", "Update mode", "Files", "Packages" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        try
        {
            List<Policy> policies = clientID == null ? service().getPolicies() : service().policiesFor(clientID);
            int imported = clientID == null ? 0 : service().importedFor(clientID).size();
            int row = 1;
            for (Policy policy : policies)
            {
                boolean editHere = clientID == null || policy.isClientOwn();
                WText name = editHere ? navLink(policy.name, "Its files, packages and settings", () -> select(policy.name))
                        : navLink(policy.name + " \u2197", "Shared with other clients: open it in the policy editor (Configuration, every client) - Back returns here", () -> openShared.accept(policy.name));
                table.getElementAt(row, 0).addWidget(name);
                if (policy.name.equals(selected))
                {
                    table.getRowAt(row).setStyleClass("info");
                }
                String forWhom = policy.appliesTo();
                if (clientID != null)
                {
                    int level = policy.level(clientID, releases().getTags(clientID));
                    forWhom = level == Rule.CLIENT ? (policy.isClientOwn() ? "this client's own" : "names this client") : level == Rule.TAG ? forWhom + " (a tag it has)" : forWhom;
                }
                table.getElementAt(row, 1).addWidget(new WText(forWhom, TextFormat.Plain));
                table.getElementAt(row, 2).addWidget(new WText(policy.priority + "", TextFormat.Plain));
                table.getElementAt(row, 3).addWidget(new WText(policy.every == null ? "" : policy.every == 0 ? "not scheduled" : policy.every + " min", TextFormat.Plain));
                table.getElementAt(row, 4).addWidget(new WText(policy.update.isEmpty() ? "" : ConfigurationService.Update.of(policy.update).label, TextFormat.Plain));
                int files = policy.rules.size() + (policy.isClientOwn() ? imported : 0);
                table.getElementAt(row, 5).addWidget(new WText(files + (policy.isClientOwn() && imported > 0 ? " (" + imported + " imported)" : ""), TextFormat.Plain));
                table.getElementAt(row, 6).addWidget(new WText(policy.packages.size() + "", TextFormat.Plain));
                row++;
            }
            if (selected != null)
            {
                showDetail();
            }
        }
        catch (Exception exception)
        {
            fail("Couldn't read the configuration policies", exception);
        }
    }

    private void make()
    {
        try
        {
            Policy policy = new Policy();
            policy.name = newName.getText().trim();
            for (Policy existing : service().getPolicies())
            {
                if (existing.name.equals(policy.name))
                {
                    throw new IllegalArgumentException("There's a policy " + policy.name + " already");
                }
            }
            service().savePolicy(policy);
            newName.setText("");
            say("Made " + policy.name + ", for nobody yet: say whom it's for below", true);
            selected = policy.name;
            load();
        }
        catch (Exception exception)
        {
            fail("Couldn't make the policy", exception);
        }
    }

    public void setOpenShared(java.util.function.Consumer<String> openShared)
    {
        this.openShared = openShared;
    }

    /** opens a policy's detail: any on the configuration node; on a client, only its own */
    public void select(String name)
    {
        selected = name;
        message.setText("");
        load();
    }

    /** the selected policy: whom it's for, priority, schedule, mode; its files; its packages */
    private void showDetail()
    {
        detail.clear();
        Policy found = null;
        try
        {
            for (Policy policy : clientID == null ? service().getPolicies() : service().policiesFor(clientID))
            {
                if (policy.name.equals(selected))
                {
                    found = policy;
                }
            }
        }
        catch (Exception exception)
        {
            fail("Couldn't read " + selected, exception);
            return;
        }
        if (found == null || clientID != null && found.isClientOwn() == false)
        {
            return;
        }
        Policy policy = found;
        WText heading = new WText("Policy " + policy.name, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-size: 15px; font-weight: bold; margin-bottom: 6px;");
        detail.addWidget(heading);

        //its settings
        WContainerWidget settings = new WContainerWidget();
        settings.setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 8px 12px; margin-bottom: 10px;");
        WCheckBox everyClient = new WCheckBox("every client");
        everyClient.setChecked(policy.all);
        WLineEdit tags = new WLineEdit(String.join(", ", policy.tags));
        tags.setPlaceholderText("tags, comma-separated");
        WLineEdit clients = new WLineEdit(String.join(", ", policy.clients));
        clients.setPlaceholderText("client ids, comma-separated");
        boolean own = policy.isClientOwn();
        everyClient.setDisabled(own);
        tags.setDisabled(own);
        clients.setDisabled(own);
        WLineEdit priority = new WLineEdit(policy.priority + "");
        priority.setWidth(new eu.webtoolkit.jwt.WLength(70));
        WLineEdit every = new WLineEdit(policy.every == null ? "" : policy.every + "");
        every.setPlaceholderText("minutes");
        every.setWidth(new eu.webtoolkit.jwt.WLength(90));
        WComboBox update = updateChooser(policy.update, "the configuration's");
        WLineEdit description = new WLineEdit(policy.description);
        description.setWidth(new eu.webtoolkit.jwt.WLength(420));
        String known = "";
        try
        {
            known = String.join(", ", releases().listTags());
        }
        catch (Exception exception)
        {
            //just no hint
        }
        settings.addWidget(row("For", everyClient, new WText(" or tags ", TextFormat.Plain), tags, new WText(" or clients ", TextFormat.Plain), clients));
        if (known.isEmpty() == false && own == false)
        {
            WText hint = new WText("Tags there are: " + known, TextFormat.Plain);
            hint.setAttributeValue("style", "color: #6c757d; font-size: 12px; margin-left: 110px;");
            hint.setInline(false);
            settings.addWidget(hint);
        }
        settings.addWidget(row("Priority", priority, hint(" between two as closely aimed at a client, the higher wins")));
        settings.addWidget(row("Check every", every, hint(" minutes between its clients' configuration checks; empty: a less closely aimed policy's, else the server's; 0: none")));
        settings.addWidget(row("Update mode", update, hint(" for its files and packages that don't set their own")));
        settings.addWidget(row("Description", description));
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(6, Side.Top);
        WPushButton save = new WPushButton("Save");
        save.addStyleClass("btn-primary");
        save.clicked().addListener(this, () -> {
            try
            {
                Policy changed = service().getPolicies().stream().filter(one -> one.name.equals(policy.name)).findFirst().orElse(policy);
                if (own == false)
                {
                    changed.all = everyClient.isChecked();
                    changed.tags.clear();
                    changed.tags.addAll(names(tags.getText()));
                    changed.clients.clear();
                    changed.clients.addAll(names(clients.getText()));
                }
                changed.priority = priority.getText().isBlank() ? 0 : Integer.parseInt(priority.getText().trim());
                changed.every = every.getText().isBlank() ? null : Integer.valueOf(every.getText().trim());
                changed.update = modeValue(update);
                changed.description = description.getText().trim();
                service().savePolicy(changed);
                say("Saved " + policy.name + " - for " + changed.appliesTo(), true);
            }
            catch (NumberFormatException notNumber)
            {
                say("Priority and Check every are whole numbers", false);
            }
            catch (Exception exception)
            {
                fail("Couldn't save " + policy.name, exception);
            }
            load();
        });
        buttons.addWidget(save);
        if (own == false)
        {
            WPushButton delete = new WPushButton("Delete");
            delete.setMargin(6, Side.Left);
            delete.setToolTip("Forget this policy, its rules and its packages; the library's files stay, and nothing on any client changes");
            delete.clicked().addListener(this, () -> {
                if (delete.getText().toString().equals("Delete"))
                {
                    delete.setText("Really delete " + policy.name + " and its " + policy.rules.size() + " files and " + policy.packages.size() + " packages?");
                    delete.addStyleClass("btn-danger");
                    return;
                }
                try
                {
                    service().deletePolicy(policy.name);
                    selected = null;
                    detail.clear();
                    say("Deleted " + policy.name, true);
                }
                catch (Exception exception)
                {
                    fail("Couldn't delete " + policy.name, exception);
                }
                load();
            });
            buttons.addWidget(delete);
        }
        settings.addWidget(buttons);
        detail.addWidget(settings);

        //its packages
        detail.addWidget(subheading("Packages"));
        WTable packages = headed();
        packages.setAttributeValue("style", "border-collapse: collapse; font-size: 13px;");
        String[] headers = { "Package", "Should be", "Update mode", "" };
        for (int column = 0; column < headers.length; column++)
        {
            packages.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        int row = 1;
        for (PackageWanted wanted : policy.packages)
        {
            packages.getElementAt(row, 0).addWidget(new WText(wanted.name, TextFormat.Plain));
            packages.getElementAt(row, 1).addWidget(new WText(wanted.describe(), TextFormat.Plain));
            packages.getElementAt(row, 2).addWidget(new WText(wanted.update.isEmpty() ? "the policy's" : ConfigurationService.Update.of(wanted.update).label, TextFormat.Plain));
            WPushButton remove = new WPushButton("Take out");
            remove.setToolTip("Take " + wanted.name + " out of this policy; nothing on any client changes");
            remove.clicked().addListener(this, () -> {
                try
                {
                    service().removePackage(policy.name, wanted.name);
                    say("Took " + wanted.name + " out of " + policy.name, true);
                }
                catch (Exception exception)
                {
                    fail("Couldn't take " + wanted.name + " out", exception);
                }
                load();
            });
            packages.getElementAt(row, 3).addWidget(remove);
            row++;
        }
        detail.addWidget(packages);
        WContainerWidget add = new WContainerWidget();
        add.setMargin(6, Side.Top);
        WLineEdit name = new WLineEdit();
        name.setPlaceholderText("package name: aide, yum-utils");
        WComboBox state = new WComboBox();
        state.addItem("installed");
        state.addItem("absent");
        WLineEdit version = new WLineEdit();
        version.setPlaceholderText("version (any)");
        version.setWidth(new eu.webtoolkit.jwt.WLength(130));
        WComboBox mode = updateChooser("", "the policy's");
        WPushButton addPackage = new WPushButton("Add the package");
        addPackage.clicked().addListener(this, () -> {
            try
            {
                PackageWanted wanted = new PackageWanted();
                wanted.name = name.getText().trim();
                wanted.state = state.getCurrentText().toString();
                wanted.version = version.getText().trim();
                wanted.update = modeValue(mode);
                service().savePackage(policy.name, wanted);
                say("Added " + wanted.name + " (" + wanted.describe() + ") to " + policy.name, true);
            }
            catch (Exception exception)
            {
                fail("Couldn't add the package", exception);
            }
            load();
        });
        for (eu.webtoolkit.jwt.WWidget widget : List.of(name, state, version, mode, addPackage))
        {
            widget.setMargin(6, Side.Right);
            add.addWidget(widget);
        }
        detail.addWidget(add);

        //its files
        detail.addWidget(subheading("Files"));
        WTable files = headed();
        files.setAttributeValue("style", "border-collapse: collapse; font-size: 13px;");
        String[] fileHeaders = { "Path", "Rule", "Library file", "Owner, mode", "Update mode" };
        for (int column = 0; column < fileHeaders.length; column++)
        {
            files.getElementAt(0, column).addWidget(new WText(fileHeaders[column], TextFormat.Plain));
        }
        List<Rule> rules = new ArrayList<Rule>(policy.rules);
        if (own)
        {
            try
            {
                rules.addAll(service().importedFor(policy.clients.iterator().next()));
            }
            catch (Exception exception)
            {
                fail("Couldn't read the imported files", exception);
            }
        }
        row = 1;
        for (Rule rule : rules)
        {
            files.getElementAt(row, 0).addWidget(new WText(rule.path, TextFormat.Plain));
            files.getElementAt(row, 1).addWidget(new WText(rule.isImported() ? "imported" : rule.name, TextFormat.Plain));
            String keptURI = rule.isImported() ? rule.imported : service().libraryURI(rule.file);
            files.getElementAt(row, 2).addWidget(navLink(rule.isImported() ? "the imported copy" : rule.file, "In the tree: " + keptURI.replaceFirst("^repo:", ""),
                    () -> ((com.delcyon.capo.webapp.servlets.CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).openInTree(keptURI)));
            files.getElementAt(row, 3).addWidget(new WText(rule.ownership(), TextFormat.Plain));
            files.getElementAt(row, 4).addWidget(new WText(rule.update.isEmpty() ? "the policy's" : ConfigurationService.Update.of(rule.update).label, TextFormat.Plain));
            row++;
        }
        detail.addWidget(files);
        WText filesHint = hint("Files are added from a client's Files tab (Import, or Add to library with a copy rule for this policy's clients) or the Files view's New rule.");
        filesHint.setInline(false);
        detail.addWidget(filesHint);
    }

    private WComboBox updateChooser(String current, String inherited)
    {
        WComboBox chooser = new WComboBox();
        chooser.addItem(inherited);
        int index = 0;
        for (ConfigurationService.Update update : ConfigurationService.Update.values())
        {
            chooser.addItem(update.label);
            if (update.value.equals(current))
            {
                index = chooser.getCount() - 1;
            }
        }
        chooser.setCurrentIndex(index);
        return chooser;
    }

    private String modeValue(WComboBox chooser)
    {
        int index = chooser.getCurrentIndex();
        return index <= 0 ? "" : ConfigurationService.Update.values()[index - 1].value;
    }

    private Set<String> names(String text)
    {
        Set<String> names = new LinkedHashSet<String>();
        for (String name : text.split("[,\\s]+"))
        {
            if (name.isBlank() == false)
            {
                names.add(name.trim());
            }
        }
        return names;
    }

    private WContainerWidget row(String label, eu.webtoolkit.jwt.WWidget... fields)
    {
        WContainerWidget row = new WContainerWidget();
        row.setMargin(4, Side.Top);
        WText name = new WText(label, TextFormat.Plain);
        name.setAttributeValue("style", "display: inline-block; width: 110px; font-weight: 600;");
        row.addWidget(name);
        for (eu.webtoolkit.jwt.WWidget field : fields)
        {
            row.addWidget(field);
        }
        return row;
    }

    private WText hint(String text)
    {
        WText hint = new WText(text, TextFormat.Plain);
        hint.setAttributeValue("style", "color: #6c757d; font-size: 12px;");
        return hint;
    }

    private WText subheading(String text)
    {
        WText heading = new WText(text, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin: 10px 0 4px 0;");
        return heading;
    }

    private void say(String text, boolean fine)
    {
        message.setText(text);
        message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: " + (fine ? "#3c763d" : "#a94442") + ";");
    }

    private void fail(String what, Exception exception)
    {
        say(what + ": " + (exception.getMessage() == null ? exception.toString() : exception.getMessage()), false);
    }
}
