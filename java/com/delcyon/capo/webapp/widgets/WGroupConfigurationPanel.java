package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.configuration.ConfigurationService.Rule;
import com.delcyon.capo.configuration.ConfigurationService.Status;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WTableCell;
import eu.webtoolkit.jwt.WText;

/**
 * The configuration of several clients (the Group page's ticked ones): each managed path a row, each host a column -
 * the copy rule it gets there and whether its file is in place - colored as a diff; a row's detail diffs the library's
 * file (filled in for a host) with the host's, and Push puts it in place on the hosts where it isn't.
 */
public class WGroupConfigurationPanel extends WContainerWidget implements ClientNames, com.delcyon.capo.security.Secured, HeadedTables
{
    private static final long TIMEOUT = 30000;
    private static final String MUTED = " color: #6c757d;";
    private final Supplier<List<String>> ticked;
    private final Function<String, String> label;
    private final BusyButtons busy = new BusyButtons(this::notice);
    private final WPushButton check = new WPushButton("Check the ticked clients' configuration");
    private final WPushButton pushAll = new WPushButton("");
    private final WCheckBox onlyOff = new WCheckBox("only paths not in place somewhere");
    private final WText message = new WText("", TextFormat.Plain);
    /** what the last push did, a line a host */
    private final WResultLines results = new WResultLines();
    private final WText progress = new WText("", TextFormat.Plain);
    private final WTable matrix = headed();
    private final WContainerWidget detail = new WContainerWidget();

    private List<String> hosts = new ArrayList<String>();
    /** path -> host -> its status there (no entry: no rule for it there) */
    private TreeMap<String, Map<String, Status>> rows = new TreeMap<String, Map<String, Status>>();
    private String selected;
    private String detailHost;
    private boolean confirmingAll;
    private String confirmingRow;

