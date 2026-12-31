package com.delcyon.capo.configuration;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.compare.CompareService;
import com.delcyon.capo.integrity.IntegrityService;
import com.delcyon.capo.integrity.ScanArchive;
import com.delcyon.capo.integrity.ScanEntry;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.server.ReleaseService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Configuration: a library of files kept once on the server, and copy rules that put them on clients.
 * <ul>
 * <li>library/&lt;path&gt; - the files, versioned; imported from a client or written here</li>
 * <li>configuration.xml - the rules (library file, path on the client, owner, group, mode, and who it's for: all,
 * tags or clients) and the values @@NAME@@ placeholders are filled in with (everyone's, then a client's tags', then
 * its own; CLIENT, HOSTNAME, SHORT_HOSTNAME and MAC always)</li>
 * </ul>
 * A rule's status on a client compares the filled-in file with the client's copy now (content, and the owner, group
 * and mode the rule gives); a push writes it there, where the client's policy allows, and approves it in the
 * client's integrity baseline.
 * <p>
 * A file imported from a client (kept under clients/&lt;client&gt;/resources by its path) is managed for that client
 * alone: a rule of its own, aimed more closely than any library rule. Each managed file has an update mode (manual,
 * keep client changes, server always wins - see Update) and may be held on a client (a local override that's left
 * alone). What was last known to be in place on each client - pushed, imported or found so - is kept by its SHA-256 in
 * clients/&lt;client&gt;/configuration-sync.xml, which is how a difference is told to be the client's or the server's.
 */
