package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.configuration.ConfigurationService.LeftBehind;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * Files capo put on a client that no policy manages there any more - a rule taken out, its path changed, a policy
 * unassigned - and cleaning them up: put back what was there before capo, remove it (into the client's backups), or
 * keep it and stop tracking it. Shown under the Files view's table, only when there are some.
 */
public class WConfigurationLeftBehind extends WContainerWidget implements ClientNames, HeadedTables
{
    private static final Map<String, String> ACTIONS = new LinkedHashMap<String, String>();
    static
    {
        ACTIONS.put("", "Clean up");
        ACTIONS.put("restore", "Put back");
        ACTIONS.put("remove", "Remove");
        ACTIONS.put("keep", "Keep");
    }

    private final WText heading = new WText("", TextFormat.UnsafeXHTML);
    private final WContainerWidget body = new WContainerWidget();
    private final WText result = new WText("", TextFormat.Plain);
    private final WTable table = headed();
    private final Map<String, WPushButton> buttons = new LinkedHashMap<String, WPushButton>();
    private final BusyButtons busy = new BusyButtons(text -> result.setText(text));
    /** client|path ticked */
    private final Set<String> ticked = new LinkedHashSet<String>();
    /** client|path -> what cleaning it up said */
    private final Map<String, String> done = new LinkedHashMap<String, String>();
    private final Map<String, LeftBehind> shown = new LinkedHashMap<String, LeftBehind>();
    /** those cleaned up, as they were: their rows keep saying where they came from */
    private final Map<String, LeftBehind> cleaned = new LinkedHashMap<String, LeftBehind>();
    private String clientID;
    private boolean open = true;

    public WConfigurationLeftBehind()
    {
        setMargin(12, Side.Top);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: 600; cursor: pointer;");
        heading.setToolTip("Files capo put on clients that no policy manages there any more");
        heading.clicked().addListener(this, () -> {
            open = open == false;
            body.setHidden(open == false);
            showHeading();
        });
        addWidget(heading);
        WText about = new WText("A rule taken out of a policy, its path changed, or a policy no longer for a client leaves its file there. Clean up does what each says: puts back what was there before capo, removes what capo made (into the client's backups - nothing is deleted), keeps what was there anyway; then runs the old rule's after task (systemd-reload...). One changed on the client since capo wrote it is left alone. Put back and Remove ask twice. In an automatic update mode the configuration check cleans up on its own, except where you have to choose.", TextFormat.Plain);
        about.setInline(false);
        about.setAttributeValue("style", "font-size: 12px; color: #6c757d; margin: 2px 0 6px 0;");
        body.addWidget(about);
        WContainerWidget bar = new WContainerWidget();
        for (Map.Entry<String, String> action : ACTIONS.entrySet())
        {
            WPushButton button = new WPushButton(action.getValue() + " (0)");
            button.setMargin(6, Side.Right);
            button.setToolTip(switch (action.getKey())
            {
                case "restore" -> "Put back the copy capo kept of what was there before it wrote the file";
                case "remove" -> "Move the file into the client's backups (capo's backups directory)";
                case "keep" -> "Leave the file as it is; capo stops tracking it";
                default -> "Do what each ticked one says (What to do)";
            });
            if (action.getKey().isEmpty())
            {
                button.addStyleClass("btn-primary");
            }
            button.clicked().addListener(this, () -> cleanUp(action.getKey(), button));
            buttons.put(action.getKey(), button);
            bar.addWidget(button);
        }
        body.addWidget(bar);
        result.setInline(false);
        result.setAttributeValue("style", "margin: 4px 0;");
        body.addWidget(result);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: 300px; overflow: auto; border: 1px solid #ddd;");
        table.setAttributeValue("style", "border-collapse: collapse; width: 100%; font-size: 13px;");
        tableBox.addWidget(table);
        body.addWidget(tableBox);
        addWidget(body);
        setHidden(true);
    }

    public void setClient(String clientID)
    {
        if ((clientID == null ? "" : clientID).equals(this.clientID == null ? "" : this.clientID) == false)
        {
            ticked.clear();
            done.clear();
            cleaned.clear();
            result.setText("");
        }
        this.clientID = clientID;
    }

    private ConfigurationService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getConfigurationService();
    }

    private List<String> clients() throws Exception
    {
        return clientID != null ? List.of(clientID) : ((CapoServer) CapoApplication.getApplication()).getReleaseService().listVisibleClients();
    }

    public void load()
    {
        shown.clear();
        try
        {
            for (String client : clients())
            {
                for (LeftBehind left : service().leftBehind(client))
                {
                    shown.put(client + "|" + left.synced.path, left);
                }
            }
        }
        catch (Exception exception)
        {
            result.setText("Couldn't look for files left behind: " + exception.getMessage());
        }
        //those just cleaned up stay shown, with what was done
        Set<String> rows = new LinkedHashSet<String>(shown.keySet());
        rows.addAll(done.keySet());
        ticked.retainAll(shown.keySet());
        setHidden(rows.isEmpty());
        table.clear();
        String[] headers = { "", "Client", "Path", "From", "Before capo", "What to do" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        int row = 1;
        for (String key : rows)
        {
            String client = key.substring(0, key.indexOf('|'));
            String path = key.substring(key.indexOf('|') + 1);
            LeftBehind left = shown.get(key);
            if (left != null)
            {
                WCheckBox tick = new WCheckBox();
                tick.setChecked(ticked.contains(key));
                tick.checked().addListener(this, () -> {
                    ticked.add(key);
                    updateButtons();
                });
                tick.unChecked().addListener(this, () -> {
                    ticked.remove(key);
                    updateButtons();
                });
                table.getElementAt(row, 0).addWidget(tick);
            }
            table.getElementAt(row, 1).addWidget(new WText(nameOf(client), TextFormat.Plain));
            table.getElementAt(row, 2).addWidget(new WText(path, TextFormat.Plain));
            LeftBehind about = left != null ? left : cleaned.get(key);
            if (about != null)
            {
                String from = about.synced.rule.isEmpty() ? (about.synced.origin.equals("imported") ? "imported" : "") : about.synced.rule + (about.synced.policy.isEmpty() ? "" : " (" + about.synced.policy + ")");
                table.getElementAt(row, 3).addWidget(new WText(from + (about.synced.after.isEmpty() ? "" : "; then " + about.synced.after), TextFormat.Plain));
                table.getElementAt(row, 4).addWidget(new WText(about.synced.describeOrigin(), TextFormat.Plain));
            }
            String said = done.get(key);
            WText what = new WText(said != null ? said : left.describeSuggested(), TextFormat.Plain);
            what.setAttributeValue("style", said == null ? (left.suggested.isEmpty() ? "color: #8a6d3b;" : "") : said.startsWith("couldn't") ? "color: #a94442;" : "color: #3c763d;");
            table.getElementAt(row, 5).addWidget(what);
            row++;
        }
        showHeading();
        updateButtons();
    }

    private void showHeading()
    {
        heading.setText((open ? "&minus; " : "+ ") + "Left behind (" + shown.size() + ")");
    }

    private void updateButtons()
    {
        for (Map.Entry<String, WPushButton> button : buttons.entrySet())
        {
            int count = (int) ticked.stream().filter(key -> applies(button.getKey(), shown.get(key))).count();
            if (busy.isBusy() == false && button.getValue().getText().toString().startsWith("Really") == false)
            {
                button.getValue().setText(ACTIONS.get(button.getKey()) + " (" + count + ")");
            }
            button.getValue().setDisabled(count == 0 || busy.isBusy());
        }
    }

    /** whether an action can be done to one: Put back needs the copy from before; Clean up, something to do */
    private boolean applies(String action, LeftBehind left)
    {
        if (left == null)
        {
            return false;
        }
        return switch (action)
        {
            case "restore" -> left.synced.backup.isEmpty() == false;
            case "" -> left.suggested.isEmpty() == false;
            default -> true;
        };
    }

    private void cleanUp(String action, WPushButton button)
    {
        List<String> keys = ticked.stream().filter(key -> applies(action, shown.get(key))).toList();
        if (keys.isEmpty())
        {
            return;
        }
        //anything that changes a client is pressed twice
        boolean changes = action.equals("restore") || action.equals("remove") || (action.isEmpty() && keys.stream().anyMatch(key -> shown.get(key).suggested.equals("keep") == false));
        if (changes && button.getText().toString().startsWith("Really") == false)
        {
            button.setText("Really " + ACTIONS.get(action).toLowerCase() + " " + (keys.size() == 1 ? keys.get(0).substring(keys.get(0).indexOf('|') + 1) : keys.size() + " files") + "?");
            button.addStyleClass("btn-danger");
            eu.webtoolkit.jwt.WTimer timer = new eu.webtoolkit.jwt.WTimer();
            timer.setSingleShot(true);
            timer.setInterval(java.time.Duration.ofSeconds(8));
            timer.timeout().addListener(this, () -> {
                button.removeStyleClass("btn-danger");
                button.setText(ACTIONS.get(action) + " (0)");
                updateButtons();
            });
            timer.start();
            return;
        }
        button.removeStyleClass("btn-danger");
        button.setText(ACTIONS.get(action) + " (0)");
        //as they are now: the list may reload while they're cleaned up (an after task's run starting)
        Map<String, LeftBehind> doing = new LinkedHashMap<String, LeftBehind>();
        keys.forEach(key -> doing.put(key, shown.get(key)));
        busy.run(button, ACTIONS.get(action) + " " + keys.size(), () -> {
            //one batch per client, so each after task runs once there, when its files are done
            Map<String, Map<String, String>> byClient = new LinkedHashMap<String, Map<String, String>>();
            for (String key : keys)
            {
                byClient.computeIfAbsent(key.substring(0, key.indexOf('|')), client -> new LinkedHashMap<String, String>()).put(key.substring(key.indexOf('|') + 1), action);
            }
            Map<String, String> said = new LinkedHashMap<String, String>();
            for (Map.Entry<String, Map<String, String>> client : byClient.entrySet())
            {
                service().cleanUp(client.getKey(), client.getValue()).forEach((path, text) -> said.put(client.getKey() + "|" + path, text));
            }
            return said;
        }, (Map<String, String> said) -> {
            cleaned.putAll(doing);
            done.putAll(said);
            ticked.removeAll(said.keySet());
            long failed = said.values().stream().filter(text -> text.startsWith("couldn't")).count();
            result.setText(failed == 0 ? "Done: " + said.size() + " - each row says what was done." : failed + " of " + said.size() + " couldn't be cleaned up - each row says why.");
            load();
        }, exception -> result.setText("Couldn't clean up: " + exception.getMessage()));
    }
}