    public WGroupConfigurationPanel(Supplier<List<String>> ticked, Function<String, String> label)
    {
        this.ticked = ticked;
        this.label = label;
        setMargin(6, Side.Top);
        WContainerWidget bar = new WContainerWidget();
        check.addStyleClass("btn-primary");
        check.clicked().addListener(this, this::checkThem);
        bar.addWidget(check);
        pushAll.setMargin(6, Side.Left);
        pushAll.setHidden(true);
        pushAll.clicked().addListener(this, () -> {
            if (confirmingAll == false)
            {
                confirmingAll = true;
                showRows();
                return;
            }
            confirmingAll = false;
            push(offTargets(null));
        });
        bar.addWidget(pushAll);
        onlyOff.setMargin(14, Side.Left);
        onlyOff.setChecked(true);
        onlyOff.checked().addListener(this, this::showRows);
        onlyOff.unChecked().addListener(this, this::showRows);
        bar.addWidget(onlyOff);
        addWidget(bar);
        progress.setInline(false);
        progress.setAttributeValue("style", "margin-top: 6px; font-size: 12px;" + MUTED);
        addWidget(progress);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        addWidget(message);
        addWidget(results);
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "max-height: 460px; overflow: auto; margin-top: 6px;");
        matrix.setAttributeValue("style", "border-collapse: collapse; font-size: 13px; width: 100%;");
        box.addWidget(matrix);
        addWidget(box);
        detail.setMargin(10, Side.Top);
        addWidget(detail);
    }

    private ConfigurationService configuration()
    {
        return ((CapoServer) CapoApplication.getApplication()).getConfigurationService();
    }

    private void notice(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #a94442;");
    }

    private void say(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #3c763d;");
    }

    /** each ticked host's rules, each checked against its file now - the hosts at once */
    private void checkThem()
    {
        results.clearLines();
        checkAgain();
    }

    /** checks them again, keeping what was pushed (results) and the path looked at */
    private void checkAgain()
    {
        List<String> clients = ticked.get();
        if (clients.isEmpty())
        {
            notice("Tick at least one client.");
            return;
        }
        message.setText("");
        Map<String, String> states = new ConcurrentHashMap<String, String>();
        clients.forEach(clientID -> states.put(clientID, "checking"));
        Map<String, List<Status>> found = new ConcurrentHashMap<String, List<Status>>();
        busy.run(check, "Checking", () -> {
            List<Thread> threads = new ArrayList<Thread>();
            for (String clientID : clients)
            {
                Thread thread = new Thread(security().carry(() -> {
                    try
                    {
                        List<Status> statuses = new ArrayList<Status>();
                        for (Rule rule : configuration().rulesFor(clientID))
                        {
                            statuses.add(configuration().status(clientID, rule));
                        }
                        found.put(clientID, statuses);
                        states.put(clientID, statuses.size() + " rule" + (statuses.size() == 1 ? "" : "s"));
                    }
                    catch (Exception exception)
                    {
                        states.put(clientID, "couldn't: " + exception.getMessage());
                    }
                }), "configuration check " + clientID);
                thread.setDaemon(true);
                threads.add(thread);
                thread.start();
            }
            for (Thread thread : threads)
            {
                thread.join();
            }
            return found;
        }, result -> {
            hosts = new ArrayList<String>(clients);
            rows = new TreeMap<String, Map<String, Status>>();
            for (String clientID : clients)
            {
                for (Status status : found.getOrDefault(clientID, List.of()))
                {
                    rows.computeIfAbsent(status.rule.path, path -> new LinkedHashMap<String, Status>()).put(clientID, status);
                }
            }
            progress.setText(describe(clients, states));
            if (selected != null && rows.containsKey(selected) == false)
            {
                selected = null;
            }
            confirmingAll = false;
            showRows();
        }, exception -> notice("Couldn't check: " + exception.getMessage()), () -> progress.setText(describe(clients, states)));
    }

    private String describe(List<String> clients, Map<String, String> states)
    {
        List<String> parts = new ArrayList<String>();
        clients.forEach(clientID -> parts.add(label.apply(clientID) + ": " + states.getOrDefault(clientID, "")));
        return String.join("   ", parts);
    }

    private boolean off(Status status)
    {
        return status != null && status.state != Status.State.same;
    }

    /** (host, status) pairs not in place: on one path, or every path (null) */
    private List<Status[]> offTargets(String path)
    {
        List<Status[]> targets = new ArrayList<Status[]>();
        rows.forEach((rowPath, byHost) -> {
            if (path == null || path.equals(rowPath))
            {
                byHost.forEach((host, status) -> {
                    if (off(status) && status.state != Status.State.unfilled)
                    {
                        targets.add(new Status[] { status });
                    }
                });
            }
        });
        return targets;
    }

    private String hostOf(Status status)
    {
        for (Map<String, Status> byHost : rows.values())
        {
            for (Map.Entry<String, Status> each : byHost.entrySet())
            {
                if (each.getValue() == status)
                {
                    return each.getKey();
                }
            }
        }
        return null;
    }

    private void showRows()
    {
        matrix.clear();
        long offCount = rows.values().stream().mapToLong(byHost -> byHost.values().stream().filter(status -> off(status) && status.state != Status.State.unfilled).count()).sum();
        pushAll.setHidden(offCount == 0);
        pushAll.setText(confirmingAll ? "Really push " + offCount + " file" + (offCount == 1 ? "" : "s") + " to the hosts where they're not in place?" : "Push everything not in place (" + offCount + ")");
        if (confirmingAll)
        {
            pushAll.addStyleClass("btn-danger");
        }
        else
        {
            pushAll.removeStyleClass("btn-danger");
        }
        if (rows.isEmpty())
        {
            detail.clear();
            if (hosts.isEmpty() == false)
            {
                say("No copy rules apply to these clients.");
            }
            return;
        }
        List<String> headers = new ArrayList<String>(List.of("Path"));
        hosts.forEach(host -> headers.add(label.apply(host)));
        for (int column = 0; column < headers.size(); column++)
        {
            matrix.getElementAt(0, column).addWidget(new WText(headers.get(column), TextFormat.Plain));
            matrix.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; white-space: nowrap;");
        }
        int row = 1;
        for (Map.Entry<String, Map<String, Status>> each : rows.entrySet())
        {
            boolean anyOff = each.getValue().values().stream().anyMatch(this::off);
            if (onlyOff.isChecked() && anyOff == false)
            {
                continue;
            }
            if (selected == null)
            {
                selected = each.getKey();
            }
            boolean allMissing = each.getValue().values().stream().allMatch(status -> status.state == Status.State.missing);
            String background = each.getKey().equals(selected) ? "#d9edf7" : anyOff == false ? (row % 2 == 0 ? "#f4f6f8" : "#ffffff") : allMissing ? "#f2dede" : "#fcf8e3";
            WTableCell pathCell = matrix.getElementAt(row, 0);
            pathCell.addWidget(new WText(each.getKey(), TextFormat.Plain));
            pathCell.setAttributeValue("style", "padding: 3px 8px; cursor: pointer; font-family: monospace; border-bottom: 1px solid #fff; background: " + background + ";");
            pathCell.clicked().addListener(this, () -> {
                selected = each.getKey();
                detailHost = null;
                confirmingRow = null;
                showRows();
            });
            int column = 1;
            for (String host : hosts)
            {
                Status status = each.getValue().get(host);
                String text = status == null ? "-" : status.state.label + " (" + status.rule.name + ")";
                String color = status == null ? " color: #9aa5b1;" : status.state == Status.State.same ? " color: #8a949e;" : status.state == Status.State.missing ? " color: #a94442; font-weight: bold;" : " color: #8a6d3b; font-weight: bold;";
                WTableCell cell = matrix.getElementAt(row, column++);
                WText cellText = new WText(text, TextFormat.Plain);
                if (status != null && status.problem.isEmpty() == false)
                {
                    cellText.setToolTip(status.problem);
                }
                cell.addWidget(cellText);
                cell.setAttributeValue("style", "padding: 3px 8px; cursor: pointer; white-space: nowrap; border-bottom: 1px solid #fff; background: " + background + ";" + color);
                cell.clicked().addListener(this, () -> {
                    selected = each.getKey();
                    detailHost = host;
                    confirmingRow = null;
                    showRows();
                });
            }
            row++;
        }
        if (row == 1)
        {
            WTableCell none = matrix.getElementAt(1, 0);
            none.setColumnSpan(headers.size());
            none.addWidget(new WText("Every managed file is in place on every ticked host.", TextFormat.Plain));
            none.setAttributeValue("style", "padding: 4px 8px; color: #3c763d; font-weight: bold;");
        }
        showDetail();
    }

    private void showDetail()
    {
        detail.clear();
        Map<String, Status> byHost = selected == null ? null : rows.get(selected);
        if (byHost == null || byHost.isEmpty())
        {
            return;
        }
        List<String> withRule = new ArrayList<String>(byHost.keySet());
        if (detailHost == null || withRule.contains(detailHost) == false)
        {
            detailHost = withRule.stream().filter(host -> off(byHost.get(host))).findFirst().orElse(withRule.get(0));
        }
        Status status = byHost.get(detailHost);
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "border: 1px solid #ddd; padding: 10px 14px;");
        WText title = new WText(selected, TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-family: monospace; font-weight: bold; font-size: 15px;");
        box.addWidget(title);
        WContainerWidget bar = new WContainerWidget();
        bar.setMargin(6, Side.Top);
        bar.addWidget(new WText("On ", TextFormat.Plain));
        WComboBox chooser = new WComboBox();
        withRule.forEach(host -> chooser.addItem(label.apply(host) + " - " + byHost.get(host).state.label));
        chooser.setCurrentIndex(withRule.indexOf(detailHost));
        chooser.changed().addListener(this, () -> {
            detailHost = withRule.get(chooser.getCurrentIndex());
            showDetail();
        });
        bar.addWidget(chooser);
        bar.addWidget(new WText(" by rule " + status.rule.name + " (" + named(status.rule.appliesTo()) + "), from " + status.rule.file + (status.followed.isEmpty() ? "" : " - through its symlink to " + status.followed), TextFormat.Plain));
        List<Status[]> rowTargets = offTargets(selected);
        if (rowTargets.isEmpty() == false)
        {
            boolean confirming = selected.equals(confirmingRow);
            List<String> names = new ArrayList<String>();
            rowTargets.forEach(target -> names.add(label.apply(hostOf(target[0]))));
            WPushButton push = new WPushButton(confirming ? "Really push it to " + String.join(", ", names) + "?" : "Push it where it's not in place (" + rowTargets.size() + ")");
            push.setMargin(10, Side.Left);
            if (confirming)
            {
                push.addStyleClass("btn-danger");
            }
            push.clicked().addListener(this, () -> {
                if (selected.equals(confirmingRow) == false)
                {
                    confirmingRow = selected;
                    showDetail();
                    return;
                }
                confirmingRow = null;
                push(rowTargets);
            });
            bar.addWidget(push);
        }
        box.addWidget(bar);
        if (status.problem.isEmpty() == false || status.differences.isEmpty() == false)
        {
            WText problem = new WText(status.state.label + (status.problem.isEmpty() ? "" : " - " + status.problem) + (status.differences.isEmpty() ? "" : " - " + String.join(", ", status.differences)), TextFormat.Plain);
            problem.setInline(false);
            problem.setAttributeValue("style", "margin-top: 6px; color: #8a6d3b; font-weight: bold;");
            box.addWidget(problem);
        }
        box.addWidget(new WEntryDiff("library: " + status.rule.file + " (filled in for " + label.apply(detailHost) + ")", null, status.filled == null ? null : status.filled.content, label.apply(detailHost), status.onClient, status.clientContent, false));
        detail.addWidget(box);
    }

    /** puts each file in place on its host, one after another */
    private void push(List<Status[]> targets)
    {
        if (targets.isEmpty())
        {
            return;
        }
        List<Object[]> done = new ArrayList<Object[]>();
        List<String[]> work = new ArrayList<String[]>();
        targets.forEach(target -> work.add(new String[] { hostOf(target[0]), target[0].rule.name }));
        CapoApplication.logger.log(Level.INFO, "Configuration pushed from the web pages: " + work.stream().map(each -> each[1] + " to " + each[0]).toList());
        busy.run(pushAll, "Pushing", () -> {
            for (Status[] target : targets)
            {
                String host = hostOf(target[0]);
                try
                {
                    done.add(new Object[] { true, host, target[0].rule.path, configuration().push(host, target[0].rule) });
                }
                catch (Exception exception)
                {
                    done.add(new Object[] { false, host, target[0].rule.path, "Couldn't push " + target[0].rule.name + ": " + exception.getMessage() });
                }
            }
            return done;
        }, result -> {
            message.setText("");
            results.clearLines();
            for (Object[] each : done)
            {
                results.add((Boolean) each[0], label.apply((String) each[1]), (String) each[2], (String) each[3]);
            }
            //and how they are now, without being asked
            checkAgain();
        }, exception -> notice("Couldn't push: " + exception.getMessage()));
    }
}
