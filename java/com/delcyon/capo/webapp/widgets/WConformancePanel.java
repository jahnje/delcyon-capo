package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.conformance.ConformanceService;
import com.delcyon.capo.conformance.ConformanceService.CheckResult;
import com.delcyon.capo.conformance.ConformanceService.Policy;
import com.delcyon.capo.conformance.ConformanceService.PolicyResult;
import com.delcyon.capo.conformance.ConformanceService.Results;
import com.delcyon.capo.conformance.ConformanceService.Test;
import com.delcyon.capo.conformance.ConformanceService.TestResult;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.RepositoryChanges.Changes;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * Conformance: on /conformance, the policies (which tests, for whom), the library of tests, and how each client did;
 * on a client, its policies' tests one by one - passed, failed (and what was seen), or couldn't be checked - with each
 * check under its test. A test or policy's name opens its file to edit; a client's, the client.
 */
public class WConformancePanel extends WContainerWidget implements QuietRefresh
{
    private static final String INK = "#191919";
    private static final String MUTED = "#666666";
    private static final String PASS = "#006c10";
    private static final String WARN = "#8a5d00";
    private static final String FAIL = "#dc3c3d";
    private static final String LINK = "color: #337ab7; cursor: pointer; text-decoration: underline;";

    private final WText title = new WText("", TextFormat.Plain);
    private final WText introduction = new WText("", TextFormat.Plain);
    private final WPushButton check = new WPushButton("Check now");
    private final WText message = new WText("", TextFormat.Plain);
    private final WContainerWidget body = new WContainerWidget();
    private final BusyButtons busy = new BusyButtons(message::setText);
    /** the client shown, or null for the library */
    private String clientID;
    private Consumer<String> openClient;
    private Consumer<String> openPath;

    public WConformancePanel()
    {
        setMargin(14);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 1.3em; font-weight: 600; margin-bottom: 4px;");
        addWidget(title);
        introduction.setInline(false);
        introduction.setAttributeValue("style", "color: " + MUTED + "; margin-bottom: 10px; max-width: 70em;");
        addWidget(introduction);
        WContainerWidget actions = new WContainerWidget();
        actions.setAttributeValue("style", "margin: 8px 0 12px 0;");
        actions.addWidget(check);
        message.setAttributeValue("style", "margin-left: 10px;");
        actions.addWidget(message);
        addWidget(actions);
        check.clicked().addListener(this, this::checkNow);
        addWidget(body);
    }

    public void setOpenClient(Consumer<String> openClient)
    {
        this.openClient = openClient;
    }

    /** opens a repository path in the tree: a test or policy's file */
    public void setOpenPath(Consumer<String> openPath)
    {
        this.openPath = openPath;
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
    }

    private ConformanceService service()
    {
        return server().getConformanceService();
    }

    /**
     * what it shows when it's next loaded (its tab shown): a client's policies and how it did, or with null
     * /conformance's policies, tests and every client's results
     */
    public void setClient(String clientID)
    {
        if (java.util.Objects.equals(this.clientID, clientID) == false)
        {
            message.setText("");
        }
        this.clientID = clientID;
    }

    @Override
    public void changed(Changes changes)
    {
        if (isVisible() && busy.isBusy() == false && (changes.touches("/conformance") || (clientID == null ? changes.getClients().isEmpty() == false : changes.touchesClient(clientID))))
        {
            load();
        }
    }

    public void load()
    {
        body.clear();
        try
        {
            if (clientID == null)
            {
                loadLibrary();
            }
            else
            {
                loadClient();
            }
        }
        catch (Exception exception)
        {
            message.setText("Couldn't read conformance: " + exception.getMessage());
        }
    }

    // ===================================== the library =====================================

