package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.integrity.ScanEntry;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/**
 * Takes a client's file into the configuration library, and - checked - makes a copy rule that keeps it on clients:
 * this one, a tag's, or every client, with an owner, group and mode (filled in from the file as it is now).
 */
public class WAddToLibraryForm extends WContainerWidget
{
    private final String clientID;
    private final String path;
    private final WLineEdit libraryName = new WLineEdit();
    private final WCheckBox makeRule = new WCheckBox("and keep it on clients with a copy rule");
    private final WContainerWidget ruleFields = new WContainerWidget();
    private final WLineEdit ruleName = new WLineEdit();
    private final WComboBox forWhom = new WComboBox();
    private final WLineEdit owner = new WLineEdit();
    private final WLineEdit group = new WLineEdit();
    private final WLineEdit mode = new WLineEdit();
    private final WText result = new WText("", TextFormat.Plain);
    private final WPushButton add = new WPushButton("Add to library");
    private final BusyButtons busy = new BusyButtons(this::say);
    /** what's already kept at this path: its rules (variants), and which one this client gets */
    private final WContainerWidget existing = new WContainerWidget();
    /** the replace (library file or rule) the Add button is waiting to be clicked again for, or "" */
    private String confirming = "";

    public WAddToLibraryForm(String clientID, String path)
    {
        this.clientID = clientID;
        this.path = path;
        setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 8px 12px; margin: 6px 0;");
        WText title = new WText("Add " + path + " to the configuration library", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-weight: bold;");
        addWidget(title);
        addWidget(new WText("A file kept once on the server, to copy to clients. Use @@NAME@@ in it for what differs between clients (values are set in configuration.xml).", TextFormat.Plain));
        ConfigurationService configuration = configuration();
        existing.setInline(false);
        addWidget(existing);
        showExisting(configuration);
        WContainerWidget nameRow = row("Library name ", libraryName);
        libraryName.setText(configuration.suggestLibraryName(path));
        libraryName.setWidth(new eu.webtoolkit.jwt.WLength(380));
        libraryName.textInput().addListener(this, this::resetConfirm);
        ruleName.textInput().addListener(this, this::resetConfirm);
        addWidget(nameRow);
        makeRule.setChecked(true);
        makeRule.setMargin(6, Side.Top);
        makeRule.setInline(false);
        makeRule.checked().addListener(this, () -> ruleFields.setHidden(false));
        makeRule.unChecked().addListener(this, () -> ruleFields.setHidden(true));
        addWidget(makeRule);
        ruleFields.setMargin(18, Side.Left);
        ruleName.setText(configuration.suggestRuleName(path, ""));
        ruleFields.addWidget(row("Rule name ", ruleName));
        forWhom.addItem("on " + clientID);
        try
        {
            for (String tag : ((CapoServer) CapoApplication.getApplication()).getReleaseService().getTags(clientID))
            {
                forWhom.addItem("on every client tagged " + tag);
            }
        }
        catch (Exception exception)
        {
            //just this client and everyone, then
        }
        forWhom.addItem("on every client");
        //the names follow whom it's for: etc/redhat-release@el9 and redhat-release-el9 for the clients tagged el9
        forWhom.changed().addListener(this, this::suggestNames);
        suggestNames();
        ruleFields.addWidget(row("At " + path + " ", forWhom));
        owner.setPlaceholderText("keep");
        group.setPlaceholderText("keep");
        mode.setPlaceholderText("keep");
        owner.setWidth(new eu.webtoolkit.jwt.WLength(110));
        group.setWidth(new eu.webtoolkit.jwt.WLength(110));
        mode.setWidth(new eu.webtoolkit.jwt.WLength(70));
        WContainerWidget ownership = row("Owner ", owner);
        ownership.addWidget(new WText(" group ", TextFormat.Plain));
        ownership.addWidget(group);
        ownership.addWidget(new WText(" mode ", TextFormat.Plain));
        ownership.addWidget(mode);
        ruleFields.addWidget(ownership);
        addWidget(ruleFields);
        add.addStyleClass("btn-primary");
        add.setMargin(8, Side.Top);
        add.clicked().addListener(this, this::add);
        WContainerWidget buttons = new WContainerWidget();
        buttons.addWidget(add);
        addWidget(buttons);
        result.setInline(false);
        result.setMargin(6, Side.Top);
        addWidget(result);
        //owner, group and mode as the file has them now
        busy.run(add, "Reading its owner and mode", () -> configuration.live(clientID, path), (ScanEntry entry) -> {
            if (entry != null && "symlink".equals(entry.type))
            {
                //a link's own owner and mode (0777) aren't the file's: a push with them would put a world-writable file
                //in the link's place
                say(path + " is a symlink to " + entry.target + ": its text is the file it points to, and owner, group and mode are left as they are. To manage that file itself, add " + entry.target + " instead.");
            }
            else if (entry != null)
            {
                owner.setText(entry.owner);
                group.setText(entry.group);
                mode.setText(entry.mode);
            }
        }, exception -> say("Couldn't read its owner and mode (left as they are, then): " + exception.getMessage()));
    }

    /** "" for every client, else the tag or the client */
    private String audience()
    {
        String chosen = forWhom.getCurrentText().toString();
        if (chosen.equals("on every client"))
        {
            return "";
        }
        return chosen.startsWith("on every client tagged ") ? chosen.substring("on every client tagged ".length()) : clientID;
    }

    private void suggestNames()
    {
        ConfigurationService configuration = configuration();
        libraryName.setText(configuration.suggestLibraryName(path, audience()));
        ruleName.setText(configuration.suggestRuleName(path, audience()));
        resetConfirm();
    }

    private void resetConfirm()
    {
        confirming = "";
        add.setText("Add to library");
        add.removeStyleClass("btn-danger");
    }

    /** the rules that already put a file at this path, for whom, from which library file - and which this client gets */
    private void showExisting(ConfigurationService configuration)
    {
        existing.clear();
        try
        {
            List<ConfigurationService.Rule> variants = configuration.rulesForPath(path);
            if (variants.isEmpty())
            {
                return;
            }
            ConfigurationService.Rule gets = configuration.ruleForPath(clientID, path);
            WText heading = new WText(path + " is already kept by " + (variants.size() == 1 ? "a copy rule" : variants.size() + " copy rules") + " (the one aimed most closely at a client wins: the client, then its tag, then every client):", TextFormat.Plain);
            heading.setInline(false);
            heading.setAttributeValue("style", "margin-top: 6px; color: #31708f;");
            existing.addWidget(heading);
            for (ConfigurationService.Rule variant : variants)
            {
                WText line = new WText("\u2022 " + variant.name + ": " + variant.file + " for " + variant.appliesTo() + (variant == gets || (gets != null && gets.name.equals(variant.name)) ? "  \u2190 " + clientID + " gets this one" : ""), TextFormat.Plain);
                line.setInline(false);
                line.setAttributeValue("style", "margin-left: 12px; font-family: monospace; font-size: 12px;");
                existing.addWidget(line);
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't list the rules for " + path, exception);
        }
    }

    private WContainerWidget row(String label, eu.webtoolkit.jwt.WWidget field)
    {
        WContainerWidget row = new WContainerWidget();
        row.setMargin(4, Side.Top);
        row.addWidget(new WText(label, TextFormat.Plain));
        row.addWidget(field);
        return row;
    }

    private ConfigurationService configuration()
    {
        return ((CapoServer) CapoApplication.getApplication()).getConfigurationService();
    }

    private void say(String text)
    {
        result.setText(text);
        result.setAttributeValue("style", "margin-top: 6px; font-weight: bold; white-space: pre-wrap; color: #8a6d3b;");
    }

    private void add()
    {
        ConfigurationService configuration = configuration();
        String name = libraryName.getText().trim();
        ConfigurationService.Rule rule = null;
        if (makeRule.isChecked())
        {
            rule = new ConfigurationService.Rule();
            rule.name = ruleName.getText().trim();
            rule.file = name;
            rule.path = path;
            rule.owner = owner.getText().trim();
            rule.group = group.getText().trim();
            rule.mode = mode.getText().trim();
            String chosen = forWhom.getCurrentText().toString();
            if (chosen.equals("on every client"))
            {
                rule.all = true;
            }
            else if (chosen.startsWith("on every client tagged "))
            {
                rule.tags.add(chosen.substring("on every client tagged ".length()));
            }
            else
            {
                rule.clients.add(clientID);
            }
        }
        //never replace a library file or a rule without saying so
        try
        {
            List<String> replaces = new ArrayList<String>();
            if (configuration.getLibraryFile(name) != null)
            {
                List<String> users = new ArrayList<String>();
                for (ConfigurationService.Rule using : configuration.rulesUsing(name))
                {
                    users.add(using.name + " (" + using.appliesTo() + ")");
                }
                replaces.add("library file " + name + (users.isEmpty() ? "" : ", used by " + String.join(", ", users)));
            }
            if (rule != null)
            {
                for (ConfigurationService.Rule other : configuration.getRules())
                {
                    if (other.name.equals(rule.name))
                    {
                        replaces.add("rule " + other.name + " (" + other.file + " to " + other.path + " for " + other.appliesTo() + ")");
                    }
                }
            }
            String replacing = String.join("; ", replaces);
            if (replacing.isEmpty() == false && replacing.equals(confirming) == false)
            {
                confirming = replacing;
                add.setText("Really replace " + replacing + "?");
                add.addStyleClass("btn-danger");
                say("That replaces " + replacing + ". Click again to replace it, or change the names (or whom it's for) to add a variant beside it.");
                return;
            }
        }
        catch (Exception exception)
        {
            say("Couldn't check the library: " + exception.getMessage());
            return;
        }
        resetConfirm();
        ConfigurationService.Rule madeRule = rule;
        busy.run(add, "Adding", () -> {
            configuration.importToLibrary(clientID, path, name);
            if (madeRule != null)
            {
                configuration.saveRule(madeRule);
            }
            return name;
        }, (String added) -> {
            result.setText("Added to the library as " + added + (madeRule != null ? "; copy rule " + madeRule.name + " puts it at " + path + " for " + madeRule.appliesTo() + " - see the Configuration tab" : "") + ".");
            result.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: #3c763d; white-space: pre-wrap;");
            showExisting(configuration);
        }, exception -> {
            if (exception instanceof IllegalArgumentException == false && exception instanceof SecurityException == false)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't add " + path + " of " + clientID + " to the library", exception);
            }
            result.setText("Couldn't: " + exception.getMessage());
            result.setAttributeValue("style", "margin-top: 6px; font-weight: bold; color: #a94442; white-space: pre-wrap;");
        });
    }
}
