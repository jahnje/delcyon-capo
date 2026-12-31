package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.configuration.ConfigurationService.ValueSource;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.tasks.Records;
import com.delcyon.capo.tasks.TaskService;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * A client's Settings: the values its library files' @@NAME@@ placeholders are filled in with. Its own (name and
 * value: its address, its hostname...) are edited here; those it gets from everyone and from its tags (a network
 * tag such as gal-net gives GATEWAY, DNS and LOG_TARGET) are shown with where they come from, crossed out where a
 * later one replaces them. Import from the machine reads its network as it is (the read-only task network-facts)
 * and takes in what's ticked, and says which network tag its gateway belongs to.
 */
public class WClientSettingsPanel extends WContainerWidget implements ClientNames, QuietRefresh
{
    private static final String FACTS_TASK = "network-facts";

    private String clientID;
    private final WText message = new WText();
    private final WContainerWidget importBox = new WContainerWidget();
    private final WContainerWidget tableBox = new WContainerWidget();
    private final WTable table = new WTable();
    /** its own values as shown, to be saved: name -> field */
    private final Map<String, WLineEdit> own = new LinkedHashMap<String, WLineEdit>();
    private final WLineEdit newName = new WLineEdit();
    private final WLineEdit newValue = new WLineEdit();
    private final WPushButton importButton = new WPushButton("Import from the machine");
    private final eu.webtoolkit.jwt.WTimer watch = new eu.webtoolkit.jwt.WTimer();
    private String runID;
    private long runSince;
    /** a value's been changed and not saved: reading again leaves the table be */
    private boolean editing;

    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        if (clientID != null && editing == false && changes.touches("/configuration"))
        {
            load();
        }
    }

    public WClientSettingsPanel()
    {
        setMargin(10);
        WText about = new WText("Its settings: the values @@NAME@@ placeholders in library files are filled in with for it. Its own are set here - its address, its hostname; the rest come from everyone's values and its tags' (a network tag, gal-net say, gives its GATEWAY, DNS and LOG_TARGET). Its own win, then its tags', then everyone's.", TextFormat.Plain);
        about.setInline(false);
        about.setMargin(8, Side.Bottom);
        addWidget(about);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-bottom: 8px;");
        addWidget(message);

        WContainerWidget bar = new WContainerWidget();
        bar.setMargin(8, Side.Bottom);
        importButton.setToolTip("Reads its hostname, interface, address, prefix, gateway and name servers as they are now (the read-only task " + FACTS_TASK + ") and shows how they differ from its settings");
        importButton.clicked().addListener(this, this::startImport);
        bar.addWidget(importButton);
        addWidget(bar);
        addWidget(importBox);
        watch.setInterval(java.time.Duration.ofSeconds(2));
        watch.timeout().addListener(this, this::watchImport);

        tableBox.setAttributeValue("style", "max-height: max(300px, calc(100vh - 420px)); overflow: auto; border: 1px solid #ddd;");
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse;");
        tableBox.addWidget(table);
        addWidget(tableBox);

        WContainerWidget addBar = new WContainerWidget();
        addBar.setMargin(8, Side.Top);
        addBar.addWidget(new WText("New value: "));
        newName.setPlaceholderText("IPADDRESS");
        newName.setWidth(new eu.webtoolkit.jwt.WLength(180));
        addBar.addWidget(newName);
        addBar.addWidget(new WText(" = "));
        newValue.setPlaceholderText("10.10.4.50");
        newValue.setWidth(new eu.webtoolkit.jwt.WLength(260));
        addBar.addWidget(newValue);
        WPushButton add = new WPushButton("Add");
        add.setMargin(6, Side.Left);
        add.clicked().addListener(this, this::add);
        addBar.addWidget(add);
        addWidget(addBar);

        WPushButton save = new WPushButton("Save");
        save.setMargin(8, Side.Top);
        save.setToolTip("Saves its own values as they are in the table: an emptied one is taken out. Nothing on the machine changes until a file that uses them is pushed");
        save.clicked().addListener(this, this::save);
        addWidget(save);
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID) == false)
        {
            message.setText("");
            importBox.clear();
            watch.stop();
            runID = null;
            importButton.setEnabled(true);
            editing = false;
        }
        this.clientID = clientID;
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
    }

    private ConfigurationService configuration()
    {
        return server().getConfigurationService();
    }

    public void load()
    {
        try
        {
            List<ValueSource> sources = configuration().valueSources(clientID);
            table.clear();
            own.clear();
            String[] heads = { "Name", "Value", "From" };
            for (int column = 0; column < heads.length; column++)
            {
                WText head = new WText(heads[column], TextFormat.Plain);
                table.getElementAt(0, column).addWidget(head);
                table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; color: #333; position: sticky; top: 0; text-align: left; z-index: 1;");
            }
            int row = 1;
            for (ValueSource source : sources)
            {
                boolean mine = source.from().equals("the client");
                String cell = "padding: 3px 8px; border-bottom: 1px solid #eee;" + (source.overridden() ? " color: #888; text-decoration: line-through;" : "");
                table.getElementAt(row, 0).addWidget(new WText(source.name(), TextFormat.Plain));
                if (mine)
                {
                    WLineEdit field = new WLineEdit(source.value());
                    field.setWidth(new eu.webtoolkit.jwt.WLength(320));
                    field.textInput().addListener(this, () -> editing = true);
                    own.put(source.name(), field);
                    table.getElementAt(row, 1).addWidget(field);
                }
                else
                {
                    table.getElementAt(row, 1).addWidget(new WText(source.value(), TextFormat.Plain));
                }
                String from = mine ? "its own" : source.from().equals("HOSTNAME") ? "its HOSTNAME" : source.from();
                table.getElementAt(row, 2).addWidget(new WText(from + (source.overridden() ? " (replaced below)" : ""), TextFormat.Plain));
                for (int column = 0; column < 3; column++)
                {
                    table.getElementAt(row, column).setAttributeValue("style", cell);
                }
                row++;
            }
            editing = false;
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load the settings of " + clientID, exception);
            message.setText("Couldn't load: " + exception.getMessage());
        }
    }

    private void add()
    {
        String name = newName.getText().trim().toUpperCase();
        if (name.isEmpty() || newValue.getText().trim().isEmpty())
        {
            message.setText("A new value needs a name and a value.");
            return;
        }
        try
        {
            configuration().setValue("client", clientID, name, newValue.getText().trim());
            message.setText("\u2714 " + name + " = " + newValue.getText().trim() + " for " + nameOf(clientID));
            newName.setText("");
            newValue.setText("");
        }
        catch (Exception exception)
        {
            message.setText("\u2718 couldn't add " + name + ": " + exception.getMessage());
        }
        load();
    }

    private void save()
    {
        List<String> done = new ArrayList<String>();
        try
        {
            for (Map.Entry<String, WLineEdit> entry : own.entrySet())
            {
                configuration().setValue("client", clientID, entry.getKey(), entry.getValue().getText().trim());
                if (entry.getValue().getText().trim().isEmpty())
                {
                    done.add(entry.getKey() + " taken out");
                }
            }
            message.setText("\u2714 saved" + (done.isEmpty() ? "" : ": " + String.join(", ", done)) + ". Nothing on " + nameOf(clientID) + " changes until a file that uses them is pushed.");
        }
        catch (Exception exception)
        {
            message.setText("\u2718 couldn't save: " + exception.getMessage());
        }
        load();
    }

    // ------------------------------------------------------------------ importing what the machine says

    private void startImport()
    {
        importBox.clear();
        try
        {
            TaskService.Run run = server().getTaskService().run(clientID, FACTS_TASK, new LinkedHashMap<String, String>(), ((com.delcyon.capo.webapp.servlets.CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).actor("web"));
            runID = run.id;
            runSince = System.currentTimeMillis();
            importButton.setEnabled(false);
            message.setText("Reading " + nameOf(clientID) + "'s network...");
            watch.start();
        }
        catch (Exception exception)
        {
            message.setText("\u2718 couldn't read its network: " + exception.getMessage());
        }
    }

    private void watchImport()
    {
        try
        {
            TaskService.Run run = server().getTaskService().status(clientID, runID);
            if (run.isFinished() == false)
            {
                if (System.currentTimeMillis() - runSince > 120000)
                {
                    stopImport("\u2718 " + FACTS_TASK + " hadn't finished after 2 minutes; see its run on the Run tab");
                }
                return;
            }
            if (run.status.equals("done") == false)
            {
                stopImport("\u2718 " + FACTS_TASK + " " + run.status + ": " + run.message);
                return;
            }
            Map<String, String> facts = new LinkedHashMap<String, String>();
            Records records = server().getTaskService().getTask(FACTS_TASK).records;
            for (Records.Record record : records.records(run.stepOutput(0)))
            {
                facts.put(record.fields.get("name"), record.fields.getOrDefault("value", ""));
            }
            stopImport("");
            showImport(facts);
        }
        catch (Exception exception)
        {
            stopImport("\u2718 couldn't read its network: " + exception.getMessage());
        }
    }

    private void stopImport(String said)
    {
        watch.stop();
        runID = null;
        importButton.setEnabled(true);
        message.setText(said);
    }

    /** what the machine says against its settings: the differences ticked to take in, and the network tag its gateway is */
    private void showImport(Map<String, String> facts) throws Exception
    {
        importBox.clear();
        importBox.setAttributeValue("style", "border: 1px solid #ccc; padding: 8px; margin-bottom: 10px;");
        Map<String, String> current = configuration().valuesFor(clientID);
        Map<String, String> mine = configuration().valuesOf("client", clientID);
        WText title = new WText("On " + nameOf(clientID) + " now - ticked ones go into its own settings:", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-weight: bold; margin-bottom: 6px;");
        importBox.addWidget(title);
        WTable compare = new WTable();
        compare.setAttributeValue("style", "border-collapse: collapse;");
        String[] heads = { "Take", "Name", "On the machine", "Its settings" };
        for (int column = 0; column < heads.length; column++)
        {
            compare.getElementAt(0, column).addWidget(new WText(heads[column], TextFormat.Plain));
            compare.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 3px 8px; border-bottom: 2px solid #bbb; text-align: left;");
        }
        Map<String, WCheckBox> takes = new LinkedHashMap<String, WCheckBox>();
        int row = 1;
        for (Map.Entry<String, String> fact : facts.entrySet())
        {
            String name = fact.getKey();
            String setting = current.getOrDefault(name, "");
            boolean same = setting.equals(fact.getValue());
            WCheckBox take = new WCheckBox();
            //what it has already, or what a tag gives it the same, needn't be its own; the rest is offered
            take.setChecked(same == false && fact.getValue().isEmpty() == false && mine.containsKey(name) == false);
            take.setEnabled(same == false && fact.getValue().isEmpty() == false);
            takes.put(name, take);
            compare.getElementAt(row, 0).addWidget(take);
            compare.getElementAt(row, 1).addWidget(new WText(name, TextFormat.Plain));
            compare.getElementAt(row, 2).addWidget(new WText(fact.getValue(), TextFormat.Plain));
            compare.getElementAt(row, 3).addWidget(new WText(setting.isEmpty() ? "(none)" : same ? "the same" : setting, TextFormat.Plain));
            for (int column = 0; column < 4; column++)
            {
                compare.getElementAt(row, column).setAttributeValue("style", "padding: 2px 8px; border-bottom: 1px solid #eee;" + (same ? " color: #666;" : ""));
            }
            row++;
        }
        importBox.addWidget(compare);

        //the network tag whose GATEWAY is the one it uses
        String gateway = facts.getOrDefault("GATEWAY", "");
        List<String> networks = new ArrayList<String>();
        for (Map.Entry<String, Map<String, String>> tag : configuration().tagValues().entrySet())
        {
            if (gateway.isEmpty() == false && gateway.equals(tag.getValue().get("GATEWAY")))
            {
                networks.add(tag.getKey());
            }
        }
        List<String> tags = server().getReleaseService().getGivenTags(clientID);
        WCheckBox tagIt = null;
        if (networks.size() == 1 && tags.contains(networks.get(0)) == false)
        {
            tagIt = new WCheckBox("Give it the tag " + networks.get(0) + " - its gateway " + gateway + " is that network's");
            tagIt.setChecked(true);
            tagIt.setInline(false);
            tagIt.setMargin(6, Side.Top);
            importBox.addWidget(tagIt);
        }
        else
        {
            WText network = new WText(networks.isEmpty() ? "No network tag has GATEWAY " + gateway + " (a network tag's values say its gateway)" : networks.size() == 1 ? "It has its network's tag, " + networks.get(0) + "." : "More than one tag has GATEWAY " + gateway + ": " + String.join(", ", networks), TextFormat.Plain);
            network.setInline(false);
            network.setMargin(6, Side.Top);
            importBox.addWidget(network);
        }
        WCheckBox addTag = tagIt;
        WPushButton take = new WPushButton("Take the ticked ones");
        take.setMargin(8, Side.Top);
        take.clicked().addListener(this, () -> {
            List<String> taken = new ArrayList<String>();
            try
            {
                for (Map.Entry<String, WCheckBox> entry : takes.entrySet())
                {
                    if (entry.getValue().isChecked())
                    {
                        configuration().setValue("client", clientID, entry.getKey(), facts.get(entry.getKey()));
                        taken.add(entry.getKey());
                    }
                }
                if (addTag != null && addTag.isChecked())
                {
                    List<String> given = new ArrayList<String>(server().getReleaseService().getGivenTags(clientID));
                    given.add(networks.get(0));
                    server().getReleaseService().setClientRelease(clientID, given, server().getReleaseService().getPinnedRelease(clientID));
                    taken.add("the tag " + networks.get(0));
                }
                importBox.clear();
                importBox.setAttributeValue("style", "");
                message.setText(taken.isEmpty() ? "Nothing was ticked." : "\u2714 took " + String.join(", ", taken));
            }
            catch (Exception exception)
            {
                message.setText("\u2718 couldn't take them: " + exception.getMessage() + (taken.isEmpty() ? "" : " (took " + String.join(", ", taken) + ")"));
            }
            load();
        });
        importBox.addWidget(take);
        WPushButton cancel = new WPushButton("Leave them");
        cancel.setMargin(8, Side.Top);
        cancel.setMargin(6, Side.Left);
        cancel.clicked().addListener(this, () -> {
            importBox.clear();
            importBox.setAttributeValue("style", "");
        });
        importBox.addWidget(cancel);
    }
}