    private void loadLibrary() throws Exception
    {
        title.setText("Conformance");
        introduction.setText("Tests are things a machine should be, checked by looking: a file's contents and permissions, a package and who it's from, a service, a process's user and SELinux context, or a command's result. A policy picks tests for every client, tags or clients, with values for their parameters (@@NAME@@ - the policy's, else the client's or its tags' in configuration.xml, else the test's default). Checks only look; a command check runs only where the client's policy allows commands. Each client is checked with its daily status check, or now.");
        List<String> clients = server().getReleaseService().listClients();
        Map<String, Results> results = new LinkedHashMap<String, Results>();
        for (String client : clients)
        {
            results.put(client, service().getResults(client));
        }
        List<Policy> policies = new ArrayList<Policy>();
        for (String name : service().listPolicies())
        {
            try
            {
                policies.add(service().getPolicy(name));
            }
            catch (Exception exception)
            {
                Policy broken = new Policy();
                broken.name = name;
                broken.title = "can't be read: " + exception.getMessage();
                policies.add(broken);
            }
        }
        check.setText("Check them all now");
        check.setToolTip("Runs every connected client's policies' tests now - only looking, nothing's changed");
        check.setHidden(false);

        heading("Clients");
        WTable clientTable = table("Client", "Policies", "Tests", "Checked", "");
        int row = 1;
        for (String client : clients)
        {
            List<String> names = new ArrayList<String>();
            for (Policy policy : policies)
            {
                if (policy.appliesTo(client, server().getReleaseService().getTags(client)))
                {
                    names.add(policy.name);
                }
            }
            if (names.isEmpty() && (results.get(client) == null || results.get(client).policies.isEmpty()))
            {
                continue;
            }
            Results result = results.get(client);
            String hostname = server().getReleaseService().getHostname(client);
            clientTable.getElementAt(row, 0).addWidget(link(hostname.isEmpty() || hostname.equals(client) ? client : hostname + " (" + client + ")", "Open " + client, () -> openClient(client)));
            clientTable.getElementAt(row, 1).addWidget(text(names.isEmpty() ? "none now" : String.join(", ", names)));
            clientTable.getElementAt(row, 2).addWidget(html(result == null ? muted("not checked") : result.problem.isEmpty() == false ? "<span style='color: " + WARN + ";'>" + escape(result.problem) + "</span>" : result.policies.isEmpty() ? muted("no policy then") : counts(result)));
            clientTable.getElementAt(row, 3).addWidget(html(result == null ? "" : muted(ago(result.time))));
            if (server().getOnDemandService().isConnected(client))
            {
                WPushButton one = new WPushButton("Check now");
                one.setToolTip("Runs " + client + "'s policies' tests now - only looking");
                one.clicked().addListener(this, () -> checkClients(List.of(client), one));
                clientTable.getElementAt(row, 4).addWidget(one);
            }
            row++;
        }
        if (row == 1)
        {
            clientTable.getElementAt(1, 0).addWidget(html(muted("No policy applies to any client yet: give a policy tags, clients, or Every client.")));
        }

        heading("Policies");
        WTable policyTable = table("Policy", "For", "Tests", "Results");
        row = 1;
        for (Policy policy : policies)
        {
            String uri = ConformanceService.POLICIES + "/" + policy.name + ".xml";
            policyTable.getElementAt(row, 0).addWidget(link(policy.name + (policy.title.equals(policy.name) ? "" : " - " + policy.title), "Edit " + policy.name + "'s policy", () -> open(uri)));
            policyTable.getElementAt(row, 1).addWidget(text(policy.appliesTo()));
            policyTable.getElementAt(row, 2).addWidget(text(String.join(", ", policy.tests.keySet())));
            int passed = 0, failed = 0, errors = 0;
            for (Results result : results.values())
            {
                for (PolicyResult policyResult : result == null ? List.<PolicyResult>of() : result.policies)
                {
                    if (policyResult.name.equals(policy.name))
                    {
                        for (TestResult test : policyResult.tests)
                        {
                            passed += test.result.equals("pass") ? 1 : 0;
                            failed += test.result.equals("fail") ? 1 : 0;
                            errors += test.result.equals("error") ? 1 : 0;
                        }
                    }
                }
            }
            policyTable.getElementAt(row, 3).addWidget(html(passed + failed + errors == 0 ? muted("not checked") : counts(passed, failed, errors)));
            row++;
        }
        newOne(false);

        heading("Tests");
        WTable testTable = table("Test", "Severity", "Checks", "Parameters", "In policies");
        row = 1;
        for (String name : service().listTests())
        {
            Test test = service().getTest(name);
            String uri = ConformanceService.TESTS + "/" + name + ".xml";
            WText testLink = link(name + " - " + test.title, "Edit the test " + name, () -> open(uri));
            if (test.description.isEmpty() == false)
            {
                testLink.setToolTip(test.description + "\n\nClick to edit it.");
            }
            testTable.getElementAt(row, 0).addWidget(testLink);
            testTable.getElementAt(row, 1).addWidget(text(test.severity));
            Set<String> kinds = new LinkedHashSet<String>();
            test.checks.forEach(element -> kinds.add(element.getNodeName()));
            testTable.getElementAt(row, 2).addWidget(test.problem.isEmpty() ? text(test.checks.size() + ": " + String.join(", ", kinds)) : html("<span style='color: " + FAIL + ";'>" + escape(test.problem) + "</span>"));
            List<String> parameters = new ArrayList<String>();
            test.parameters.forEach((parameter, value) -> parameters.add(parameter + (value == null ? " (no default)" : "=" + value)));
            testTable.getElementAt(row, 3).addWidget(text(String.join(", ", parameters)));
            List<String> usedBy = new ArrayList<String>();
            for (Policy policy : policies)
            {
                if (policy.tests.containsKey(name))
                {
                    usedBy.add(policy.name);
                }
            }
            testTable.getElementAt(row, 4).addWidget(html(usedBy.isEmpty() ? muted("none") : escape(String.join(", ", usedBy))));
            row++;
        }
        newOne(true);
    }

