package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.configuration.ConfigurationService.PackageStatus;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * The packages configuration policies say a client should have (or not), beside what its last package list says it
 * has - for one client, or every client. Those not so can be ticked and installed or removed together; a mode other
 * than manual has it done at the client's configuration check.
 */
public class WConfigurationPackages extends WContainerWidget implements ClientNames, HeadedTables
{
    private String clientID;
    private final WText introduction = new WText("", TextFormat.Plain);
    private final WText result = new WText("", TextFormat.Plain);
    private final WPushButton apply = new WPushButton("Install / remove checked (0)");
    private final WTable table = headed();
    /** client|package ticked */
    private final Set<String> ticked = new LinkedHashSet<String>();
    private final BusyButtons busy = new BusyButtons(text -> result.setText(text));

    public WConfigurationPackages()
    {
        introduction.setInline(false);
        introduction.setAttributeValue("style", "margin: 6px 0;");
        addWidget(introduction);
        WContainerWidget bar = new WContainerWidget();
        apply.addStyleClass("btn-primary");
        apply.setDisabled(true);
        apply.setToolTip("Install or remove each ticked package as its policy says, one change per client (see the Packages tab for its output)");
        apply.clicked().addListener(this, this::applyTicked);
        bar.addWidget(apply);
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
    }

    private ConfigurationService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getConfigurationService();
    }

    public void load()
    {
        introduction.setText("What its configuration policies say about packages, beside what its last package list (Packages tab, Read now) says. Where policies disagree about one, the one aimed most closely wins, then the higher priority. Manual: tick and install or remove here; another mode has it done at the client's configuration check.");
        table.clear();
        String[] headers = { "", "Client", "Package", "Should be", "Now", "From policy", "Update mode" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        int row = 1;
        try
        {
            List<String> clients = clientID != null ? List.of(clientID) : ((CapoServer) CapoApplication.getApplication()).getReleaseService().listVisibleClients();
            for (String client : clients)
            {
                for (PackageStatus status : service().packageStatus(client))
                {
                    String key = client + "|" + status.applied.wanted.name;
                    if (status.inPlace == false && status.problem.isEmpty() && status.applied.tied.isEmpty())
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
                    table.getElementAt(row, 2).addWidget(new WText(status.applied.wanted.name, TextFormat.Plain));
                    table.getElementAt(row, 3).addWidget(new WText(status.applied.wanted.describe(), TextFormat.Plain));
                    String now = status.problem.isEmpty() ? (status.installed.isEmpty() ? "not installed" : String.join(", ", status.installed)) : status.problem;
                    WText nowText = new WText(now, TextFormat.Plain);
                    nowText.setAttributeValue("style", "color: " + (status.inPlace ? "#3c763d" : "#a94442") + ";");
                    table.getElementAt(row, 4).addWidget(nowText);
                    StringBuilder from = new StringBuilder(status.applied.wanted.policy);
                    for (ConfigurationService.PackageWanted other : status.applied.overridden)
                    {
                        from.append("; beats ").append(other.policy).append(" (").append(other.describe()).append(")");
                    }
                    for (ConfigurationService.PackageWanted other : status.applied.tied)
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
                table.getElementAt(1, 1).addWidget(new WText("No policy says anything about packages" + (clientID == null ? "" : " for " + nameOf(clientID)) + " - add them to a policy on the Policies view", TextFormat.Plain));
            }
        }
        catch (Exception exception)
        {
            result.setText("Couldn't read the packages: " + exception.getMessage());
        }
        updateApply();
    }

    private void updateApply()
    {
        apply.setText("Install / remove checked (" + ticked.size() + ")");
        apply.setDisabled(ticked.isEmpty());
    }

    private void applyTicked()
    {
        Map<String, List<String>> byClient = new LinkedHashMap<String, List<String>>();
        for (String key : ticked)
        {
            byClient.computeIfAbsent(key.substring(0, key.indexOf('|')), client -> new ArrayList<String>()).add(key.substring(key.indexOf('|') + 1));
        }
        busy.run(apply, "Starting", () -> {
            List<String> said = new ArrayList<String>();
            for (Map.Entry<String, List<String>> one : byClient.entrySet())
            {
                try
                {
                    com.delcyon.capo.resources.PackageService.PackageJob job = service().applyPackages(one.getKey(), one.getValue());
                    said.add(job == null ? one.getKey() + ": nothing to change" : one.getKey() + ": changing " + String.join(", ", one.getValue()));
                }
                catch (Exception exception)
                {
                    said.add(one.getKey() + ": " + exception.getMessage());
                }
            }
            return String.join("; ", said);
        }, (String said) -> {
            ticked.clear();
            result.setText(said + " - its Packages tab shows the output; its package list is read again when it's done");
            load();
        }, exception -> result.setText("Couldn't: " + exception.getMessage()));
    }
}
