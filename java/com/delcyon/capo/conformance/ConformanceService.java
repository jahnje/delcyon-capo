package com.delcyon.capo.conformance;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.server.ReleaseService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Conformance: a library of tests (conformance/tests/&lt;name&gt;.xml) - each something a machine should be, checked by
 * looking at files, packages, services, processes and commands' results - and policies (conformance/policies) that
 * choose tests for clients, every client or tags', with values for their parameters. A client is checked by filling
 * in its values and sending every check of every test that applies to it in one request; what comes back is kept as
 * clients/&lt;id&gt;/health/conformance.xml, and how many of its tests pass is its conformance.
 * <p>
 * It's XCCDF and OVAL in spirit (a test is a Rule with its definition inline, a policy a Profile selecting Rules and
 * setting Values) with checks OVAL hasn't got: a command's result, a process's user and SELinux context.
 */
public class ConformanceService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    public static final String CONFORMANCE = "repo:/compliance";
    public static final String TESTS = CONFORMANCE + "/tests";
    public static final String POLICIES = CONFORMANCE + "/policies";
    public static final String RESULTS = "conformance.xml";
    public static final String SCHEMA = "defaults/conformance/conformance.xsd";
    private static final String[] SHIPPED_TESTS = { "selinux-enforcing", "selinux-boolean-on", "selinux-boolean-off", "selinux-module-installed", "selinux-service-domain", "sshd-no-root-password", "firewalld-running", "time-synchronized", "postgres-from-pgdg", "jetty-confined", "webapp-responds", "sshd-confined", "no-unconfined-services", "aide-database-stored", "aide-installed", "aide-scheduled-daily", "aide-ran-recently", "oscap-profile-passes", "audit-rules-immutable", "audit-rules-watched", "crypto-policy", "nftables-running", "nft-default-drop", "nft-ssh-only-from", "nft-port-open", "nft-names-in-hosts", "kernel-cmdline-audit", "rsyslog-forwards", "wazuh-agent-running", "accounts-no-empty-passwords", "accounts-only-root-uid0", "accounts-password-aging", "ssh-authorized-keys-private", "mount-options", "hostname-set", "cron-locked-down", "grub-config-private", "kernel-modules-blocked", "sshd-hardened", "network-matches", "grub-password-set" };
    private static final String[] SHIPPED_POLICIES = { "linux-baseline", "web-jetty", "postgres-pgdg", "aide" };
    private static final String DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n";
    private static final Pattern PLACEHOLDER = Pattern.compile("@@([A-Z][A-Z0-9_]*)@@");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._\\-]+");
    private static final Set<String> CHECKS = Set.of("file", "package", "service", "process", "selinux", "boolean", "module", "task", "stored", "and", "or", "xor");
    /** checks made of checks: all of them pass (and), at least one (or), exactly one (xor) */
    private static final Set<String> GROUPS = Set.of("and", "or", "xor");
    private static final long TIMEOUT = 5 * 60 * 1000L;

    private final OnDemandService onDemandService;
    private final ReleaseService releaseService;
    private final ConfigurationService configurationService;
    /** a task check's task: its steps go to the client with the check */
    private final com.delcyon.capo.tasks.TaskService taskService;
    private com.delcyon.capo.schema.SchemaModel schema;

    public ConformanceService(OnDemandService onDemandService, ReleaseService releaseService, ConfigurationService configurationService, com.delcyon.capo.tasks.TaskService taskService)
    {
        this.onDemandService = onDemandService;
        this.releaseService = releaseService;
        this.configurationService = configurationService;
        this.taskService = taskService;
        this.storedFiles = new com.delcyon.capo.tasks.StoredFiles(onDemandService);
    }

    /** what tasks stored on the server for clients, for stored checks */
    private final com.delcyon.capo.tasks.StoredFiles storedFiles;

    /** where the library was before it was called compliance */
    private static final String OLD_FOLDER = "/conformance";

    /**
     * Once: the library at /conformance moves to /compliance (the repository's own move, so edits and history go with
     * it), and shipped.xml's records of the files capo shipped there follow, so none comes back where it was deleted.
     */
    private void moveFromConformance() throws Exception
    {
        javax.jcr.Session session = com.delcyon.capo.server.jackrabbit.CapoJcrServer.getSession();
        String target = CONFORMANCE.substring("repo:".length());
        if (session.nodeExists(OLD_FOLDER) == false || session.nodeExists(target))
        {
            return;
        }
        session.move(OLD_FOLDER, target);
        session.save();
        if (exists(SHIPPED))
        {
            String text = new String(readBytes(SHIPPED), StandardCharsets.UTF_8);
            writeBytes(SHIPPED, text.replace("\"repo:" + OLD_FOLDER + "/", "\"" + CONFORMANCE + "/").getBytes(StandardCharsets.UTF_8));
        }
        CapoApplication.logger.log(Level.INFO, "Moved the library from " + OLD_FOLDER + " to " + target + " (conformance is called compliance now)");
    }

    /** makes /compliance, with the shipped tests and policies, the first time */
    public void ensureConformanceNode() throws Exception
    {
        moveFromConformance();
        node(TESTS);
        node(POLICIES);
        //each shipped test and policy it's never had (one deleted stays deleted)
        shipNew(TESTS, "defaults/conformance/tests", SHIPPED_TESTS);
        shipNew(POLICIES, "defaults/conformance/policies", SHIPPED_POLICIES);
        //the repository takes a file for XML (and the editor gives it its schema) by its declaration
        for (String uri : List.of(TESTS, POLICIES))
        {
            for (String name : xmlNames(uri))
            {
                byte[] content = readBytes(uri + "/" + name + ".xml");
                if (content != null && new String(content, StandardCharsets.UTF_8).stripLeading().startsWith("<?xml") == false)
                {
                    writeBytes(uri + "/" + name + ".xml", (DECLARATION + new String(content, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8));
                }
            }
        }
    }

    /** what tests and policies are checked against, and the editor's help comes from */
    public synchronized com.delcyon.capo.schema.SchemaModel getSchema() throws Exception
    {
        if (schema == null)
        {
            try (InputStream inputStream = ConformanceService.class.getClassLoader().getResourceAsStream(SCHEMA))
            {
                if (inputStream == null)
                {
                    throw new java.io.IOException(SCHEMA + " isn't in this build");
                }
                schema = new com.delcyon.capo.schema.SchemaModel(inputStream.readAllBytes());
            }
        }
        return schema;
    }

    // ===================================== tests =====================================

    /** a test from the library */
    public static class Test
    {
        public String name = "";
        public String title = "";
        public String severity = "medium";
        public String description = "";
        /** parameter -> its default (null when it has none) */
        public final Map<String, String> parameters = new LinkedHashMap<String, String>();
        public final Map<String, String> parameterDescriptions = new LinkedHashMap<String, String>();
        /** its checks, as written (placeholders not filled in) */
        public final List<Element> checks = new ArrayList<Element>();
        /** why it can't be used, when it can't (it doesn't read, say) */
        public String problem = "";
    }

    public List<String> listTests() throws Exception
    {
        return xmlNames(TESTS);
    }

    public Test getTest(String name) throws Exception
    {
        Test test = new Test();
        test.name = name;
        Document document = readDocument(TESTS + "/" + checkName(name) + ".xml");
        if (document == null)
        {
            test.problem = "there's no test " + name + " in the library";
            return test;
        }
        Element root = document.getDocumentElement();
        test.title = root.getAttribute("title").isEmpty() ? name : root.getAttribute("title");
        test.severity = root.getAttribute("severity").isEmpty() ? "medium" : root.getAttribute("severity");
        for (Element child : children(root))
        {
            String kind = child.getNodeName();
            if (kind.equals("description"))
            {
                test.description = child.getTextContent().trim();
            }
            else if (kind.equals("parameter"))
            {
                test.parameters.put(child.getAttribute("name"), child.hasAttribute("default") ? child.getAttribute("default") : null);
                test.parameterDescriptions.put(child.getAttribute("name"), child.getAttribute("description"));
            }
            else if (CHECKS.contains(kind))
            {
                test.checks.add(child);
            }
            else if (kind.equals("command"))
            {
                //a test from before tasks: its command has to become a task in the library, checked with <task name=""/>
                test.problem = "its command check (" + child.getAttribute("exec") + ") won't run: commands run on clients only as tasks - put it in a task in the task library, and check it with <task name=\"...\" output=\"...\"/>";
            }
        }
        if (test.checks.isEmpty() && test.problem.isEmpty())
        {
            test.problem = "it has no checks";
        }
        return test;
    }

    // ===================================== policies =====================================

    /** a policy: tests for some clients, with values */
    public static class Policy
    {
        public String name = "";
        public String title = "";
        public String description = "";
        public boolean all;
        public final Set<String> tags = new LinkedHashSet<String>();
        public final Set<String> clients = new LinkedHashSet<String>();
        /** test name -> the values this policy gives its parameters */
        public final Map<String, Map<String, String>> tests = new LinkedHashMap<String, Map<String, String>>();
        /** tests other policies have that aren't run on the clients this one is for (&lt;skip name=""/&gt;) */
        public final Set<String> skips = new LinkedHashSet<String>();
        /** minutes between its clients' policy-test checks; null: it doesn't say */
        public Integer every;
        /** between two as closely aimed at a client, whose every wins */
        public int priority;

        public boolean appliesTo(String clientID, List<String> clientTags)
        {
            return all || clients.contains(clientID) || clientTags.stream().anyMatch(tags::contains);
        }

        /** "every client", "tags web, db; capo.client.3", or "nobody yet" */
        public String appliesTo()
        {
            if (all)
            {
                return "every client";
            }
            List<String> parts = new ArrayList<String>();
            if (tags.isEmpty() == false)
            {
                parts.add((tags.size() == 1 ? "tag " : "tags ") + String.join(", ", tags));
            }
            if (clients.isEmpty() == false)
            {
                parts.add(String.join(", ", clients));
            }
            return parts.isEmpty() ? "nobody yet" : String.join("; ", parts);
        }
    }

    public List<String> listPolicies() throws Exception
    {
        return xmlNames(POLICIES);
    }

    public Policy getPolicy(String name) throws Exception
    {
        Document document = readDocument(POLICIES + "/" + checkName(name) + ".xml");
        if (document == null)
        {
            throw new IllegalArgumentException("There's no policy " + name);
        }
        Element root = document.getDocumentElement();
        Policy policy = new Policy();
        policy.name = name;
        policy.title = root.getAttribute("title").isEmpty() ? name : root.getAttribute("title");
        policy.all = "true".equals(root.getAttribute("all"));
        policy.tags.addAll(list(root.getAttribute("tags")));
        policy.clients.addAll(list(root.getAttribute("clients")));
        if (root.getAttribute("every").isBlank() == false)
        {
            policy.every = Integer.valueOf(root.getAttribute("every").trim());
        }
        if (root.getAttribute("priority").isBlank() == false)
        {
            policy.priority = Integer.parseInt(root.getAttribute("priority").trim());
        }
        for (Element child : children(root))
        {
            if (child.getNodeName().equals("description"))
            {
                policy.description = child.getTextContent().trim();
            }
            else if (child.getNodeName().equals("test"))
            {
                Map<String, String> values = new LinkedHashMap<String, String>();
                for (Element value : children(child))
                {
                    if (value.getNodeName().equals("value"))
                    {
                        values.put(value.getAttribute("name"), value.getAttribute("value"));
                    }
                }
                policy.tests.put(child.getAttribute("name"), values);
            }
            else if (child.getNodeName().equals("skip"))
            {
                policy.skips.add(child.getAttribute("name"));
            }
        }
        return policy;
    }

    /**
     * how often its policy tests run: its policies' every - one naming it beats a tag's, which beats every client's;
     * then the higher priority - else the server's
     */
    public com.delcyon.capo.server.Schedule scheduleFor(String clientID, int defaultMinutes) throws Exception
    {
        List<String> tags = releaseService.getTags(clientID);
        List<com.delcyon.capo.server.Schedule.Candidate> candidates = new ArrayList<com.delcyon.capo.server.Schedule.Candidate>();
        for (Policy policy : policiesFor(clientID))
        {
            if (policy.every != null)
            {
                int level = policy.clients.contains(clientID) ? (policy.clients.size() == 1 && policy.all == false && policy.tags.isEmpty() ? com.delcyon.capo.server.Schedule.OWN : com.delcyon.capo.server.Schedule.CLIENT) : tags.stream().anyMatch(policy.tags::contains) ? com.delcyon.capo.server.Schedule.TAG : com.delcyon.capo.server.Schedule.EVERY_CLIENT;
                candidates.add(new com.delcyon.capo.server.Schedule.Candidate(level, policy.priority, policy.every, "compliance policy " + policy.name));
            }
        }
        return new com.delcyon.capo.server.Schedule("compliance").choose(candidates, defaultMinutes, "the server's default");
    }

    /** the policies a client has, by its id and tags */
    public List<Policy> policiesFor(String clientID) throws Exception
    {
        List<String> tags = releaseService.getTags(clientID);
        List<Policy> policies = new ArrayList<Policy>();
        for (String name : listPolicies())
        {
            try
            {
                Policy policy = getPolicy(name);
                if (policy.appliesTo(clientID, tags))
                {
                    policies.add(policy);
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't read policy " + name, exception);
            }
        }
        return policies;
    }

    /** a new test or policy, from a starting text; its name has to be new */
    public String create(boolean test, String name) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_COMPLIANCE, null);
        checkName(name);
        String uri = (test ? TESTS : POLICIES) + "/" + name + ".xml";
        if (exists(uri))
        {
            throw new IllegalArgumentException("There's already a " + (test ? "test" : "policy") + " called " + name);
        }
        String text = DECLARATION + (test
                ? "<test name=\"" + name + "\" title=\"What it checks\" severity=\"medium\">\n    <description>Why it matters, and how to put it right.</description>\n    <file path=\"/etc/example.conf\" contains=\"^setting\\s*=\\s*on\"/>\n</test>\n"
                : "<policy name=\"" + name + "\" title=\"Who it's for\" clients=\"\" tags=\"\">\n    <description>The tests these machines should pass.</description>\n</policy>\n");
        writeBytes(uri, text.getBytes(StandardCharsets.UTF_8));
        return uri;
    }

    /** a library test's or policy's file, as it's kept */
    public String text(boolean test, String name) throws Exception
    {
        String uri = (test ? TESTS : POLICIES) + "/" + checkName(name) + ".xml";
        if (exists(uri) == false)
        {
            throw new IllegalArgumentException("There's no " + (test ? "test" : "policy") + " called " + name);
        }
        return new String(readBytes(uri), StandardCharsets.UTF_8);
    }

    /**
     * Saves a library test or policy, new or as a new version: a &lt;test&gt; or &lt;policy&gt; of that name that the
     * compliance schema accepts, or nothing changes.
     */
    public void save(boolean test, String name, String text) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_COMPLIANCE, null);
        checkName(name);
        if (java.util.regex.Pattern.compile("<" + (test ? "test" : "policy") + "\\b[^>]*\\sname=\"" + java.util.regex.Pattern.quote(name) + "\"").matcher(text).find() == false)
        {
            throw new IllegalArgumentException("it has to be a <" + (test ? "test" : "policy") + " name=\"" + name + "\">");
        }
        List<String> problems = getSchema().validate(text);
        if (problems.isEmpty() == false)
        {
            throw new IllegalArgumentException("not saved: " + String.join("; ", problems));
        }
        writeBytes((test ? TESTS : POLICIES) + "/" + name + ".xml", text.getBytes(StandardCharsets.UTF_8));
    }

    // ===================================== assigning =====================================

    /** the policy holding the tests chosen for one client alone */
    public String clientPolicyName(String clientID)
    {
        return "client-" + checkName(clientID);
    }

    /**
     * Applies a policy to a client by naming it in the policy's clients, or stops it naming the client. A policy that
     * applies by a tag or to every client still does: it says so. The rest of the file is kept as it is.
     */
    public String assign(String policyName, String clientID, boolean assign) throws Exception
    {
        require(com.delcyon.capo.security.Permission.COMPLIANCE_ASSIGN, clientID);
        Policy policy = getPolicy(policyName);
        Set<String> clients = new LinkedHashSet<String>(policy.clients);
        if (assign ? clients.add(checkName(clientID)) == false : clients.remove(clientID) == false)
        {
            return assign ? policyName + " already names " + clientID : policyName + " doesn't name " + clientID;
        }
        String uri = POLICIES + "/" + policyName + ".xml";
        String text = new String(readBytes(uri), StandardCharsets.UTF_8);
        writeBytes(uri, withRootAttribute(text, "policy", "clients", String.join(",", clients)).getBytes(StandardCharsets.UTF_8));
        boolean still = assign == false && policy.appliesTo(clientID, releaseService.getTags(clientID));
        return (assign ? policyName + " applies to " + clientID + " now" : policyName + " doesn't name " + clientID + " any more")
                + (still ? ", but it still applies to it: " + policy.appliesTo() : "") + ". Check now to see how it does.";
    }

    /**
     * Adds a library test to the client's own policy (client-&lt;id&gt;, made the first time), or takes it out: tests
     * for one client alone, beside its policies'.
     */
    public String chooseTest(String clientID, String testName, boolean add) throws Exception
    {
        require(com.delcyon.capo.security.Permission.COMPLIANCE_ASSIGN, clientID);
        getTest(testName);
        String uri = ownPolicy(clientID, add);
        if (uri == null)
        {
            return clientID + " has no tests of its own";
        }
        if (add)
        {
            //added back: no longer skipped here
            editOwnPolicy(uri, "skip", testName, false);
        }
        String result = editOwnPolicy(uri, "test", testName, add);
        if (result != null)
        {
            return result.equals("there") ? testName + " is already one of " + clientID + "'s tests" : testName + " isn't one of " + clientID + "'s own tests";
        }
        return (add ? testName + " is one of " + clientID + "'s tests now" : testName + " isn't one of " + clientID + "'s tests any more") + ". Check now to see how it does.";
    }

    /**
     * Removes a test from a client, as listed under a policy: one added for it alone (its own policy's) is taken out of
     * its own policy; one another policy gives it is skipped on it (&lt;skip name=""/&gt; in its own policy) - the policy is the same for its other clients.
     */
    public String removeTest(String clientID, String testName, String fromPolicy) throws Exception
    {
        require(com.delcyon.capo.security.Permission.COMPLIANCE_ASSIGN, clientID);
        if (fromPolicy.equals(clientPolicyName(clientID)) && ownTests(clientID).contains(testName))
        {
            return chooseTest(clientID, testName, false);
        }
        return skip(clientID, testName, true);
    }

    /** ignores a policy's test on one client (a skip in its own policy), or stops ignoring it */
    public String skip(String clientID, String testName, boolean skip) throws Exception
    {
        require(com.delcyon.capo.security.Permission.COMPLIANCE_IGNORE, clientID);
        String uri = ownPolicy(clientID, skip);
        if (uri == null || editOwnPolicy(uri, "skip", testName, skip) != null)
        {
            return skip ? testName + " is already ignored on " + clientID : testName + " isn't ignored on " + clientID;
        }
        return (skip ? testName + " is ignored on " + clientID + " (its policies still run it on their other clients)" : testName + " isn't ignored on " + clientID + " any more") + ". Check now to see how it does.";
    }

    /** the tests added for a client alone (its own policy's) */
    public Set<String> ownTests(String clientID) throws Exception
    {
        return exists(POLICIES + "/" + clientPolicyName(clientID) + ".xml") ? getPolicy(clientPolicyName(clientID)).tests.keySet() : Set.of();
    }

    /** the tests its policies have that are skipped on a client */
    public Set<String> skippedTests(String clientID) throws Exception
    {
        Set<String> skipped = new LinkedHashSet<String>();
        for (Policy policy : policiesFor(clientID))
        {
            skipped.addAll(policy.skips);
        }
        return skipped;
    }

    /** a client's own policy's address, made if asked and it isn't there (null if it isn't and wasn't made) */
    private String ownPolicy(String clientID, boolean make) throws Exception
    {
        String policyName = clientPolicyName(clientID);
        String uri = POLICIES + "/" + policyName + ".xml";
        if (exists(uri) == false)
        {
            if (make == false)
            {
                return null;
            }
            String hostname = releaseService.getHostname(clientID);
            writeBytes(uri, (DECLARATION + "<policy name=\"" + policyName + "\" title=\"Just for " + escapeAttribute(hostname.isEmpty() ? clientID : hostname) + "\" clients=\"" + clientID + "\">\n"
                    + "    <description>The tests chosen for " + escapeAttribute(clientID) + " alone, and those skipped on it, on its Compliance tab.</description>\n</policy>\n").getBytes(StandardCharsets.UTF_8));
        }
        return uri;
    }

    /**
     * Adds (or takes out) a &lt;test name=""/&gt; or &lt;skip name=""/&gt; line in a client's own policy, the rest kept as
     * it is. Null when done; "there" or "not there" when there was nothing to do.
     */
    /**
     * Adds a test for this client alone with values for its parameters (those left blank: from configuration.xml's
     * values, or the test's default); a test it already has gets these values
     */
    public String chooseTest(String clientID, String testName, Map<String, String> values) throws Exception
    {
        String said = chooseTest(clientID, testName, true);
        boolean had = said.endsWith("already one of " + clientID + "'s tests");
        setValues(clientID, testName, values);
        List<String> given = new ArrayList<String>();
        values.forEach((name, value) -> {
            if (value != null && value.isBlank() == false)
            {
                given.add(name + "=" + value.trim());
            }
        });
        return had ? testName + "'s values for " + clientID + ": " + (given.isEmpty() ? "none - the defaults" : String.join(", ", given)) + ". Check now to see how it does." : said.replace(" now.", " now" + (given.isEmpty() ? "" : ", with " + String.join(", ", given)) + ".");
    }

    /** the values one of its own tests is run with here: blank ones are left out (configuration.xml's, or the default) */
    public void setValues(String clientID, String testName, Map<String, String> values) throws Exception
    {
        require(com.delcyon.capo.security.Permission.COMPLIANCE_ASSIGN, clientID);
        Test test = getTest(testName);
        StringBuilder element = new StringBuilder();
        for (Map.Entry<String, String> value : values.entrySet())
        {
            if (test.parameters.containsKey(value.getKey()) == false)
            {
                throw new IllegalArgumentException(testName + " has no parameter " + value.getKey());
            }
            if (value.getValue() != null && value.getValue().isBlank() == false)
            {
                element.append("\n        <value name=\"").append(value.getKey()).append("\" value=\"").append(attribute(value.getValue().trim())).append("\"/>");
            }
        }
        String uri = POLICIES + "/" + clientPolicyName(clientID) + ".xml";
        if (exists(uri) == false)
        {
            throw new IllegalArgumentException(clientID + " has no tests of its own");
        }
        String text = new String(readBytes(uri), StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("<test\\s+name=\"" + Pattern.quote(testName) + "\"(?:\\s*/>|.*?</test>)", Pattern.DOTALL).matcher(text);
        if (matcher.find() == false)
        {
            throw new IllegalArgumentException(testName + " isn't one of " + clientID + "'s own tests");
        }
        String replacement = element.length() == 0 ? "<test name=\"" + testName + "\"/>" : "<test name=\"" + testName + "\">" + element + "\n    </test>";
        text = text.substring(0, matcher.start()) + replacement + text.substring(matcher.end());
        writeBytes(uri, text.getBytes(StandardCharsets.UTF_8));
    }

    /** text for an XML attribute's value */
    private String attribute(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;").replace(">", "&gt;");
    }

    private String editOwnPolicy(String uri, String element, String testName, boolean add) throws Exception
    {
        String text = new String(readBytes(uri), StandardCharsets.UTF_8);
        Pattern existing = Pattern.compile("[ \\t]*<" + element + "\\s+name=\"" + Pattern.quote(testName) + "\"(?:\\s*/>|.*?</" + element + ">)[ \\t]*\\r?\\n?", Pattern.DOTALL);
        Matcher matcher = existing.matcher(text);
        if (add)
        {
            if (matcher.find())
            {
                return "there";
            }
            int end = text.lastIndexOf("</policy>");
            if (end < 0)
            {
                throw new IllegalArgumentException(uri + " has no </policy>");
            }
            int lineStart = text.lastIndexOf('\n', end - 1) + 1;
            String before = text.substring(lineStart, end).isBlank() ? text.substring(0, lineStart) : text.substring(0, end) + "\n";
            //the schema has a policy's tests before its skips
            if (element.equals("test"))
            {
                Matcher firstSkip = Pattern.compile("[ \\t]*<skip\\s").matcher(text);
                if (firstSkip.find())
                {
                    text = text.substring(0, firstSkip.start()) + "    <test name=\"" + testName + "\"/>\n" + text.substring(firstSkip.start());
                    writeBytes(uri, text.getBytes(StandardCharsets.UTF_8));
                    return null;
                }
            }
            text = before + "    <" + element + " name=\"" + testName + "\"/>\n" + text.substring(end);
        }
        else
        {
            if (matcher.find() == false)
            {
                return "not there";
            }
            text = text.substring(0, matcher.start()) + text.substring(matcher.end());
        }
        writeBytes(uri, text.getBytes(StandardCharsets.UTF_8));
        return null;
    }

    private String escapeAttribute(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;");
    }

    // ===================================== checking =====================================

    /** how a client did: by policy, then test, then check */
    public static class Results
    {
        public final String clientID;
        public long time;
        /** the whole check couldn't run (not connected, a release from before conformance checks) */
        public String problem = "";
        public final List<PolicyResult> policies = new ArrayList<PolicyResult>();

        public Results(String clientID)
        {
            this.clientID = clientID;
        }

        /** tests by result, across its policies: a test in two policies counts twice */
        public int count(String result)
        {
            int count = 0;
            for (PolicyResult policy : policies)
            {
                for (TestResult test : policy.tests)
                {
                    count += test.result.equals(result) ? 1 : 0;
                }
            }
            return count;
        }
    }

    public static class PolicyResult
    {
        public String name = "";
        public String title = "";
        public final List<TestResult> tests = new ArrayList<TestResult>();
    }

    public static class TestResult
    {
        public String name = "";
        public String title = "";
        public String severity = "medium";
        public String description = "";
        /** pass, fail or error */
        public String result = "error";
        public String message = "";
        public final List<CheckResult> checks = new ArrayList<CheckResult>();
    }

    public static class CheckResult
    {
        public String kind = "";
        /** what it checks, in short: file /etc/x contains ... */
        public String what = "";
        /** what it looks at: a path, a package's or service's name, a task (empty in results from before) */
        public String target = "";
        /** what it expects of it: name=value, each its own (contains=^1, enabled=true, record where @x) */
        public List<String> conditions = new ArrayList<String>();
        public String result = "error";
        public String observed = "";
        public String message = "";
        /** an and, or or xor check's checks, which its result comes from */
        public final List<CheckResult> parts = new ArrayList<CheckResult>();
    }

    /**
     * Checks a client now against every policy it has: one request with every check of every test, values filled in.
     * A test whose values aren't all there is an error without asking. The results are kept and returned.
     */
    public Results check(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        Results results = new Results(clientID);
        results.time = System.currentTimeMillis();
        Map<String, String> configured = configurationService.valuesFor(clientID);
        Document request = CapoApplication.getDocumentBuilder().newDocument();
        Element checks = request.createElement("checks");
        request.appendChild(checks);
        //the request's check elements, each with its result's place
        List<Object[]> sent = new ArrayList<Object[]>();
        //task checks' record rules, kept here: the client sends what the task wrote, and they're checked against it here
        Map<Element, List<Element>> recordRules = new java.util.IdentityHashMap<Element, List<Element>>();
        //stored checks: the server checks them itself
        List<Object[]> serverSide = new ArrayList<Object[]>();
        Map<String, Test> tests = new LinkedHashMap<String, Test>();
        List<Policy> applying = policiesFor(clientID);
        Set<String> skipped = new LinkedHashSet<String>();
        applying.forEach(policy -> skipped.addAll(policy.skips));
        for (Policy policy : applying)
        {
            PolicyResult policyResult = new PolicyResult();
            policyResult.name = policy.name;
            policyResult.title = policy.title;
            results.policies.add(policyResult);
            for (Map.Entry<String, Map<String, String>> chosen : policy.tests.entrySet())
            {
                if (skipped.contains(chosen.getKey()))
                {
                    //removed on this client: not run here
                    continue;
                }
                Test test = tests.containsKey(chosen.getKey()) ? tests.get(chosen.getKey()) : getTest(chosen.getKey());
                tests.put(chosen.getKey(), test);
                TestResult testResult = new TestResult();
                testResult.name = test.name;
                testResult.title = test.title;
                testResult.severity = test.severity;
                testResult.description = test.description;
                policyResult.tests.add(testResult);
                if (test.problem.isEmpty() == false)
                {
                    testResult.message = test.problem;
                    continue;
                }
                Map<String, String> values = new LinkedHashMap<String, String>();
                Set<String> missing = new LinkedHashSet<String>();
                for (Map.Entry<String, String> parameter : test.parameters.entrySet())
                {
                    String value = chosen.getValue().containsKey(parameter.getKey()) ? chosen.getValue().get(parameter.getKey()) : configured.containsKey(parameter.getKey()) ? configured.get(parameter.getKey()) : parameter.getValue();
                    if (value == null)
                    {
                        missing.add(parameter.getKey());
                    }
                    else
                    {
                        values.put(parameter.getKey(), value);
                    }
                }
                List<Element> filled = new ArrayList<Element>();
                for (Element check : test.checks)
                {
                    Element copy = (Element) request.importNode(check, true);
                    prepare(copy, clientID, values, configured, missing, recordRules);
                    filled.add(copy);
                }
                if (missing.isEmpty() == false)
                {
                    testResult.message = "no value for " + String.join(", ", missing) + " - set it in the policy, or for " + clientID + " or a tag of its in configuration.xml's values";
                    continue;
                }
                for (Element copy : filled)
                {
                    testResult.checks.add(send(copy, checks, sent, recordRules, serverSide));
                }
            }
        }
        if (sent.isEmpty() == false)
        {
            try
            {
                Element answer = onDemandService.ask(clientID, session -> session.check(checks), TIMEOUT);
                Map<String, Element> answered = new LinkedHashMap<String, Element>();
                for (Element child : children(answer))
                {
                    if (child.hasAttribute("ref"))
                    {
                        answered.put(child.getAttribute("ref"), child);
                    }
                }
                for (int index = 0; index < sent.size(); index++)
                {
                    CheckResult checkResult = (CheckResult) sent.get(index)[1];
                    Element one = answered.get(index + "");
                    if (one == null)
                    {
                        checkResult.message = "the client didn't say";
                        continue;
                    }
                    checkResult.result = one.getAttribute("result").isEmpty() ? "error" : one.getAttribute("result");
                    checkResult.observed = one.getAttribute("observed");
                    checkResult.message = one.getAttribute("message");
                    Element sentCheck = (Element) sent.get(index)[0];
                    if (recordRules.containsKey(sentCheck) && checkResult.result.equals("pass"))
                    {
                        checkRecords(sentCheck.getAttribute("name"), recordRules.get(sentCheck), one, checkResult);
                    }
                }
            }
            catch (Exception exception)
            {
                results.problem = "couldn't check " + clientID + ": " + (exception.getMessage() == null ? exception.toString() : exception.getMessage());
                for (Object[] one : sent)
                {
                    ((CheckResult) one[1]).message = results.problem;
                }
            }
        }
        for (Object[] one : serverSide)
        {
            checkStored(clientID, ((Element) one[0]).getAttribute("path"), (CheckResult) one[1]);
        }
        for (PolicyResult policy : results.policies)
        {
            for (TestResult test : policy.tests)
            {
                test.checks.forEach(this::judgeGroup);
                if (test.checks.isEmpty())
                {
                    continue;
                }
                boolean anyError = test.checks.stream().anyMatch(check -> check.result.equals("error"));
                boolean anyFail = test.checks.stream().anyMatch(check -> check.result.equals("fail"));
                //a failure is a failure even when another check couldn't run
                test.result = anyFail ? "fail" : anyError ? "error" : "pass";
                List<String> messages = new ArrayList<String>();
                for (CheckResult check : test.checks)
                {
                    if (check.result.equals("pass") == false && check.message.isEmpty() == false && messages.contains(check.message) == false)
                    {
                        messages.add(check.message);
                    }
                }
                test.message = String.join("; ", messages);
            }
        }
        writeResults(results);
        CapoApplication.logger.log(Level.INFO, "Conformance of " + clientID + ": " + results.count("pass") + " passed, " + results.count("fail") + " failed, " + results.count("error") + " couldn't be checked" + (results.problem.isEmpty() ? "" : " (" + results.problem + ")"));
        return results;
    }

    /** a check filled in for a client: its values, and a task check's steps and record rules */
    private void prepare(Element copy, String clientID, Map<String, String> values, Map<String, String> configured, Set<String> missing, Map<Element, List<Element>> recordRules) throws Exception
    {
        if (GROUPS.contains(copy.getNodeName()))
        {
            for (Element part : children(copy))
            {
                prepare(part, clientID, values, configured, missing, recordRules);
            }
            return;
        }
        fill(copy, values, configured, missing);
        if (copy.getNodeName().equals("task"))
        {
            List<Element> rules = new ArrayList<Element>();
            for (Element rule : children(copy))
            {
                if (rule.getNodeName().equals("record"))
                {
                    fill(rule, values, configured, missing);
                    rules.add(rule);
                    copy.removeChild(rule);
                }
            }
            if (rules.isEmpty() == false)
            {
                recordRules.put(copy, rules);
                copy.setAttribute("records", "true");
            }
            expandTask(copy, clientID, values, missing);
        }
    }

    /** what an and, or or xor check asks of its checks */
    private static final Map<String, String> GROUP_TARGETS = Map.of("and", "all of these", "or", "at least one of these", "xor", "exactly one of these");

    /**
     * puts a check in the request to the client, with the result it will get; an and, or or xor check's checks are
     * each sent as their own, and its result is worked out from theirs (judgeGroup)
     */
    private CheckResult send(Element copy, Element checks, List<Object[]> sent, Map<Element, List<Element>> recordRules, List<Object[]> serverSide)
    {
        if (copy.getNodeName().equals("stored"))
        {
            //the server's to check, not the client's: its copy beside what's stored here
            CheckResult checkResult = new CheckResult();
            checkResult.kind = "stored";
            checkResult.what = "stored " + copy.getAttribute("path");
            checkResult.target = copy.getAttribute("path");
            checkResult.conditions.add("matches=the copy stored on the server");
            serverSide.add(new Object[] { copy, checkResult });
            return checkResult;
        }
        if (GROUPS.contains(copy.getNodeName()))
        {
            CheckResult group = new CheckResult();
            group.kind = copy.getNodeName();
            group.target = GROUP_TARGETS.get(group.kind);
            List<String> whats = new ArrayList<String>();
            for (Element part : children(copy))
            {
                copy.removeChild(part);
                CheckResult one = send(part, checks, sent, recordRules, serverSide);
                group.parts.add(one);
                whats.add(one.what);
            }
            group.what = group.kind + " (" + String.join(" | ", whats) + ")";
            return group;
        }
        CheckResult checkResult = new CheckResult();
        checkResult.kind = copy.getNodeName();
        checkResult.what = describe(copy);
        describeParts(copy, checkResult);
        for (Element rule : recordRules.getOrDefault(copy, List.of()))
        {
            checkResult.what += "; record" + (rule.getAttribute("where").isEmpty() ? "s" : " where " + rule.getAttribute("where")) + (rule.getAttribute("count").isEmpty() ? "" : ", count " + rule.getAttribute("count")) + (rule.getAttribute("expect").isEmpty() ? "" : ", expect " + rule.getAttribute("expect"));
            checkResult.conditions.add("records=" + (rule.getAttribute("where").isEmpty() ? "all" : "where " + rule.getAttribute("where")) + (rule.getAttribute("count").isEmpty() ? "" : ", count " + rule.getAttribute("count")) + (rule.getAttribute("expect").isEmpty() ? "" : ", expect " + rule.getAttribute("expect")));
        }
        copy.setAttribute("ref", sent.size() + "");
        checks.appendChild(copy);
        sent.add(new Object[] { copy, checkResult });
        return checkResult;
    }

    /**
     * An and, or or xor check's result from its checks' (each group in it judged first):
     * <ul>
     * <li>and passes when they all pass; it fails when one fails, else it couldn't be checked when one couldn't;</li>
     * <li>or passes when one passes; otherwise it fails when one failed, and couldn't be checked when none could be;</li>
     * <li>xor passes when exactly one passes; it fails when more than one does, or when none does and all could be
     * checked; otherwise it couldn't be checked (one that couldn't might have been the one).</li>
     * </ul>
     * A check that isn't a group is left as it is.
     */
    void judgeGroup(CheckResult group)
    {
        if (GROUPS.contains(group.kind) == false)
        {
            return;
        }
        group.parts.forEach(this::judgeGroup);
        List<String> passing = new ArrayList<String>();
        List<String> messages = new ArrayList<String>();
        int failed = 0;
        int errors = 0;
        for (CheckResult one : group.parts)
        {
            String name = one.target.isEmpty() ? one.kind : (GROUPS.contains(one.kind) ? one.kind + " " : "") + one.target;
            if (one.result.equals("pass"))
            {
                passing.add(name);
                continue;
            }
            failed += one.result.equals("fail") ? 1 : 0;
            errors += one.result.equals("fail") ? 0 : 1;
            if (one.message.isEmpty() == false)
            {
                messages.add(name + ": " + one.message);
            }
        }
        String why = String.join("; ", messages);
        group.observed = passing.isEmpty() ? "" : "passed: " + String.join(", ", passing);
        group.message = "";
        if (group.parts.isEmpty())
        {
            group.result = "error";
            group.message = "it has no checks";
            return;
        }
        switch (group.kind)
        {
            case "and":
                group.result = failed > 0 ? "fail" : errors > 0 ? "error" : "pass";
                group.message = group.result.equals("pass") ? "" : why;
                break;
            case "or":
                group.result = passing.isEmpty() == false ? "pass" : failed > 0 ? "fail" : "error";
                group.message = group.result.equals("pass") ? "" : "none of them passed - " + why;
                break;
            default:
                if (passing.size() == 1)
                {
                    group.result = "pass";
                }
                else if (passing.size() > 1)
                {
                    group.result = "fail";
                    group.message = "only one should pass, but " + passing.size() + " did: " + String.join(", ", passing);
                }
                else
                {
                    group.result = errors > 0 ? "error" : "fail";
                    group.message = "none of them passed - " + why;
                }
        }
    }

    /** fills @@NAME@@ in a check's attributes: the test's values, then any configured value; what's neither is missing */
    private void fill(Element check, Map<String, String> values, Map<String, String> configured, Set<String> missing)
    {
        NamedNodeMap attributes = check.getAttributes();
        for (int index = 0; index < attributes.getLength(); index++)
        {
            Node attribute = attributes.item(index);
            Matcher matcher = PLACEHOLDER.matcher(attribute.getNodeValue());
            StringBuilder filled = new StringBuilder();
            while (matcher.find())
            {
                String value = values.containsKey(matcher.group(1)) ? values.get(matcher.group(1)) : configured.get(matcher.group(1));
                if (value == null)
                {
                    missing.add(matcher.group(1));
                    value = matcher.group();
                }
                matcher.appendReplacement(filled, Matcher.quoteReplacement(value));
            }
            matcher.appendTail(filled);
            attribute.setNodeValue(filled.toString());
        }
    }

    /**
     * A task check gets its task's steps, filled in with the test's values (then the client's, then the task's
     * defaults), for the client to run; a task that isn't in the library is the check's error, sent as an empty task.
     */
    private void expandTask(Element check, String clientID, Map<String, String> values, Set<String> missing) throws Exception
    {
        try
        {
            com.delcyon.capo.tasks.TaskService.Task task = taskService.getTask(check.getAttribute("name"));
            if (task.problem.isEmpty() == false)
            {
                check.setAttribute("problem", "the task " + task.name + " can't run: " + task.problem);
                return;
            }
            //a test only looks: a task that changes things isn't run for one
            if (task.isReadOnly() == false)
            {
                check.setAttribute("problem", "the task " + task.name + " is functional (it changes things, or doesn't say it only looks): compliance tests only run read-only tasks - mark it kind=\"read-only\" if it only looks");
                return;
            }
            check.setAttribute("kind", task.kind);
            for (Element step : taskService.steps(task, taskService.values(task, clientID, values), missing, check.getOwnerDocument()))
            {
                check.appendChild(step);
            }
        }
        catch (IllegalArgumentException exception)
        {
            check.setAttribute("problem", exception.getMessage());
        }
    }

    /**
     * A task check's record rules, against what the client says the task wrote: its records (by the task's &lt;records&gt;,
     * or a record of each line when it has none), each rule's where, count and expect. All must hold.
     */
    void checkRecords(String taskName, List<Element> rules, Element answered, CheckResult checkResult)
    {
        try
        {
            if (answered.hasAttribute("outputs") == false)
            {
                checkResult.result = "error";
                checkResult.message = "the client's release doesn't send what a task wrote, so its records can't be checked - update it (0.1.18.35 or later)";
                return;
            }
            com.delcyon.capo.tasks.TaskService.Task task = taskService.getTask(taskName);
            com.delcyon.capo.tasks.Records records = task.records != null ? task.records : new com.delcyon.capo.tasks.Records(CapoApplication.getDocumentBuilder().newDocument().createElement("records"));
            List<String> outputs = new ArrayList<String>();
            for (String encoded : answered.getAttribute("outputs").split(",", -1))
            {
                outputs.add(encoded.isEmpty() ? "" : new String(java.util.Base64.getDecoder().decode(encoded), java.nio.charset.StandardCharsets.UTF_8));
            }
            int index = records.step <= 0 ? outputs.size() - 1 : records.step - 1;
            if (index < 0 || index >= outputs.size())
            {
                checkResult.result = "error";
                checkResult.message = taskName + " has no step " + (index + 1) + " to make records of";
                return;
            }
            Document parsed = records.parse(outputs.get(index));
            List<String> seen = new ArrayList<String>();
            List<String> wrong = new ArrayList<String>();
            for (Element rule : rules)
            {
                StringBuilder observed = new StringBuilder();
                String problem = records.check(parsed, rule.getAttribute("where"), rule.getAttribute("expect"), rule.getAttribute("count"), observed);
                seen.add(observed.toString());
                if (problem != null)
                {
                    wrong.add(rule.getAttribute("message").isEmpty() ? problem : rule.getAttribute("message") + ": " + problem);
                }
            }
            checkResult.result = wrong.isEmpty() ? "pass" : "fail";
            checkResult.observed = String.join("; ", seen);
            checkResult.message = String.join("; ", wrong);
        }
        catch (Exception exception)
        {
            checkResult.result = "error";
            checkResult.message = "its records couldn't be checked: " + (exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
    }

    /** a check in short: package postgresql18-server, vendor PostgreSQL... */
    /** the check's target (path, name, exec, match) and its other attributes as name=value, kept apart */
    private void describeParts(Element check, CheckResult result)
    {
        NamedNodeMap attributes = check.getAttributes();
        List<String> targets = new ArrayList<String>();
        for (int index = 0; index < attributes.getLength(); index++)
        {
            Node attribute = attributes.item(index);
            String name = attribute.getNodeName();
            if (List.of("ref", "problem", "records", "kind").contains(name))
            {
                continue;
            }
            if (List.of("path", "name", "exec", "match").contains(name))
            {
                targets.add(attribute.getNodeValue());
            }
            else
            {
                result.conditions.add(name + "=" + attribute.getNodeValue());
            }
        }
        result.target = String.join(" ", targets);
    }

    /** a stored check: the client's copy of path is the one a task stored on the server for it */
    void checkStored(String clientID, String path, CheckResult checkResult)
    {
        try
        {
            com.delcyon.capo.tasks.StoredFiles.Stored stored = storedFiles.stored(clientID, path);
            if (stored == null)
            {
                checkResult.result = "fail";
                checkResult.message = "nothing is stored on the server for " + path + " yet";
                return;
            }
            String when = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(stored.time));
            String client = storedFiles.clientSha256(clientID, path);
            checkResult.observed = client == null ? "missing" : "sha256 " + client.substring(0, 12) + "...";
            if (client == null)
            {
                checkResult.result = "fail";
                checkResult.message = path + " isn't on the client (one was stored " + when + ")";
            }
            else if (client.equals(stored.sha256))
            {
                checkResult.result = "pass";
                checkResult.message = "the one stored " + when;
            }
            else
            {
                checkResult.result = "fail";
                checkResult.message = path + " isn't the one stored on the server " + when;
            }
        }
        catch (Exception exception)
        {
            checkResult.result = "error";
            checkResult.message = "couldn't check " + path + ": " + (exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
    }

    private String describe(Element check)
    {
        List<String> parts = new ArrayList<String>();
        NamedNodeMap attributes = check.getAttributes();
        for (int index = 0; index < attributes.getLength(); index++)
        {
            Node attribute = attributes.item(index);
            String name = attribute.getNodeName();
            if (name.equals("ref") == false && name.equals("problem") == false && name.equals("records") == false && name.equals("kind") == false)
            {
                parts.add(name.equals("path") || name.equals("name") || name.equals("exec") || name.equals("match") ? attribute.getNodeValue() : name + "=" + attribute.getNodeValue());
            }
        }
        return check.getNodeName() + " " + String.join(", ", parts);
    }

    // ===================================== results =====================================

    private String resultsURI(String clientID)
    {
        return "repo:/clients/" + checkName(clientID) + "/health/" + RESULTS;
    }

    private void writeResults(Results results) throws Exception
    {
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element root = document.createElement("conformance");
        document.appendChild(root);
        root.setAttribute("time", results.time + "");
        if (results.problem.isEmpty() == false)
        {
            root.setAttribute("problem", results.problem);
        }
        root.setAttribute("passed", results.count("pass") + "");
        root.setAttribute("failed", results.count("fail") + "");
        root.setAttribute("errors", results.count("error") + "");
        for (PolicyResult policy : results.policies)
        {
            Element policyElement = document.createElement("policy");
            policyElement.setAttribute("name", policy.name);
            policyElement.setAttribute("title", policy.title);
            root.appendChild(policyElement);
            for (TestResult test : policy.tests)
            {
                Element testElement = document.createElement("test");
                testElement.setAttribute("name", test.name);
                testElement.setAttribute("title", test.title);
                testElement.setAttribute("severity", test.severity);
                testElement.setAttribute("result", test.result);
                testElement.setAttribute("message", test.message);
                if (test.description.isEmpty() == false)
                {
                    Element description = document.createElement("description");
                    description.setTextContent(test.description);
                    testElement.appendChild(description);
                }
                policyElement.appendChild(testElement);
                for (CheckResult check : test.checks)
                {
                    testElement.appendChild(checkElement(document, check));
                }
            }
        }
        writeDocument(resultsURI(results.clientID), document);
    }

    /** a check's result as XML: an and, or or xor check's checks inside it */
    private Element checkElement(Document document, CheckResult check)
    {
        Element checkElement = document.createElement("check");
        checkElement.setAttribute("kind", check.kind);
        checkElement.setAttribute("what", check.what);
        checkElement.setAttribute("target", check.target);
        for (String condition : check.conditions)
        {
            Element conditionElement = document.createElement("condition");
            conditionElement.setTextContent(condition);
            checkElement.appendChild(conditionElement);
        }
        checkElement.setAttribute("result", check.result);
        checkElement.setAttribute("observed", check.observed);
        checkElement.setAttribute("message", check.message);
        for (CheckResult part : check.parts)
        {
            checkElement.appendChild(checkElement(document, part));
        }
        return checkElement;
    }

    /** a client's last results, or null if it's never been checked */
    public Results getResults(String clientID) throws Exception
    {
        Document document = readDocument(resultsURI(clientID));
        if (document == null)
        {
            return null;
        }
        Element root = document.getDocumentElement();
        Results results = new Results(clientID);
        results.time = root.getAttribute("time").isEmpty() ? 0 : Long.parseLong(root.getAttribute("time"));
        results.problem = root.getAttribute("problem");
        for (Element policyElement : children(root))
        {
            PolicyResult policy = new PolicyResult();
            policy.name = policyElement.getAttribute("name");
            policy.title = policyElement.getAttribute("title");
            results.policies.add(policy);
            for (Element testElement : children(policyElement))
            {
                TestResult test = new TestResult();
                test.name = testElement.getAttribute("name");
                test.title = testElement.getAttribute("title");
                test.severity = testElement.getAttribute("severity");
                test.result = testElement.getAttribute("result");
                test.message = testElement.getAttribute("message");
                policy.tests.add(test);
                for (Element checkElement : children(testElement))
                {
                    if (checkElement.getNodeName().equals("description"))
                    {
                        test.description = checkElement.getTextContent();
                        continue;
                    }
                    test.checks.add(readCheck(checkElement));
                }
            }
        }
        return results;
    }

    /** a check's result from XML, an and, or or xor check's checks with it */
    private CheckResult readCheck(Element checkElement)
    {
        CheckResult check = new CheckResult();
        check.kind = checkElement.getAttribute("kind");
        check.what = checkElement.getAttribute("what");
        check.target = checkElement.getAttribute("target");
        for (Element child : children(checkElement))
        {
            if (child.getNodeName().equals("condition"))
            {
                check.conditions.add(child.getTextContent());
            }
            else if (child.getNodeName().equals("check"))
            {
                check.parts.add(readCheck(child));
            }
        }
        check.result = checkElement.getAttribute("result");
        check.observed = checkElement.getAttribute("observed");
        check.message = checkElement.getAttribute("message");
        return check;
    }

    // ===================================== repository =====================================

    private List<String> xmlNames(String uri) throws Exception
    {
        List<String> names = new ArrayList<String>();
        for (String file : childNames(uri))
        {
            if (file.endsWith(".xml"))
            {
                names.add(file.substring(0, file.length() - ".xml".length()));
            }
        }
        return names;
    }

    private String checkName(String name)
    {
        if (name == null || NAME.matcher(name).matches() == false)
        {
            throw new IllegalArgumentException("Not a name: " + name + " (letters, digits, . _ and -)");
        }
        return name;
    }

    private List<String> list(String text)
    {
        List<String> items = new ArrayList<String>();
        for (String item : Arrays.asList(text.split(",")))
        {
            if (item.isBlank() == false)
            {
                items.add(item.trim());
            }
        }
        return items;
    }

    private List<Element> children(Element parent)
    {
        List<Element> children = new ArrayList<Element>();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling())
        {
            if (child instanceof Element)
            {
                children.add((Element) child);
            }
        }
        return children;
    }
}