    /** a name box and New test / New policy: makes the file from a start and opens it to edit */
    private void newOne(boolean test)
    {
        WContainerWidget line = new WContainerWidget();
        line.setAttributeValue("style", "margin: 4px 0 16px 0;");
        WLineEdit name = new WLineEdit();
        name.setPlaceholderText(test ? "new-test-name" : "new-policy-name");
        name.setAttributeValue("style", "width: 16em; display: inline-block; margin-right: 6px;");
        WPushButton create = new WPushButton(test ? "New test" : "New policy");
        create.setToolTip(test ? "Makes a test in the library from a start, and opens it to edit" : "Makes a policy from a start, and opens it to edit: add <test name=\"...\"/> for each test, and who it's for");
        create.clicked().addListener(this, () -> {
            try
            {
                String uri = service().create(test, name.getText().trim());
                open(uri);
            }
            catch (Exception exception)
            {
                message.setText("Couldn't make it: " + exception.getMessage());
            }
        });
        line.addWidget(name);
        line.addWidget(create);
        body.addWidget(line);
    }

    // ===================================== a client =====================================

    private void loadClient() throws Exception
    {
        String hostname = server().getReleaseService().getHostname(clientID);
        title.setText("Conformance of " + (hostname.isEmpty() ? clientID : hostname + " (" + clientID + ")"));
        List<Policy> policies = service().policiesFor(clientID);
        Results results = service().getResults(clientID);
        List<String> names = new ArrayList<String>();
        policies.forEach(policy -> names.add(policy.name));
        introduction.setText(policies.isEmpty()
                ? "No policy applies to " + clientID + ". A policy applies to it when it names " + clientID + ", one of its tags, or every client - see Conformance at the top of the tree."
                : clientID + "'s policies: " + String.join(", ", names) + ". Their tests are run with its daily status check, or now; checks only look." + (results == null ? "" : " Last checked " + ago(results.time) + "."));
        check.setText("Check now");
        check.setToolTip("Runs " + clientID + "'s policies' tests now - only looking");
        check.setHidden(policies.isEmpty() || server().getOnDemandService().isConnected(clientID) == false);
        if (results == null)
        {
            if (policies.isEmpty() == false)
            {
                body.addWidget(html(muted("Not checked yet.")));
            }
            return;
        }
        if (results.problem.isEmpty() == false)
        {
            body.addWidget(html("<div style='color: " + FAIL + "; margin-bottom: 8px;'>" + escape(results.problem) + "</div>"));
        }
        body.addWidget(html("<div style='margin-bottom: 8px;'>" + counts(results) + "</div>"));
        for (PolicyResult policy : results.policies)
        {
            String uri = ConformanceService.POLICIES + "/" + policy.name + ".xml";
            WContainerWidget policyHeading = new WContainerWidget();
            policyHeading.setAttributeValue("style", "font-weight: 600; margin: 12px 0 4px 0;");
            policyHeading.addWidget(link(policy.name + (policy.title.equals(policy.name) ? "" : " - " + policy.title), "Edit the policy " + policy.name, () -> open(uri)));
            body.addWidget(policyHeading);
            WTable testTable = table("", "Test", "Severity", "What was seen");
            int row = 1;
            for (TestResult test : policy.tests)
            {
                testTable.getElementAt(row, 0).addWidget(html(mark(test.result)));
                WText testLink = link(test.title.isEmpty() ? test.name : test.title, "Edit the test " + test.name, () -> open(ConformanceService.TESTS + "/" + test.name + ".xml"));
                testLink.setToolTip(test.name + (test.description.isEmpty() ? "" : "\n" + test.description) + "\n\nClick to edit it.");
                testTable.getElementAt(row, 1).addWidget(testLink);
                testTable.getElementAt(row, 2).addWidget(text(test.severity));
                testTable.getElementAt(row, 3).addWidget(html(test.result.equals("pass") ? muted("passed") : "<span style='color: " + (test.result.equals("fail") ? FAIL : WARN) + ";'>" + escape(test.message) + "</span>"));
                row++;
                for (CheckResult one : test.checks)
                {
                    testTable.getElementAt(row, 0).addWidget(html(""));
                    testTable.getElementAt(row, 1).addWidget(html("<span style='padding-left: 1.5em;'>" + mark(one.result) + " <span style='color: " + MUTED + ";'>" + escape(one.what) + "</span></span>"));
                    testTable.getElementAt(row, 3).addWidget(html("<span style='color: " + MUTED + ";'>" + escape(one.observed) + "</span>" + (one.result.equals("pass") || one.message.isEmpty() ? "" : " <span style='color: " + (one.result.equals("fail") ? FAIL : WARN) + ";'>- " + escape(one.message) + "</span>")));
                    row++;
                }
            }
        }
    }

