package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.resources.SelinuxService;
import com.delcyon.capo.resources.SelinuxService.SettingStatus;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * What configuration policies say about a client's SELinux - its mode, booleans and modules from the library - beside
 * how it was last read, for one client or every client. Those not so can be ticked and applied; a mode other than
 * manual has it done at the client's configuration check. Import SELinux takes in how it is now, into its own policy.
 */
public class WConfigurationSelinux extends WContainerWidget implements ClientNames, HeadedTables
{
    private String clientID;
    private final WText introduction = new WText("", TextFormat.Plain);
    private final WText result = new WText("", TextFormat.Plain);
    private final WComboBox show = new WComboBox();
    private final WPushButton apply = new WPushButton("Apply checked (0)");
    private final WPushButton importSelinux = new WPushButton("Import SELinux");
    private final WPushButton readNow = new WPushButton("Read now");
    private final WTable table = headed();
    /** client|service ticked */
    private final Set<String> ticked = new LinkedHashSet<String>();
    private final BusyButtons busy = new BusyButtons(text -> result.setText(text));

    public WConfigurationSelinux()
    {
        introduction.setInline(false);
        introduction.setAttributeValue("style", "margin: 6px 0;");
        addWidget(introduction);
        WContainerWidget bar = new WContainerWidget();
        show.addItem("Not so");
        show.addItem("Everything");
        show.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        show.changed().addListener(this, this::load);
        bar.addWidget(show);
        apply.addStyleClass("btn-primary");
        apply.setDisabled(true);
        apply.setToolTip("Put each ticked setting as its policy says (Apply)");
        apply.clicked().addListener(this, this::applyTicked);
        bar.addWidget(apply);
        importSelinux.setMargin(6, Side.Left);
        importSelinux.clicked().addListener(this, this::importNow);
        bar.addWidget(importSelinux);
        readNow.setMargin(6, Side.Left);
        readNow.setToolTip("Read what each setting is on its client now (they're compared with the last read)");
        readNow.clicked().addListener(this, this::readNow);
        bar.addWidget(readNow);
        result.setMargin(10, Side.Left);
        bar.addWidget(result);
        addWidget(bar);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: max(320px, calc(100vh - 380px)); overflow: auto; border: 1px solid #ddd; margin-top: 6px;");
        table.setAttributeValue("style", "border-collapse: collapse; width: 100%; font-size: 13px;");
        tableBox.addWidget(table);
        addWidget(tableBox);
    }

    public void setClient(String clientID)
    {
        if (java.util.Objects.equals(clientID, this.clientID) == false)
        {
            ticked.clear();
            result.setText("");
        }
        this.clientID = clientID;
        importSelinux.setToolTip((clientID == null ? "Each connected client's" : "Its") + " SELinux as it is now into its own policy: its mode at boot, the booleans set on it, and the modules added on it that are in the library - those a policy already says, or a shared one says otherwise, left as they are");
    }