public class ConfigurationService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    public static final String CONFIGURATION = "repo:/configuration";
    public static final String LIBRARY = CONFIGURATION + "/library";
    public static final String DOCUMENT = CONFIGURATION + "/configuration.xml";
    public static final String SCHEMA = "defaults/configuration/configuration.xsd";
    /** the schema a client's policy (config/policy.xml) follows, for a copy of it kept in the library */
    public static final String CLIENT_POLICY_SCHEMA = "defaults/client_policy.xsd";
    /** @@NAME@@ */
    private static final Pattern PLACEHOLDER = Pattern.compile("@@([A-Z][A-Z0-9_]*)@@");
    private static final Pattern LIBRARY_NAME = Pattern.compile("[A-Za-z0-9._@+-]+(/[A-Za-z0-9._@+-]+)*");
    private static final long TIMEOUT = 120000;

    private final OnDemandService onDemandService;
    private final ReleaseService releaseService;
    private final IntegrityService integrityService;
    private final CompareService compareService;
    private com.delcyon.capo.schema.SchemaModel schema;
    private com.delcyon.capo.schema.SchemaModel clientPolicySchema;

    public ConfigurationService(OnDemandService onDemandService, ReleaseService releaseService, IntegrityService integrityService, CompareService compareService)
    {
        this.onDemandService = onDemandService;
        this.releaseService = releaseService;
        this.integrityService = integrityService;
        this.compareService = compareService;
    }

    /** makes /configuration, its library, and an empty configuration.xml, the first time */
    public void ensureConfigurationNode() throws Exception
    {
        node(LIBRARY);
        if (readBytes(DOCUMENT) == null || readBytes(DOCUMENT).length == 0)
        {
            writeBytes(DOCUMENT, ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<!-- Copy rules: a library file (repo:/configuration/library), where it goes on a client, and who it's for.\n"
                    + "     Values fill @@NAME@@ placeholders in library files: everyone's, then a client's tags', then its own. -->\n"
                    + "<configuration>\n    <values/>\n</configuration>\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    /** the client policy's schema, for editing a policy.xml in the library */
    public synchronized com.delcyon.capo.schema.SchemaModel getClientPolicySchema() throws Exception
    {
        if (clientPolicySchema == null)
        {
            try (InputStream inputStream = ConfigurationService.class.getClassLoader().getResourceAsStream(CLIENT_POLICY_SCHEMA))
            {
                if (inputStream == null)
                {
                    throw new java.io.IOException(CLIENT_POLICY_SCHEMA + " isn't in this build");
                }
                clientPolicySchema = new com.delcyon.capo.schema.SchemaModel(inputStream.readAllBytes());
            }
        }
        return clientPolicySchema;
    }

    public synchronized com.delcyon.capo.schema.SchemaModel getSchema() throws Exception
    {
        if (schema == null)
        {
            try (InputStream inputStream = ConfigurationService.class.getClassLoader().getResourceAsStream(SCHEMA))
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

    // ===================================== library =====================================

    /** the library's files, by their path in it, sorted */
    public List<String> listLibrary() throws Exception
    {
        List<String> files = new ArrayList<String>();
        addLibrary(files, LIBRARY, "");
        Collections.sort(files);
        return files;
    }

    private void addLibrary(List<String> files, String uri, String prefix) throws Exception
    {
        for (String name : childNames(uri))
        {
            String childURI = uri + "/" + name;
            ResourceDescriptor child = CapoApplication.getDataManager().getResourceDescriptor(null, childURI);
            if (child.getResourceMetaData(null).isContainer() && child.getResourceMetaData(null).getContainedResources().isEmpty() == false)
            {
                addLibrary(files, childURI, prefix + name + "/");
            }
            else
            {
                files.add(prefix + name);
            }
        }
    }

    /** a library file's content, or null if there's no such file */
    public byte[] getLibraryFile(String name) throws Exception
    {
        return readBytes(libraryURI(name));
    }

    /** a library file's versions, oldest first (what its history shows) */
    public List<java.util.Map<String, String>> libraryVersions(String name) throws Exception
    {
        return versions(libraryURI(name));
    }

    /** one version of a library file, or null */
    public byte[] getLibraryFileVersion(String name, String version) throws Exception
    {
        return readVersion(libraryURI(name), version);
    }

    public String libraryURI(String name)
    {
        if (name == null || LIBRARY_NAME.matcher(name).matches() == false || ("/" + name + "/").contains("/../") || ("/" + name + "/").contains("/./"))
        {
            throw new IllegalArgumentException("Not a library name: " + name + " (letters, digits, . _ @ + - and / between names)");
        }
        return LIBRARY + "/" + name;
    }

    /** writes a library file as a new version */
    public void saveLibraryFile(String name, byte[] content) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION, null);
        writeVersioned(libraryURI(name), content);
    }

    /** a library file deleted, with its versions - not while a copy rule uses it */
    public void deleteLibraryFile(String name) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION, null);
        List<Rule> using = rulesUsing(name);
        if (using.isEmpty() == false)
        {
            throw new IllegalStateException(name + " is used by " + using.stream().map(rule -> rule.name).toList() + ": change those rules first");
        }
        delete(libraryURI(name));
    }

    /** reads a text file from a client into the library */
    public void importToLibrary(String clientID, String path, String name) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION, null);
        byte[] content = onDemandService.read(clientID, path, OnDemandService.MAXIMUM_IMPORT_BYTES, TIMEOUT);
        if (onDemandService.isText(content) == false)
        {
            throw new IllegalArgumentException(path + " isn't a text file; the library takes text files");
        }
        saveLibraryFile(name, content);
    }

    /** a library name for a client path: /etc/ssh/sshd_config -> etc/ssh/sshd_config */
    public String suggestLibraryName(String path)
    {
        String name = path.replaceAll("^/+", "").replaceAll("[^A-Za-z0-9._@+/-]", "_");
        return name.isEmpty() ? "file" : name;
    }

    /**
     * the library name for the variant of a path for one audience (a tag or a client; "" for every client):
     * etc/redhat-release@el9, etc/hosts
     */
    public String suggestLibraryName(String path, String audience)
    {
        return suggestLibraryName(path) + (audience == null || audience.isEmpty() ? "" : "@" + audience.replaceAll("[^A-Za-z0-9._+-]", "_"));
    }

    /** the rule name for the variant of a path for one audience: redhat-release-el9, hosts */
    public String suggestRuleName(String path, String audience)
    {
        String base = path.substring(path.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_");
        base = base.isEmpty() ? "file" : base;
        return audience == null || audience.isEmpty() ? base : base + "-" + audience.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** the rules that use a library file */
    public List<Rule> rulesUsing(String file) throws Exception
    {
        List<Rule> using = new ArrayList<Rule>();
        for (Rule rule : getRules())
        {
            if (rule.file.equals(file))
            {
                using.add(rule);
            }
        }
        return using;
    }

    /** every rule that puts a file at path - its variants, for whoever each is for */
    public List<Rule> rulesForPath(String path) throws Exception
    {
        List<Rule> variants = new ArrayList<Rule>();
        for (Rule rule : getRules())
        {
            if (rule.path.equals(path))
            {
                variants.add(rule);
            }
        }
        return variants;
    }

    // ===================================== rules =====================================

    /** a copy rule: a library file, where it goes, and who it's for */
    public static class Rule
    {
        public String name = "";
        public String file = "";
        public String path = "";
        public String owner = "";
        public String group = "";
        public String mode = "";
        public boolean all;
        public final Set<String> tags = new LinkedHashSet<String>();
        public final Set<String> clients = new LinkedHashSet<String>();
        /** its update mode as set on it ("" for configuration.xml's default) */
        public String update = "";
        /** for a file imported from a client: where it's kept (repo:/clients/&lt;client&gt;/resources/...); "" for a library rule */
        public String imported = "";
        /** the configuration policy it's in (whose audience it has); a client's imported files are in client-&lt;id&gt; */
        public String policy = "";
        /** its policy's priority: between two as closely aimed at a client, the higher wins */
        public int priority;
        /** its policy's update mode, for a rule without its own ("" for the configuration's default) */
        public String policyUpdate = "";
        /** a task run on the client after the file's written there (newaliases after /etc/aliases); "" for none */
        public String after = "";

        /** imported from its one client and managed for it alone, not a library file */
        public boolean isImported()
        {
            return imported.isEmpty() == false;
        }

        /** a client's own imported copy: closer than any rule from the library */
        public static final int IMPORTED = 4;
        /** the client itself */
        public static final int CLIENT = 3;
        /** a tag the client has */
        public static final int TAG = 2;
        /** every client */
        public static final int EVERY_CLIENT = 1;

        /**
         * how closely it's aimed at a client: CLIENT, TAG, EVERY_CLIENT, or 0 when it isn't. Where several rules put a
         * file at one path on a client, the closest wins.
         */
        public int level(String clientID, List<String> clientTags)
        {
            if (clients.contains(clientID))
            {
                return isImported() ? IMPORTED : CLIENT;
            }
            for (String tag : clientTags)
            {
                if (tags.contains(tag))
                {
                    return TAG;
                }
            }
            return all ? EVERY_CLIENT : 0;
        }

        public boolean appliesTo(String clientID, List<String> clientTags)
        {
            if (all || clients.contains(clientID))
            {
                return true;
            }
            for (String tag : clientTags)
            {
                if (tags.contains(tag))
                {
                    return true;
                }
            }
            return false;
        }

        /** "everyone", "tags web, db; capo.client.3" */
        public String appliesTo()
        {
            if (isImported())
            {
                return "this client only (imported)";
            }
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
            return String.join("; ", parts);
        }

        /** "root:root 0600", or what's left out */
        public String ownership()
        {
            String who = owner.isEmpty() && group.isEmpty() ? "" : (owner.isEmpty() ? "?" : owner) + ":" + (group.isEmpty() ? owner.isEmpty() ? "?" : owner : group);
            return (who + " " + mode).trim();
        }
    }

    /**
     * A configuration policy: files (copy rules) - and packages - for the clients it applies to: every client, those
     * with its tags, or those it names. A client gets everything from every policy it's in; where two say different
     * things about one path (or package), the one aimed more closely at it wins - its imported copy, then a policy
     * naming it, then one for a tag it has, then one for every client - and, as closely aimed, the higher priority.
     * Each client has its own, client-&lt;id&gt;, for what's for it alone (with its imported files).
     */
    public static class Policy
    {
        public String name = "";
        public String description = "";
        public boolean all;
        public final Set<String> tags = new LinkedHashSet<String>();
        public final Set<String> clients = new LinkedHashSet<String>();
        public int priority;
        /** minutes between its clients' configuration checks; null when it doesn't say */
        public Integer every;
        /** the update mode of its rules (and packages) that don't set their own; "" for the configuration's default */
        public String update = "";
        public final List<Rule> rules = new ArrayList<Rule>();
        public final List<PackageWanted> packages = new ArrayList<PackageWanted>();
        public final List<ServiceWanted> services = new ArrayList<ServiceWanted>();
        /** its SELinux: &lt;selinux mode/&gt;, &lt;boolean name value/&gt;, &lt;module name installed/&gt; */
        public final List<SelinuxWanted> selinux = new ArrayList<SelinuxWanted>();

        /** a client's own policy: client-&lt;id&gt;, for that client alone */
        public boolean isClientOwn()
        {
            return clients.size() == 1 && tags.isEmpty() && all == false && name.equals(CLIENT_POLICY_PREFIX + clients.iterator().next());
        }

        /** as Rule.level: CLIENT, TAG, EVERY_CLIENT, or 0 when it doesn't apply */
        public int level(String clientID, List<String> clientTags)
        {
            if (clients.contains(clientID))
            {
                return Rule.CLIENT;
            }
            for (String tag : clientTags)
            {
                if (tags.contains(tag))
                {
                    return Rule.TAG;
                }
            }
            return all ? Rule.EVERY_CLIENT : 0;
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

        /** the same clients as a rule's (all, tags, clients) */
        boolean sameAudience(boolean all, Set<String> tags, Set<String> clients)
        {
            return this.all == all && this.tags.equals(tags) && this.clients.equals(clients);
        }
    }

    /** a package a policy wants installed, or absent */
    public static class PackageWanted
    {
        public String name = "";
        /** installed or absent */
        public String state = INSTALLED;
        /** a version (version-release, or just version) it should be at; "" for any */
        public String version = "";
        /** its own update mode; "" for its policy's, else the configuration's */
        public String update = "";
        public String policy = "";
        public int priority;
        public String policyUpdate = "";
        public boolean all;
        public final Set<String> tags = new LinkedHashSet<String>();
        public final Set<String> clients = new LinkedHashSet<String>();

        public static final String INSTALLED = "installed";
        public static final String ABSENT = "absent";

        public boolean wantsInstalled()
        {
            return ABSENT.equals(state) == false;
        }

        /** "installed", "absent", "installed at 1.2-3" */
        public String describe()
        {
            return state + (version.isEmpty() || wantsInstalled() == false ? "" : " at " + version);
        }
    }

    /** a service a policy wants enabled (started at boot), or disabled - and running, or stopped, where it says */
    public static class ServiceWanted
    {
        /** a service's hold: its path among a client's holds (a file's is its path) */
        public static final String HOLD_PREFIX = "service:";
        public String name = "";
        public boolean enabled = true;
        /** running (true), stopped (false), or not said (null) */
        public Boolean running;
        /** its own update mode; "" for its policy's, else the configuration's */
        public String update = "";
        public String policy = "";
        public int priority;
        public String policyUpdate = "";
        public boolean all;
        public final Set<String> tags = new LinkedHashSet<String>();
        public final Set<String> clients = new LinkedHashSet<String>();

        public ServiceWanted()
        {
        }

        public ServiceWanted(String name, boolean enabled)
        {
            this.name = name;
            this.enabled = enabled;
        }

        public ServiceWanted(String name, boolean enabled, Boolean running)
        {
            this(name, enabled);
            this.running = running;
        }

        /** "enabled", "enabled and running", "disabled and stopped" */
        public String describe()
        {
            return (enabled ? "enabled" : "disabled") + (running == null ? "" : running ? " and running" : " and stopped");
        }

        /** the same as another says: enabled, and running (or not said) alike */
        public boolean saysSame(ServiceWanted other)
        {
            return enabled == other.enabled && java.util.Objects.equals(running, other.running);
        }
    }

    /**
     * Something a policy says about its clients' SELinux: its mode (&lt;selinux mode="enforcing"/&gt;: at boot, and now
     * where it can be), a boolean (&lt;boolean name="httpd_can_network_connect" value="on"/&gt;, now and at boot), or a
     * module from the library (&lt;module name="wazuh_control"/&gt; installed and enabled, installed="false" not there).
     */
    public static class SelinuxWanted
    {
        public static final String MODE = "selinux";
        public static final String BOOLEAN = "boolean";
        public static final String MODULE = "module";
        public static final List<String> MODES = List.of("enforcing", "permissive", "disabled");

        /** selinux, boolean or module - its element */
        public String kind = "";
        /** the boolean's or module's name; "mode" for the mode */
        public String name = "";
        /** enforcing/permissive/disabled, on/off, or installed/removed */
        public String value = "";
        public String update = "";
        public String policy = "";
        public int priority;
        public String policyUpdate = "";
        public boolean all;
        public final Set<String> tags = new LinkedHashSet<String>();
        public final Set<String> clients = new LinkedHashSet<String>();

        public SelinuxWanted()
        {
        }

        public SelinuxWanted(String kind, String name, String value)
        {
            this.kind = kind;
            this.name = kind.equals(MODE) ? "mode" : name;
            this.value = value;
        }

        /** one a name: kind:name */
        public String key()
        {
            return kind + ":" + name;
        }

        /** "SELinux enforcing", "boolean httpd_can_network_connect on", "module wazuh_control installed" */
        public String label()
        {
            return kind.equals(MODE) ? "SELinux" : kind + " " + name;
        }

        public String describe()
        {
            return value;
        }

        /** the value is one it can be */
        public void check()
        {
            switch (kind)
            {
                case MODE -> {
                    if (MODES.contains(value) == false)
                    {
                        throw new IllegalArgumentException("SELinux is enforcing, permissive or disabled, not " + value);
                    }
                }
                case BOOLEAN -> {
                    if (name.matches("[A-Za-z0-9_]+") == false || List.of("on", "off").contains(value) == false)
                    {
                        throw new IllegalArgumentException("A boolean is a name (letters, digits, _) on or off: " + name + " " + value);
                    }
                }
                case MODULE -> {
                    if (name.matches("[A-Za-z][A-Za-z0-9_]*") == false || List.of("installed", "removed").contains(value) == false)
                    {
                        throw new IllegalArgumentException("A module is a name (letters, digits, _) installed or removed: " + name + " " + value);
                    }
                }
                default -> throw new IllegalArgumentException("Not something about SELinux: " + kind);
            }
        }
    }

    /** a client's own configuration policy is named this, then its id */
    public static final String CLIENT_POLICY_PREFIX = "client-";

    public Document getDocument() throws Exception
    {
        Document document = readDocument(DOCUMENT);
        if (document == null)
        {
            ensureConfigurationNode();
            document = readDocument(DOCUMENT);
        }
        if (children(document.getDocumentElement(), "rule").isEmpty() == false)
        {
            migrateRules(document);
        }
        return document;
    }

    /**
     * Rules from before policies, each with its own audience, go into the policy for that audience - every-client,
     * tag-&lt;tag&gt;, client-&lt;id&gt; or for-&lt;names&gt; - made as needed. Nothing else about them changes.
     */
    private synchronized void migrateRules(Document document) throws Exception
    {
        Element root = document.getDocumentElement();
        List<Element> loose = children(root, "rule");
        if (loose.isEmpty())
        {
            return;
        }
        for (Element element : loose)
        {
            boolean all = element.getAttribute("all").equals("true") || element.getAttribute("all").equals("1");
            Set<String> tags = new LinkedHashSet<String>(names(element.getAttribute("tags")));
            Set<String> clients = new LinkedHashSet<String>(names(element.getAttribute("clients")));
            Element policy = policyElementFor(document, all, tags, clients);
            for (String attribute : List.of("all", "tags", "clients"))
            {
                element.removeAttribute(attribute);
            }
            Node before = element.getPreviousSibling();
            if (before != null && before.getNodeType() == Node.TEXT_NODE && before.getTextContent().isBlank())
            {
                root.removeChild(before);
            }
            root.removeChild(element);
            policy.appendChild(document.createTextNode("\n        "));
            policy.appendChild(element);
        }
        for (Element policy : children(root, "policy"))
        {
            Node last = policy.getLastChild();
            if (last != null && (last.getNodeType() != Node.TEXT_NODE || last.getTextContent().isBlank() == false))
            {
                policy.appendChild(document.createTextNode("\n    "));
            }
        }
        saveDocument(document);
        CapoApplication.logger.log(java.util.logging.Level.INFO, "Configuration: " + loose.size() + " copy rules moved into policies for their clients");
    }

    /** the policy element for exactly these clients, made (named for them) if there's none */
    private Element policyElementFor(Document document, boolean all, Set<String> tags, Set<String> clients)
    {
        Element root = document.getDocumentElement();
        for (Element element : children(root, "policy"))
        {
            Policy policy = readPolicy(element, false);
            if (policy.sameAudience(all, tags, clients))
            {
                return element;
            }
        }
        List<String> everyone = new ArrayList<String>(tags);
        everyone.addAll(clients);
        String base = all ? "every-client" : tags.size() == 1 && clients.isEmpty() ? "tag-" + tags.iterator().next()
                : clients.size() == 1 && tags.isEmpty() ? CLIENT_POLICY_PREFIX + clients.iterator().next() : "for-" + String.join("-", everyone);
        String name = base;
        for (int number = 2; policyElement(document, name) != null; number++)
        {
            name = base + "-" + number;
        }
        Element element = document.createElementNS(null, "policy");
        element.setAttributeNS(null, "name", name);
        if (all)
        {
            element.setAttributeNS(null, "all", "true");
        }
        setIfThere(element, "tags", String.join(",", tags));
        setIfThere(element, "clients", String.join(",", clients));
        Node after = firstAfterPolicies(root);
        root.insertBefore(element, after);
        root.insertBefore(document.createTextNode("\n    "), after);
        return element;
    }

    private Element policyElement(Document document, String name)
    {
        for (Element element : children(document.getDocumentElement(), "policy"))
        {
            if (element.getAttribute("name").equals(name))
            {
                return element;
            }
        }
        return null;
    }

    /** a policy element read; with its rules and packages if asked */
    private Policy readPolicy(Element element, boolean withContents)
    {
        Policy policy = new Policy();
        policy.name = element.getAttribute("name");
        policy.description = element.getAttribute("description");
        policy.all = element.getAttribute("all").equals("true") || element.getAttribute("all").equals("1");
        policy.tags.addAll(names(element.getAttribute("tags")));
        policy.clients.addAll(names(element.getAttribute("clients")));
        policy.priority = element.getAttribute("priority").matches("-?[0-9]+") ? Integer.parseInt(element.getAttribute("priority")) : 0;
        policy.every = element.getAttribute("every").matches("[0-9]+") ? Integer.valueOf(element.getAttribute("every")) : null;
        policy.update = element.getAttribute("update").trim();
        if (withContents)
        {
            for (Element child : children(element, "rule"))
            {
                Rule rule = readRule(child);
                rule.policy = policy.name;
                rule.priority = policy.priority;
                rule.policyUpdate = policy.update;
                rule.all = policy.all;
                rule.tags.addAll(policy.tags);
                rule.clients.addAll(policy.clients);
                policy.rules.add(rule);
            }
            for (Element child : children(element, "package"))
            {
                PackageWanted wanted = new PackageWanted();
                wanted.name = child.getAttribute("name");
                wanted.state = child.getAttribute("state").isEmpty() ? PackageWanted.INSTALLED : child.getAttribute("state");
                wanted.version = child.getAttribute("version").trim();
                wanted.update = child.getAttribute("update").trim();
                wanted.policy = policy.name;
                wanted.priority = policy.priority;
                wanted.policyUpdate = policy.update;
                wanted.all = policy.all;
                wanted.tags.addAll(policy.tags);
                wanted.clients.addAll(policy.clients);
                policy.packages.add(wanted);
            }
            for (Element child : children(element, "service"))
            {
                ServiceWanted wanted = new ServiceWanted();
                wanted.name = child.getAttribute("name");
                wanted.enabled = child.getAttribute("enabled").isEmpty() || Boolean.parseBoolean(child.getAttribute("enabled").trim()) || child.getAttribute("enabled").trim().equals("1");
                String running = child.getAttribute("running").trim();
                wanted.running = running.isEmpty() ? null : Boolean.valueOf(running.equals("true") || running.equals("1"));
                wanted.update = child.getAttribute("update").trim();
                wanted.policy = policy.name;
                wanted.priority = policy.priority;
                wanted.policyUpdate = policy.update;
                wanted.all = policy.all;
                wanted.tags.addAll(policy.tags);
                wanted.clients.addAll(policy.clients);
                policy.services.add(wanted);
            }
            for (String kind : List.of(SelinuxWanted.MODE, SelinuxWanted.BOOLEAN, SelinuxWanted.MODULE))
            {
                for (Element child : children(element, kind))
                {
                    SelinuxWanted wanted = new SelinuxWanted(kind, child.getAttribute("name").trim(), switch (kind)
                    {
                        case SelinuxWanted.MODE -> child.getAttribute("mode").trim();
                        case SelinuxWanted.BOOLEAN -> child.getAttribute("value").trim().isEmpty() ? "on" : child.getAttribute("value").trim();
                        default -> child.getAttribute("installed").trim().equals("false") ? "removed" : "installed";
                    });
                    wanted.update = child.getAttribute("update").trim();
                    wanted.policy = policy.name;
                    wanted.priority = policy.priority;
                    wanted.policyUpdate = policy.update;
                    wanted.all = policy.all;
                    wanted.tags.addAll(policy.tags);
                    wanted.clients.addAll(policy.clients);
                    policy.selinux.add(wanted);
                }
            }
        }
        return policy;
    }

    private Rule readRule(Element element)
    {
        Rule rule = new Rule();
        rule.name = element.getAttribute("name");
        rule.file = element.getAttribute("file");
        rule.path = element.getAttribute("path");
        rule.owner = element.getAttribute("owner").trim();
        rule.group = element.getAttribute("group").trim();
        rule.mode = element.getAttribute("mode").trim();
        rule.all = element.getAttribute("all").equals("true") || element.getAttribute("all").equals("1");
        rule.tags.addAll(names(element.getAttribute("tags")));
        rule.clients.addAll(names(element.getAttribute("clients")));
        rule.update = element.getAttribute("update").trim();
        rule.after = element.getAttribute("after").trim();
        return rule;
    }

    /** every rule element, in its policy or (from before policies) on its own */
    private List<Element> ruleElements(Document document)
    {
        List<Element> elements = new ArrayList<Element>();
        for (Element policy : children(document.getDocumentElement(), "policy"))
        {
            elements.addAll(children(policy, "rule"));
        }
        elements.addAll(children(document.getDocumentElement(), "rule"));
        return elements;
    }

    private Element ruleElement(Document document, String name)
    {
        for (Element element : ruleElements(document))
        {
            if (element.getAttribute("name").equals(name))
            {
                return element;
            }
        }
        return null;
    }

    // ===================================== policies =====================================

    /** every configuration policy, with its rules and packages, in the document's order */
    public List<Policy> getPolicies() throws Exception
    {
        List<Policy> policies = new ArrayList<Policy>();
        for (Element element : children(getDocument().getDocumentElement(), "policy"))
        {
            policies.add(readPolicy(element, true));
        }
        return policies;
    }

    public Policy getPolicy(String name) throws Exception
    {
        Element element = policyElement(getDocument(), name);
        if (element == null)
        {
            throw new IllegalArgumentException("There's no configuration policy " + name);
        }
        return readPolicy(element, true);
    }

    /** how often its configuration is checked: its policies' every, the closest (then highest priority) winning; else the server's */
    public com.delcyon.capo.server.Schedule scheduleFor(String clientID, int defaultMinutes) throws Exception
    {
        List<String> tags = releaseService.getTags(clientID);
        List<com.delcyon.capo.server.Schedule.Candidate> candidates = new ArrayList<com.delcyon.capo.server.Schedule.Candidate>();
        for (Policy policy : policiesFor(clientID))
        {
            if (policy.every != null)
            {
                int level = policy.isClientOwn() ? com.delcyon.capo.server.Schedule.OWN : policy.level(clientID, tags);
                candidates.add(new com.delcyon.capo.server.Schedule.Candidate(level, policy.priority, policy.every, "configuration policy " + policy.name));
            }
        }
        return new com.delcyon.capo.server.Schedule("configuration").choose(candidates, defaultMinutes, "the server's default");
    }

    /** the policies a client is in, most closely aimed (then highest priority) first; its own is always there */
    public List<Policy> policiesFor(String clientID) throws Exception
    {
        List<String> tags = releaseService.getTags(clientID);
        List<Policy> policies = new ArrayList<Policy>();
        boolean own = false;
        for (Policy policy : getPolicies())
        {
            if (policy.level(clientID, tags) > 0)
            {
                policies.add(policy);
                own = own || policy.name.equals(clientPolicyName(clientID));
            }
        }
        if (own == false)
        {
            //made when something's first put in it
            Policy policy = new Policy();
            policy.name = clientPolicyName(clientID);
            policy.clients.add(clientID);
            policies.add(policy);
        }
        policies.sort(java.util.Comparator.comparing((Policy policy) -> -policy.level(clientID, tags)).thenComparing(policy -> -policy.priority));
        return policies;
    }

    /**
     * Puts a package in a policy (or changes what it says about one): installed or absent, at a version or any, with its
     * own update mode or the policy's. A client's own policy is made when it's first given something.
     */
    public synchronized void savePackage(String policyName, PackageWanted wanted) throws Exception
    {
        if (wanted.name == null || wanted.name.matches("[A-Za-z0-9][A-Za-z0-9._+\\-]*") == false)
        {
            throw new IllegalArgumentException("A package's name is letters, digits, '.', '_', '+' and '-'");
        }
        if (List.of(PackageWanted.INSTALLED, PackageWanted.ABSENT).contains(wanted.state) == false)
        {
            throw new IllegalArgumentException("A package is wanted installed or absent, not " + wanted.state);
        }
        Document document = getDocument();
        Element policy = policyElement(document, policyName);
        if (policy == null && policyName.startsWith(CLIENT_POLICY_PREFIX))
        {
            String clientID = policyName.substring(CLIENT_POLICY_PREFIX.length());
            policy = policyElementFor(document, false, new LinkedHashSet<String>(), new LinkedHashSet<String>(List.of(clientID)));
        }
        if (policy == null)
        {
            throw new IllegalArgumentException("There's no configuration policy " + policyName);
        }
        Policy read = readPolicy(policy, false);
        requireAudience(read.all, read.tags, read.clients);
        Element element = null;
        for (Element existing : children(policy, "package"))
        {
            if (existing.getAttribute("name").equals(wanted.name))
            {
                element = existing;
            }
        }
        if (element == null && firstOf(policy, "service") != null)
        {
            //packages before services, as the schema has them
            element = document.createElementNS(null, "package");
            policy.insertBefore(element, firstOf(policy, "service"));
            policy.insertBefore(document.createTextNode("\n        "), firstOf(policy, "service"));
        }
        if (element == null)
        {
            element = document.createElementNS(null, "package");
            Node last = policy.getLastChild();
            Node before = last != null && last.getNodeType() == Node.TEXT_NODE && last.getTextContent().isBlank() ? last : null;
            policy.insertBefore(document.createTextNode("\n        "), before);
            policy.insertBefore(element, before);
            if (before == null)
            {
                policy.appendChild(document.createTextNode("\n    "));
            }
        }
        for (String attribute : List.of("state", "version", "update"))
        {
            element.removeAttribute(attribute);
        }
        element.setAttributeNS(null, "name", wanted.name);
        if (wanted.wantsInstalled() == false)
        {
            element.setAttributeNS(null, "state", PackageWanted.ABSENT);
        }
        setIfThere(element, "version", wanted.wantsInstalled() ? wanted.version : "");
        setIfThere(element, "update", wanted.update);
        saveDocument(document);
        sayTies();
    }

    /** takes a package out of a policy (nothing on any client changes) */
    public synchronized void removePackage(String policyName, String name) throws Exception
    {
        Document document = getDocument();
        Element policy = policyElement(document, policyName);
        if (policy == null)
        {
            throw new IllegalArgumentException("There's no configuration policy " + policyName);
        }
        Policy read = readPolicy(policy, false);
        requireAudience(read.all, read.tags, read.clients);
        boolean found = false;
        for (Element existing : children(policy, "package"))
        {
            if (existing.getAttribute("name").equals(name))
            {
                Node before = existing.getPreviousSibling();
                if (before != null && before.getNodeType() == Node.TEXT_NODE && before.getTextContent().isBlank())
                {
                    policy.removeChild(before);
                }
                policy.removeChild(existing);
                found = true;
            }
        }
        if (found == false)
        {
            throw new IllegalArgumentException("Policy " + policyName + " doesn't have " + name);
        }
        saveDocument(document);
    }

    /** a package's mode: its own, else its policy's, else the default */
    public Update updateFor(PackageWanted wanted) throws Exception
    {
        Update update = Update.of(wanted.update);
        if (update == null)
        {
            update = Update.of(wanted.policyUpdate);
        }
        return update == null ? getDefaultUpdate() : update;
    }

    /** a package a client's policies say something about, beside what it has (from its last package list) */
    public static class PackageStatus
    {
        public final AppliedPackage applied;
        /** the versions installed now (epoch:version-release.arch); empty when it isn't */
        public final List<String> installed = new ArrayList<String>();
        /** name.arch of each installed one (what removing takes) */
        final List<String> keys = new ArrayList<String>();
        public boolean inPlace;
        /** when the package list was read */
        public String listed = "";
        public Update update = Update.manual;
        public String problem = "";

        PackageStatus(AppliedPackage applied)
        {
            this.applied = applied;
        }

        /** "installed 0.14-7.el6.x86_64", "not installed", "installed 0.15-1 - wants 0.14" */
        public String describe()
        {
            if (problem.isEmpty() == false)
            {
                return problem;
            }
            String now = installed.isEmpty() ? "not installed" : "installed " + String.join(", ", installed);
            return inPlace ? now : now + " - wants " + applied.wanted.describe();
        }
    }

    private com.delcyon.capo.resources.PackageService packageService()
    {
        return ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getPackageService();
    }

    /** the packages a client's policies want, each beside what its last package list says it has */
    public List<PackageStatus> packageStatus(String clientID) throws Exception
    {
        List<AppliedPackage> applied = packagesAppliedFor(clientID);
        List<PackageStatus> statuses = new ArrayList<PackageStatus>();
        if (applied.isEmpty())
        {
            return statuses;
        }
        com.delcyon.capo.resources.PackageService.PackageList list = null;
        String problem = "";
        try
        {
            list = packageService().latestOrRead(clientID);
        }
        catch (Exception exception)
        {
            problem = "couldn't read its packages: " + (exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        for (AppliedPackage one : applied)
        {
            PackageStatus status = new PackageStatus(one);
            status.update = updateFor(one.wanted);
            if (list == null)
            {
                status.problem = problem;
                statuses.add(status);
                continue;
            }
            status.listed = list.id;
            boolean versionFound = false;
            for (com.delcyon.capo.resources.PackageService.InstalledPackage installed : list.packages)
            {
                if (installed.name.equals(one.wanted.name))
                {
                    status.installed.add(installed.evr() + (installed.arch.isEmpty() ? "" : "." + installed.arch));
                    status.keys.add(installed.key());
                    versionFound = versionFound || versionMatches(installed, one.wanted.version);
                }
            }
            status.inPlace = one.wanted.wantsInstalled() ? status.installed.isEmpty() == false && (one.wanted.version.isEmpty() || versionFound) : status.installed.isEmpty();
            statuses.add(status);
        }
        return statuses;
    }

    /** "0.14", "0.14-7.el6" or "1:0.14-7.el6" against what's installed */
    boolean versionMatches(com.delcyon.capo.resources.PackageService.InstalledPackage installed, String version)
    {
        String wanted = version.trim();
        String withoutEpoch = wanted.replaceFirst("^[0-9]+:", "");
        return wanted.equals(installed.evr()) || withoutEpoch.equals(installed.version) || withoutEpoch.equals(installed.version + "-" + installed.release);
    }

    /**
     * Installs or removes, as its policies say, the client's packages that aren't so (these, by name; all of them for
     * null) - in the background, as one change; null when there's nothing to do.
     */
    public com.delcyon.capo.resources.PackageService.PackageJob applyPackages(String clientID, java.util.Collection<String> names) throws Exception
    {
        List<String> install = new ArrayList<String>();
        List<String> remove = new ArrayList<String>();
        for (PackageStatus status : packageStatus(clientID))
        {
            if (status.inPlace || status.problem.isEmpty() == false || status.applied.tied.isEmpty() == false || (names != null && names.contains(status.applied.wanted.name) == false))
            {
                continue;
            }
            PackageWanted wanted = status.applied.wanted;
            if (wanted.wantsInstalled())
            {
                install.add(wanted.version.isEmpty() ? wanted.name : wanted.name + "-" + wanted.version.replaceFirst("^[0-9]+:", ""));
            }
            else
            {
                remove.addAll(status.keys);
            }
        }
        if (install.isEmpty() && remove.isEmpty())
        {
            return null;
        }
        return packageService().apply(packageService().planFor(clientID, install, remove), false);
    }

    /**
     * Auto-update's packages: those whose mode isn't manual and aren't so, installed or removed together. A package
     * can't tell which side changed it, so either automatic mode puts it as its policy says. Says what it started.
     */
    public String autoUpdatePackages(String clientID)
    {
        try
        {
            List<String> names = new ArrayList<String>();
            for (PackageStatus status : packageStatus(clientID))
            {
                if (status.inPlace == false && status.update != Update.manual && status.problem.isEmpty() && status.applied.tied.isEmpty())
                {
                    names.add(status.applied.wanted.name);
                }
            }
            if (names.isEmpty())
            {
                return "";
            }
            com.delcyon.capo.resources.PackageService.PackageJob job = applyPackages(clientID, names);
            if (job == null)
            {
                return "";
            }
            CapoApplication.logger.log(java.util.logging.Level.INFO, "Auto-update: " + clientID + "'s packages " + String.join(", ", names) + ", as its configuration policies say");
            return "packages " + String.join(", ", names);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(java.util.logging.Level.WARNING, "Auto-update: couldn't put " + clientID + "'s packages as its policies say", exception);
            return "";
        }
    }

    // ===================================== services =====================================

    /**
     * Puts services in a policy (or changes what it says about them): enabled or disabled, with their own update mode or
     * the policy's. A client's own policy is made when it's first given something. One save for them all.
     */
    public synchronized void saveServices(String policyName, List<ServiceWanted> services) throws Exception
    {
        for (ServiceWanted wanted : services)
        {
            if (wanted.name == null || wanted.name.matches("[A-Za-z0-9@][A-Za-z0-9@._:\\\\-]*") == false)
            {
                throw new IllegalArgumentException("A service's name is letters, digits, '@', '.', '_', ':' and '-': " + wanted.name);
            }
        }
        Document document = getDocument();
        Element policy = policyElement(document, policyName);
        if (policy == null && policyName.startsWith(CLIENT_POLICY_PREFIX))
        {
            String clientID = policyName.substring(CLIENT_POLICY_PREFIX.length());
            policy = policyElementFor(document, false, new LinkedHashSet<String>(), new LinkedHashSet<String>(List.of(clientID)));
        }
        if (policy == null)
        {
            throw new IllegalArgumentException("There's no configuration policy " + policyName);
        }
        Policy read = readPolicy(policy, false);
        requireAudience(read.all, read.tags, read.clients);
        for (ServiceWanted wanted : services)
        {
            Element element = null;
            for (Element existing : children(policy, "service"))
            {
                if (existing.getAttribute("name").equals(wanted.name))
                {
                    element = existing;
                }
            }
            if (element == null)
            {
                element = document.createElementNS(null, "service");
                Node last = policy.getLastChild();
                Node before = last != null && last.getNodeType() == Node.TEXT_NODE && last.getTextContent().isBlank() ? last : null;
                //services come before what it says about SELinux
                Node selinux = firstOf(policy, SelinuxWanted.MODE, SelinuxWanted.BOOLEAN, SelinuxWanted.MODULE);
                if (selinux != null)
                {
                    policy.insertBefore(element, selinux);
                    policy.insertBefore(document.createTextNode("\n        "), selinux);
                }
                else
                {
                    policy.insertBefore(document.createTextNode("\n        "), before);
                    policy.insertBefore(element, before);
                    if (before == null)
                    {
                        policy.appendChild(document.createTextNode("\n    "));
                    }
                }
            }
            element.removeAttribute("update");
            element.removeAttribute("running");
            element.setAttributeNS(null, "name", wanted.name);
            element.setAttributeNS(null, "enabled", wanted.enabled + "");
            if (wanted.running != null)
            {
                element.setAttributeNS(null, "running", wanted.running + "");
            }
            setIfThere(element, "update", wanted.update);
        }
        saveDocument(document);
        sayTies();
    }

    /**
     * Put in a policy: these services, as wanted, in every client's policy, or else in each tag's own (tag-&lt;tag&gt;)
     * and each client's own - not one policy made for them together - as Add to library does for a file (one's made
     * when there's none). Returns the policies' names. Nothing on any client changes; Apply (or auto-update, by its
     * mode) does.
     */
    public synchronized String putServices(boolean all, Set<String> tags, Set<String> clients, List<ServiceWanted> services) throws Exception
    {
        requireAudience(all, tags, clients);
        Document document = getDocument();
        List<String> names = new ArrayList<String>();
        for (Audience one : audiences(all, tags, clients))
        {
            names.add(policyElementFor(document, one.all, one.tags, one.clients).getAttribute("name"));
        }
        saveDocument(document);
        for (String name : names)
        {
            saveServices(name, services);
        }
        return String.join(", ", names);
    }

    /** whom a put is for, one policy's worth: every client, one tag, or one client */
    public record Audience(boolean all, Set<String> tags, Set<String> clients)
    {
    }

    /** a put's audience split as its policies are: every client; else each tag, and each client, alone */
    public List<Audience> audiences(boolean all, Set<String> tags, Set<String> clients)
    {
        List<Audience> audiences = new ArrayList<Audience>();
        if (all)
        {
            audiences.add(new Audience(true, new LinkedHashSet<String>(), new LinkedHashSet<String>()));
            return audiences;
        }
        for (String tag : tags)
        {
            audiences.add(new Audience(false, new LinkedHashSet<String>(List.of(tag)), new LinkedHashSet<String>()));
        }
        for (String client : clients)
        {
            audiences.add(new Audience(false, new LinkedHashSet<String>(), new LinkedHashSet<String>(List.of(client))));
        }
        return audiences;
    }

    /**
     * Clients' own policies that say otherwise about these services, among the clients a put is for: a client's own
     * beats a tag's and every client's, so the put doesn't apply there until it's taken out of theirs. Each is
     * {its own policy, the client, the service, what its own says}.
     */
    public List<String[]> ownSayingOtherwise(boolean all, Set<String> tags, Set<String> clients, List<ServiceWanted> services) throws Exception
    {
        List<String[]> found = new ArrayList<String[]>();
        for (Policy policy : getPolicies())
        {
            if (policy.isClientOwn() == false)
            {
                continue;
            }
            String client = policy.clients.iterator().next();
            //put in its own: that is its own
            if (clients.contains(client))
            {
                continue;
            }
            boolean forIt = all || releaseService.getTags(client).stream().anyMatch(tags::contains);
            if (forIt == false)
            {
                continue;
            }
            for (ServiceWanted said : policy.services)
            {
                for (ServiceWanted one : services)
                {
                    if (said.name.equals(one.name) && said.saysSame(one) == false)
                    {
                        found.add(new String[] { policy.name, client, said.name, said.describe() });
                    }
                }
            }
        }
        return found;
    }

    /**
     * What putting these services in the policies for these clients would mean on one client, a line each: whether
     * it applies there, and if so whether it wins (what it beats) or loses (to what, more closely aimed or higher
     * priority) or ties (a conflict, applied nowhere until one changes). A put for several tags is one policy each.
     */
    public List<String> putServicesPlan(String clientID, boolean all, Set<String> tags, Set<String> clients, List<ServiceWanted> services) throws Exception
    {
        List<String> lines = new ArrayList<String>();
        for (Audience one : audiences(all, tags, clients))
        {
            lines.addAll(putServicesPlanOne(clientID, one.all, one.tags, one.clients, services));
        }
        return lines;
    }

    /** putServicesPlan for one policy's audience */
    private List<String> putServicesPlanOne(String clientID, boolean all, Set<String> tags, Set<String> clients, List<ServiceWanted> services) throws Exception
    {
        Policy existing = null;
        for (Policy policy : getPolicies())
        {
            if (policy.sameAudience(all, tags, clients))
            {
                existing = policy;
            }
        }
        String policyName = existing != null ? existing.name : "a new policy for " + (all ? "every client" : clients.isEmpty() ? "tag " + String.join(", ", tags) : String.join(", ", clients));
        List<String> lines = new ArrayList<String>();
        List<String> clientTags = releaseService.getTags(clientID);
        for (ServiceWanted one : services)
        {
            ServiceWanted put = new ServiceWanted(one.name, one.enabled, one.running);
            put.policy = existing != null ? existing.name : policyName;
            put.priority = existing != null ? existing.priority : 0;
            put.all = all;
            put.tags.addAll(tags);
            put.clients.addAll(clients);
            List<ServiceWanted> everything = new ArrayList<ServiceWanted>();
            for (Policy policy : getPolicies())
            {
                for (ServiceWanted said : policy.services)
                {
                    //what that policy says now is replaced
                    if (said.name.equals(one.name) && said.policy.equals(put.policy))
                    {
                        continue;
                    }
                    everything.add(said);
                }
            }
            everything.add(put);
            String line = one.name + ": " + put.describe() + " in " + policyName;
            if (level(put, clientID, clientTags) == 0)
            {
                lines.add(line + " - which isn't for " + clientID + " (nothing changes there)");
                continue;
            }
            AppliedService applied = servicesAppliedFor(clientID, clientTags, everything).stream().filter(service -> service.wanted.name.equals(one.name)).findFirst().orElse(null);
            if (applied == null)
            {
                lines.add(line);
            }
            else if (applied.tied.contains(put) || (applied.wanted == put && applied.tied.isEmpty() == false))
            {
                List<String> others = new ArrayList<String>();
                for (ServiceWanted tie : applied.wanted == put ? applied.tied : List.of(applied.wanted))
                {
                    others.add(tie.policy + " (" + tie.describe() + ")");
                }
                lines.add(line + " - conflicts with " + String.join(", ", others) + ": as closely aimed, the same priority - neither applies until one changes");
            }
            else if (applied.wanted == put)
            {
                List<String> beaten = new ArrayList<String>();
                for (ServiceWanted other : applied.overridden)
                {
                    beaten.add(other.policy + " (" + other.describe() + ")");
                }
                lines.add(line + (beaten.isEmpty() ? "" : " - beats " + String.join(", ", beaten)));
            }
            else
            {
                lines.add(line + " - but " + applied.wanted.policy + " wins on " + clientID + " (" + applied.wanted.describe() + ": more closely aimed, or a higher priority)");
            }
        }
        return lines;
    }

    /** takes a service out of a policy (nothing on any client changes) */
    public synchronized void removeService(String policyName, String name) throws Exception
    {
        Document document = getDocument();
        Element policy = policyElement(document, policyName);
        if (policy == null)
        {
            throw new IllegalArgumentException("There's no configuration policy " + policyName);
        }
        Policy read = readPolicy(policy, false);
        requireAudience(read.all, read.tags, read.clients);
        boolean found = false;
        for (Element existing : children(policy, "service"))
        {
            if (existing.getAttribute("name").equals(name))
            {
                Node before = existing.getPreviousSibling();
                if (before != null && before.getNodeType() == Node.TEXT_NODE && before.getTextContent().isBlank())
                {
                    policy.removeChild(before);
                }
                policy.removeChild(existing);
                found = true;
            }
        }
        if (found == false)
        {
            throw new IllegalArgumentException("Policy " + policyName + " doesn't have " + name);
        }
        saveDocument(document);
    }

    // ===================================== SELinux =====================================

    /**
     * Puts what policies say about SELinux in one (or changes it): its mode, booleans, modules - after its services. A
     * client's own policy is made when it's first given something. One save for them all.
     */
    public synchronized void saveSelinux(String policyName, List<SelinuxWanted> settings) throws Exception
    {
        settings.forEach(SelinuxWanted::check);
        Document document = getDocument();
        Element policy = policyElement(document, policyName);
        if (policy == null && policyName.startsWith(CLIENT_POLICY_PREFIX))
        {
            policy = policyElementFor(document, false, new LinkedHashSet<String>(), new LinkedHashSet<String>(List.of(policyName.substring(CLIENT_POLICY_PREFIX.length()))));
        }
        if (policy == null)
        {
            throw new IllegalArgumentException("There's no configuration policy " + policyName);
        }
        Policy read = readPolicy(policy, false);
        requireAudience(read.all, read.tags, read.clients);
        for (SelinuxWanted wanted : settings)
        {
            Element element = selinuxElement(policy, wanted.kind, wanted.name);
            if (element == null)
            {
                element = document.createElementNS(null, wanted.kind);
                Node last = policy.getLastChild();
                Node before = last != null && last.getNodeType() == Node.TEXT_NODE && last.getTextContent().isBlank() ? last : null;
                policy.insertBefore(document.createTextNode("\n        "), before);
                policy.insertBefore(element, before);
                if (before == null)
                {
                    policy.appendChild(document.createTextNode("\n    "));
                }
            }
            element.removeAttribute("update");
            switch (wanted.kind)
            {
                case SelinuxWanted.MODE -> element.setAttributeNS(null, "mode", wanted.value);
                case SelinuxWanted.BOOLEAN -> {
                    element.setAttributeNS(null, "name", wanted.name);
                    element.setAttributeNS(null, "value", wanted.value);
                }
                default -> {
                    element.setAttributeNS(null, "name", wanted.name);
                    if (wanted.value.equals("removed"))
                    {
                        element.setAttributeNS(null, "installed", "false");
                    }
                    else
                    {
                        element.removeAttribute("installed");
                    }
                }
            }
            setIfThere(element, "update", wanted.update);
        }
        saveDocument(document);
    }

    /** takes what a policy says about SELinux out of it (nothing on any client changes): kind and name as SelinuxWanted's */
    public synchronized void removeSelinux(String policyName, String kind, String name) throws Exception
    {
        Document document = getDocument();
        Element policy = policyElement(document, policyName);
        if (policy == null)
        {
            throw new IllegalArgumentException("There's no configuration policy " + policyName);
        }
        Policy read = readPolicy(policy, false);
        requireAudience(read.all, read.tags, read.clients);
        Element existing = selinuxElement(policy, kind, name);
        if (existing == null)
        {
            throw new IllegalArgumentException("Policy " + policyName + " doesn't say anything about " + (kind.equals(SelinuxWanted.MODE) ? "SELinux's mode" : kind + " " + name));
        }
        Node before = existing.getPreviousSibling();
        if (before != null && before.getNodeType() == Node.TEXT_NODE && before.getTextContent().isBlank())
        {
            policy.removeChild(before);
        }
        policy.removeChild(existing);
        saveDocument(document);
    }

    private Element selinuxElement(Element policy, String kind, String name)
    {
        for (Element existing : children(policy, kind))
        {
            if (kind.equals(SelinuxWanted.MODE) || existing.getAttribute("name").equals(name))
            {
                return existing;
            }
        }
        return null;
    }

    /** a setting's mode: its own, else its policy's, else the default */
    public Update updateFor(SelinuxWanted wanted) throws Exception
    {
        Update update = Update.of(wanted.update);
        if (update == null)
        {
            update = Update.of(wanted.policyUpdate);
        }
        return update == null ? getDefaultUpdate() : update;
    }

    /** what a client gets from its policies about one setting (kind:name), and the others that said something about it */
    public static class AppliedSelinux
    {
        public final SelinuxWanted wanted;
        public final List<SelinuxWanted> overridden = new ArrayList<SelinuxWanted>();
        public final List<SelinuxWanted> tied = new ArrayList<SelinuxWanted>();

        public AppliedSelinux(SelinuxWanted wanted)
        {
            this.wanted = wanted;
        }
    }

    /** a client's SELinux from its policies, one a setting: the most closely aimed, then the highest priority */
    public List<AppliedSelinux> selinuxAppliedFor(String clientID) throws Exception
    {
        List<SelinuxWanted> all = new ArrayList<SelinuxWanted>();
        for (Policy policy : getPolicies())
        {
            all.addAll(policy.selinux);
        }
        return selinuxAppliedFor(clientID, releaseService.getTags(clientID), all);
    }

    List<AppliedSelinux> selinuxAppliedFor(String clientID, List<String> tags, List<SelinuxWanted> wanted)
    {
        Map<String, List<SelinuxWanted>> byKey = new java.util.LinkedHashMap<String, List<SelinuxWanted>>();
        for (SelinuxWanted one : wanted)
        {
            if (level(one, clientID, tags) > 0)
            {
                byKey.computeIfAbsent(one.key(), key -> new ArrayList<SelinuxWanted>()).add(one);
            }
        }
        List<AppliedSelinux> applied = new ArrayList<AppliedSelinux>();
        for (List<SelinuxWanted> variants : byKey.values())
        {
            SelinuxWanted winner = variants.get(0);
            for (SelinuxWanted variant : variants)
            {
                int level = level(variant, clientID, tags);
                int winning = level(winner, clientID, tags);
                if (level > winning || (level == winning && variant.priority > winner.priority))
                {
                    winner = variant;
                }
            }
            AppliedSelinux one = new AppliedSelinux(winner);
            for (SelinuxWanted variant : variants)
            {
                if (variant == winner)
                {
                    continue;
                }
                boolean tie = level(variant, clientID, tags) == level(winner, clientID, tags) && variant.priority == winner.priority;
                //two saying the same thing don't fight
                (tie && variant.value.equals(winner.value) == false ? one.tied : one.overridden).add(variant);
            }
            applied.add(one);
        }
        //the mode first, then booleans, then modules
        applied.sort(java.util.Comparator.comparing((AppliedSelinux one) -> List.of(SelinuxWanted.MODE, SelinuxWanted.BOOLEAN, SelinuxWanted.MODULE).indexOf(one.wanted.kind)).thenComparing(one -> one.wanted.name));
        return applied;
    }

    private int level(SelinuxWanted wanted, String clientID, List<String> tags)
    {
        Rule audience = new Rule();
        audience.all = wanted.all;
        audience.tags.addAll(wanted.tags);
        audience.clients.addAll(wanted.clients);
        return audience.level(clientID, tags);
    }

    /** a service's mode: its own, else its policy's, else the default */
    public Update updateFor(ServiceWanted wanted) throws Exception
    {
        Update update = Update.of(wanted.update);
        if (update == null)
        {
            update = Update.of(wanted.policyUpdate);
        }
        return update == null ? getDefaultUpdate() : update;
    }

    /** the service a client gets from its policies for one name, and the others that said something about it */
    public static class AppliedService
    {
        public final ServiceWanted wanted;
        public final List<ServiceWanted> overridden = new ArrayList<ServiceWanted>();
        public final List<ServiceWanted> tied = new ArrayList<ServiceWanted>();

        AppliedService(ServiceWanted wanted)
        {
            this.wanted = wanted;
        }
    }

    /** a client's services from its policies, one a name: as with files and packages, the most closely aimed, then the highest priority */
    public List<AppliedService> servicesAppliedFor(String clientID) throws Exception
    {
        List<ServiceWanted> all = new ArrayList<ServiceWanted>();
        for (Policy policy : getPolicies())
        {
            all.addAll(policy.services);
        }
        return servicesAppliedFor(clientID, releaseService.getTags(clientID), all);
    }

    List<AppliedService> servicesAppliedFor(String clientID, List<String> tags, List<ServiceWanted> wanted)
    {
        Map<String, List<ServiceWanted>> byName = new java.util.LinkedHashMap<String, List<ServiceWanted>>();
        for (ServiceWanted one : wanted)
        {
            if (level(one, clientID, tags) > 0)
            {
                byName.computeIfAbsent(one.name, name -> new ArrayList<ServiceWanted>()).add(one);
            }
        }
        List<AppliedService> applied = new ArrayList<AppliedService>();
        for (List<ServiceWanted> variants : byName.values())
        {
            ServiceWanted winner = variants.get(0);
            for (ServiceWanted variant : variants)
            {
                int level = level(variant, clientID, tags);
                int winning = level(winner, clientID, tags);
                if (level > winning || (level == winning && variant.priority > winner.priority))
                {
                    winner = variant;
                }
            }
            AppliedService one = new AppliedService(winner);
            for (ServiceWanted variant : variants)
            {
                if (variant == winner)
                {
                    continue;
                }
                boolean tie = level(variant, clientID, tags) == level(winner, clientID, tags) && variant.priority == winner.priority;
                //two saying the same thing don't fight
                (tie && variant.saysSame(winner) == false ? one.tied : one.overridden).add(variant);
            }
            applied.add(one);
        }
        return applied;
    }

    /** how closely a policy's service is aimed at a client (as Rule.level) */
    private int level(ServiceWanted wanted, String clientID, List<String> tags)
    {
        Rule audience = new Rule();
        audience.all = wanted.all;
        audience.tags.addAll(wanted.tags);
        audience.clients.addAll(wanted.clients);
        return audience.level(clientID, tags);
    }

    /** a service a client's policies say something about, beside how it is (from its last list of services) */
    public static class ServiceStatus
    {
        public final AppliedService applied;
        /** its enabled state as listed (enabled, disabled, static, masked...); "" when there's no such service */
        public String now = "";
        public boolean inPlace;
        /** when its services were listed, ms */
        public long listed;
        public Update update = Update.manual;
        public String problem = "";
        /** running or not, as listed: active, inactive, failed; "" when there's no such service */
        public String active = "";
        /** a hold on it there: auto-update leaves it alone (changed by hand, say) */
        public Hold hold;

        ServiceStatus(AppliedService applied)
        {
            this.applied = applied;
        }

        /** "enabled", "disabled - wants enabled", "no such service" */
        public String describe()
        {
            if (problem.isEmpty() == false)
            {
                return problem;
            }
            String state = now.isEmpty() ? "no such service" : now + (applied.wanted.running == null || active.isEmpty() ? "" : ", " + active);
            return inPlace ? state : state + " - wants " + applied.wanted.describe();
        }
    }

    private com.delcyon.capo.resources.ServicesService servicesService()
    {
        return ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getServicesService();
    }

    /** the services a client's policies say something about, each beside how it is (listed now when it's connected) */
    public List<ServiceStatus> serviceStatus(String clientID) throws Exception
    {
        List<AppliedService> applied = servicesAppliedFor(clientID);
        List<ServiceStatus> statuses = new ArrayList<ServiceStatus>();
        if (applied.isEmpty())
        {
            return statuses;
        }
        com.delcyon.capo.resources.ServicesService.ServiceList list = null;
        String problem = "";
        try
        {
            list = servicesService().latestOrList(clientID);
        }
        catch (Exception exception)
        {
            problem = "couldn't list its services: " + (exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        return serviceStatus(applied, list, problem);
    }

    /** the services a client's policies say something about, beside its last list kept (not listed now: quick, for many clients) */
    public List<ServiceStatus> serviceStatusKept(String clientID) throws Exception
    {
        List<AppliedService> applied = servicesAppliedFor(clientID);
        if (applied.isEmpty())
        {
            return new ArrayList<ServiceStatus>();
        }
        com.delcyon.capo.resources.ServicesService.ServiceList list = servicesService().latest(clientID);
        return serviceStatus(applied, list, "not listed yet - open its Services tab");
    }

    /** the services wanted, beside a list of how they are (null: problem says why there's none) */
    public List<ServiceStatus> serviceStatus(List<AppliedService> applied, com.delcyon.capo.resources.ServicesService.ServiceList list, String problem) throws Exception
    {
        List<ServiceStatus> statuses = new ArrayList<ServiceStatus>();
        Map<String, com.delcyon.capo.resources.ServicesService.ServiceState> byName = list == null ? Map.of() : list.byName();
        Map<String, Hold> holds = list == null || applied.isEmpty() ? Map.of() : activeHolds();
        for (AppliedService one : applied)
        {
            ServiceStatus status = new ServiceStatus(one);
            status.update = updateFor(one.wanted);
            if (list != null)
            {
                status.hold = holds.get(list.clientID + "|" + ServiceWanted.HOLD_PREFIX + one.wanted.name);
            }
            if (list == null)
            {
                status.problem = problem;
                statuses.add(status);
                continue;
            }
            status.listed = list.time();
            com.delcyon.capo.resources.ServicesService.ServiceState state = byName.get(one.wanted.name);
            status.now = state == null ? "" : state.enabled;
            status.active = state == null ? "" : state.active;
            status.inPlace = inPlace(one.wanted, state);
            if (state == null && (one.wanted.enabled || Boolean.TRUE.equals(one.wanted.running)))
            {
                status.problem = "not installed - no such service: install its package";
            }
            statuses.add(status);
        }
        return statuses;
    }

    /** whether a service is as a policy says: wanted disabled and not there is so; static (and the like) starts when needed, so counts as enabled */
    boolean inPlace(ServiceWanted wanted, com.delcyon.capo.resources.ServicesService.ServiceState state)
    {
        return enabledAsWanted(wanted, state) && (wanted.running == null || (state == null ? wanted.running == false : state.isRunning() == wanted.running));
    }

    /** whether a service is enabled as a policy says (running aside) */
    boolean enabledAsWanted(ServiceWanted wanted, com.delcyon.capo.resources.ServicesService.ServiceState state)
    {
        if (state == null)
        {
            return wanted.enabled == false;
        }
        return state.isEnabled() == wanted.enabled || (wanted.enabled && List.of("static", "alias", "indirect", "generated").contains(state.enabled));
    }

    /**
     * Enables or disables, as its policies say, the client's services that aren't so (these, by name; all of them for
     * null), one at a time. Says what it did, a line a service.
     */
    public List<String> applyServices(String clientID, java.util.Collection<String> names) throws Exception
    {
        List<String> done = new ArrayList<String>();
        com.delcyon.capo.resources.ServicesService.ServiceList list = servicesService().latest(clientID);
        Map<String, com.delcyon.capo.resources.ServicesService.ServiceState> byName = list == null ? Map.of() : list.byName();
        for (ServiceStatus status : serviceStatus(clientID))
        {
            ServiceWanted wanted = status.applied.wanted;
            if (status.problem.isEmpty() == false || status.applied.tied.isEmpty() == false || (names != null && names.contains(wanted.name) == false))
            {
                continue;
            }
            //putting it as policy says ends a hand change
            if (status.hold != null)
            {
                releaseService(clientID, wanted.name);
            }
            if (status.inPlace)
            {
                continue;
            }
            com.delcyon.capo.resources.ServicesService.ServiceState state = byName.get(wanted.name);
            List<String> actions = new ArrayList<String>();
            if (enabledAsWanted(wanted, state) == false)
            {
                actions.add(wanted.enabled ? "enable" : "disable");
            }
            if (wanted.running != null && (state == null || state.isRunning() != wanted.running))
            {
                actions.add(wanted.running ? "start" : "stop");
            }
            List<String> said = new ArrayList<String>();
            boolean failed = false;
            for (String action : actions)
            {
                try
                {
                    com.delcyon.capo.resources.ServicesService.Result result = servicesService().change(clientID, wanted.name, action);
                    failed |= result.exit != 0;
                    said.add(result.exit == 0 ? PAST.getOrDefault(action, action) : "couldn't " + action + " (exit " + result.exit + "): " + result.output.trim());
                }
                catch (Exception exception)
                {
                    failed = true;
                    said.add("couldn't " + action + " - " + exception.getMessage());
                }
            }
            done.add(wanted.name + ": " + (failed ? "couldn't be " + wanted.describe() + " - " : "") + String.join(", ", said) + (failed ? "" : " - " + wanted.describe()));
        }
        return done;
    }

    private static final Map<String, String> PAST = Map.of("enable", "enabled", "disable", "disabled", "start", "started", "stop", "stopped");

    /** holds a service on a client: auto-update leaves it as it is (changed by hand), until a day (null: until it's lifted or policy's applied) */
    public void holdService(String clientID, String name, java.time.LocalDate until, String note) throws Exception
    {
        hold(clientID, ServiceWanted.HOLD_PREFIX + name, until, note);
    }

    public void releaseService(String clientID, String name) throws Exception
    {
        release(clientID, ServiceWanted.HOLD_PREFIX + name);
    }

    /**
     * A service changed by hand (enabled, disabled, started or stopped on the machine, not in policy): held while it
     * isn't as its policy says - so auto-update doesn't put it back, and Status keeps saying so - and the hold's lifted
     * once it is again. Says what it did ("" nothing).
     */
    public String heldAfterHandChange(String clientID, String name, String action) throws Exception
    {
        ServiceStatus status = serviceStatus(clientID).stream().filter(one -> one.applied.wanted.name.equals(name)).findFirst().orElse(null);
        if (status == null)
        {
            return "";
        }
        if (status.inPlace)
        {
            if (status.hold != null)
            {
                releaseService(clientID, name);
                return "as " + status.applied.wanted.policy + " says again: its hold's lifted";
            }
            return "";
        }
        if (status.hold == null)
        {
            holdService(clientID, name, null, PAST.getOrDefault(action, action) + " by hand - " + status.applied.wanted.policy + " says " + status.applied.wanted.describe());
        }
        return "held: " + status.applied.wanted.policy + " says " + status.applied.wanted.describe() + " - Apply policy puts it back";
    }

    /** Auto-update's services: those whose mode isn't manual and aren't so, enabled or disabled. Says what it did. */
    public String autoUpdateServices(String clientID)
    {
        try
        {
            List<String> names = new ArrayList<String>();
            for (ServiceStatus status : serviceStatus(clientID))
            {
                if (status.inPlace == false && status.update != Update.manual && status.problem.isEmpty() && status.applied.tied.isEmpty() && status.hold == null)
                {
                    names.add(status.applied.wanted.name);
                }
            }
            if (names.isEmpty())
            {
                return "";
            }
            List<String> done = applyServices(clientID, names);
            CapoApplication.logger.log(java.util.logging.Level.INFO, "Auto-update: " + clientID + "'s services, as its configuration policies say: " + String.join("; ", done));
            return "services " + String.join(", ", names);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(java.util.logging.Level.WARNING, "Auto-update: couldn't put " + clientID + "'s services as its policies say", exception);
            return "";
        }
    }

    /** what importing a client's services did */
    public static class ServicesImport
    {
        /** written into its own policy, as they are now */
        public final List<String> added = new ArrayList<String>();
        /** already said by a policy, the way they are */
        public final List<String> alreadySo = new ArrayList<String>();
        /** a policy that isn't its own says otherwise: left to that policy (they show as not so) */
        public final List<String> otherwise = new ArrayList<String>();

        public String describe()
        {
            return added.size() + " added to its own policy, " + alreadySo.size() + " already in a policy" + (otherwise.isEmpty() ? "" : ", " + otherwise.size() + " left to a policy that says otherwise (" + String.join(", ", otherwise) + ")");
        }
    }

    /**
     * Import services: each service on the client that can be enabled or disabled goes into its own policy as it is
     * now - unless a policy already says the same, or a policy that isn't its own says otherwise (that policy's left to
     * win, and shows it isn't so). What it says from then on is changed only in policies.
     */
    public ServicesImport importServices(String clientID) throws Exception
    {
        return importServices(clientID, servicesService().list(clientID));
    }

    public ServicesImport importServices(String clientID, com.delcyon.capo.resources.ServicesService.ServiceList list) throws Exception
    {
        String own = clientPolicyName(clientID);
        List<ServiceWanted> adding = new ArrayList<ServiceWanted>();
        ServicesImport result = importPlan(own, servicesAppliedFor(clientID), list.services, adding);
        if (adding.isEmpty() == false)
        {
            saveServices(own, adding);
        }
        servicesService().imported(clientID);
        CapoApplication.logger.log(java.util.logging.Level.INFO, "Imported " + clientID + "'s services: " + result.describe());
        return result;
    }

    /** what importing these services into its own policy (own) does, given what its policies say: what to add goes in adding */
    ServicesImport importPlan(String own, List<AppliedService> policies, List<com.delcyon.capo.resources.ServicesService.ServiceState> states, List<ServiceWanted> adding)
    {
        Map<String, AppliedService> applied = new java.util.LinkedHashMap<String, AppliedService>();
        for (AppliedService one : policies)
        {
            applied.put(one.wanted.name, one);
        }
        ServicesImport result = new ServicesImport();
        for (com.delcyon.capo.resources.ServicesService.ServiceState state : states)
        {
            if (state.isSwitchable() == false)
            {
                continue;
            }
            AppliedService said = applied.get(state.name);
            if (said != null && said.wanted.enabled == state.isEnabled() && said.wanted.running == null)
            {
                result.alreadySo.add(state.name);
            }
            else if (said != null && said.wanted.policy.equals(own) == false)
            {
                result.otherwise.add(state.name);
            }
            else
            {
                adding.add(new ServiceWanted(state.name, state.isEnabled()));
                result.added.add(state.name);
            }
        }
        return result;
    }

    /** a client's services imported the first time it's listed (a new client, or one from before services): its own policy says how they are */
    public String importServicesIfNew(String clientID)
    {
        try
        {
            if (servicesService().importedAt(clientID) > 0)
            {
                return "";
            }
            return "services imported: " + importServices(clientID).describe();
        }
        catch (Exception exception)
        {
            //not connected, or a release from before services: next time
            CapoApplication.logger.log(java.util.logging.Level.FINE, "Couldn't import " + clientID + "'s services yet: " + exception.getMessage());
            return "";
        }
    }

    /** a client's own policy's name: client-&lt;id&gt; */
    public String clientPolicyName(String clientID)
    {
        return CLIENT_POLICY_PREFIX + clientID;
    }

    /** a policy's audience is changed by someone who may manage configuration on each client it applies to (or the library) */
    private void requireAudience(boolean all, Set<String> tags, Set<String> clients) throws Exception
    {
        Rule audience = new Rule();
        audience.all = all;
        audience.tags.addAll(tags);
        audience.clients.addAll(clients);
        requireRule(audience);
    }

    /**
     * Adds a policy, or changes one's description, clients, priority, schedule and update mode (its rules and packages
     * stay). Refused if it doesn't fit the schema; saved but said if two rules then fight over a path on a client.
     */
    /** a client's files and packages from its policies, merged: one a path, one a package name, each with what it beat */
    public static class Effective
    {
        public final List<Applied> files;
        public final List<AppliedPackage> packages;

        Effective(List<Applied> files, List<AppliedPackage> packages)
        {
            this.files = files;
            this.packages = packages;
        }
    }

    /** what a client gets from its policies as they are */
    public Effective effectiveFor(String clientID) throws Exception
    {
        return effectiveFor(clientID, null, false);
    }

    /** what a client would get if this policy were assigned to it (assign) or taken off it - nothing saved; policyName null: as they are */
    public Effective effectiveFor(String clientID, String policyName, boolean assign) throws Exception
    {
        List<String> tags = releaseService.getTags(clientID);
        List<Rule> rules = new ArrayList<Rule>();
        List<PackageWanted> packages = new ArrayList<PackageWanted>();
        for (Policy policy : getPolicies())
        {
            if (policy.name.equals(policyName))
            {
                policy.clients.remove(clientID);
                if (assign)
                {
                    policy.clients.add(clientID);
                }
                for (Rule rule : policy.rules)
                {
                    rule.clients.clear();
                    rule.clients.addAll(policy.clients);
                }
                for (PackageWanted wanted : policy.packages)
                {
                    wanted.clients.clear();
                    wanted.clients.addAll(policy.clients);
                }
            }
            rules.addAll(policy.rules);
            packages.addAll(policy.packages);
        }
        rules.addAll(importedFor(clientID));
        return new Effective(appliedFor(clientID, tags, rules), packagesAppliedFor(clientID, tags, packages));
    }

    /** what assigning a policy to a client (or taking it off) would change there, in words; none: nothing */
    public List<String> effectsOf(String clientID, String policyName, boolean assign) throws Exception
    {
        return differences(effectiveFor(clientID), effectiveFor(clientID, policyName, assign));
    }

    List<String> differences(Effective before, Effective after)
    {
        List<String> said = new ArrayList<String>();
        Map<String, Applied> was = new java.util.LinkedHashMap<String, Applied>();
        before.files.forEach(one -> was.put(one.rule.path, one));
        Map<String, Applied> will = new java.util.LinkedHashMap<String, Applied>();
        after.files.forEach(one -> will.put(one.rule.path, one));
        for (Applied one : after.files)
        {
            Applied old = was.get(one.rule.path);
            if (one.tied.isEmpty() == false)
            {
                //a tie has no real winner: say only that they fight
                if (old == null || old.tied.isEmpty())
                {
                    said.add("CONFLICT: " + one.rule.path + " - " + one.rule.policy + " and " + one.tied.get(0).policy + " at the same priority");
                }
                continue;
            }
            if (old == null)
            {
                said.add("puts " + one.rule.path + " (" + one.rule.file + ", from " + one.rule.policy + ")");
            }
            else if (old.rule.policy.equals(one.rule.policy) == false || old.rule.name.equals(one.rule.name) == false)
            {
                said.add(one.rule.path + ": " + one.rule.file + " from " + one.rule.policy + " instead of " + (old.rule.isImported() ? "its imported copy" : old.rule.file + " from " + old.rule.policy));
            }
        }
        for (Applied old : before.files)
        {
            if (will.containsKey(old.rule.path) == false)
            {
                said.add("stops managing " + old.rule.path + " (left behind on the client: Configuration > Files, Left behind, cleans it up)");
            }
        }
        Map<String, AppliedPackage> wasPackages = new java.util.LinkedHashMap<String, AppliedPackage>();
        before.packages.forEach(one -> wasPackages.put(one.wanted.name, one));
        Map<String, AppliedPackage> willPackages = new java.util.LinkedHashMap<String, AppliedPackage>();
        after.packages.forEach(one -> willPackages.put(one.wanted.name, one));
        for (AppliedPackage one : after.packages)
        {
            AppliedPackage old = wasPackages.get(one.wanted.name);
            if (one.tied.isEmpty() == false)
            {
                if (old == null || old.tied.isEmpty())
                {
                    said.add("CONFLICT: package " + one.wanted.name + " - " + one.wanted.policy + " and " + one.tied.get(0).policy + " at the same priority");
                }
                continue;
            }
            if (old == null)
            {
                said.add("wants " + one.wanted.name + " " + one.wanted.describe() + " (from " + one.wanted.policy + ")");
            }
            else if (old.wanted.describe().equals(one.wanted.describe()) == false || old.wanted.policy.equals(one.wanted.policy) == false)
            {
                said.add(one.wanted.name + ": " + one.wanted.describe() + " from " + one.wanted.policy + " instead of " + old.wanted.describe() + " from " + old.wanted.policy);
            }
        }
        for (AppliedPackage old : before.packages)
        {
            if (willPackages.containsKey(old.wanted.name) == false)
            {
                said.add("no longer says anything about " + old.wanted.name + " (it stays as it is)");
            }
        }
        return said;
    }

    /** names a client in a shared policy, or takes it off; a client's own policy is always its own */
    public synchronized void assignPolicy(String policyName, String clientID, boolean assign) throws Exception
    {
        Policy policy = getPolicy(policyName);
        if (policy.isClientOwn())
        {
            throw new IllegalArgumentException(policyName + " is a client's own policy: it's for that client alone");
        }
        if (assign ? policy.clients.add(clientID) == false : policy.clients.remove(clientID) == false)
        {
            throw new IllegalArgumentException(assign ? policyName + " names " + clientID + " already" : policyName + " doesn't name " + clientID + " - it applies by " + (policy.all ? "every client" : "a tag it has") + "; change that in the policy editor");
        }
        savePolicy(policy);
    }

    public synchronized void savePolicy(Policy policy) throws Exception
    {
        checkPolicyName(policy.name);
        Document document = getDocument();
        Element element = policyElement(document, policy.name);
        if (element != null)
        {
            Policy was = readPolicy(element, false);
            requireAudience(was.all, was.tags, was.clients);
        }
        requireAudience(policy.all, policy.tags, policy.clients);
        if (element == null)
        {
            element = document.createElementNS(null, "policy");
            Node after = firstAfterPolicies(document.getDocumentElement());
            document.getDocumentElement().insertBefore(element, after);
            document.getDocumentElement().insertBefore(document.createTextNode("\n    "), after);
        }
        for (String attribute : List.of("description", "all", "tags", "clients", "priority", "every", "update"))
        {
            element.removeAttribute(attribute);
        }
        element.setAttributeNS(null, "name", policy.name);
        setIfThere(element, "description", policy.description);
        if (policy.all)
        {
            element.setAttributeNS(null, "all", "true");
        }
        setIfThere(element, "tags", String.join(",", policy.tags));
        setIfThere(element, "clients", String.join(",", policy.clients));
        if (policy.priority != 0)
        {
            element.setAttributeNS(null, "priority", policy.priority + "");
        }
        if (policy.every != null)
        {
            element.setAttributeNS(null, "every", policy.every + "");
        }
        setIfThere(element, "update", policy.update);
        saveDocument(document);
        sayTies();
    }

    /** a policy, its rules and its packages, gone (the library files stay; nothing on any client changes) */
    public synchronized void deletePolicy(String name) throws Exception
    {
        Document document = getDocument();
        Element element = policyElement(document, name);
        if (element == null)
        {
            throw new IllegalArgumentException("There's no configuration policy " + name);
        }
        Policy policy = readPolicy(element, false);
        requireAudience(policy.all, policy.tags, policy.clients);
        Node before = element.getPreviousSibling();
        if (before != null && before.getNodeType() == Node.TEXT_NODE && before.getTextContent().isBlank())
        {
            element.getParentNode().removeChild(before);
        }
        element.getParentNode().removeChild(element);
        saveDocument(document);
    }

    private String checkPolicyName(String name)
    {
        if (name == null || name.matches("[A-Za-z0-9._\\-]+") == false)
        {
            throw new IllegalArgumentException("A policy's name is letters, digits, '.', '-' and '_'");
        }
        return name;
    }

    /** where policies go: before the loose rules, imported files' settings, holds and values */
    private Node firstAfterPolicies(Element root)
    {
        return firstOf(root, "rule", "imported", "hold", "values");
    }

    /**
     * Two as closely aimed at a client, at the same priority, putting a file at one path (or saying different things
     * about one package) fight: said, after saving, so one can be changed.
     */
    private void sayTies() throws Exception
    {
        for (String clientID : releaseService.listClients())
        {
            for (Applied applied : appliedFor(clientID))
            {
                if (applied.tied.isEmpty() == false)
                {
                    List<String> names = new ArrayList<String>();
                    names.add(applied.rule.name + " (policy " + applied.rule.policy + ")");
                    for (Rule tied : applied.tied)
                    {
                        names.add(tied.name + " (policy " + tied.policy + ")");
                    }
                    throw new IllegalArgumentException("Saved, but " + String.join(" and ", names) + " both put " + applied.rule.path + " on " + clientID + " at the same priority - give one policy a higher priority, or aim one more closely");
                }
            }
            for (AppliedPackage applied : packagesAppliedFor(clientID))
            {
                if (applied.tied.isEmpty() == false)
                {
                    List<String> names = new ArrayList<String>();
                    names.add(applied.wanted.describe() + " (policy " + applied.wanted.policy + ")");
                    for (PackageWanted tied : applied.tied)
                    {
                        names.add(tied.describe() + " (policy " + tied.policy + ")");
                    }
                    throw new IllegalArgumentException("Saved, but policies say " + String.join(" and ", names) + " for " + applied.wanted.name + " on " + clientID + " at the same priority - give one a higher priority, or aim one more closely");
                }
            }
        }
    }

    /**
     * A rule is changed by someone who may manage configuration on every server it applies to; one that applies to
     * none yet, by someone who may edit the library.
     */
    private void requireRule(Rule rule) throws Exception
    {
        boolean appliesToAny = false;
        for (String clientID : releaseService.listClients())
        {
            if (rule.appliesTo(clientID, releaseService.getTags(clientID)))
            {
                appliesToAny = true;
                require(com.delcyon.capo.security.Permission.CONFIGURATION_RULES, clientID);
            }
        }
        if (appliesToAny == false)
        {
            require(com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION, null);
        }
    }

    private void requireRule(String name) throws Exception
    {
        for (Rule rule : getRules())
        {
            if (rule.name.equals(name))
            {
                requireRule(rule);
            }
        }
    }

    /** every copy rule, each with its policy's clients and priority, in the document's order */
    public List<Rule> getRules() throws Exception
    {
        List<Rule> rules = new ArrayList<Rule>();
        for (Policy policy : getPolicies())
        {
            rules.addAll(policy.rules);
        }
        return rules;
    }

    /** a rule by name - a library rule, or (named imported:&lt;path&gt;) one of the client's imported files */
    public Rule getRule(String clientID, String name) throws Exception
    {
        for (Rule rule : rulesFor(clientID))
        {
            if (rule.name.equals(name))
            {
                return rule;
            }
        }
        return getRule(name);
    }

    public Rule getRule(String name) throws Exception
    {
        for (Rule rule : getRules())
        {
            if (rule.name.equals(name))
            {
                return rule;
            }
        }
        throw new IllegalArgumentException("There's no copy rule " + name);
    }

    /** the rule a client gets for one path, and the others for that path it would have had */
    public static class Applied
    {
        public final Rule rule;
        /** less closely aimed at the client (every client, when this is for its tag or itself) */
        public final List<Rule> overridden = new ArrayList<Rule>();
        /** as closely aimed (two tags it has): they fight - change one */
        public final List<Rule> tied = new ArrayList<Rule>();

        Applied(Rule rule)
        {
            this.rule = rule;
        }
    }

    /**
     * the rules for a client, one a path: where several put a file at one path, the one aimed most closely at it - its
     * imported copy, then a policy naming it, then a tag it has, then every client - and, as closely aimed, the one in
     * the policy with the higher priority. In the document's order.
     */
    public List<Applied> appliedFor(String clientID) throws Exception
    {
        List<Rule> rules = getRules();
        rules.addAll(importedFor(clientID));
        return appliedFor(clientID, releaseService.getTags(clientID), rules);
    }

    List<Applied> appliedFor(String clientID, List<String> tags, List<Rule> rules)
    {
        Map<String, List<Rule>> byPath = new java.util.LinkedHashMap<String, List<Rule>>();
        for (Rule rule : rules)
        {
            if (rule.level(clientID, tags) > 0)
            {
                byPath.computeIfAbsent(rule.path, path -> new ArrayList<Rule>()).add(rule);
            }
        }
        List<Applied> applied = new ArrayList<Applied>();
        for (List<Rule> variants : byPath.values())
        {
            Rule winner = variants.get(0);
            for (Rule variant : variants)
            {
                int level = variant.level(clientID, tags);
                int winning = winner.level(clientID, tags);
                if (level > winning || (level == winning && variant.priority > winner.priority))
                {
                    winner = variant;
                }
            }
            Applied one = new Applied(winner);
            for (Rule variant : variants)
            {
                if (variant != winner)
                {
                    boolean tie = variant.level(clientID, tags) == winner.level(clientID, tags) && variant.priority == winner.priority;
                    (tie ? one.tied : one.overridden).add(variant);
                }
            }
            applied.add(one);
        }
        return applied;
    }

    /** the package a client gets from its policies for one name, and the others that said something about it */
    public static class AppliedPackage
    {
        public final PackageWanted wanted;
        public final List<PackageWanted> overridden = new ArrayList<PackageWanted>();
        public final List<PackageWanted> tied = new ArrayList<PackageWanted>();

        AppliedPackage(PackageWanted wanted)
        {
            this.wanted = wanted;
        }
    }

    /** a client's packages from its policies, one a name: as with files, the most closely aimed, then the highest priority */
    public List<AppliedPackage> packagesAppliedFor(String clientID) throws Exception
    {
        List<PackageWanted> all = new ArrayList<PackageWanted>();
        for (Policy policy : getPolicies())
        {
            all.addAll(policy.packages);
        }
        return packagesAppliedFor(clientID, releaseService.getTags(clientID), all);
    }

    List<AppliedPackage> packagesAppliedFor(String clientID, List<String> tags, List<PackageWanted> wanted)
    {
        Map<String, List<PackageWanted>> byName = new java.util.LinkedHashMap<String, List<PackageWanted>>();
        for (PackageWanted one : wanted)
        {
            if (level(one, clientID, tags) > 0)
            {
                byName.computeIfAbsent(one.name, name -> new ArrayList<PackageWanted>()).add(one);
            }
        }
        List<AppliedPackage> applied = new ArrayList<AppliedPackage>();
        for (List<PackageWanted> variants : byName.values())
        {
            PackageWanted winner = variants.get(0);
            for (PackageWanted variant : variants)
            {
                int level = level(variant, clientID, tags);
                int winning = level(winner, clientID, tags);
                if (level > winning || (level == winning && variant.priority > winner.priority))
                {
                    winner = variant;
                }
            }
            AppliedPackage one = new AppliedPackage(winner);
            for (PackageWanted variant : variants)
            {
                if (variant == winner)
                {
                    continue;
                }
                boolean tie = level(variant, clientID, tags) == level(winner, clientID, tags) && variant.priority == winner.priority;
                //two saying the same thing don't fight
                boolean same = variant.state.equals(winner.state) && variant.version.equals(winner.version);
                (tie && same == false ? one.tied : one.overridden).add(variant);
            }
            applied.add(one);
        }
        return applied;
    }

    /** how closely a policy's package is aimed at a client (as Rule.level) */
    private int level(PackageWanted wanted, String clientID, List<String> tags)
    {
        Rule audience = new Rule();
        audience.all = wanted.all;
        audience.tags.addAll(wanted.tags);
        audience.clients.addAll(wanted.clients);
        return audience.level(clientID, tags);
    }

    /** the rules a client gets - one a path, the most closely aimed (appliedFor) - in the document's order */
    public List<Rule> rulesFor(String clientID) throws Exception
    {
        List<Rule> rules = new ArrayList<Rule>();
        for (Applied applied : appliedFor(clientID))
        {
            rules.add(applied.rule);
        }
        return rules;
    }

    /** the rule that puts a file at this path on this client, or null */
    public Rule ruleForPath(String clientID, String path) throws Exception
    {
        for (Rule rule : rulesFor(clientID))
        {
            if (rule.path.equals(path))
            {
                return rule;
            }
        }
        return null;
    }

    /**
     * Adds a rule (or replaces the one with its name). Refused if it doesn't fit the schema, its library file isn't
     * there, or another rule already puts a file at its path for one of the same clients.
     */
    public synchronized void saveRule(Rule rule) throws Exception
    {
        requireRule(rule);
        if (getLibraryFile(rule.file) == null)
        {
            throw new IllegalArgumentException("There's no library file " + rule.file);
        }
        Document document = getDocument();
        //its policy: the one named, if it's for the rule's clients, else the one for exactly them (made if need be)
        Element policy = rule.policy.isEmpty() ? null : policyElement(document, rule.policy);
        if (policy != null && readPolicy(policy, false).sameAudience(rule.all, rule.tags, rule.clients) == false)
        {
            policy = null;
        }
        if (policy == null)
        {
            policy = policyElementFor(document, rule.all, rule.tags, rule.clients);
        }
        Element element = ruleElement(document, rule.name);
        //a task to run after its pushes: only by someone who may run it on its clients
        if (rule.after.equals(element == null ? "" : element.getAttribute("after").trim()) == false)
        {
            requireAfter(rule, null);
        }
        if (element != null && element.getParentNode() != policy)
        {
            element.getParentNode().removeChild(element);
            element = null;
        }
        if (element == null)
        {
            element = document.createElementNS(null, "rule");
            Node after = firstOf(policy, "package", "service");
            policy.insertBefore(document.createTextNode("\n        "), after);
            policy.insertBefore(element, after);
            if (after == null)
            {
                policy.appendChild(document.createTextNode("\n    "));
            }
        }
        for (String attribute : List.of("owner", "group", "mode", "all", "tags", "clients"))
        {
            element.removeAttribute(attribute);
        }
        element.setAttributeNS(null, "name", rule.name);
        element.setAttributeNS(null, "file", rule.file);
        element.setAttributeNS(null, "path", rule.path);
        setIfThere(element, "owner", rule.owner);
        setIfThere(element, "group", rule.group);
        setIfThere(element, "mode", rule.mode);
        element.removeAttribute("update");
        setIfThere(element, "update", rule.update);
        element.removeAttribute("after");
        setIfThere(element, "after", rule.after);
        saveDocument(document);
        rule.policy = policy.getAttribute("name");
        //a policy for a client's tag overrides one for every client, and one naming the client both; two as closely
        //aimed at a client (for two tags it has), at the same priority, fight
        sayTies();
    }

    public synchronized void deleteRule(String name) throws Exception
    {
        requireRule(name);
        Document document = getDocument();
        Element existing = ruleElement(document, name);
        if (existing != null)
        {
            Node before = existing.getPreviousSibling();
            if (before != null && before.getNodeType() == Node.TEXT_NODE && before.getTextContent().isBlank())
            {
                existing.getParentNode().removeChild(before);
            }
            existing.getParentNode().removeChild(existing);
        }
        saveDocument(document);
    }

    /** checks the whole document against the schema, then writes it */
    private void saveDocument(Document document) throws Exception
    {
        java.io.ByteArrayOutputStream content = new java.io.ByteArrayOutputStream();
        com.delcyon.capo.xml.XPath.dumpNode(document, content);
        String text = content.toString(StandardCharsets.UTF_8);
        List<String> problems = getSchema().validate(text);
        if (problems.isEmpty() == false)
        {
            throw new IllegalArgumentException("That doesn't fit the configuration schema: " + String.join("; ", problems));
        }
        writeBytes(DOCUMENT, content.toByteArray());
    }

    private void setIfThere(Element element, String name, String value)
    {
        if (value != null && value.isBlank() == false)
        {
            element.setAttributeNS(null, name, value.trim());
        }
    }

    // ===================================== values =====================================

    /** the values a client's placeholders are filled in with, and where each came from (name -> value) */
    public Map<String, String> valuesFor(String clientID) throws Exception
    {
        Map<String, String> values = new LinkedHashMap<String, String>();
        values.put("CLIENT", clientID);
        Map<String, String> identity = releaseService.getIdentity(clientID);
        String hostname = identity.getOrDefault("hostname", "");
        if (hostname.isEmpty() == false)
        {
            values.put("HOSTNAME", hostname);
            values.put("SHORT_HOSTNAME", hostname.contains(".") ? hostname.substring(0, hostname.indexOf('.')) : hostname);
        }
        if (identity.containsKey("MAC"))
        {
            values.put("MAC", identity.get("MAC"));
        }
        Element valuesElement = children(getDocument().getDocumentElement(), "values").isEmpty() ? null : children(getDocument().getDocumentElement(), "values").get(0);
        if (valuesElement == null)
        {
            return values;
        }
        addValues(values, valuesElement);
        for (String tag : releaseService.getTags(clientID))
        {
            for (Element tagElement : children(valuesElement, "tag"))
            {
                if (tagElement.getAttribute("name").equals(tag))
                {
                    addValues(values, tagElement);
                }
            }
        }
        for (Element clientElement : children(valuesElement, "client"))
        {
            if (clientElement.getAttribute("name").equals(clientID))
            {
                addValues(values, clientElement);
            }
        }
        //a HOSTNAME set in its Settings (the name it should have) brings its short name with it
        String named = values.getOrDefault("HOSTNAME", "");
        if (named.isEmpty() == false)
        {
            values.put("SHORT_HOSTNAME", named.contains(".") ? named.substring(0, named.indexOf('.')) : named);
        }
        return values;
    }

    /** one value a client gets and where it's from: everyone, tag &lt;name&gt;, the client, or the machine (CLIENT, HOSTNAME...) */
    public record ValueSource(String name, String value, String from, boolean overridden) {}

    /** every value the client gets, in the order they apply, each marked when a later one replaces it */
    public List<ValueSource> valueSources(String clientID) throws Exception
    {
        List<String[]> found = new ArrayList<String[]>();
        Map<String, String> identity = releaseService.getIdentity(clientID);
        found.add(new String[] {"CLIENT", clientID, "the machine"});
        String hostname = identity.getOrDefault("hostname", "");
        if (hostname.isEmpty() == false)
        {
            found.add(new String[] {"HOSTNAME", hostname, "the machine"});
            found.add(new String[] {"SHORT_HOSTNAME", hostname.contains(".") ? hostname.substring(0, hostname.indexOf('.')) : hostname, "the machine"});
        }
        if (identity.containsKey("MAC"))
        {
            found.add(new String[] {"MAC", identity.get("MAC"), "the machine"});
        }
        Element valuesElement = valuesElement(getDocument(), false);
        if (valuesElement != null)
        {
            for (Element value : children(valuesElement, "value"))
            {
                found.add(new String[] {value.getAttribute("name"), value.getAttribute("value"), "everyone"});
            }
            for (String tag : releaseService.getTags(clientID))
            {
                for (Element tagElement : children(valuesElement, "tag"))
                {
                    if (tagElement.getAttribute("name").equals(tag))
                    {
                        for (Element value : children(tagElement, "value"))
                        {
                            found.add(new String[] {value.getAttribute("name"), value.getAttribute("value"), "tag " + tag});
                        }
                    }
                }
            }
            for (Element clientElement : children(valuesElement, "client"))
            {
                if (clientElement.getAttribute("name").equals(clientID))
                {
                    for (Element value : children(clientElement, "value"))
                    {
                        found.add(new String[] {value.getAttribute("name"), value.getAttribute("value"), "the client"});
                    }
                }
            }
        }
        String named = "";
        for (String[] one : found)
        {
            named = one[0].equals("HOSTNAME") ? one[1] : named;
        }
        if (named.isEmpty() == false && named.equals(hostname) == false)
        {
            found.add(new String[] {"SHORT_HOSTNAME", named.contains(".") ? named.substring(0, named.indexOf('.')) : named, "HOSTNAME"});
        }
        List<ValueSource> sources = new ArrayList<ValueSource>();
        for (int index = 0; index < found.size(); index++)
        {
            boolean overridden = false;
            for (int later = index + 1; later < found.size(); later++)
            {
                overridden |= found.get(later)[0].equals(found.get(index)[0]);
            }
            sources.add(new ValueSource(found.get(index)[0], found.get(index)[1], found.get(index)[2], overridden));
        }
        return sources;
    }

    /** the values set for everyone (scope "all"), a tag ("tag") or a client ("client"): name -> value */
    public Map<String, String> valuesOf(String scope, String name) throws Exception
    {
        Map<String, String> values = new LinkedHashMap<String, String>();
        Element valuesElement = valuesElement(getDocument(), false);
        Element holder = valuesElement == null ? null : valuesHolder(valuesElement, scope, name, false);
        if (holder != null)
        {
            addValues(values, holder);
        }
        return values;
    }

    /** every tag that has values, with them: tag -> name -> value */
    public Map<String, Map<String, String>> tagValues() throws Exception
    {
        Map<String, Map<String, String>> tags = new LinkedHashMap<String, Map<String, String>>();
        Element valuesElement = valuesElement(getDocument(), false);
        if (valuesElement != null)
        {
            for (Element tag : children(valuesElement, "tag"))
            {
                Map<String, String> values = new LinkedHashMap<String, String>();
                addValues(values, tag);
                tags.put(tag.getAttribute("name"), values);
            }
        }
        return tags;
    }

    /**
     * Sets (or with an empty value, takes out) one value for everyone (scope "all"), a tag ("tag") or a client
     * ("client"). CLIENT, HOSTNAME, SHORT_HOSTNAME and MAC come from the machine and can't be set.
     */
    public synchronized void setValue(String scope, String name, String valueName, String value) throws Exception
    {
        if (valueName == null || valueName.matches("[A-Za-z_][A-Za-z0-9_]*") == false)
        {
            throw new IllegalArgumentException("A value's name is letters, digits and _, not starting with a digit: " + valueName);
        }
        if (Set.of("CLIENT", "MAC", "SHORT_HOSTNAME").contains(valueName))
        {
            throw new IllegalArgumentException(valueName + (valueName.equals("SHORT_HOSTNAME") ? " follows HOSTNAME" : " comes from the machine itself") + "; it can't be set");
        }
        //a client's own values are its copy rules' business; everyone's and a tag's are the library's
        if ("client".equals(scope))
        {
            require(com.delcyon.capo.security.Permission.CONFIGURATION_RULES, name);
        }
        else
        {
            require(com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION, null);
        }
        Document document = getDocument();
        boolean removing = value == null || value.isEmpty();
        Element valuesElement = valuesElement(document, removing == false);
        if (valuesElement == null)
        {
            return;
        }
        Element holder = valuesHolder(valuesElement, scope, name, removing == false);
        if (holder == null)
        {
            return;
        }
        Element existing = null;
        for (Element element : children(holder, "value"))
        {
            if (element.getAttribute("name").equals(valueName))
            {
                existing = element;
            }
        }
        if (removing)
        {
            if (existing == null)
            {
                return;
            }
            removeWithSpace(holder, existing);
            if (holder != valuesElement && children(holder, "value").isEmpty())
            {
                removeWithSpace(valuesElement, holder);
            }
        }
        else if (existing != null)
        {
            existing.setAttributeNS(null, "value", value);
        }
        else
        {
            Element element = document.createElementNS(holder.getNamespaceURI(), "value");
            element.setAttributeNS(null, "name", valueName);
            element.setAttributeNS(null, "value", value);
            //everyone's values come before the tags and clients
            Node before = null;
            if (holder == valuesElement)
            {
                List<Element> groups = new ArrayList<Element>(children(holder, "tag"));
                groups.addAll(children(holder, "client"));
                before = groups.isEmpty() ? null : groups.get(0);
            }
            holder.insertBefore(element, before);
        }
        saveDocument(document);
    }

    private void removeWithSpace(Element parent, Element child)
    {
        Node before = child.getPreviousSibling();
        if (before != null && before.getNodeType() == Node.TEXT_NODE && before.getTextContent().isBlank())
        {
            parent.removeChild(before);
        }
        parent.removeChild(child);
    }

    /** configuration.xml's values element, made (last in it) when asked to and it isn't there */
    private Element valuesElement(Document document, boolean make)
    {
        List<Element> found = children(document.getDocumentElement(), "values");
        if (found.isEmpty() == false || make == false)
        {
            return found.isEmpty() ? null : found.get(0);
        }
        Element element = document.createElementNS(document.getDocumentElement().getNamespaceURI(), "values");
        document.getDocumentElement().appendChild(element);
        return element;
    }

    private Element valuesHolder(Element valuesElement, String scope, String name, boolean make)
    {
        if ("all".equals(scope))
        {
            return valuesElement;
        }
        if ("tag".equals(scope) == false && "client".equals(scope) == false)
        {
            throw new IllegalArgumentException("A value is for all, a tag or a client, not " + scope);
        }
        if (name == null || name.isBlank())
        {
            throw new IllegalArgumentException("Which " + scope + "?");
        }
        for (Element element : children(valuesElement, scope))
        {
            if (element.getAttribute("name").equals(name))
            {
                return element;
            }
        }
        if (make == false)
        {
            return null;
        }
        Element element = valuesElement.getOwnerDocument().createElementNS(valuesElement.getNamespaceURI(), scope);
        element.setAttributeNS(null, "name", name);
        //tags before clients
        List<Element> clients = children(valuesElement, "client");
        valuesElement.insertBefore(element, "tag".equals(scope) && clients.isEmpty() == false ? clients.get(0) : null);
        return element;
    }

    private void addValues(Map<String, String> values, Element parent)
    {
        for (Element value : children(parent, "value"))
        {
            values.put(value.getAttribute("name"), value.getAttribute("value"));
        }
    }

    /** a library file filled in for one client */
    public static class Filled
    {
        public byte[] content;
        /** placeholders it uses that have no value for the client */
        public final Set<String> missing = new LinkedHashSet<String>();
        /** the placeholders it uses */
        public final Set<String> used = new LinkedHashSet<String>();
    }

    /** the rule's library file with its placeholders filled in for the client */
    public Filled fill(Rule rule, String clientID) throws Exception
    {
        if (rule.isImported())
        {
            //the client's own copy: as it was taken, nothing filled in
            Filled filled = new Filled();
            filled.content = readBytes(rule.imported);
            if (filled.content == null)
            {
                throw new IllegalArgumentException("The imported copy of " + rule.path + " isn't there");
            }
            return filled;
        }
        byte[] content = getLibraryFile(rule.file);
        if (content == null)
        {
            throw new IllegalArgumentException("The library file " + rule.file + " isn't there");
        }
        return fill(content, valuesFor(clientID));
    }

    public Filled fill(byte[] content, Map<String, String> values)
    {
        Filled filled = new Filled();
        if (onDemandService.isText(content) == false)
        {
            filled.content = content;
            return filled;
        }
        Matcher matcher = PLACEHOLDER.matcher(new String(content, StandardCharsets.UTF_8));
        StringBuilder text = new StringBuilder();
        while (matcher.find())
        {
            String name = matcher.group(1);
            filled.used.add(name);
            String value = values.get(name);
            if (value == null)
            {
                filled.missing.add(name);
                value = matcher.group();
            }
            matcher.appendReplacement(text, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(text);
        filled.content = text.toString().getBytes(StandardCharsets.UTF_8);
        return filled;
    }

    // ===================================== status and push =====================================

    /** how a rule's file is on a client */
    public static class Status
    {
        public enum State
        {
            same("In place"), differs("Content differs"), details("Owner or permissions differ"), missing("Not there"), unfilled("Values missing"), unknown("Couldn't ask");

            public final String label;

            State(String label)
            {
                this.label = label;
            }
        }

        public final Rule rule;
        public State state = State.unknown;
        public Filled filled;
        /** the client's file, when it's there */
        public ScanEntry onClient;
        /** its text, when the snapshot kept it */
        public byte[] clientContent;
        /** where the rule's path leads on the client when it's a symlink (the file checked and written); "" when it isn't one */
        public String followed = "";
        /** owner, group, mode: what differs from the rule */
        public final List<String> differences = new ArrayList<String>();
        public String problem = "";
        /** where it isn't in place: which side changed since it last was */
        public Side side = Side.none;
        /** its update mode, and a hold on it on this client (null: none) */
        public Update update = Update.manual;
        public Hold hold;

        /** "Content differs - changed on the client", "In place" */
        public String describe()
        {
            return state.label + (side.words.isEmpty() ? "" : " - " + side.words) + (hold != null ? " (held)" : "");
        }

        Status(Rule rule)
        {
            this.rule = rule;
        }
    }

    /** a path on a client as it is now (owner, group, mode, SHA-256...), or null if it isn't there */
    public ScanEntry live(String clientID, String path) throws Exception
    {
        return compareService.live(clientID, path).entries.get(path);
    }

    /** the most symlinks followed from one path (more is a loop, or near enough) */
    private static final int MAXIMUM_LINKS = 8;

    /**
     * where path leads on the client: itself, or - through each symlink, a relative target taken from the link's own
     * directory - the file at the end (which may not be there yet). Refused for a loop.
     */
    public String resolve(String clientID, String path) throws Exception
    {
        return readThrough(clientID, path).path;
    }

    /** where a path leads on a client, and that file as it is now - read once, not again after finding where it leads */
    public static final class Reached
    {
        public final String path;
        public final ScanArchive now;

        Reached(String path, ScanArchive now)
        {
            this.path = path;
            this.now = now;
        }

        public ScanEntry entry()
        {
            return now.entries.get(path);
        }
    }

    /** resolve's walk, keeping the last read: the file the path leads to, with its text (each read is a few trips to the client) */
    public Reached readThrough(String clientID, String path) throws Exception
    {
        String current = path;
        for (int links = 0; links < MAXIMUM_LINKS; links++)
        {
            ScanArchive now = compareService.live(clientID, current);
            ScanEntry entry = now.entries.get(current);
            if (entry == null || "symlink".equals(entry.type) == false || entry.target.isEmpty())
            {
                return new Reached(current, now);
            }
            current = followLink(current, entry.target);
        }
        throw new IllegalArgumentException(path + " leads through more than " + MAXIMUM_LINKS + " symlinks on " + clientID + " - a loop?");
    }

    /** a link's target as an absolute path: /etc/redhat-release -> almalinux-release is /etc/almalinux-release */
    public String followLink(String link, String target)
    {
        java.nio.file.Path linkPath = java.nio.file.Path.of(link);
        java.nio.file.Path resolved = target.startsWith("/") ? java.nio.file.Path.of(target) : (linkPath.getParent() == null ? java.nio.file.Path.of("/") : linkPath.getParent()).resolve(target);
        return resolved.normalize().toString();
    }

    /** a rule's file on a client now: the filled-in library file against the client's copy */
    /** told each file checked on a client: what the client status keeps its conformance from */
    private final List<java.util.function.BiConsumer<String, Status>> statusWatchers = new java.util.concurrent.CopyOnWriteArrayList<java.util.function.BiConsumer<String, Status>>();

    public void watchStatus(java.util.function.BiConsumer<String, Status> watcher)
    {
        statusWatchers.add(watcher);
    }

    public Status status(String clientID, Rule rule)
    {
        Status status = checkStatus(clientID, rule);
        for (java.util.function.BiConsumer<String, Status> watcher : statusWatchers)
        {
            watcher.accept(clientID, status);
        }
        return status;
    }

    private Status checkStatus(String clientID, Rule rule)
    {
        Status status = new Status(rule);
        try
        {
            status.update = updateFor(rule);
            status.hold = holdOn(clientID, rule.path);
            status.filled = fill(rule, clientID);
            if (status.filled.missing.isEmpty() == false)
            {
                status.state = Status.State.unfilled;
                status.problem = "no value for " + String.join(", ", status.filled.missing) + " on " + clientID;
            }
            //a symlink is followed: the file it leads to is what's kept
            Reached reached = readThrough(clientID, rule.path);
            String path = reached.path;
            status.followed = path.equals(rule.path) ? "" : path;
            ScanArchive now = reached.now;
            status.onClient = now.entries.get(path);
            status.clientContent = now.content.get(path);
            if (status.onClient == null)
            {
                if (status.state != Status.State.unfilled)
                {
                    status.state = Status.State.missing;
                }
                return status;
            }
            if (status.onClient.type.equals("file") == false)
            {
                status.state = Status.State.differs;
                status.problem = path + " is a " + status.onClient.type + " on " + clientID;
                return status;
            }
            if (rule.owner.isEmpty() == false && rule.owner.equals(status.onClient.owner) == false)
            {
                status.differences.add("owner " + status.onClient.owner + ", not " + rule.owner);
            }
            String group = rule.group.isEmpty() ? rule.owner : rule.group;
            if (group.isEmpty() == false && group.equals(status.onClient.group) == false)
            {
                status.differences.add("group " + status.onClient.group + ", not " + group);
            }
            if (rule.mode.isEmpty() == false && Integer.parseInt(rule.mode, 8) != Integer.parseInt(status.onClient.mode.isEmpty() ? "0" : status.onClient.mode, 8))
            {
                status.differences.add("mode " + status.onClient.mode + ", not " + (rule.mode.length() == 3 ? "0" + rule.mode : rule.mode));
            }
            if (status.state == Status.State.unfilled)
            {
                return status;
            }
            String sha256 = hash(status.filled.content);
            status.state = sha256.equals(status.onClient.sha256) == false ? Status.State.differs : status.differences.isEmpty() ? Status.State.same : Status.State.details;
        }
        catch (Exception exception)
        {
            status.state = Status.State.unknown;
            status.problem = exception.getMessage() == null ? exception.toString() : exception.getMessage();
        }
        try
        {
            whichSide(clientID, status);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(java.util.logging.Level.WARNING, "Couldn't tell which side changed " + rule.path + " on " + clientID, exception);
        }
        return status;
    }

    /** which side changed a file that isn't in place; one that is, is remembered as in sync */
    private void whichSide(String clientID, Status status) throws Exception
    {
        if (status.state == Status.State.unknown || status.state == Status.State.unfilled || status.filled == null)
        {
            return;
        }
        String server = hash(status.filled.content);
        if (status.state == Status.State.same)
        {
            recordSynced(clientID, status.rule.path, server, "found", "", status.rule);
            return;
        }
        status.side = side(server, status.onClient == null ? null : status.onClient.sha256, synced(clientID).get(status.rule.path), status.state);
    }

    /**
     * Which side changed a file that isn't in place, from the SHA-256s of the server's copy, the client's (null: it
     * isn't there) and what was last in place there (null: never known).
     */
    public Side side(String server, String client, String synced, Status.State state)
    {
        if (state == Status.State.same)
        {
            return Side.none;
        }
        if (synced == null)
        {
            //a new file isn't anyone's change; otherwise there's no telling
            return client == null ? Side.server : Side.unknown;
        }
        if (state == Status.State.details)
        {
            //the content's as the server has it: its owner or mode changed there
            return Side.client;
        }
        boolean clientChanged = synced.equals(client) == false;
        boolean serverChanged = synced.equals(server) == false;
        return clientChanged && serverChanged ? Side.both : clientChanged ? Side.client : serverChanged ? Side.server : Side.unknown;
    }

    /**
     * Writes a rule's filled-in file to a client, with the rule's owner, group and mode, and approves it in the
     * client's integrity baseline. Refused when a placeholder has no value. Returns what happened, in English.
     */
    public String push(String clientID, Rule rule) throws Exception
    {
        require(com.delcyon.capo.security.Permission.CONFIGURATION_PUSH, clientID);
        Filled filled = fill(rule, clientID);
        if (filled.missing.isEmpty() == false)
        {
            throw new IllegalArgumentException("Not pushed: no value for " + String.join(", ", filled.missing) + " on " + clientID + " - add it under <values> in configuration.xml");
        }
        String group = rule.group.isEmpty() ? rule.owner : rule.group;
        //through a symlink to the file it leads to: the link stays
        String path = resolve(clientID, rule.path);
        Element answer = onDemandService.write(clientID, path, filled.content, rule.owner, group, rule.mode, TIMEOUT);
        ScanEntry written = new ScanEntry(answer.getAttribute("entry"));
        recordSynced(clientID, rule.path, hash(filled.content), answer.getAttribute("backup").isEmpty() ? "made" : "replaced", answer.getAttribute("backup"), rule);
        String baselined = integrityService.recordPush(clientID, written, filled.content);
        //and what's to be done once it's there (newaliases after /etc/aliases)
        String after = runAfter(clientID, rule.path, rule.after);
        return "Wrote " + (path.equals(rule.path) ? rule.path : path + " (where " + rule.path + " leads)") + " on " + clientID + " (" + filled.content.length + " bytes, " + written.mode + " " + written.owner + ":" + written.group + ")"
                + (answer.getAttribute("backup").isEmpty() ? " - it's new there" : " - the old copy is at " + answer.getAttribute("backup")) + (answer.getAttribute("created").isEmpty() ? "" : " (its folder made: " + answer.getAttribute("created") + ")") + (baselined.isEmpty() ? "" : "; " + baselined) + (after.isEmpty() ? "" : "; " + after) + ".";
    }

    /**
     * Takes a client's copy of a rule's file into the library, as its new version - when the library file has no
     * placeholders (a filled-in copy can't be turned back into one with them).
     */
    public void takeIntoLibrary(String clientID, Rule rule) throws Exception
    {
        if (rule.isImported())
        {
            importForClient(clientID, rule.path);
            return;
        }
        require(com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION, null);
        byte[] current = getLibraryFile(rule.file);
        if (current != null && fill(current, Map.of()).used.isEmpty() == false)
        {
            throw new IllegalArgumentException(rule.file + " has placeholders (" + String.join(", ", fill(current, Map.of()).used) + "); edit the library file instead");
        }
        importToLibrary(clientID, rule.path, rule.file);
    }

    // ===================================== update modes =====================================

    /** what's done about a managed file that isn't in place */
    public enum Update
    {
        manual("manual", "Manual", "Its status is shown; it's pushed by hand"),
        keep("keep-client-changes", "Keep client changes", "The server's changes are pushed as they're made; a file changed on the client is left as it is and flagged"),
        server("server-wins", "Server always wins", "Pushed whenever it isn't in place, whichever side changed it");

        /** as written in configuration.xml */
        public final String value;
        public final String label;
        public final String about;

        Update(String value, String label, String about)
        {
            this.value = value;
            this.label = label;
            this.about = about;
        }

        /** the mode written as value; null for none or one that isn't a mode */
        public static Update of(String value)
        {
            for (Update update : values())
            {
                if (update.value.equals(value))
                {
                    return update;
                }
            }
            return null;
        }
    }

    /** which side changed a file since it was last in place on its client */
    public enum Side
    {
        none(""), server("changed on the server"), client("changed on the client"), both("changed on both sides"), unknown("never pushed or seen in place, so no telling whose change it is");

        public final String words;

        Side(String words)
        {
            this.words = words;
        }
    }

    /** the mode a rule has no mode of its own gets: configuration.xml's update attribute, or manual */
    public Update getDefaultUpdate() throws Exception
    {
        Update update = Update.of(getDocument().getDocumentElement().getAttribute("update"));
        return update == null ? Update.manual : update;
    }

    public synchronized void setDefaultUpdate(Update update) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION, null);
        Document document = getDocument();
        document.getDocumentElement().setAttributeNS(null, "update", update.value);
        saveDocument(document);
    }

    /** a rule's mode: its own, else its policy's, else the default */
    public Update updateFor(Rule rule) throws Exception
    {
        Update update = Update.of(rule.update);
        if (update == null)
        {
            update = Update.of(rule.policyUpdate);
        }
        return update == null ? getDefaultUpdate() : update;
    }

    // ===================================== after a push =====================================

    /**
     * Sets the task run on the client after a rule's file is written there ("" for none); an imported file's is set
     * for it on its client. Only by someone who may run the task where it would run: the client for an imported file
     * or a rule naming clients, an admin for a rule for tags or every client - the server runs it after its own
     * pushes (auto-update) too.
     */
    public synchronized void setAfter(String clientID, Rule rule, String taskName) throws Exception
    {
        String task = taskName == null ? "" : taskName.trim();
        Document document = getDocument();
        Element element;
        if (rule.isImported())
        {
            require(com.delcyon.capo.security.Permission.CONFIGURATION_RULES, clientID);
            element = importedElement(document, clientID, rule.path, true);
        }
        else
        {
            requireRule(rule);
            element = ruleElement(document, rule.name);
            if (element == null)
            {
                throw new IllegalArgumentException("There's no copy rule " + rule.name);
            }
        }
        Rule changed = new Rule();
        changed.after = task;
        changed.all = rule.all;
        changed.tags.addAll(rule.tags);
        changed.clients.addAll(rule.clients);
        changed.imported = rule.imported;
        requireAfter(changed, clientID);
        if (task.isEmpty())
        {
            element.removeAttribute("after");
        }
        else
        {
            element.setAttributeNS(null, "after", task);
        }
        saveDocument(document);
        rule.after = task;
    }

    /** a task to run after a file's written, and the values it's given: after="restart-service SERVICE=sshd" */
    public record AfterTask(String name, Map<String, String> values)
    {
    }

    /** reads an after: the task's name, then NAME=value for its parameters, separated by spaces */
    private AfterTask afterTask(String after)
    {
        String[] words = after.trim().split("\\s+");
        Map<String, String> values = new LinkedHashMap<String, String>();
        for (int index = 1; index < words.length; index++)
        {
            int equals = words[index].indexOf('=');
            if (equals < 1)
            {
                throw new IllegalArgumentException("\"" + words[index] + "\" in after=\"" + after + "\" isn't NAME=value");
            }
            values.put(words[index].substring(0, equals), words[index].substring(equals + 1));
        }
        return new AfterTask(words[0], values);
    }

    /** refused unless the task's in the library and whoever's acting may run it wherever the rule's pushes go */
    private void requireAfter(Rule rule, String clientID) throws Exception
    {
        if (rule.after.isEmpty())
        {
            return;
        }
        com.delcyon.capo.tasks.TaskService tasks = tasks();
        if (tasks == null)
        {
            return;
        }
        AfterTask after = afterTask(rule.after);
        com.delcyon.capo.tasks.TaskService.Task task = tasks.getTask(after.name());
        for (String name : after.values().keySet())
        {
            if (task.parameters.stream().noneMatch(parameter -> parameter.name.equals(name)))
            {
                throw new IllegalArgumentException(after.name() + " has no parameter " + name);
            }
        }
        if (rule.isImported())
        {
            requireTask(after.name(), task.isReadOnly(), clientID);
        }
        else if (rule.all || rule.tags.isEmpty() == false)
        {
            requireAdmin("run " + after.name() + " after a shared rule's pushes");
        }
        else
        {
            for (String client : rule.clients)
            {
                requireTask(after.name(), task.isReadOnly(), client);
            }
        }
    }

    /** the task run after the path's written on the client, by the rule that manages it there; "" for none */
    public String afterFor(String clientID, String path)
    {
        try
        {
            for (Rule rule : rulesFor(clientID))
            {
                if (rule.path.equals(path))
                {
                    return rule.after;
                }
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(java.util.logging.Level.FINE, "Couldn't read the rules for " + clientID, exception);
        }
        return "";
    }

    /**
     * Runs a task on the client after a file's written there, as whoever wrote it (the server for auto-update); what
     * it said, for the push's message: "then started newaliases", or why it couldn't.
     */
    public String runAfter(String clientID, String path, String taskName)
    {
        if (taskName == null || taskName.isBlank())
        {
            return "";
        }
        com.delcyon.capo.tasks.TaskService tasks = tasks();
        if (tasks == null)
        {
            return "";
        }
        try
        {
            String actor = security() == null ? null : security().getActor();
            AfterTask after = afterTask(taskName);
            com.delcyon.capo.tasks.TaskService.Run run = tasks.run(clientID, after.name(), after.values(), (actor == null ? "the server" : actor) + ", after writing " + path);
            return "then started " + taskName + " (run " + run.id + ", on its Run tab)";
        }
        catch (Exception exception)
        {
            if (exception instanceof IllegalArgumentException == false && exception instanceof SecurityException == false)
            {
                CapoApplication.logger.log(java.util.logging.Level.WARNING, "Couldn't run " + taskName + " on " + clientID + " after writing " + path, exception);
            }
            return "but " + taskName + " (to run after it) didn't start: " + exception.getMessage();
        }
    }

    /** the task library, on a server; null otherwise (a test's service) */
    private com.delcyon.capo.tasks.TaskService tasks()
    {
        return CapoApplication.getApplication() instanceof com.delcyon.capo.server.CapoServer server ? server.getTaskService() : null;
    }

    /** sets a rule's mode on it (null: back to the default); an imported file's is set for it on its client */
    public synchronized void setUpdate(String clientID, Rule rule, Update update) throws Exception
    {
        Document document = getDocument();
        Element element = null;
        if (rule.isImported())
        {
            require(com.delcyon.capo.security.Permission.CONFIGURATION_RULES, clientID);
            element = importedElement(document, clientID, rule.path, true);
        }
        else
        {
            requireRule(rule);
            element = ruleElement(document, rule.name);
            if (element == null)
            {
                throw new IllegalArgumentException("There's no copy rule " + rule.name);
            }
        }
        if (update == null)
        {
            element.removeAttribute("update");
        }
        else
        {
            element.setAttributeNS(null, "update", update.value);
        }
        saveDocument(document);
        rule.update = update == null ? "" : update.value;
    }

    // ===================================== files imported from a client =====================================

    /** where a client's imported copy of path is kept: repo:/clients/&lt;client&gt;/resources/&lt;path&gt; */
    public String importedURI(String clientID, String path)
    {
        if (clientID == null || clientID.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a client id: " + clientID);
        }
        if (path == null || path.startsWith("/") == false || (path + "/").contains("/../") || (path + "/").contains("/./"))
        {
            throw new IllegalArgumentException("Not an absolute path: " + path);
        }
        return "repo:/clients/" + clientID + "/" + CapoApplication.getConfiguration().getValue(com.delcyon.capo.Configuration.PREFERENCE.RESOURCE_DIR) + (path.equals("/") ? "" : onDemandService.repositoryName(path));
    }

    /** a client's imported (kept) copy of path, or null if it has none */
    public byte[] getImportedFile(String clientID, String path) throws Exception
    {
        return readBytes(importedURI(clientID, path));
    }

    /**
     * Saves new content for a client's imported (kept) copy of path, as a new version (its History has every one).
     * Only a file already imported; nothing on the client changes until it's pushed (or auto-update does it).
     */
    public void saveImportedFile(String clientID, String path, byte[] content) throws Exception
    {
        require(com.delcyon.capo.security.Permission.CONFIGURATION_RULES, clientID);
        if (exists(importedURI(clientID, path)) == false)
        {
            throw new IllegalArgumentException(path + " isn't imported for " + clientID + ": import it first");
        }
        writeVersioned(importedURI(clientID, path), content);
    }

    /**
     * text with old replaced by replacement - old must be there exactly once (so an edit says where it goes); the
     * shared way an API edit changes part of a file without sending all of it
     */
    public String replaceOnce(String text, String old, String replacement)
    {
        int at = text.indexOf(old);
        if (old.isEmpty() || at < 0)
        {
            throw new IllegalArgumentException("Not in the file: " + old);
        }
        if (text.indexOf(old, at + 1) >= 0)
        {
            throw new IllegalArgumentException("In the file more than once - give more of it: " + old);
        }
        return text.substring(0, at) + replacement + text.substring(at + old.length());
    }

    /** the files imported from a client, each a rule for it alone; their owner, group, mode and update mode as set */
    public List<Rule> importedFor(String clientID) throws Exception
    {
        List<Rule> rules = new ArrayList<Rule>();
        String root = importedURI(clientID, "/");
        if (exists(root) == false)
        {
            return rules;
        }
        List<String> paths = new ArrayList<String>();
        addImported(paths, root, "");
        Map<String, Element> settings = new java.util.HashMap<String, Element>();
        for (Element element : children(getDocument().getDocumentElement(), "imported"))
        {
            if (element.getAttribute("client").equals(clientID))
            {
                settings.put(element.getAttribute("path"), element);
            }
        }
        for (String path : paths)
        {
            Rule rule = new Rule();
            rule.name = "imported:" + path;
            rule.path = path;
            rule.imported = importedURI(clientID, path);
            rule.clients.add(clientID);
            rule.policy = clientPolicyName(clientID);
            Element setting = settings.get(path);
            if (setting != null)
            {
                rule.owner = setting.getAttribute("owner").trim();
                rule.group = setting.getAttribute("group").trim();
                rule.mode = setting.getAttribute("mode").trim();
                rule.update = setting.getAttribute("update").trim();
                rule.after = setting.getAttribute("after").trim();
            }
            rules.add(rule);
        }
        return rules;
    }

    private void addImported(List<String> paths, String uri, String prefix) throws Exception
    {
        for (String name : childNames(uri))
        {
            String childURI = uri + "/" + name;
            ResourceDescriptor child = CapoApplication.getDataManager().getResourceDescriptor(null, childURI);
            if (child.getResourceMetaData(null).getContainedResources().isEmpty() == false)
            {
                addImported(paths, childURI, prefix + "/" + onDemandService.fileName(name));
            }
            else if (Boolean.TRUE.equals(child.getResourceMetaData(null).isContainer()) == false)
            {
                paths.add(prefix + "/" + onDemandService.fileName(name));
            }
        }
    }

    /**
     * Reads a file from a client and keeps it for that client (a new version when it's been imported before), with
     * the owner, group and mode it has there: from then on it's managed for that client alone.
     */
    public ResourceDescriptor importForClient(String clientID, String path) throws Exception
    {
        require(com.delcyon.capo.security.Permission.CONFIGURATION_RULES, clientID);
        String uri = importedURI(clientID, path);
        ResourceDescriptor stored = onDemandService.importFile(clientID, path, node("repo:/clients/" + clientID), TIMEOUT);
        ScanEntry entry = null;
        try
        {
            entry = readThrough(clientID, path).entry();
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(java.util.logging.Level.FINE, "Couldn't read " + path + "'s owner and mode on " + clientID, exception);
        }
        synchronized (this)
        {
            Document document = getDocument();
            Element element = importedElement(document, clientID, path, true);
            if (entry != null && "file".equals(entry.type))
            {
                setOrRemove(element, "owner", entry.owner);
                setOrRemove(element, "group", entry.group);
                setOrRemove(element, "mode", entry.mode);
            }
            saveDocument(document);
        }
        byte[] content = readBytes(uri);
        if (content != null)
        {
            recordSynced(clientID, path, hash(content), "imported", "", null);
        }
        return stored;
    }

    /** stops managing an imported file: its kept copy (and versions) and its settings and hold go; the client's is left */
    public synchronized void stopManaging(String clientID, String path) throws Exception
    {
        require(com.delcyon.capo.security.Permission.CONFIGURATION_RULES, clientID);
        String uri = importedURI(clientID, path);
        delete(uri);
        Document document = getDocument();
        boolean changed = false;
        for (String name : List.of("imported", "hold"))
        {
            for (Element element : children(document.getDocumentElement(), name))
            {
                if (element.getAttribute("client").equals(clientID) && element.getAttribute("path").equals(path))
                {
                    element.getParentNode().removeChild(element);
                    changed = true;
                }
            }
        }
        if (changed)
        {
            saveDocument(document);
        }
        forgetSynced(clientID, path);
    }

    /** an imported file's settings element, made (before the holds and values) when asked to */
    private Element importedElement(Document document, String clientID, String path, boolean make)
    {
        for (Element element : children(document.getDocumentElement(), "imported"))
        {
            if (element.getAttribute("client").equals(clientID) && element.getAttribute("path").equals(path))
            {
                return element;
            }
        }
        if (make == false)
        {
            return null;
        }
        Element element = document.createElementNS(null, "imported");
        element.setAttributeNS(null, "client", clientID);
        element.setAttributeNS(null, "path", path);
        Element root = document.getDocumentElement();
        Node before = firstOf(root, "hold", "values");
        root.insertBefore(element, before);
        root.insertBefore(document.createTextNode("\n    "), before);
        return element;
    }

    /** the first child after the rules: where a new rule goes */
    /** the first child that's one of these elements, or null */
    private Node firstOf(Element root, String... names)
    {
        for (Node child = root.getFirstChild(); child != null; child = child.getNextSibling())
        {
            if (child instanceof Element && List.of(names).contains(child.getLocalName() != null ? child.getLocalName() : child.getNodeName()))
            {
                return child;
            }
        }
        return null;
    }

    private void setOrRemove(Element element, String name, String value)
    {
        if (value == null || value.isBlank())
        {
            element.removeAttribute(name);
        }
        else
        {
            element.setAttributeNS(null, name, value.trim());
        }
    }

    // ===================================== holds =====================================

    /** a file on one client left alone by auto-update: a local override, until a day or until it's lifted */
    public static class Hold
    {
        public String clientID = "";
        public String path = "";
        /** the last day it holds; null: until it's lifted */
        public java.time.LocalDate until;
        public String note = "";
        public String by = "";
        public long since;

        public boolean isActive(java.time.LocalDate today)
        {
            return until == null || today.isAfter(until) == false;
        }

        /** "held by admin since 2026-12-22, until 2027-01-05: testing a mirror" */
        public String describe()
        {
            return "held" + (by.isEmpty() ? "" : " by " + by) + (since == 0 ? "" : " since " + java.time.LocalDate.ofInstant(java.time.Instant.ofEpochMilli(since), java.time.ZoneId.systemDefault())) + (until == null ? "" : ", until " + until) + (note.isEmpty() ? "" : ": " + note);
        }
    }

    /** the holds that last today, by client and path ("capo.client.3|/etc/hosts") */
    public Map<String, Hold> activeHolds() throws Exception
    {
        Map<String, Hold> holds = new java.util.HashMap<String, Hold>();
        java.time.LocalDate today = java.time.LocalDate.now();
        for (Element element : children(getDocument().getDocumentElement(), "hold"))
        {
            Hold hold = hold(element);
            if (hold.isActive(today))
            {
                holds.put(hold.clientID + "|" + hold.path, hold);
            }
        }
        return holds;
    }

    /** the hold on a path on a client, while it lasts; null when there's none */
    public Hold holdOn(String clientID, String path) throws Exception
    {
        java.time.LocalDate today = java.time.LocalDate.now();
        for (Element element : children(getDocument().getDocumentElement(), "hold"))
        {
            if (element.getAttribute("client").equals(clientID) && element.getAttribute("path").equals(path))
            {
                Hold hold = hold(element);
                return hold.isActive(today) ? hold : null;
            }
        }
        return null;
    }

    private Hold hold(Element element)
    {
        Hold hold = new Hold();
        hold.clientID = element.getAttribute("client");
        hold.path = element.getAttribute("path");
        hold.until = element.getAttribute("until").isEmpty() ? null : java.time.LocalDate.parse(element.getAttribute("until"));
        hold.note = element.getAttribute("note");
        hold.by = element.getAttribute("by");
        hold.since = element.getAttribute("since").isEmpty() ? 0 : Long.parseLong(element.getAttribute("since"));
        return hold;
    }

    /** holds a path on a client (replacing any hold on it), until a day (null: until it's lifted); ended holds are cleared */
    public synchronized void hold(String clientID, String path, java.time.LocalDate until, String note) throws Exception
    {
        require(com.delcyon.capo.security.Permission.CONFIGURATION_PUSH, clientID);
        if (until != null && until.isBefore(java.time.LocalDate.now()))
        {
            throw new IllegalArgumentException("A hold until " + until + " would already be over");
        }
        Document document = getDocument();
        removeHolds(document, clientID, path);
        Element element = document.createElementNS(null, "hold");
        element.setAttributeNS(null, "client", clientID);
        element.setAttributeNS(null, "path", path);
        if (until != null)
        {
            element.setAttributeNS(null, "until", until.toString());
        }
        setIfThere(element, "note", note);
        com.delcyon.capo.security.SecurityService security = security();
        String actor = security == null ? null : security.getActor();
        setIfThere(element, "by", actor == null ? "server" : actor);
        element.setAttributeNS(null, "since", System.currentTimeMillis() + "");
        Element root = document.getDocumentElement();
        Node before = firstOf(root, "values");
        root.insertBefore(element, before);
        root.insertBefore(document.createTextNode("\n    "), before);
        saveDocument(document);
    }

    /** lifts the hold on a path on a client */
    public synchronized void release(String clientID, String path) throws Exception
    {
        require(com.delcyon.capo.security.Permission.CONFIGURATION_PUSH, clientID);
        Document document = getDocument();
        removeHolds(document, clientID, path);
        saveDocument(document);
    }

    /** this one, and every hold that's over */
    private void removeHolds(Document document, String clientID, String path)
    {
        java.time.LocalDate today = java.time.LocalDate.now();
        for (Element element : children(document.getDocumentElement(), "hold"))
        {
            boolean over = false;
            try
            {
                over = hold(element).isActive(today) == false;
            }
            catch (Exception exception)
            {
                over = true;
            }
            if (over || (element.getAttribute("client").equals(clientID) && element.getAttribute("path").equals(path)))
            {
                Node next = element.getNextSibling();
                if (next != null && next.getNodeType() == Node.TEXT_NODE && next.getTextContent().isBlank())
                {
                    next.getParentNode().removeChild(next);
                }
                element.getParentNode().removeChild(element);
            }
        }
    }

    // ===================================== what was last in place =====================================

    /** what capo last had in place at a path on a client, and how it came to have it */
    public static class Synced
    {
        public String path = "";
        public String sha256 = "";
        /**
         * how capo first had it there: made (written where nothing was), replaced (written over a file, kept at
         * backup), found (already as the library's), imported (taken from the client); "" when that wasn't kept yet
         */
        public String origin = "";
        /** the client's copy of what was there before capo wrote it (replaced) */
        public String backup = "";
        /** the task its rule runs after writing it: run again when it's cleaned up */
        public String after = "";
        public String rule = "";
        public String policy = "";

        public String describeOrigin()
        {
            return switch (origin)
            {
                case "made" -> "nothing - capo made it";
                case "replaced" -> "a file, kept at " + backup;
                case "found" -> "the same file - capo found it so";
                case "imported" -> "this file - imported from the client";
                default -> "not known (from before capo kept it)";
            };
        }
    }

    /** client -> path -> what was last in place there */
    private final Map<String, Map<String, Synced>> syncedCache = new java.util.concurrent.ConcurrentHashMap<String, Map<String, Synced>>();

    private String syncURI(String clientID)
    {
        if (clientID == null || clientID.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a client id: " + clientID);
        }
        return "repo:/clients/" + clientID + "/configuration-sync.xml";
    }

    /** path -> the SHA-256 of what was last in place on the client: pushed, imported, or found so */
    public Map<String, String> synced(String clientID) throws Exception
    {
        Map<String, String> synced = new java.util.HashMap<String, String>();
        syncedRecords(clientID).forEach((path, record) -> synced.put(path, record.sha256));
        return synced;
    }

    /** path -> what was last in place on the client, and how capo came to have it */
    public Map<String, Synced> syncedRecords(String clientID) throws Exception
    {
        Map<String, Synced> synced = syncedCache.get(clientID);
        if (synced == null)
        {
            synced = new java.util.concurrent.ConcurrentHashMap<String, Synced>();
            Document document = readDocument(syncURI(clientID));
            if (document != null)
            {
                for (Element file : children(document.getDocumentElement(), "file"))
                {
                    Synced record = new Synced();
                    record.path = file.getAttribute("path");
                    record.sha256 = file.getAttribute("sha256");
                    record.origin = file.getAttribute("origin");
                    record.backup = file.getAttribute("backup");
                    record.after = file.getAttribute("after");
                    record.rule = file.getAttribute("rule");
                    record.policy = file.getAttribute("policy");
                    synced.put(record.path, record);
                }
            }
            syncedCache.put(clientID, synced);
        }
        return synced;
    }

    /**
     * remembers what's in place at a path on a client now, from a rule (null: imported). How capo first had it - and
     * the copy of what was there before - is kept from the first time; the rule, its after and the hash are the latest
     */
    private synchronized void recordSynced(String clientID, String path, String sha256, String origin, String backup, Rule rule) throws Exception
    {
        Map<String, Synced> synced = syncedRecords(clientID);
        Synced record = synced.get(path);
        boolean first = record == null;
        if (first)
        {
            record = new Synced();
            record.path = path;
        }
        String was = record.sha256 + "|" + record.origin + "|" + record.backup + "|" + record.after + "|" + record.rule + "|" + record.policy;
        record.sha256 = sha256;
        //what was there before capo is what it first found: a record from before this was kept stays not known
        if (first)
        {
            record.origin = origin;
            record.backup = backup;
        }
        record.after = rule == null ? "" : rule.after;
        record.rule = rule == null ? "" : rule.name;
        record.policy = rule == null ? "" : rule.policy;
        if (first || was.equals(record.sha256 + "|" + record.origin + "|" + record.backup + "|" + record.after + "|" + record.rule + "|" + record.policy) == false)
        {
            synced.put(path, record);
            writeSynced(clientID, synced);
        }
    }

    private synchronized void forgetSynced(String clientID, String path) throws Exception
    {
        Map<String, Synced> synced = syncedRecords(clientID);
        if (synced.remove(path) != null)
        {
            writeSynced(clientID, synced);
        }
    }

    private void writeSynced(String clientID, Map<String, Synced> synced) throws Exception
    {
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element root = document.createElement("sync");
        document.appendChild(root);
        for (Synced record : new java.util.TreeMap<String, Synced>(synced).values())
        {
            Element file = document.createElement("file");
            file.setAttribute("path", record.path);
            file.setAttribute("sha256", record.sha256);
            for (String[] attribute : new String[][] { { "origin", record.origin }, { "backup", record.backup }, { "after", record.after }, { "rule", record.rule }, { "policy", record.policy } })
            {
                if (attribute[1].isEmpty() == false)
                {
                    file.setAttribute(attribute[0], attribute[1]);
                }
            }
            root.appendChild(file);
        }
        writeDocument(syncURI(clientID), document);
    }

    // ===================================== cleaning up =====================================

    /** a file capo put on a client that no policy manages there any more: a rule taken out, its path changed, a policy unassigned */
    public static class LeftBehind
    {
        public final Synced synced;
        /** what cleaning it up does unless told otherwise: restore, remove or keep ("" when a person has to say) */
        public final String suggested;

        public LeftBehind(Synced synced)
        {
            this.synced = synced;
            this.suggested = switch (synced.origin)
            {
                case "made" -> "remove";
                case "replaced" -> synced.backup.isEmpty() ? "" : "restore";
                case "found", "imported" -> "keep";
                default -> "";
            };
        }

        public String describeSuggested()
        {
            return switch (suggested)
            {
                case "remove" -> "remove it (capo made it)";
                case "restore" -> "put back the copy from before capo";
                case "keep" -> "keep it (it was there before capo)";
                default -> "choose: remove it, or keep it";
            };
        }
    }

    /** what capo put on a client that no policy manages there now */
    public List<LeftBehind> leftBehind(String clientID) throws Exception
    {
        Set<String> managed = new java.util.HashSet<String>();
        appliedFor(clientID).forEach(one -> managed.add(one.rule.path));
        List<LeftBehind> left = new ArrayList<LeftBehind>();
        for (Synced record : new java.util.TreeMap<String, Synced>(syncedRecords(clientID)).values())
        {
            if (managed.contains(record.path) == false)
            {
                left.add(new LeftBehind(record));
            }
        }
        return left;
    }

    /**
     * Cleans up a file left behind on a client: restore (the copy from before capo put back), remove (into the client's
     * backups) or keep (left as it is, no longer tracked); "" does what it suggests. Only while it's still the file capo
     * wrote; then its old rule's after task runs again (systemd-reload after a unit, say).
     */
    public String cleanUp(String clientID, String path, String action) throws Exception
    {
        String[] done = cleanUpOne(clientID, path, action);
        String after = runAfter(clientID, path, done[1]);
        return done[0] + (after.isEmpty() ? "" : "; " + after) + ".";
    }

    /**
     * Cleans up several files left behind on a client (path -> action, as cleanUp); each after task runs once, when
     * they're all done (one systemd-reload for two units). What each said, "couldn't: why" for one that failed.
     */
    public Map<String, String> cleanUp(String clientID, Map<String, String> actions)
    {
        Map<String, String> said = new LinkedHashMap<String, String>();
        Map<String, List<String>> afters = new LinkedHashMap<String, List<String>>();
        for (Map.Entry<String, String> one : actions.entrySet())
        {
            try
            {
                String[] done = cleanUpOne(clientID, one.getKey(), one.getValue());
                said.put(one.getKey(), done[0]);
                if (done[1].isEmpty() == false)
                {
                    afters.computeIfAbsent(done[1], task -> new ArrayList<String>()).add(one.getKey());
                }
            }
            catch (Exception exception)
            {
                said.put(one.getKey(), "couldn't: " + exception.getMessage());
            }
        }
        said.replaceAll((path, text) -> text.startsWith("couldn't: ") || text.endsWith(".") ? text : text + ".");
        for (Map.Entry<String, List<String>> task : afters.entrySet())
        {
            String after = runAfter(clientID, String.join(", ", task.getValue()), task.getKey());
            for (String path : task.getValue())
            {
                String text = said.get(path);
                said.put(path, text.substring(0, text.length() - 1) + (after.isEmpty() ? "" : "; " + after) + ".");
            }
        }
        return said;
    }

    /** cleans up one: what it said (no full stop), and the after task still to run ("" none) */
    private String[] cleanUpOne(String clientID, String path, String action) throws Exception
    {
        require(com.delcyon.capo.security.Permission.CONFIGURATION_PUSH, clientID);
        LeftBehind left = leftBehind(clientID).stream().filter(one -> one.synced.path.equals(path)).findFirst().orElse(null);
        if (left == null)
        {
            throw new IllegalArgumentException(syncedRecords(clientID).containsKey(path) ? path + " is still managed by a policy on " + clientID : "capo doesn't track " + path + " on " + clientID);
        }
        String doing = action == null || action.isEmpty() ? left.suggested : action;
        Synced record = left.synced;
        switch (doing)
        {
            case "keep" -> {
                forgetSynced(clientID, path);
                return new String[] { path + " stays as it is on " + clientID + "; capo no longer tracks it", "" };
            }
            case "remove", "restore" -> {
                if (doing.equals("restore") && record.backup.isEmpty())
                {
                    throw new IllegalArgumentException("capo didn't keep a copy of what was at " + path + " before it - remove it, or keep it");
                }
                Element answer = onDemandService.cleanUp(clientID, path, record.sha256, doing.equals("restore") ? record.backup : "", TIMEOUT);
                forgetSynced(clientID, path);
                if ("true".equals(answer.getAttribute("missing")))
                {
                    return new String[] { path + " was already gone from " + clientID + "; capo no longer tracks it", "" };
                }
                String baselined = doing.equals("remove") ? integrityService.recordRemoval(clientID, path) : integrityService.recordPush(clientID, new ScanEntry(answer.getAttribute("entry")), null);
                return new String[] { (doing.equals("remove") ? "Removed " + path + " from " + clientID + " (it's kept in the client's backups: " + answer.getAttribute("backup") + ")" : "Put back what was at " + path + " on " + clientID + " before capo (capo's copy is kept in its backups: " + answer.getAttribute("backup") + ")")
                        + (baselined.isEmpty() ? "" : "; " + baselined), record.after == null ? "" : record.after };
            }
            default -> throw new IllegalArgumentException(doing.isEmpty() ? "say what to do with " + path + ": remove it, or keep it (what was there before capo isn't known)" : "not a clean-up: " + doing + " (restore, remove or keep)");
        }
    }

    /**
     * the configuration check's clean-up: in a mode other than manual (the old rule's policy's, else the default), what's
     * left behind is cleaned up as suggested - never one a person has to choose for
     */
    public List<String> autoCleanUp(String clientID)
    {
        List<String> done = new ArrayList<String>();
        try
        {
            Map<String, String> actions = new LinkedHashMap<String, String>();
            for (LeftBehind left : leftBehind(clientID))
            {
                if (left.suggested.isEmpty() == false && cleanUpMode(left.synced) != Update.manual)
                {
                    actions.put(left.synced.path, left.suggested);
                }
            }
            if (actions.isEmpty() == false)
            {
                for (Map.Entry<String, String> said : asServer(() -> cleanUp(clientID, actions)).entrySet())
                {
                    if (said.getValue().startsWith("couldn't: "))
                    {
                        CapoApplication.logger.log(java.util.logging.Level.WARNING, "Auto-update couldn't clean up " + said.getKey() + " on " + clientID + ": " + said.getValue().substring(10));
                        continue;
                    }
                    CapoApplication.logger.log(java.util.logging.Level.INFO, "Auto-update clean-up on " + clientID + ": " + said.getValue());
                    done.add(said.getValue());
                }
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(java.util.logging.Level.WARNING, "Auto-update couldn't look for what's left behind on " + clientID, exception);
        }
        return done;
    }

    /** a left-behind file's update mode: its old policy's, when it's still there and says one, else the default */
    public Update cleanUpMode(Synced record) throws Exception
    {
        if (record.policy.isEmpty() == false)
        {
            for (Policy policy : getPolicies())
            {
                if (policy.name.equals(record.policy) && Update.of(policy.update) != null)
                {
                    return Update.of(policy.update);
                }
            }
        }
        return getDefaultUpdate();
    }

    // ===================================== auto-update =====================================

    /**
     * Whether auto-update writes a checked file now: null when it does, otherwise why not ("in place", "manual",
     * "held", "changed on the client"...).
     */
    public String whyNotPushed(Status status)
    {
        switch (status.state)
        {
            case same:
                return "in place";
            case unknown:
                return "couldn't ask";
            case unfilled:
                return "values missing";
            default:
                break;
        }
        if (status.hold != null)
        {
            return status.hold.describe();
        }
        switch (status.update)
        {
            case server:
                return null;
            case keep:
                return status.side == Side.server ? null : status.side.words;
            default:
                return "updated by hand";
        }
    }

    /** pushes a checked file, as the server, when its mode says to; what was done, or "" */
    public String autoUpdate(String clientID, Status status)
    {
        if (whyNotPushed(status) != null)
        {
            return "";
        }
        try
        {
            String result = asServer(() -> push(clientID, status.rule));
            CapoApplication.logger.log(java.util.logging.Level.INFO, "Auto-update (" + status.update.label + ", " + status.rule.name + "): " + result);
            //what it is now, for the client's status
            asServer(() -> status(clientID, status.rule));
            return result;
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(java.util.logging.Level.WARNING, "Auto-update couldn't write " + status.rule.path + " on " + clientID + " (" + status.rule.name + "): " + exception.getMessage());
            return "";
        }
    }

    /** checks each of a client's files that has a mode other than manual, and pushes those it says to; what was written */
    public List<String> autoUpdate(String clientID) throws Exception
    {
        List<String> written = new ArrayList<String>();
        for (Rule rule : rulesFor(clientID))
        {
            if (updateFor(rule) != Update.manual)
            {
                String result = autoUpdate(clientID, status(clientID, rule));
                if (result.isEmpty() == false)
                {
                    written.add(result);
                }
            }
        }
        //what its policies no longer manage there
        written.addAll(autoCleanUp(clientID));
        //and its policies' packages
        String packages = autoUpdatePackages(clientID);
        if (packages.isEmpty() == false)
        {
            written.add(packages);
        }
        return written;
    }

    /** whether anything is updated automatically: a default or any rule or imported file with a mode other than manual */
    public boolean anyAutomatic() throws Exception
    {
        if (getDefaultUpdate() != Update.manual)
        {
            return true;
        }
        Document document = getDocument();
        List<Element> withModes = new ArrayList<Element>(ruleElements(document));
        withModes.addAll(children(document.getDocumentElement(), "imported"));
        for (Element policy : children(document.getDocumentElement(), "policy"))
        {
            withModes.add(policy);
            withModes.addAll(children(policy, "package"));
            withModes.addAll(children(policy, "service"));
            for (String kind : List.of(SelinuxWanted.MODE, SelinuxWanted.BOOLEAN, SelinuxWanted.MODULE))
            {
                withModes.addAll(children(policy, kind));
            }
        }
        for (List<Element> group : List.of(withModes))
        {
            for (Element element : group)
            {
                Update update = Update.of(element.getAttribute("update"));
                if (update != null && update != Update.manual)
                {
                    return true;
                }
            }
        }
        return false;
    }

    // ===================================== xml =====================================

    private List<Element> children(Element parent, String name)
    {
        List<Element> elements = new ArrayList<Element>();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling())
        {
            if (child instanceof Element && name.equals(child.getLocalName() != null ? child.getLocalName() : child.getNodeName()))
            {
                elements.add((Element) child);
            }
        }
        return elements;
    }

    private List<String> names(String list)
    {
        List<String> names = new ArrayList<String>();
        for (String name : list.split("[,\\s]+"))
        {
            if (name.isEmpty() == false)
            {
                names.add(name);
            }
        }
        return names;
    }
}
