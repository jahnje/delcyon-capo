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
                return CLIENT;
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

    public Document getDocument() throws Exception
    {
        Document document = readDocument(DOCUMENT);
        if (document == null)
        {
            ensureConfigurationNode();
            document = readDocument(DOCUMENT);
        }
        return document;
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

    public List<Rule> getRules() throws Exception
    {
        List<Rule> rules = new ArrayList<Rule>();
        for (Element element : children(getDocument().getDocumentElement(), "rule"))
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
            rules.add(rule);
        }
        return rules;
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
     * the rules for a client, one a path: where several put a file at one path, the one aimed most closely at it - the
     * client itself, then a tag it has, then every client. In the document's order.
     */
    public List<Applied> appliedFor(String clientID) throws Exception
    {
        return appliedFor(clientID, releaseService.getTags(clientID), getRules());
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
                if (variant.level(clientID, tags) > winner.level(clientID, tags))
                {
                    winner = variant;
                }
            }
            Applied one = new Applied(winner);
            for (Rule variant : variants)
            {
                if (variant != winner)
                {
                    (variant.level(clientID, tags) == winner.level(clientID, tags) ? one.tied : one.overridden).add(variant);
                }
            }
            applied.add(one);
        }
        return applied;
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
        Element root = document.getDocumentElement();
        Element element = null;
        for (Element existing : children(root, "rule"))
        {
            if (existing.getAttribute("name").equals(rule.name))
            {
                element = existing;
            }
        }
        if (element == null)
        {
            element = document.createElementNS(null, "rule");
            //rules before the values
            Node values = children(root, "values").isEmpty() ? null : children(root, "values").get(0);
            root.insertBefore(element, values);
            root.insertBefore(document.createTextNode("\n    "), values);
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
        if (rule.all)
        {
            element.setAttributeNS(null, "all", "true");
        }
        setIfThere(element, "tags", String.join(",", rule.tags));
        setIfThere(element, "clients", String.join(",", rule.clients));
        saveDocument(document);
        //a rule for a client's tag overrides one for every client, and one for the client itself both; two as closely
        //aimed at a client (for two tags it has) would fight
        for (String clientID : releaseService.listClients())
        {
            for (Applied applied : appliedFor(clientID))
            {
                if (applied.tied.isEmpty() == false)
                {
                    List<String> names = new ArrayList<String>();
                    names.add(applied.rule.name + " (" + applied.rule.appliesTo() + ")");
                    for (Rule tied : applied.tied)
                    {
                        names.add(tied.name + " (" + tied.appliesTo() + ")");
                    }
                    throw new IllegalArgumentException("Saved, but " + String.join(" and ", names) + " both put " + applied.rule.path + " on " + clientID + " - aim one at it more closely, or change one");
                }
            }
        }
    }

    public synchronized void deleteRule(String name) throws Exception
    {
        requireRule(name);
        Document document = getDocument();
        for (Element existing : children(document.getDocumentElement(), "rule"))
        {
            if (existing.getAttribute("name").equals(name))
            {
                existing.getParentNode().removeChild(existing);
            }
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
        return values;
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
        String current = path;
        for (int links = 0; links < MAXIMUM_LINKS; links++)
        {
            ScanEntry entry = live(clientID, current);
            if (entry == null || "symlink".equals(entry.type) == false || entry.target.isEmpty())
            {
                return current;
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
            status.filled = fill(rule, clientID);
            if (status.filled.missing.isEmpty() == false)
            {
                status.state = Status.State.unfilled;
                status.problem = "no value for " + String.join(", ", status.filled.missing) + " on " + clientID;
            }
            //a symlink is followed: the file it leads to is what's kept
            String path = resolve(clientID, rule.path);
            status.followed = path.equals(rule.path) ? "" : path;
            ScanArchive now = compareService.live(clientID, path);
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
            String sha256 = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(status.filled.content));
            status.state = sha256.equals(status.onClient.sha256) == false ? Status.State.differs : status.differences.isEmpty() ? Status.State.same : Status.State.details;
        }
        catch (Exception exception)
        {
            status.state = Status.State.unknown;
            status.problem = exception.getMessage() == null ? exception.toString() : exception.getMessage();
        }
        return status;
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
        String baselined = integrityService.recordPush(clientID, written, filled.content);
        return "Wrote " + (path.equals(rule.path) ? rule.path : path + " (where " + rule.path + " leads)") + " on " + clientID + " (" + filled.content.length + " bytes, " + written.mode + " " + written.owner + ":" + written.group + ")"
                + (answer.getAttribute("backup").isEmpty() ? " - it's new there" : " - the old copy is at " + answer.getAttribute("backup")) + (baselined.isEmpty() ? "" : "; " + baselined) + ".";
    }

    /**
     * Takes a client's copy of a rule's file into the library, as its new version - when the library file has no
     * placeholders (a filled-in copy can't be turned back into one with them).
     */
    public void takeIntoLibrary(String clientID, Rule rule) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION, null);
        byte[] current = getLibraryFile(rule.file);
        if (current != null && fill(current, Map.of()).used.isEmpty() == false)
        {
            throw new IllegalArgumentException(rule.file + " has placeholders (" + String.join(", ", fill(current, Map.of()).used) + "); edit the library file instead");
        }
        importToLibrary(clientID, rule.path, rule.file);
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