    private SelinuxService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getSelinuxService();
    }

    private List<String> clients() throws Exception
    {
        return clientID != null ? List.of(clientID) : ((CapoServer) CapoApplication.getApplication()).getReleaseService().listVisibleClients();
    }

    public void load()
    {
        introduction.setText("What configuration policies say about each client's SELinux - its mode (at boot, and now where it can be), booleans (now and at boot), and modules from the SELinux library - beside how it was last read (its SELinux tab, or its configuration check). Where policies disagree about one, the one aimed most closely wins, then the higher priority. Manual: tick and Apply; another mode has it done at the client's configuration check.");
        table.clear();
        String[] headers = { "", "Client", "Setting", "Should be", "Now", "From policy", "Update mode" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        boolean everything = show.getCurrentIndex() == 1;
        int row = 1;
        int said = 0;
        try
        {
            for (String client : clients())
            {
                for (SettingStatus status : service().policyStatus(client, false))
                {
                    said++;
                    if (everything == false && status.inPlace && status.applied.tied.isEmpty())
                    {
                        continue;
                    }
                    String key = client + "|" + status.applied.wanted.key();
                    if (status.isApplicable())
                    {
                        WCheckBox tick = new WCheckBox();
                        tick.setChecked(ticked.contains(key));
                        tick.checked().addListener(this, () -> {
                            ticked.add(key);
                            updateApply();
                        });
                        tick.unChecked().addListener(this, () -> {
                            ticked.remove(key);
                            updateApply();
                        });
                        table.getElementAt(row, 0).addWidget(tick);
                    }
                    else
                    {
                        ticked.remove(key);
                    }
                    table.getElementAt(row, 1).addWidget(new WText(nameOf(client), TextFormat.Plain));
                    table.getElementAt(row, 2).addWidget(new WText(status.applied.wanted.label(), TextFormat.Plain));
                    table.getElementAt(row, 3).addWidget(new WText(status.applied.wanted.describe(), TextFormat.Plain));
                    WText nowText = new WText(status.problem.isEmpty() ? status.now : (status.now.isEmpty() ? "" : status.now + " - ") + status.problem, TextFormat.Plain);
                    nowText.setAttributeValue("style", "color: " + (status.inPlace ? "#3c763d" : status.problem.isEmpty() ? "#a94442" : "#8a6d3b") + ";");
                    if (status.read > 0)
                    {
                        nowText.setToolTip("As read " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(status.read)));
                    }
                    table.getElementAt(row, 4).addWidget(nowText);
                    StringBuilder from = new StringBuilder(status.applied.wanted.policy);
                    for (ConfigurationService.SelinuxWanted other : status.applied.overridden)
                    {
                        from.append("; beats ").append(other.policy).append(" (").append(other.describe()).append(")");
                    }
                    for (ConfigurationService.SelinuxWanted other : status.applied.tied)
                    {
                        from.append("; CONFLICT with ").append(other.policy).append(" (").append(other.describe()).append(") - same priority");
                    }
                    table.getElementAt(row, 5).addWidget(new WText(from.toString(), TextFormat.Plain));
                    table.getElementAt(row, 6).addWidget(new WText(status.update.label, TextFormat.Plain));
                    row++;
                }
            }
            if (row == 1)
            {
                table.getElementAt(1, 1).addWidget(new WText(said == 0 ? "No policy says anything about SELinux" + (clientID == null ? "" : " for " + nameOf(clientID)) + " - Import SELinux takes in how it is now" : "All " + said + " SELinux settings the policies say are so.", TextFormat.Plain));
            }
        }
        catch (Exception exception)
        {
            result.setText("Couldn't read the SELinux settings: " + exception.getMessage());
        }
        updateApply();
    }

    /** each client's settings read now (connected ones), then shown */
    private void readNow()
    {
        busy.run(readNow, "Reading SELinux", () -> {
            List<String> said = new ArrayList<String>();
            for (String client : clients())
            {
                try
                {
                    service().policyStatus(client, true);
                }
                catch (Exception exception)
                {
                    said.add(nameOf(client) + ": couldn't - " + exception.getMessage());
                }
            }
            return String.join(" | ", said);
        }, (String said) -> {
            result.setText(said);
            load();
        }, exception -> result.setText("Couldn't read: " + exception.getMessage()));
    }

    private void updateApply()
    {
        apply.setText("Apply checked (" + ticked.size() + ")");
        apply.setDisabled(ticked.isEmpty());
    }

    private void applyTicked()
    {
        Map<String, List<String>> byClient = new LinkedHashMap<String, List<String>>();
        for (String key : ticked)
        {
            byClient.computeIfAbsent(key.substring(0, key.indexOf('|')), client -> new ArrayList<String>()).add(key.substring(key.indexOf('|') + 1));
        }
        busy.run(apply, "Applying", () -> {
            List<String> said = new ArrayList<String>();
            for (Map.Entry<String, List<String>> one : byClient.entrySet())
            {
                try
                {
                    List<String> done = service().applyPolicy(one.getKey(), one.getValue());
                    said.add(nameOf(one.getKey()) + ": " + (done.isEmpty() ? "nothing to change" : String.join("; ", done)));
                }
                catch (Exception exception)
                {
                    said.add(nameOf(one.getKey()) + ": " + exception.getMessage());
                }
            }
            return String.join(" | ", said);
        }, (String said) -> {
            ticked.clear();
            result.setText(said);
            load();
        }, exception -> result.setText("Couldn't: " + exception.getMessage()));
    }

    private void importNow()
    {
        busy.run(importSelinux, "Importing SELinux", () -> {
            List<String> said = new ArrayList<String>();
            for (String client : clients())
            {
                try
                {
                    said.add(nameOf(client) + ": " + service().importToPolicy(client).describe());
                }
                catch (Exception exception)
                {
                    said.add(nameOf(client) + ": couldn't - " + exception.getMessage());
                }
            }
            return String.join(" | ", said);
        }, (String said) -> {
            result.setText(said);
            load();
        }, exception -> result.setText("Couldn't import: " + exception.getMessage()));
    }
}
