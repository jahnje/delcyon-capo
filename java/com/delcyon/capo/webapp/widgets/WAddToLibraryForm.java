package com.delcyon.capo.webapp.widgets;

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
        WContainerWidget nameRow = row("Library name ", libraryName);
        libraryName.setText(configuration.suggestLibraryName(path));
        libraryName.setWidth(new eu.webtoolkit.jwt.WLength(380));
        addWidget(nameRow);
        makeRule.setChecked(true);
        makeRule.setMargin(6, Side.Top);
        makeRule.setInline(false);
        makeRule.checked().addListener(this, () -> ruleFields.setHidden(false));
        makeRule.unChecked().addListener(this, () -> ruleFields.setHidden(true));
        addWidget(makeRule);
        ruleFields.setMargin(18, Side.Left);
        ruleName.setText(path.substring(path.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_"));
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
            if (entry != null)
            {
                owner.setText(entry.owner);
                group.setText(entry.group);
                mode.setText(entry.mode);
            }
        }, exception -> say("Couldn't read its owner and mode (left as they are, then): " + exception.getMessage()));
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
