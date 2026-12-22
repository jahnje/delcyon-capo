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
public class WConfigurationPanel extends WContainerWidget implements QuietRefresh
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
            if (pair.status != null && changes.touches("/configuration/library/" + pair.rule.file))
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
    private final WTable table = new WTable();
    private final WContainerWidget detail = new WContainerWidget();
    private final WContainerWidget values = new WContainerWidget();
    private final BusyButtons busy = new BusyButtons(this::notice);
    private final WPushButton newRule = new WPushButton("New rule\u2026");
    private final WContainerWidget ruleForm = new WContainerWidget();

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
        addWidget(bar);
        ruleForm.setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 8px 12px; margin: 6px 0;");
        ruleForm.setHidden(true);
        addWidget(ruleForm);
        message.setInline(false);
        addWidget(message);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: 420px; overflow: auto; border: 1px solid #ddd; margin-top: 6px;");
        table.setAttributeValue("style", "border-collapse: collapse; width: 100%; font-size: 13px;");
        tableBox.addWidget(table);
        addWidget(tableBox);
        detail.setAttributeValue("style", "margin-top: 10px;");
        addWidget(detail);
        values.setAttributeValue("style", "margin-top: 14px;");
        addWidget(values);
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
    }

    private ConfigurationService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getConfigurationService();
    }

    public void load()
    {
        loadRules();
        //one client's few rules: check them straight away
        if (clientID != null && pairs.isEmpty() == false && pairs.stream().allMatch(pair -> pair.status == null))
        {
            checkAll();
        }
    }

    /** the rules (and, for every client, the clients they apply to) as they are now, keeping what's been found */
    private void loadRules()
    {
        title.setText(clientID == null ? "Configuration" : "Configuration of " + clientID);
        introduction.setText(clientID == null
                ? "Every copy rule, on every client it applies to. Rules and values are in configuration.xml (its Edit tab); the files are under library. Add a file from a client's Files tab (Add to library)."
                : "The copy rules that apply to " + clientID + ": a library file, where it goes, and its owner, group and mode. Add one from the Files tab (Add to library); edit them in configuration/configuration.xml.");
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
        for (Pair pair : pairs)
        {
            pair.status = known.get(pair.key());
        }
        checked.retainAll(pairs.stream().map(Pair::key).toList());
        showTable();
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
                check(changed, "Saved copy rule " + rule.name + ": " + rule.file + " to " + rule.path + " for " + rule.appliesTo() + ". ");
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
            message.setText(before + (notSame == 0 ? (statuses.size() == 1 ? "It's in place." : "Every file is in place.") : notSame + " of " + statuses.size() + " aren't as the library has them."));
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
                results.add(pair.rule.name + " on " + pair.clientID + ": " + (exception instanceof SecurityException ? "refused - " : "not written - ") + exception.getMessage());
            }
            pair.status = service().status(pair.clientID, pair.rule);
        }
        return results;
    }

    // ===================================== showing =====================================

    private void showTable()
    {
        table.clear();
        String[] headers = clientID == null ? new String[] { "", "Path", "Client", "Rule", "For", "Library file", "Owner, mode", "Status" } : new String[] { "", "Path", "Rule", "For", "Library file", "Owner, mode", "Status" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; z-index: 1;");
        }
        if (pairs.isEmpty())
        {
            table.getElementAt(1, 1).addWidget(new WText(clientID == null ? "No copy rules yet." : "No copy rules apply to " + clientID + " yet.", TextFormat.Plain));
            table.getElementAt(1, 1).setAttributeValue("style", "padding: 6px 8px; color: #6c757d;");
        }
        int row = 1;
        for (Pair pair : pairs)
        {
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
                texts.add(pair.clientID);
            }
            texts.add(pair.rule.name);
            texts.add(pair.rule.appliesTo() + (pair.applied.tied.isEmpty() ? "" : " \u26a0 ties with " + pair.applied.tied.get(0).name));
            texts.add(pair.rule.file);
            texts.add(pair.rule.ownership().isEmpty() ? "as it is" : pair.rule.ownership());
            texts.add(pair.status == null ? "not checked" : pair.status.state.label + (pair.status.state == Status.State.details ? " (" + String.join(", ", pair.status.differences) + ")" : ""));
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
                });
            }
            row++;
        }
        updatePushButton();
    }

    private String color(Status status)
    {
        if (status == null)
        {
            return "#6c757d";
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
        WText heading = new WText(rule.name + ": " + rule.file + " \u2192 " + pair.clientID + ":" + rule.path, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; font-size: 15px; font-family: monospace;");
        detail.addWidget(heading);
        detail.addWidget(line("For " + rule.appliesTo() + (rule.ownership().isEmpty() ? "" : "; " + rule.ownership()), "color: #6c757d;"));
        if (pair.applied.tied.isEmpty() == false)
        {
            List<String> tied = new ArrayList<String>();
            for (Rule other : pair.applied.tied)
            {
                tied.add(other.name + " (" + other.appliesTo() + ")");
            }
            detail.addWidget(line("\u26a0 " + String.join(", ", tied) + " also puts " + rule.path + " on " + pair.clientID + ", aimed at it as closely - the two fight. Aim one more closely (at the client itself), or change one.", "font-weight: bold; color: #a94442;"));
        }
        if (pair.applied.overridden.isEmpty() == false)
        {
            List<String> overridden = new ArrayList<String>();
            for (Rule other : pair.applied.overridden)
            {
                overridden.add(other.name + " (" + other.file + ", for " + other.appliesTo() + ")");
            }
            detail.addWidget(line("On " + pair.clientID + " this overrides " + String.join(", ", overridden) + ".", "color: #31708f;"));
        }
        try
        {
            List<Rule> variants = service().rulesForPath(rule.path);
            if (variants.size() > 1)
            {
                List<String> others = new ArrayList<String>();
                for (Rule variant : variants)
                {
                    others.add(variant.name + ": " + variant.file + " for " + variant.appliesTo());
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
            detail.addWidget(line(status.state.label + (status.problem.isEmpty() ? "" : " - " + status.problem) + (status.differences.isEmpty() ? "" : " - " + String.join(", ", status.differences)), "font-weight: bold; color: " + color(status) + ";"));
        }
        if (status != null && status.followed.isEmpty() == false)
        {
            detail.addWidget(line(rule.path + " is a symlink on " + pair.clientID + ": the rule follows it to " + status.followed + ", which is what's checked and written (the link stays).", "color: #31708f;"));
        }
        WText feedback = new WText("", TextFormat.Plain);
        feedback.setInline(false);
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(6, Side.Top);
        WPushButton push = new WPushButton("Push to " + pair.clientID);
        push.addStyleClass("btn-primary");
        push.setToolTip("Write the library's version, filled in for " + pair.clientID + ", to " + rule.path + " with the rule's owner, group and mode; the old copy is kept in the client's backups");
        push.clicked().addListener(this, () -> {
            if (push.getText().toString().startsWith("Push"))
            {
                push.setText("Really write " + rule.path + " on " + pair.clientID + "?");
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
        if (status != null && status.onClient != null && status.state != Status.State.same)
        {
            WPushButton takeIn = new WPushButton("Take " + pair.clientID + "'s copy into the library");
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
                return "Took " + pair.clientID + "'s " + rule.path + " into the library as " + rule.file + ".";
            }, (String result) -> {
                message.setText(result);
                message.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: #3c763d;");
                showTable();
                showDetail();
            }, exception -> fail("Couldn't take it in", exception)));
            buttons.addWidget(takeIn);
        }
        detail.addWidget(buttons);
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
            showDifference(pair, status);
        }
    }

    /** the client's copy beside the library's (filled in) */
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
            WDiffWidget diff = new WDiffWidget();
            diff.setHeaders("On " + pair.clientID, "The library's, filled in");
            diff.setDiff(new Diff(new ByteArrayInputStream(status.clientContent), new ByteArrayInputStream(status.filled.content), TokenList.NEW_LINE).getDifferences(), WDiffWidget.DiffFormat.CAPO);
            diff.setMargin(6, Side.Top);
            detail.addWidget(diff);
        }
        catch (Exception exception)
        {
            detail.addWidget(line("Couldn't show the difference: " + exception.getMessage(), "color: #a94442;"));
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
            WText heading = new WText("Values for " + clientID + " (@@NAME@@ in a library file)", TextFormat.Plain);
            heading.setInline(false);
            heading.setAttributeValue("style", "font-weight: bold;");
            values.addWidget(heading);
            WText list = new WText(clientValues.entrySet().stream().map(entry -> "@@" + entry.getKey() + "@@ = " + entry.getValue()).reduce((left, right) -> left + "\n" + right).orElse(""), TextFormat.Plain);
            list.setInline(false);
            list.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; color: #444;");
            values.addWidget(list);
            values.addWidget(line("Set more in configuration/configuration.xml under <values>: everyone's, a tag's, or <client name=\"" + clientID + "\">.", "color: #6c757d; font-size: 12px;"));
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
