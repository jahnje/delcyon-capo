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
        if (isVisible() && busy.isBusy() == false && (changes.touches("/compliance") || (clientID == null ? changes.getClients().isEmpty() == false : changes.touchesClient(clientID))))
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
            message.setText("Couldn't read compliance: " + exception.getMessage());
        }
    }

    // ===================================== the library =====================================

    private void loadLibrary() throws Exception
    {
        title.setText("Compliance");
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
        title.setText("Compliance of " + (hostname.isEmpty() ? clientID : hostname + " (" + clientID + ")"));
        List<Policy> policies = service().policiesFor(clientID);
        Results results = service().getResults(clientID);
        List<String> names = new ArrayList<String>();
        policies.forEach(policy -> names.add(policy.name));
        introduction.setText(policies.isEmpty()
                ? "No policy applies to " + clientID + ". A policy applies to it when it names " + clientID + ", one of its tags, or every client - see Compliance at the top of the tree."
                : clientID + "'s policies: " + String.join(", ", names) + ". Their tests are run with its daily status check, or now; checks only look." + (results == null ? "" : " Last checked " + ago(results.time) + "."));
        check.setText("Check now");
        check.setToolTip("Runs " + clientID + "'s policies' tests now - only looking");
        check.setHidden(policies.isEmpty() || server().getOnDemandService().isConnected(clientID) == false);
        showConformance(policies, results);
        showAssigning(policies);
        if (results == null)
        {
            return;
        }
        if (results.problem.isEmpty() == false)
        {
            body.addWidget(html("<div style='color: " + FAIL + "; margin-bottom: 8px;'>" + escape(results.problem) + "</div>"));
        }
        heading("Its tests, one by one");
        showTests(policies, results);
    }

    /** which of a client's tests the tree shows: all, pass, fail, error or ignored */
    private String filter = "all";
    /** the tree's rows opened or closed by hand (policy, or policy/test), kept while it's reloaded */
    private final java.util.Map<String, Boolean> opened = new java.util.HashMap<String, Boolean>();

    /** one test's line in the tree: how it did (or ignored here), from the results or, ignored, from its policy */
    private record TestLine(PolicyResult policy, TestResult test, boolean ignored) {}

    /**
     * A client's tests as a tree table: each policy, its tests, and each test's checks, opened and closed with +/-, and
     * filtered by how they did - or the policies' tests ignored on this client.
     */
    private void showTests(List<Policy> policies, Results results) throws Exception
    {
        Set<String> ignored = service().skippedTests(clientID);
        Set<String> ownTests = service().ownTests(clientID);
        String ownPolicy = service().clientPolicyName(clientID);
        java.util.Map<String, Policy> byName = new java.util.HashMap<String, Policy>();
        policies.forEach(policy -> byName.put(policy.name, policy));
        //each policy's lines: its checked tests (less those since removed) and its tests ignored here
        java.util.Map<PolicyResult, List<TestLine>> lines = new java.util.LinkedHashMap<PolicyResult, List<TestLine>>();
        for (PolicyResult policy : results.policies)
        {
            List<TestLine> mine = new ArrayList<TestLine>();
            Set<String> listed = new LinkedHashSet<String>();
            for (TestResult test : policy.tests)
            {
                if (policy.name.equals(ownPolicy) && ownTests.contains(test.name) == false)
                {
                    continue;
                }
                boolean ignoredHere = ignored.contains(test.name) && policy.name.equals(ownPolicy) == false;
                mine.add(new TestLine(policy, test, ignoredHere));
                listed.add(test.name);
            }
            Policy definition = byName.get(policy.name);
            if (definition != null && policy.name.equals(ownPolicy) == false)
            {
                //ignored since before its last check: not in its results, so from the policy and the library
                for (String name : definition.tests.keySet())
                {
                    if (ignored.contains(name) && listed.contains(name) == false)
                    {
                        TestResult test = new TestResult();
                        test.name = name;
                        try
                        {
                            Test library = service().getTest(name);
                            test.title = library.title;
                            test.severity = library.severity;
                            test.description = library.description;
                        }
                        catch (Exception exception)
                        {
                            test.title = name;
                        }
                        test.result = "";
                        mine.add(new TestLine(policy, test, true));
                    }
                }
            }
            lines.put(policy, mine);
        }
        //the filter, with how many of each
        int[] counts = new int[5];
        String[] kinds = { "all", "pass", "fail", "error", "ignored" };
        String[] labels = { "All", "Passed", "Failed", "Couldn't be checked", "Ignored" };
        for (List<TestLine> mine : lines.values())
        {
            for (TestLine line : mine)
            {
                counts[0]++;
                counts[line.ignored() ? 4 : line.test().result.equals("pass") ? 1 : line.test().result.equals("fail") ? 2 : 3]++;
            }
        }
        WContainerWidget filters = new WContainerWidget();
        filters.addStyleClass("btn-group");
        filters.setAttributeValue("style", "margin-bottom: 8px;");
        for (int index = 0; index < kinds.length; index++)
        {
            String kind = kinds[index];
            String marker = kind.equals("all") ? "" : kind.equals("ignored") ? "\u2013 " : kind.equals("pass") ? "\u2713 " : kind.equals("fail") ? "\u2717 " : "? ";
            WPushButton button = new WPushButton(marker + labels[index] + " " + counts[index]);
            button.addStyleClass("btn-sm");
            if (kind.equals(filter))
            {
                button.addStyleClass("active");
                button.addStyleClass("btn-primary");
            }
            button.setToolTip(kind.equals("all") ? "Every test" : kind.equals("ignored") ? "Its policies' tests ignored on " + clientID + " - they aren't run here" : "Just the tests that " + labels[index].toLowerCase());
            button.clicked().addListener(this, () -> {
                filter = kind;
                load();
            });
            filters.addWidget(button);
        }
        body.addWidget(filters);
        WTable tree = table("Test", "Severity", "What was seen", "");
        tree.setAttributeValue("style", "width: 100%;");
        int row = 1;
        boolean any = false;
        for (java.util.Map.Entry<PolicyResult, List<TestLine>> entry : lines.entrySet())
        {
            PolicyResult policy = entry.getKey();
            List<TestLine> shown = new ArrayList<TestLine>();
            for (TestLine line : entry.getValue())
            {
                if (filter.equals("all") || (filter.equals("ignored") ? line.ignored() : line.ignored() == false && line.test().result.equals(filter)))
                {
                    shown.add(line);
                }
            }
            if (shown.isEmpty())
            {
                continue;
            }
            any = true;
            //the policy's row
            String policyKey = policy.name;
            boolean policyOpen = opened.getOrDefault(policyKey, true);
            int policyRow = row++;
            List<Integer> policyRows = new ArrayList<Integer>();
            WContainerWidget policyCell = new WContainerWidget();
            WText policyToggle = toggle(policyOpen);
            policyCell.addWidget(policyToggle);
            WText policyLink = link(policy.name + (policy.title.equals(policy.name) ? "" : " - " + policy.title), "Edit the policy " + policy.name, () -> open(ConformanceService.POLICIES + "/" + policy.name + ".xml"));
            policyLink.setAttributeValue("style", LINK + " font-weight: 600;");
            policyCell.addWidget(policyLink);
            tree.getElementAt(policyRow, 0).addWidget(policyCell);
            int passed = 0, failed = 0, errors = 0, ignoring = 0;
            for (TestLine line : entry.getValue())
            {
                if (line.ignored())
                {
                    ignoring++;
                }
                else if (line.test().result.equals("pass"))
                {
                    passed++;
                }
                else if (line.test().result.equals("fail"))
                {
                    failed++;
                }
                else
                {
                    errors++;
                }
            }
            tree.getElementAt(policyRow, 2).addWidget(html(counts(passed, failed, errors) + (ignoring > 0 ? " &#160; " + muted("\u2013 " + ignoring + " ignored") : "")));
            tree.getElementAt(policyRow, 2).setColumnSpan(2);
            for (TestLine line : shown)
            {
                TestResult test = line.test();
                String testKey = policy.name + "/" + test.name;
                //open: a test that didn't pass, unless closed by hand
                boolean testOpen = opened.getOrDefault(testKey, line.ignored() == false && test.result.equals("pass") == false);
                int testRow = row++;
                policyRows.add(testRow);
                List<Integer> checkRows = new ArrayList<Integer>();
                WContainerWidget testCell = new WContainerWidget();
                testCell.setAttributeValue("style", "padding-left: 1.6em;");
                WText testToggle = toggle(testOpen);
                if (line.ignored() || test.checks.isEmpty())
                {
                    testToggle.setAttributeValue("style", "visibility: hidden; display: inline-block; width: 1.4em;");
                }
                testCell.addWidget(testToggle);
                testCell.addWidget(html((line.ignored() ? "<span style='color: " + MUTED + "; font-weight: 600;' title='ignored here'>\u2013</span>" : mark(test.result)) + " "));
                WText testLink = link(test.title.isEmpty() ? test.name : test.title, "Edit the test " + test.name, () -> open(ConformanceService.TESTS + "/" + test.name + ".xml"));
                testLink.setToolTip(test.name + (test.description.isEmpty() ? "" : "\n" + test.description) + "\n\nClick to edit it.");
                if (line.ignored())
                {
                    testLink.setAttributeValue("style", LINK + " color: " + MUTED + ";");
                }
                testCell.addWidget(testLink);
                tree.getElementAt(testRow, 0).addWidget(testCell);
                tree.getElementAt(testRow, 1).addWidget(text(test.severity));
                tree.getElementAt(testRow, 2).addWidget(html(line.ignored() ? muted("ignored on " + clientID + " - " + policy.name + " still runs it on its other clients")
                        : test.result.equals("pass") ? muted("passed") : "<span style='color: " + (test.result.equals("fail") ? FAIL : WARN) + ";'>" + escape(test.message) + "</span>"));
                tree.getElementAt(testRow, 3).addWidget(testAction(line, ownPolicy));
                if (line.ignored() == false)
                {
                    for (CheckResult one : test.checks)
                    {
                        int checkRow = row++;
                        checkRows.add(checkRow);
                        policyRows.add(checkRow);
                        tree.getElementAt(checkRow, 0).addWidget(html("<div style='padding-left: 4.6em;'>" + mark(one.result) + " " + checkWhat(one) + "</div>"));
                        tree.getElementAt(checkRow, 2).addWidget(html(seen(one)));
                        tree.getElementAt(checkRow, 2).setColumnSpan(2);
                        tree.getRowAt(checkRow).setHidden(policyOpen == false || testOpen == false);
                    }
                }
                tree.getRowAt(testRow).setHidden(policyOpen == false);
                testToggle.clicked().addListener(this, () -> {
                    boolean open = opened.getOrDefault(testKey, testOpen) == false;
                    opened.put(testKey, open);
                    testToggle.setText(open ? "\u2212" : "+");
                    checkRows.forEach(checkRow -> tree.getRowAt(checkRow).setHidden(open == false));
                });
            }
            policyToggle.clicked().addListener(this, () -> {
                boolean open = opened.getOrDefault(policyKey, true) == false;
                opened.put(policyKey, open);
                policyToggle.setText(open ? "\u2212" : "+");
                if (open == false)
                {
                    policyRows.forEach(hidden -> tree.getRowAt(hidden).setHidden(true));
                }
                else
                {
                    //the tests, and the checks of the tests that are open
                    load();
                }
            });
        }
        if (any == false)
        {
            tree.getElementAt(1, 0).addWidget(html(muted(filter.equals("ignored") ? "No test is ignored on " + clientID + "." : "No test here is in that state.")));
            tree.getElementAt(1, 0).setColumnSpan(4);
        }
    }

    /** a tree row's +/- */
    private WText toggle(boolean open)
    {
        WText toggle = new WText(open ? "\u2212" : "+", TextFormat.Plain);
        toggle.setAttributeValue("style", "display: inline-block; width: 1.4em; font-weight: 600; cursor: pointer; color: #337ab7;");
        toggle.setToolTip("Open or close it");
        return toggle;
    }

    /** Remove for a test added for the client alone; Ignore for a policy's; Stop ignoring for one ignored */
    private WPushButton testAction(TestLine line, String ownPolicy)
    {
        String test = line.test().name;
        String policy = line.policy().name;
        boolean own = policy.equals(ownPolicy);
        WPushButton button = new WPushButton(line.ignored() ? "Stop ignoring" : own ? "Remove" : "Ignore");
        button.addStyleClass("btn-xs");
        button.setToolTip(line.ignored() ? "Run " + test + " on " + clientID + " again"
                : own ? "Take " + test + " out of " + clientID + "'s own tests"
                : "Don't run " + test + " on " + clientID + " - " + policy + " keeps it for its other clients");
        button.clicked().addListener(this, () -> busy.run(button, line.ignored() ? "Putting it back" : own ? "Removing" : "Ignoring",
                () -> line.ignored() ? service().skip(clientID, test, false) : service().removeTest(clientID, test, policy), (String said) -> {
                    load();
                    message.setText(said);
                }, exception -> message.setText("Couldn't change it: " + exception.getMessage())));
        return button;
    }

    private static final String CODE = "font-family: monospace; font-size: 12px;";

    /** a check: its kind as a label, what it looks at as code, and each thing it expects as a chip */
    private String checkWhat(CheckResult check)
    {
        if (check.target.isEmpty() && check.conditions.isEmpty())
        {
            //results from before the parts were kept
            return "<span style='color: " + MUTED + ";'>" + escape(check.what) + "</span>";
        }
        StringBuilder html = new StringBuilder();
        html.append("<span style='font-size: 11px; text-transform: uppercase; letter-spacing: 0.04em; color: ").append(MUTED).append("; border: 1px solid #ccd; border-radius: 3px; padding: 0 4px; margin-right: 6px;'>").append(escape(check.kind)).append("</span>");
        if (check.target.isEmpty() == false)
        {
            html.append("<span style='").append(CODE).append(" font-weight: 600; color: ").append(INK).append(";'>").append(escape(check.target)).append("</span>");
        }
        for (String condition : check.conditions)
        {
            int equals = condition.indexOf('=');
            String name = equals < 0 ? "" : condition.substring(0, equals);
            String value = equals < 0 ? condition : condition.substring(equals + 1);
            html.append(" <span style='display: inline-block; background: #eef1f5; border-radius: 10px; padding: 0 8px; margin: 1px 0 1px 4px; white-space: nowrap;'>");
            if (name.isEmpty() == false)
            {
                html.append("<span style='font-size: 11px; color: ").append(MUTED).append(";'>").append(escape(name)).append(" </span>");
            }
            html.append("<span style='").append(CODE).append("'>").append(escape(value)).append("</span></span>");
        }
        return html.toString();
    }

    /** an owner, group and mode the client put first: file root:root 0644 */
    private static final java.util.regex.Pattern FILE_META = java.util.regex.Pattern.compile("^(file|directory|symlink|other) (\\S+:\\S+) ([0-7]{3,4})$");
    /** a package as the client saw it: name version-release (vendor) */
    private static final java.util.regex.Pattern PACKAGE_SEEN = java.util.regex.Pattern.compile("^(\\S+) (\\S+)(?: \\((.*)\\))?$");
        /** what the client quotes from the thing itself */
    private static final java.util.regex.Pattern QUOTED = java.util.regex.Pattern.compile("^(it reads|it has|has): (.*)$", java.util.regex.Pattern.DOTALL);

    /**
     * What was seen, as labelled fields rather than a sentence: a file's type, owner and mode, its content (what was
     * read, or the line found) in a code box, anything else as a value - and, under them, why it failed.
     */
    private String seen(CheckResult check)
    {
        StringBuilder html = new StringBuilder("<div style='display: flex; flex-wrap: wrap; gap: 4px 16px; align-items: flex-start;'>");
        String observed = check.observed;
        //"it reads: 0 - no line matches ^1": the reason is shown below, on its own
        if (check.message.isEmpty() == false && observed.endsWith(" - " + check.message))
        {
            observed = observed.substring(0, observed.length() - check.message.length() - 3);
        }
        for (String part : observed.split("; "))
        {
            if (part.isBlank())
            {
                continue;
            }
            java.util.regex.Matcher meta = FILE_META.matcher(part.trim());
            java.util.regex.Matcher quoted = QUOTED.matcher(part.trim());
            if (meta.matches())
            {
                html.append(field("type", escape(meta.group(1)), false));
                html.append(field("owner", escape(meta.group(2)), true));
                html.append(field("mode", escape(meta.group(3)), true));
            }
            else if (quoted.matches())
            {
                String label = switch (quoted.group(1))
                {
                    case "it reads" -> "content";
                    case "has" -> "matching line";
                    default -> "line it shouldn't have";
                };
                html.append(field(label, "<code style='" + CODE + " background: #f4f5f7; border: 1px solid #e1e4e8; border-radius: 3px; padding: 0 5px; color: " + INK + "; white-space: pre-wrap; word-break: break-all;'>" + escape(quoted.group(2)) + "</code>", false));
            }
            else if (check.kind.equals("package") && part.trim().equals("not installed"))
            {
                html.append(field("installed", "no", false));
            }
            else if (check.kind.equals("package") && PACKAGE_SEEN.matcher(part.trim()).matches())
            {
                java.util.regex.Matcher seenPackage = PACKAGE_SEEN.matcher(part.trim());
                seenPackage.matches();
                html.append(field("version", escape(seenPackage.group(2)), true));
                if (seenPackage.group(3) != null)
                {
                    html.append(field("vendor", escape(seenPackage.group(3)), false));
                }
            }
            else if (check.kind.equals("service") && part.trim().matches("(enabled|disabled|static|masked|[a-z-]+), [a-z-]+"))
            {
                String[] states = part.trim().split(", ");
                html.append(field("at boot", escape(states[0]), false));
                html.append(field("now", escape(states[1]), false));
            }
            else
            {
                html.append(field("seen", escape(part.trim()), false));
            }
        }
        html.append("</div>");
        if (check.result.equals("pass") == false && check.message.isEmpty() == false)
        {
            html.append("<div style='color: ").append(check.result.equals("fail") ? FAIL : WARN).append("; margin-top: 3px;'>").append(check.result.equals("fail") ? "\u2717 " : "! ").append(escape(check.message)).append("</div>");
        }
        return html.toString();
    }

    /** a small grey label over its value */
    private String field(String label, String valueHtml, boolean monospace)
    {
        return "<div><div style='font-size: 10px; text-transform: uppercase; letter-spacing: 0.05em; color: " + MUTED + ";'>" + escape(label) + "</div><div style='color: " + INK + ";" + (monospace ? " " + CODE : "") + "'>" + valueHtml + "</div></div>";
    }

    /** how conformant it is: of each policy's tests, how many passed - and all of them together */
    private void showConformance(List<Policy> policies, Results results)
    {
        if (policies.isEmpty())
        {
            return;
        }
        if (results == null)
        {
            body.addWidget(html("<div style='margin-bottom: 10px;'>" + muted("Not checked yet: Check now to see how compliant it is.") + "</div>"));
            return;
        }
        int passed = results.count("pass"), failed = results.count("fail"), errors = results.count("error");
        int total = passed + failed + errors;
        StringBuilder html = new StringBuilder("<div style='display: flex; align-items: baseline; gap: 14px; margin-bottom: 6px;'>");
        html.append("<span style='font-size: 2em; font-weight: 600; color: ").append(INK).append(";'>").append(total == 0 ? "\u2014" : percent(passed, total) + "%").append("</span>");
        html.append("<span>").append(escape("compliant: " + passed + " of " + total + " tests passed")).append(errors > 0 ? muted(" (" + errors + " couldn't be checked - they count against it)") : "").append(muted(", checked " + ago(results.time))).append("</span></div>");
        //rows of divs, not a table: the site's tables are grey
        html.append("<div style='display: grid; grid-template-columns: max-content 190px max-content max-content; gap: 4px 12px; align-items: center; margin-bottom: 14px;'>");
        for (PolicyResult policy : results.policies)
        {
            int policyPassed = 0;
            for (TestResult test : policy.tests)
            {
                policyPassed += test.result.equals("pass") ? 1 : 0;
            }
            int policyTotal = policy.tests.size();
            int policyFailed = (int) policy.tests.stream().filter(test -> test.result.equals("fail")).count();
            int policyErrors = policyTotal - policyPassed - policyFailed;
            int percent = policyTotal == 0 ? 100 : percent(policyPassed, policyTotal);
            html.append("<span style='font-weight: 600;'>").append(escape(policy.name + (policy.title.equals(policy.name) ? "" : " - " + policy.title))).append("</span>");
            html.append("<span>").append(meter(percent)).append("</span>");
            html.append("<span style='text-align: right; font-weight: 600;'>").append(policyTotal == 0 ? "\u2014" : percent + "%").append("</span>");
            html.append("<span>").append(counts(policyPassed, policyFailed, policyErrors)).append("</span>");
        }
        html.append("</div>");
        body.addWidget(html(html.toString()));
    }

    private int percent(int part, int whole)
    {
        return whole == 0 ? 0 : (int) Math.floor(part * 100.0 / whole);
    }

    /** a bar: green for what passed, on a pale track */
    private String meter(int percent)
    {
        String color = percent >= 100 ? PASS : percent >= 70 ? WARN : FAIL;
        return "<span style='display: inline-block; width: 180px; height: 10px; background: #e8eaed; border-radius: 5px; vertical-align: middle;'>"
                + "<span style='display: block; width: " + Math.max(0, Math.min(100, percent)) + "%; height: 10px; background: " + color + "; border-radius: 5px;'></span></span>";
    }

    /** which policies apply to it (assign or take one off), and tests chosen for it alone */
    private void showAssigning(List<Policy> applying) throws Exception
    {
        heading("Policies and tests for it");
        List<String> tags = server().getReleaseService().getTags(clientID);
        String own = service().clientPolicyName(clientID);
        WTable table = table("Policy", "Applies to it", "");
        int row = 1;
        for (String name : service().listPolicies())
        {
            //another client's own tests aren't a policy to choose
            if (name.startsWith("client-") || name.equals(own))
            {
                continue;
            }
            Policy policy = service().getPolicy(name);
            table.getElementAt(row, 0).addWidget(link(name + (policy.title.equals(name) ? "" : " - " + policy.title), "Edit the policy " + name, () -> open(ConformanceService.POLICIES + "/" + name + ".xml")));
            boolean named = policy.clients.contains(clientID);
            boolean applies = policy.appliesTo(clientID, tags);
            List<String> how = new ArrayList<String>();
            if (named)
            {
                how.add("named");
            }
            if (policy.all)
            {
                how.add("every client");
            }
            tags.stream().filter(policy.tags::contains).forEach(tag -> how.add("tag " + tag));
            table.getElementAt(row, 1).addWidget(html(applies ? "<span style='color: " + PASS + ";'>\u2713</span> " + escape(String.join(", ", how)) : muted("no - " + policy.tests.size() + " tests, for " + policy.appliesTo())));
            WPushButton change = new WPushButton(named ? "Take it off" : "Assign");
            change.addStyleClass("btn-xs");
            change.setToolTip(named ? "Stops " + name + " naming " + clientID + (how.size() > 1 ? " (it still applies by " + String.join(", ", how.subList(1, how.size())) + ")" : "") : "Names " + clientID + " in " + name + ", so its tests are checked here");
            change.clicked().addListener(this, () -> busy.run(change, named ? "Taking it off" : "Assigning", () -> service().assign(name, clientID, named == false), (String said) -> {
                load();
                message.setText(said);
            }, exception -> message.setText("Couldn't change it: " + exception.getMessage())));
            table.getElementAt(row, 2).addWidget(change);
            row++;
        }
        if (row == 1)
        {
            table.getElementAt(1, 0).addWidget(html(muted("No policies yet - add one under Compliance at the top of the tree.")));
        }
        //tests for it alone: its own policy
        Policy mine = service().listPolicies().contains(own) ? service().getPolicy(own) : null;
        WContainerWidget tests = new WContainerWidget();
        tests.setAttributeValue("style", "margin: 6px 0 16px 0;");
        tests.addWidget(html("<div style='font-weight: 600; margin-bottom: 4px;'>" + escape("Tests for " + clientID + " alone") + " " + muted("(kept in the policy " + own + ")") + "</div>"));
        if (mine != null)
        {
            for (String test : mine.tests.keySet())
            {
                WContainerWidget line = new WContainerWidget();
                line.setAttributeValue("style", "margin: 2px 0;");
                line.addWidget(link(test, "Edit the test " + test, () -> open(ConformanceService.TESTS + "/" + test + ".xml")));
                WPushButton remove = new WPushButton("Remove");
                remove.addStyleClass("btn-xs");
                remove.setAttributeValue("style", "margin-left: 8px;");
                remove.clicked().addListener(this, () -> busy.run(remove, "Removing", () -> service().chooseTest(clientID, test, false), (String said) -> {
                    load();
                    message.setText(said);
                }, exception -> message.setText("Couldn't remove it: " + exception.getMessage())));
                line.addWidget(remove);
                tests.addWidget(line);
            }
        }
        //its policies' tests ignored here, on it alone
        for (String test : service().skippedTests(clientID))
        {
            WContainerWidget line = new WContainerWidget();
            line.setAttributeValue("style", "margin: 2px 0;");
            line.addWidget(html("<span style='text-decoration: line-through; color: " + MUTED + ";'>" + escape(test) + "</span> " + muted("ignored here - its policies still run it on their other clients")));
            WPushButton back = new WPushButton("Stop ignoring");
            back.addStyleClass("btn-xs");
            back.setAttributeValue("style", "margin-left: 8px;");
            back.clicked().addListener(this, () -> busy.run(back, "Putting it back", () -> service().skip(clientID, test, false), (String said) -> {
                load();
                message.setText(said);
            }, exception -> message.setText("Couldn't put it back: " + exception.getMessage())));
            line.addWidget(back);
            tests.addWidget(line);
        }
        Set<String> already = new LinkedHashSet<String>();
        applying.forEach(policy -> already.addAll(policy.tests.keySet()));
        eu.webtoolkit.jwt.WComboBox choice = new eu.webtoolkit.jwt.WComboBox();
        choice.setAttributeValue("style", "display: inline-block; width: auto; min-width: 22em; margin-right: 6px;");
        List<String> choices = new ArrayList<String>();
        for (String name : service().listTests())
        {
            if (already.contains(name) == false)
            {
                Test test = service().getTest(name);
                choice.addItem(name + (test.title.isEmpty() || test.title.equals(name) ? "" : " - " + test.title));
                choices.add(name);
            }
        }
        WContainerWidget add = new WContainerWidget();
        add.setAttributeValue("style", "margin-top: 4px;");
        if (choices.isEmpty())
        {
            add.addWidget(html(muted("Every test in the library is already checked here.")));
        }
        else
        {
            add.addWidget(choice);
            WPushButton addButton = new WPushButton("Add the test");
            addButton.setToolTip("Checks this test on " + clientID + " as well as its policies' tests");
            addButton.clicked().addListener(this, () -> {
                String test = choices.get(Math.max(0, choice.getCurrentIndex()));
                busy.run(addButton, "Adding", () -> service().chooseTest(clientID, test, true), (String said) -> {
                    load();
                    message.setText(said);
                }, exception -> message.setText("Couldn't add it: " + exception.getMessage()));
            });
            add.addWidget(addButton);
        }
        tests.addWidget(add);
        body.addWidget(tests);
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
