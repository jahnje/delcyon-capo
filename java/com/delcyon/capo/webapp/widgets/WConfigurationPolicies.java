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
import com.delcyon.capo.configuration.ConfigurationService.ServiceWanted;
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
public class WConfigurationPolicies extends WContainerWidget implements ClientNames, HeadedTables, NavLinks, Located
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
            proposed = null;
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

    @Override
    public void reportLocation()
    {
        if (clientID == null && selected != null)
        {
            located("item", selected);
        }
        else if (clientID != null && proposed != null)
        {
            located("item", proposed);
            located("with", proposedAssign ? "assign" : "take off");
        }
    }

    public void load()
    {
        //the address can ask for a policy (the editor: open it; a client: what assigning or taking it off would do)
        String item = requested("Configuration", "item");
        if (item != null)
        {
            String with = requested("Configuration", "with");
            if (clientID == null)
            {
                selected = item;
            }
            else
            {
                proposed = item;
                proposedAssign = "take off".equals(with) == false;
            }
        }
        if (clientID != null)
        {
            loadClient();
            return;
        }
        introduction.setText(clientID == null
                ? "Each policy has files (copy rules), packages, services and SELinux settings for every client, some tags or some clients. A client gets everything from every policy it's in; where two say different things about one path, package, service or SELinux setting, the one aimed more closely at it wins - a client's own (client-<id>, with its imported files), then a policy naming it, then a tag it has, then every client - and, as closely aimed, the higher priority. A policy can set how often its clients' configuration is checked (every, minutes) and its update mode."
                : "The policies " + nameOf(clientID) + " is in, most closely aimed first: what each says about a path or package beats those below it. Its own, " + service().clientPolicyName(clientID) + ", is for it alone - with the files imported from it - and is edited here; a shared one (\u2197) opens in the policy editor.");
        newBar.setHidden(clientID != null);
        table.clear();
        String[] headers = { "Policy", "For", "Priority", "Check every", "Update mode", "Files", "Packages", "Services", "SELinux" };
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
                WText name = editHere ? navLink(named(policy.name), "Its files, packages and settings", () -> select(policy.name))
                        : navLink(named(policy.name) + " \u2197", "Shared with other clients: open it in the policy editor (Configuration, every client) - Back returns here", () -> openShared.accept(policy.name));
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
                table.getElementAt(row, 1).addWidget(new WText(named(forWhom), TextFormat.Plain));
                table.getElementAt(row, 2).addWidget(new WText(policy.priority + "", TextFormat.Plain));
                table.getElementAt(row, 3).addWidget(new WText(policy.every == null ? "" : policy.every == 0 ? "not scheduled" : policy.every + " min", TextFormat.Plain));
                table.getElementAt(row, 4).addWidget(new WText(policy.update.isEmpty() ? "" : ConfigurationService.Update.of(policy.update).label, TextFormat.Plain));
                int files = policy.rules.size() + (policy.isClientOwn() ? imported : 0);
                table.getElementAt(row, 5).addWidget(new WText(files + (policy.isClientOwn() && imported > 0 ? " (" + imported + " imported)" : ""), TextFormat.Plain));
                table.getElementAt(row, 6).addWidget(new WText(policy.packages.size() + "", TextFormat.Plain));
                table.getElementAt(row, 7).addWidget(new WText(policy.services.size() + "", TextFormat.Plain));
                table.getElementAt(row, 8).addWidget(new WText(policy.selinux.size() + "", TextFormat.Plain));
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

    // ===================================== one client =====================================

    /** a policy to assign or take off, waiting for its effects to be confirmed */
    private String proposed;
    private boolean proposedAssign;

    /**
     * every shared policy - whether it applies here and how, with Assign / Take it off (its effects shown first) - then
     * what the client gets from them all: the effective policy, its own settings and packages changed here
     */
    private void loadClient()
    {
        String own = service().clientPolicyName(clientID);
        introduction.setText("Every shared configuration policy, and whether it applies to " + nameOf(clientID) + ". Assign names it in one (Take it off undoes that); each shows what it would change first. A policy for a tag it has or every client applies anyway - change that in the policy editor (\u2197). Below: what it gets from them all, and its own policy, " + own + ", for what's for it alone.");
        newBar.setHidden(true);
        table.clear();
        detail.clear();
        String[] headers = { "Policy", "For", "Applies here", "Priority", "Files", "Packages", "Services", "SELinux", "" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        try
        {
            List<String> tags = releases().getTags(clientID);
            int row = 1;
            for (Policy policy : service().getPolicies())
            {
                if (policy.isClientOwn())
                {
                    //its own is below; other clients' own are theirs
                    continue;
                }
                table.getElementAt(row, 0).addWidget(navLink(named(policy.name) + " \u2197", "Open it in the policy editor (Configuration, every client) - Back returns here", () -> openShared.accept(policy.name)));
                table.getElementAt(row, 1).addWidget(new WText(policy.appliesTo(), TextFormat.Plain));
                int level = policy.level(clientID, tags);
                String applies = level == Rule.CLIENT ? "\u2713 names it" : level == Rule.TAG ? "\u2713 by tag " + String.join(", ", policy.tags.stream().filter(tags::contains).toList()) : level == Rule.EVERY_CLIENT ? "\u2713 every client" : "no";
                WText appliesText = new WText(applies, TextFormat.Plain);
                appliesText.setAttributeValue("style", level > 0 ? "color: #3c763d; font-weight: 600;" : "color: #6c757d;");
                table.getElementAt(row, 2).addWidget(appliesText);
                table.getElementAt(row, 3).addWidget(new WText(policy.priority + "", TextFormat.Plain));
                table.getElementAt(row, 4).addWidget(new WText(policy.rules.size() + "", TextFormat.Plain));
                table.getElementAt(row, 5).addWidget(new WText(policy.packages.size() + "", TextFormat.Plain));
                table.getElementAt(row, 6).addWidget(new WText(policy.services.size() + "", TextFormat.Plain));
                table.getElementAt(row, 7).addWidget(new WText(policy.selinux.size() + "", TextFormat.Plain));
                if (policy.clients.contains(clientID))
                {
                    WPushButton off = new WPushButton("Take it off\u2026");
                    off.setToolTip("Stop naming " + nameOf(clientID) + " in " + policy.name + " - see what that changes first" + (policy.all || policy.tags.stream().anyMatch(tags::contains) ? " (it would still apply by tag or every client)" : ""));
                    off.clicked().addListener(this, () -> propose(policy.name, false));
                    table.getElementAt(row, 8).addWidget(off);
                }
                else if (level > 0)
                {
                    WText anyway = hint("applies anyway");
                    anyway.setToolTip("It's for " + named(policy.appliesTo()) + ", so it applies to " + nameOf(clientID) + " without naming it; change whom it's for in the policy editor (\u2197)");
                    table.getElementAt(row, 8).addWidget(anyway);
                }
                else
                {
                    WPushButton assign = new WPushButton("Assign\u2026");
                    assign.setToolTip("Name " + nameOf(clientID) + " in " + policy.name + " - see what that changes first");
                    assign.clicked().addListener(this, () -> propose(policy.name, true));
                    table.getElementAt(row, 8).addWidget(assign);
                }
                if (policy.name.equals(proposed))
                {
                    table.getRowAt(row).setStyleClass("info");
                }
                row++;
            }
            if (row == 1)
            {
                table.getElementAt(1, 0).addWidget(new WText("No shared policies yet: make one in the policy editor (Configuration, every client).", TextFormat.Plain));
            }
            if (proposed != null)
            {
                showProposal();
            }
            showEffective();
        }
        catch (Exception exception)
        {
            fail("Couldn't read the configuration policies", exception);
        }
    }

    private void propose(String name, boolean assign)
    {
        proposed = name;
        proposedAssign = assign;
        reportLocation();
        message.setText("");
        load();
    }

    /** what assigning (or taking off) the proposed policy would change, and the button that does it */
    private void showProposal() throws Exception
    {
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "border: 1px solid #bce8f1; background: #f4fafd; padding: 8px 12px; margin-bottom: 10px;");
        WText heading = new WText((proposedAssign ? "Assign " : "Take ") + proposed + (proposedAssign ? " to " : " off ") + nameOf(clientID) + "?", TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-bottom: 4px;");
        box.addWidget(heading);
        List<String> effects = service().effectsOf(clientID, proposed, proposedAssign);
        if (effects.isEmpty())
        {
            box.addWidget(line("Nothing would change on " + nameOf(clientID) + (proposedAssign ? " - what it says is already said by a policy aimed more closely, or it has nothing yet" : " - it would still apply, or what it says comes from elsewhere too") + ".", "color: #6c757d;"));
        }
        for (String effect : effects)
        {
            box.addWidget(line("\u2022 " + effect, effect.startsWith("CONFLICT") ? "color: #a94442; font-weight: 600;" : ""));
        }
        box.addWidget(line("Files and packages change on the client at its next configuration check, by their update modes (Manual: only when pushed or applied).", "color: #6c757d; font-size: 12px; margin-top: 4px;"));
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(6, Side.Top);
        WPushButton confirm = new WPushButton(proposedAssign ? "Assign it" : "Take it off");
        confirm.addStyleClass("btn-primary");
        confirm.clicked().addListener(this, () -> {
            String name = proposed;
            boolean assign = proposedAssign;
            try
            {
                service().assignPolicy(name, clientID, assign);
                say((assign ? "Assigned " + name + " to " : "Took " + name + " off ") + nameOf(clientID), true);
            }
            catch (Exception exception)
            {
                fail("Couldn't " + (assign ? "assign " : "take off ") + name, exception);
            }
            proposed = null;
            located("item", null);
            load();
        });
        buttons.addWidget(confirm);
        WText cancel = navLink("Cancel", "Leave it as it is", () -> {
            proposed = null;
            located("item", null);
            load();
        });
        cancel.setMargin(10, Side.Left);
        buttons.addWidget(cancel);
        box.addWidget(buttons);
        detail.addWidget(box);
    }

    /** what the client gets from all its policies: schedule, its own settings, its files and packages, each with its policy */
    private void showEffective() throws Exception
    {
        String ownName = service().clientPolicyName(clientID);
        Policy own = service().policiesFor(clientID).stream().filter(Policy::isClientOwn).findFirst().orElse(null);
        detail.addWidget(subheading("Effective policy for " + nameOf(clientID)));
        WContainerWidget settings = new WContainerWidget();
        settings.setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 8px 12px; margin-bottom: 10px;");
        com.delcyon.capo.server.Schedule schedule = ((CapoServer) CapoApplication.getApplication()).getClientStatusService().schedulesFor(clientID).get(0);
        settings.addWidget(row("Checked", new WText(schedule.describe() + (schedule.notes.isEmpty() ? "" : "; " + String.join("; ", schedule.notes)), TextFormat.Plain)));
        WLineEdit every = new WLineEdit(own == null || own.every == null ? "" : own.every + "");
        every.setPlaceholderText("minutes");
        every.setWidth(new eu.webtoolkit.jwt.WLength(90));
        settings.addWidget(row("Its own every", every, hint(" minutes, beating every shared policy's; empty: theirs (above); 0: not scheduled")));
        WComboBox update = updateChooser(own == null ? "" : own.update, "the default (" + service().getDefaultUpdate().label + ")");
        settings.addWidget(row("Its own mode", update, hint(" for its own files and packages that don't set their own")));
        WPushButton save = new WPushButton("Save its own settings");
        save.setMargin(6, Side.Top);
        save.clicked().addListener(this, () -> {
            try
            {
                Policy changed = service().policiesFor(clientID).stream().filter(Policy::isClientOwn).findFirst().orElseThrow();
                changed.every = every.getText().isBlank() ? null : Integer.valueOf(every.getText().trim());
                changed.update = modeValue(update);
                service().savePolicy(changed);
                say("Saved " + ownName, true);
            }
            catch (NumberFormatException notNumber)
            {
                say("Its own every is a whole number of minutes", false);
            }
            catch (Exception exception)
            {
                fail("Couldn't save " + ownName, exception);
            }
            load();
        });
        settings.addWidget(save);
        detail.addWidget(settings);

        ConfigurationService.Effective effective = service().effectiveFor(clientID);
        detail.addWidget(subheading("Files (" + effective.files.size() + ")"));
        WTable files = headed();
        files.setAttributeValue("style", "border-collapse: collapse; font-size: 13px;");
        String[] fileHeaders = { "Path", "From", "Library file", "Owner, mode", "Update mode", "Beats / ties" };
        for (int column = 0; column < fileHeaders.length; column++)
        {
            files.getElementAt(0, column).addWidget(new WText(fileHeaders[column], TextFormat.Plain));
        }
        int row = 1;
        for (ConfigurationService.Applied applied : effective.files)
        {
            Rule rule = applied.rule;
            files.getElementAt(row, 0).addWidget(new WText(rule.path, TextFormat.Plain));
            files.getElementAt(row, 1).addWidget(new WText(rule.isImported() ? "imported (its own)" : named(rule.policy) + (rule.policy.equals(ownName) ? " (its own)" : ""), TextFormat.Plain));
            String keptURI = rule.isImported() ? rule.imported : service().libraryURI(rule.file);
            files.getElementAt(row, 2).addWidget(navLink(rule.isImported() ? "the imported copy" : rule.file, "In the tree: " + keptURI.replaceFirst("^repo:", ""),
                    () -> ((com.delcyon.capo.webapp.servlets.CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).openInTree(keptURI)));
            files.getElementAt(row, 3).addWidget(new WText(rule.ownership(), TextFormat.Plain));
            files.getElementAt(row, 4).addWidget(new WText(service().updateFor(rule).label, TextFormat.Plain));
            files.getElementAt(row, 5).addWidget(beats(applied.overridden.stream().map(other -> named(other.policy) + " (" + other.file + ")").toList(), applied.tied.stream().map(other -> named(other.policy) + " (" + other.file + ")").toList()));
            row++;
        }
        if (effective.files.isEmpty())
        {
            files.getElementAt(1, 0).addWidget(new WText("None.", TextFormat.Plain));
        }
        detail.addWidget(files);
        WText filesHint = hint("Its own files come from its Files tab (Import); a shared policy's from Add to library there, or the Files view's New rule.");
        filesHint.setInline(false);
        detail.addWidget(filesHint);

        detail.addWidget(subheading("Packages (" + effective.packages.size() + ")"));
        WTable packages = headed();
        packages.setAttributeValue("style", "border-collapse: collapse; font-size: 13px;");
        String[] packageHeaders = { "Package", "Should be", "From", "Update mode", "Beats / ties", "" };
        for (int column = 0; column < packageHeaders.length; column++)
        {
            packages.getElementAt(0, column).addWidget(new WText(packageHeaders[column], TextFormat.Plain));
        }
        row = 1;
        for (ConfigurationService.AppliedPackage applied : effective.packages)
        {
            PackageWanted wanted = applied.wanted;
            boolean ownOne = wanted.policy.equals(ownName);
            packages.getElementAt(row, 0).addWidget(new WText(wanted.name, TextFormat.Plain));
            packages.getElementAt(row, 1).addWidget(new WText(wanted.describe(), TextFormat.Plain));
            packages.getElementAt(row, 2).addWidget(new WText(named(wanted.policy) + (ownOne ? " (its own)" : ""), TextFormat.Plain));
            packages.getElementAt(row, 3).addWidget(new WText(service().updateFor(wanted).label, TextFormat.Plain));
            packages.getElementAt(row, 4).addWidget(beats(applied.overridden.stream().map(other -> named(other.policy) + " (" + other.describe() + ")").toList(), applied.tied.stream().map(other -> named(other.policy) + " (" + other.describe() + ")").toList()));
            if (ownOne)
            {
                WPushButton remove = new WPushButton("Take out");
                remove.setToolTip("Take " + wanted.name + " out of its own policy; a shared policy's say about it applies again, and nothing on the client changes now");
                remove.clicked().addListener(this, () -> {
                    try
                    {
                        service().removePackage(ownName, wanted.name);
                        say("Took " + wanted.name + " out of " + ownName, true);
                    }
                    catch (Exception exception)
                    {
                        fail("Couldn't take " + wanted.name + " out", exception);
                    }
                    load();
                });
                packages.getElementAt(row, 5).addWidget(remove);
            }
            row++;
        }
        if (effective.packages.isEmpty())
        {
            packages.getElementAt(1, 0).addWidget(new WText("None.", TextFormat.Plain));
        }
        detail.addWidget(packages);
        detail.addWidget(addPackageRow(ownName, "for " + nameOf(clientID) + " alone: beats what a shared policy says about it"));
        WText packagesHint = hint("Whether each is in place: the Packages view.");
        packagesHint.setInline(false);
        detail.addWidget(packagesHint);

        List<ConfigurationService.AppliedService> services = service().servicesAppliedFor(clientID);
        detail.addWidget(subheading("Services (" + services.size() + ")"));
        WTable serviceTable = headed();
        serviceTable.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; width: 100%;");
        String[] serviceHeaders = { "Service", "Should be", "From", "Update mode", "Beats / ties", "" };
        for (int column = 0; column < serviceHeaders.length; column++)
        {
            serviceTable.getElementAt(0, column).addWidget(new WText(serviceHeaders[column], TextFormat.Plain));
        }
        row = 1;
        for (ConfigurationService.AppliedService applied : services)
        {
            ServiceWanted wanted = applied.wanted;
            boolean ownOne = wanted.policy.equals(ownName);
            serviceTable.getElementAt(row, 0).addWidget(new WText(wanted.name, TextFormat.Plain));
            serviceTable.getElementAt(row, 1).addWidget(new WText(wanted.describe(), TextFormat.Plain));
            serviceTable.getElementAt(row, 2).addWidget(new WText(named(wanted.policy) + (ownOne ? " (its own)" : ""), TextFormat.Plain));
            serviceTable.getElementAt(row, 3).addWidget(new WText(service().updateFor(wanted).label, TextFormat.Plain));
            serviceTable.getElementAt(row, 4).addWidget(beats(applied.overridden.stream().map(other -> named(other.policy) + " (" + other.describe() + ")").toList(), applied.tied.stream().map(other -> named(other.policy) + " (" + other.describe() + ")").toList()));
            if (ownOne)
            {
                serviceTable.getElementAt(row, 5).addWidget(toggleService(ownName, wanted));
            }
            row++;
        }
        if (services.isEmpty())
        {
            serviceTable.getElementAt(1, 0).addWidget(new WText("None - Import services on its Services tab takes in how they are now.", TextFormat.Plain));
        }
        WContainerWidget serviceBox = new WContainerWidget();
        serviceBox.setAttributeValue("style", "max-height: 360px; overflow: auto; border: 1px solid #ddd;");
        serviceBox.addWidget(serviceTable);
        detail.addWidget(serviceBox);
        detail.addWidget(addServiceRow(ownName, "for " + nameOf(clientID) + " alone: beats what a shared policy says about it"));
        WText servicesHint = hint("Whether each is so, and starting or stopping them: its Services tab.");
        servicesHint.setInline(false);
        detail.addWidget(servicesHint);

        //its SELinux: mode, booleans, modules
        List<ConfigurationService.AppliedSelinux> selinux = service().selinuxAppliedFor(clientID);
        detail.addWidget(subheading("SELinux (" + selinux.size() + ")"));
        WTable selinuxTable = headed();
        selinuxTable.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; width: 100%;");
        String[] selinuxHeaders = { "Setting", "Should be", "From", "Update mode", "Beats / ties", "" };
        for (int column = 0; column < selinuxHeaders.length; column++)
        {
            selinuxTable.getElementAt(0, column).addWidget(new WText(selinuxHeaders[column], TextFormat.Plain));
        }
        row = 1;
        for (ConfigurationService.AppliedSelinux applied : selinux)
        {
            ConfigurationService.SelinuxWanted wanted = applied.wanted;
            boolean ownOne = wanted.policy.equals(ownName);
            selinuxTable.getElementAt(row, 0).addWidget(new WText(wanted.label(), TextFormat.Plain));
            selinuxTable.getElementAt(row, 1).addWidget(new WText(wanted.describe(), TextFormat.Plain));
            selinuxTable.getElementAt(row, 2).addWidget(new WText(named(wanted.policy) + (ownOne ? " (its own)" : ""), TextFormat.Plain));
            selinuxTable.getElementAt(row, 3).addWidget(new WText(service().updateFor(wanted).label, TextFormat.Plain));
            selinuxTable.getElementAt(row, 4).addWidget(beats(applied.overridden.stream().map(other -> named(other.policy) + " (" + other.describe() + ")").toList(), applied.tied.stream().map(other -> named(other.policy) + " (" + other.describe() + ")").toList()));
            if (ownOne)
            {
                selinuxTable.getElementAt(row, 5).addWidget(takeOutSelinux(ownName, wanted));
            }
            row++;
        }
        if (selinux.isEmpty())
        {
            selinuxTable.getElementAt(1, 0).addWidget(new WText("None - Import SELinux (Configuration > SELinux) takes in how it is now.", TextFormat.Plain));
        }
        detail.addWidget(selinuxTable);
        detail.addWidget(addSelinuxRow(ownName, "for " + nameOf(clientID) + " alone: beats what a shared policy says about it"));
        WText selinuxHint = hint("Whether each is so: Configuration > SELinux, or its SELinux tab. Modules come from the SELinux library (its SELinux tab > Library).");
        selinuxHint.setInline(false);
        detail.addWidget(selinuxHint);
    }

    /** take a setting out of a policy: nothing on a client changes */
    private WPushButton takeOutSelinux(String policyName, ConfigurationService.SelinuxWanted wanted)
    {
        WPushButton remove = new WPushButton("Take out");
        remove.addStyleClass("btn-mini");
        remove.setToolTip("Take " + wanted.label() + " out of " + named(policyName) + "; nothing on any client changes");
        remove.clicked().addListener(this, () -> {
            try
            {
                service().removeSelinux(policyName, wanted.kind, wanted.name);
                say("Took " + wanted.label() + " out of " + policyName, true);
            }
            catch (Exception exception)
            {
                fail("Couldn't take " + wanted.label() + " out", exception);
            }
            load();
        });
        return remove;
    }

    /** what, its name, its value, the mode, Add: into this policy (adding one it already has changes it) */
    private WContainerWidget addSelinuxRow(String policyName, String tip)
    {
        WContainerWidget add = new WContainerWidget();
        add.setMargin(6, Side.Top);
        WComboBox kind = new WComboBox();
        kind.addItem("SELinux mode");
        kind.addItem("boolean");
        kind.addItem("module");
        WLineEdit name = new WLineEdit();
        WComboBox value = new WComboBox();
        Runnable kinds = () -> {
            int chosen = kind.getCurrentIndex();
            value.clear();
            List<String> values = chosen == 0 ? ConfigurationService.SelinuxWanted.MODES : chosen == 1 ? List.of("on", "off") : List.of("installed", "removed");
            values.forEach(value::addItem);
            name.setHidden(chosen == 0);
            name.setPlaceholderText(chosen == 1 ? "boolean: httpd_can_network_connect" : "module (from the library): wazuh_control");
        };
        kinds.run();
        kind.changed().addListener(this, kinds::run);
        WComboBox mode = updateChooser("", "the policy's");
        WPushButton addIt = new WPushButton("Add");
        addIt.setToolTip("Into " + named(policyName) + ": " + tip + " (one it says already is changed)");
        addIt.clicked().addListener(this, () -> {
            try
            {
                String which = List.of(ConfigurationService.SelinuxWanted.MODE, ConfigurationService.SelinuxWanted.BOOLEAN, ConfigurationService.SelinuxWanted.MODULE).get(kind.getCurrentIndex());
                ConfigurationService.SelinuxWanted wanted = new ConfigurationService.SelinuxWanted(which, name.getText().trim(), value.getCurrentText().toString());
                wanted.update = modeValue(mode);
                service().saveSelinux(policyName, List.of(wanted));
                say("Added " + wanted.label() + " " + wanted.describe() + " to " + policyName, true);
            }
            catch (Exception exception)
            {
                fail("Couldn't add it", exception);
            }
            load();
        });
        for (eu.webtoolkit.jwt.WWidget widget : List.of(kind, name, value, mode, addIt))
        {
            widget.setMargin(6, Side.Right);
            add.addWidget(widget);
        }
        return add;
    }

    /** enable or disable a service in a policy (the other of what it says), or take it out: nothing on a client changes until its check or Apply */
    private WContainerWidget toggleService(String policyName, ServiceWanted wanted)
    {
        WContainerWidget box = new WContainerWidget();
        WPushButton flip = new WPushButton(wanted.enabled ? "Disable" : "Enable");
        flip.addStyleClass("btn-mini");
        flip.setToolTip("Say " + wanted.name + " is " + (wanted.enabled ? "disabled" : "enabled") + " in " + named(policyName) + " - done on the client at its configuration check (Manual: Apply on its Services tab)");
        flip.clicked().addListener(this, () -> {
            try
            {
                ServiceWanted changed = new ServiceWanted(wanted.name, wanted.enabled == false);
                changed.update = wanted.update;
                service().saveServices(policyName, List.of(changed));
                say(wanted.name + " is " + changed.describe() + " in " + policyName, true);
            }
            catch (Exception exception)
            {
                fail("Couldn't change " + wanted.name, exception);
            }
            load();
        });
        box.addWidget(flip);
        WPushButton remove = new WPushButton("Take out");
        remove.addStyleClass("btn-mini");
        remove.setMargin(4, Side.Left);
        remove.setToolTip("Take " + wanted.name + " out of " + named(policyName) + "; nothing on any client changes");
        remove.clicked().addListener(this, () -> {
            try
            {
                service().removeService(policyName, wanted.name);
                say("Took " + wanted.name + " out of " + policyName, true);
            }
            catch (Exception exception)
            {
                fail("Couldn't take " + wanted.name + " out", exception);
            }
            load();
        });
        box.addWidget(remove);
        return box;
    }

    private WContainerWidget addServiceRow(String policyName, String tip)
    {
        WContainerWidget add = new WContainerWidget();
        add.setMargin(6, Side.Top);
        WLineEdit name = new WLineEdit();
        name.setPlaceholderText("service: sshd, httpd");
        WComboBox state = new WComboBox();
        state.addItem("enabled");
        state.addItem("disabled");
        WComboBox mode = updateChooser("", "the policy's");
        WPushButton addService = new WPushButton("Add the service");
        addService.setToolTip("Into " + named(policyName) + ": " + tip);
        addService.clicked().addListener(this, () -> {
            try
            {
                ServiceWanted wanted = new ServiceWanted(name.getText().trim().replaceFirst("\\.service$", ""), state.getCurrentIndex() == 0);
                wanted.update = modeValue(mode);
                service().saveServices(policyName, List.of(wanted));
                say("Added " + wanted.name + " (" + wanted.describe() + ") to " + policyName, true);
            }
            catch (Exception exception)
            {
                fail("Couldn't add the service", exception);
            }
            load();
        });
        for (eu.webtoolkit.jwt.WWidget widget : List.of(name, state, mode, addService))
        {
            widget.setMargin(6, Side.Right);
            add.addWidget(widget);
        }
        return add;
    }

    private WText beats(List<String> overridden, List<String> tied)
    {
        List<String> parts = new ArrayList<String>();
        if (overridden.isEmpty() == false)
        {
            parts.add("beats " + String.join(", ", overridden));
        }
        if (tied.isEmpty() == false)
        {
            parts.add("CONFLICT with " + String.join(", ", tied) + " - same priority");
        }
        WText text = new WText(String.join("; ", parts), TextFormat.Plain);
        text.setAttributeValue("style", tied.isEmpty() ? "color: #6c757d;" : "color: #a94442; font-weight: 600;");
        return text;
    }

    private WText line(String text, String style)
    {
        WText line = new WText(text, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", style);
        return line;
    }

    /** name, state, version, mode, Add: into this policy */
    private WContainerWidget addPackageRow(String policyName, String tip)
    {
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
        addPackage.setToolTip("Into " + named(policyName) + ": " + tip);
        addPackage.clicked().addListener(this, () -> {
            try
            {
                PackageWanted wanted = new PackageWanted();
                wanted.name = name.getText().trim();
                wanted.state = state.getCurrentText().toString();
                wanted.version = version.getText().trim();
                wanted.update = modeValue(mode);
                service().savePackage(policyName, wanted);
                say("Added " + wanted.name + " (" + wanted.describe() + ") to " + policyName, true);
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
        //what the capo server makes available itself: a client gets it from the server, not its repositories
        List<com.delcyon.capo.resources.ServerPackages.ServerPackage> onServer = ((CapoServer) CapoApplication.getApplication()).getPackageService().serverPackages().list();
        if (onServer.isEmpty() == false)
        {
            WContainerWidget offered = new WContainerWidget();
            offered.setMargin(4, Side.Top);
            WText onServerLabel = new WText("On the capo server (its public files' packages/): ", TextFormat.Plain);
            onServerLabel.setAttributeValue("style", "color: #6c757d;");
            offered.addWidget(onServerLabel);
            for (com.delcyon.capo.resources.ServerPackages.ServerPackage serverPackage : onServer)
            {
                eu.webtoolkit.jwt.WAnchor use = new eu.webtoolkit.jwt.WAnchor(new eu.webtoolkit.jwt.WLink(""), serverPackage.info().name);
                use.setToolTip(serverPackage.info().evr() + " " + serverPackage.info().arch + " - " + serverPackage.info().summary + " (" + serverPackage.file() + "): a client installs it from the server, by the install-server-package task");
                use.setMargin(10, Side.Right);
                use.clicked().preventDefaultAction();
                use.clicked().addListener(this, () -> {
                    name.setText(serverPackage.info().name);
                    state.setCurrentIndex(0);
                });
                offered.addWidget(use);
            }
            add.addWidget(offered);
        }
        return add;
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
        located("item", name);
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
        WText heading = new WText("Policy " + named(policy.name), TextFormat.Plain);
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
                say("Saved " + policy.name + " - for " + named(changed.appliesTo()), true);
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
            delete.setToolTip("Forget this policy - its rules, packages, services and SELinux settings; the library's files stay, and nothing on any client changes");
            delete.clicked().addListener(this, () -> {
                if (delete.getText().toString().equals("Delete"))
                {
                    delete.setText("Really delete " + policy.name + " and its " + count(policy.rules.size(), "file") + ", " + count(policy.packages.size(), "package") + ", " + count(policy.services.size(), "service") + " and " + count(policy.selinux.size(), "SELinux setting") + "?");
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
        detail.addWidget(addPackageRow(policy.name, "for the clients it's for"));

        //its services: whether each is enabled
        detail.addWidget(subheading("Services (" + policy.services.size() + ")"));
        WTable serviceTable = headed();
        serviceTable.setAttributeValue("style", "border-collapse: collapse; font-size: 13px;");
        String[] serviceHeaders = { "Service", "Should be", "Update mode", "" };
        for (int column = 0; column < serviceHeaders.length; column++)
        {
            serviceTable.getElementAt(0, column).addWidget(new WText(serviceHeaders[column], TextFormat.Plain));
        }
        row = 1;
        for (ServiceWanted wanted : policy.services)
        {
            serviceTable.getElementAt(row, 0).addWidget(new WText(wanted.name, TextFormat.Plain));
            serviceTable.getElementAt(row, 1).addWidget(new WText(wanted.describe(), TextFormat.Plain));
            serviceTable.getElementAt(row, 2).addWidget(new WText(wanted.update.isEmpty() ? "the policy's" : ConfigurationService.Update.of(wanted.update).label, TextFormat.Plain));
            serviceTable.getElementAt(row, 3).addWidget(toggleService(policy.name, wanted));
            row++;
        }
        WContainerWidget serviceBox = new WContainerWidget();
        serviceBox.setAttributeValue("style", "max-height: 360px; overflow: auto; border: 1px solid #ddd;");
        serviceBox.addWidget(serviceTable);
        detail.addWidget(serviceBox);
        detail.addWidget(addServiceRow(policy.name, "for the clients it's for"));

        //its SELinux: mode, booleans, modules
        detail.addWidget(subheading("SELinux (" + policy.selinux.size() + ")"));
        WTable selinuxTable = headed();
        selinuxTable.setAttributeValue("style", "border-collapse: collapse; font-size: 13px;");
        String[] selinuxHeaders = { "Setting", "Should be", "Update mode", "" };
        for (int column = 0; column < selinuxHeaders.length; column++)
        {
            selinuxTable.getElementAt(0, column).addWidget(new WText(selinuxHeaders[column], TextFormat.Plain));
        }
        row = 1;
        for (ConfigurationService.SelinuxWanted wanted : policy.selinux)
        {
            selinuxTable.getElementAt(row, 0).addWidget(new WText(wanted.label(), TextFormat.Plain));
            selinuxTable.getElementAt(row, 1).addWidget(new WText(wanted.describe(), TextFormat.Plain));
            selinuxTable.getElementAt(row, 2).addWidget(new WText(wanted.update.isEmpty() ? "the policy's" : ConfigurationService.Update.of(wanted.update).label, TextFormat.Plain));
            selinuxTable.getElementAt(row, 3).addWidget(takeOutSelinux(policy.name, wanted));
            row++;
        }
        detail.addWidget(selinuxTable);
        detail.addWidget(addSelinuxRow(policy.name, "for the clients it's for"));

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

    /** "1 file", "3 files" */
    private String count(int number, String what)
    {
        return number + " " + what + (number == 1 ? "" : "s");
    }
}