    // ===================================== checking =====================================

    private void checkNow()
    {
        if (clientID != null)
        {
            checkClients(List.of(clientID), check);
            return;
        }
        List<String> connected = new ArrayList<String>();
        try
        {
            for (String client : server().getReleaseService().listClients())
            {
                if (server().getOnDemandService().isConnected(client) && service().policiesFor(client).isEmpty() == false)
                {
                    connected.add(client);
                }
            }
        }
        catch (Exception exception)
        {
            message.setText("Couldn't list the clients: " + exception.getMessage());
            return;
        }
        if (connected.isEmpty())
        {
            message.setText("No connected client has a policy to check.");
            return;
        }
        checkClients(connected, check);
    }

    private void checkClients(List<String> clients, WPushButton button)
    {
        busy.run(button, "Checking " + (clients.size() == 1 ? clients.get(0) : clients.size() + " clients"), () -> {
            List<String> problems = java.util.Collections.synchronizedList(new ArrayList<String>());
            clients.parallelStream().forEach(client -> {
                try
                {
                    Results results = service().check(client);
                    if (results.problem.isEmpty() == false)
                    {
                        problems.add(results.problem);
                    }
                }
                catch (Exception exception)
                {
                    problems.add(client + ": " + exception.getMessage());
                }
            });
            return problems;
        }, (List<String> problems) -> {
            message.setText(problems.isEmpty() ? "Checked " + (clients.size() == 1 ? clients.get(0) : clients.size() + " clients") + "." : String.join("; ", problems));
            load();
        }, exception -> message.setText("Couldn't check: " + exception.getMessage()));
    }

    // ===================================== drawing =====================================

    private void open(String uri)
    {
        if (openPath != null)
        {
            openPath.accept(uri.replaceFirst("^repo:", ""));
        }
    }

    private void openClient(String client)
    {
        if (openClient != null)
        {
            openClient.accept(client);
        }
    }

    private void heading(String text)
    {
        WText heading = new WText(text, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-size: 1.1em; font-weight: 600; margin: 10px 0 4px 0;");
        body.addWidget(heading);
    }

    private WTable table(String... headers)
    {
        WTable table = new WTable();
        table.addStyleClass("table table-condensed table-striped");
        table.setHeaderCount(1);
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        body.addWidget(table);
        return table;
    }

    private WText link(String label, String tip, Runnable action)
    {
        WText link = new WText(label, TextFormat.Plain);
        link.setAttributeValue("style", LINK);
        link.setToolTip(tip);
        link.clicked().addListener(this, action::run);
        return link;
    }

    private WText text(String text)
    {
        return new WText(text, TextFormat.Plain);
    }

    private WText html(String html)
    {
        return new WText(html, TextFormat.UnsafeXHTML);
    }

    /** passed, failed or couldn't be checked: a mark and its color, so it isn't color alone */
    private String mark(String result)
    {
        switch (result)
        {
            case "pass":
                return "<span style='color: " + PASS + "; font-weight: 600;' title='passed'>\u2713</span>";
            case "fail":
                return "<span style='color: " + FAIL + "; font-weight: 600;' title='failed'>\u2717</span>";
            default:
                return "<span style='color: " + WARN + "; font-weight: 600;' title=\"couldn't be checked\">?</span>";
        }
    }

    private String counts(Results results)
    {
        return counts(results.count("pass"), results.count("fail"), results.count("error"));
    }

    private String counts(int passed, int failed, int errors)
    {
        List<String> parts = new ArrayList<String>();
        parts.add(mark("pass") + " " + passed + " passed");
        if (failed > 0)
        {
            parts.add(mark("fail") + " " + failed + " failed");
        }
        if (errors > 0)
        {
            parts.add(mark("error") + " " + errors + " couldn't be checked");
        }
        return "<span style='color: " + INK + ";'>" + String.join(" &#160; ", parts) + "</span>";
    }

    private String muted(String text)
    {
        return "<span style='color: " + MUTED + ";'>" + escape(text) + "</span>";
    }

    private String ago(long time)
    {
        if (time <= 0)
        {
            return "never";
        }
        long minutes = Math.max(0, (System.currentTimeMillis() - time) / 60000);
        return minutes < 1 ? "just now" : minutes < 60 ? minutes + " min ago" : minutes < 48 * 60 ? (minutes / 60) + " h ago" : (minutes / 1440) + " days ago";
    }

    private String escape(String text)
    {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }
}
