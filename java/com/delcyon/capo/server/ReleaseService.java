package com.delcyon.capo.server;

import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.logging.Level;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.Configuration.PREFERENCE;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.resourcemanager.types.ContentMetaData;

/**
 * Client releases, and which client runs which. A release is a named set of client jars with a manifest (each jar's
 * size and MD5), kept in the repository: /releases/&lt;version&gt;/lib/*.jar and /releases/&lt;version&gt;/manifest.xml.
 * Which release a client should run: its pin if it has one, else the release assigned to its tags, else the default
 * (/releases/assignments.xml); tags pointing at different releases are a conflict, and the client is left as it is.
 * A client's tags and pin are in clients/&lt;client&gt;/release.xml, its last update in clients/&lt;client&gt;/update.xml.
 */
public class ReleaseService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    public static final String RELEASES = "repo:/releases";
    public static final String MANIFEST = "manifest.xml";
    public static final String ASSIGNMENTS = "assignments.xml";
    public static final String CLIENT_RELEASE = "release.xml";
    public static final String CLIENT_UPDATE = "update.xml";
    private static final String NAME_PATTERN = "[A-Za-z0-9._-]+";

    /** which release a client should run, and why */
    public static class Resolution
    {
        /** the release, or null for none (nothing assigned, or a conflict) */
        public final String release;
        /** "pinned", "tag beta", "default", "nothing assigned" or a conflict's description */
        public final String reason;
        public final boolean conflict;

        public Resolution(String release, String reason, boolean conflict)
        {
            this.release = release;
            this.reason = reason;
            this.conflict = conflict;
        }

        @Override
        public String toString()
        {
            return (release == null ? "no release" : release) + " (" + reason + ")";
        }
    }

    /** makes /releases if it isn't there, so it shows in the repository from the start */
    public void ensureReleasesNode() throws Exception
    {
        node(RELEASES);
        writeTagNodes();
    }

    // ===================================== clients by tag =====================================

    /** repo:/clients/by-tag/<tag>/<client>: the clients under each of their tags, for the tree */
    public static final String BY_TAG = "repo:/clients/by-tag";

    /**
     * Makes repo:/clients/by-tag match the clients' tags: a node for each tag a client has, holding a node for each of
     * its clients; tags no client has any more, and clients that lost a tag, are taken away.
     */
    public synchronized void writeTagNodes() throws Exception
    {
        Map<String, TreeSet<String>> wanted = new TreeMap<String, TreeSet<String>>();
        for (String clientID : listClients())
        {
            for (String tag : getTags(clientID))
            {
                wanted.computeIfAbsent(tag, name -> new TreeSet<String>()).add(clientID);
            }
        }
        for (String tag : childNames(BY_TAG))
        {
            if (wanted.containsKey(tag) == false)
            {
                delete(BY_TAG + "/" + tag);
                continue;
            }
            for (String clientID : childNames(BY_TAG + "/" + tag))
            {
                if (wanted.get(tag).contains(clientID) == false)
                {
                    delete(BY_TAG + "/" + tag + "/" + clientID);
                }
            }
        }
        for (Map.Entry<String, TreeSet<String>> tag : wanted.entrySet())
        {
            for (String clientID : tag.getValue())
            {
                if (exists(BY_TAG + "/" + tag.getKey() + "/" + clientID) == false)
                {
                    node(BY_TAG + "/" + tag.getKey() + "/" + clientID);
                }
            }
        }
    }

    /** the clients with a tag */
    /** the clients whoever's acting may see (all of them for the server itself): what a page lists */
    public List<String> listVisibleClients() throws Exception
    {
        return visibleOnly(listClients());
    }

    /** of these clients, the ones whoever's acting may see */
    public List<String> visibleOnly(java.util.Collection<String> clientIDs)
    {
        com.delcyon.capo.security.SecurityService security = security();
        List<String> visible = new ArrayList<String>();
        for (String clientID : clientIDs)
        {
            if (security == null || security.actorMay(com.delcyon.capo.security.Permission.VIEW, clientID))
            {
                visible.add(clientID);
            }
        }
        return visible;
    }

    public List<String> clientsTagged(String tag) throws Exception
    {
        List<String> clients = new ArrayList<String>();
        for (String clientID : listClients())
        {
            if (getTags(clientID).contains(tag))
            {
                clients.add(clientID);
            }
        }
        return clients;
    }

    // ===================================== identity =====================================

    /** what a client's identity.xml records (hostname, MAC...) */
    public Map<String, String> getIdentity(String clientID) throws Exception
    {
        Map<String, String> identity = new LinkedHashMap<String, String>();
        Document document = readDocument(clientNode(clientID) + "/identity.xml");
        if (document != null)
        {
            NodeList elements = document.getElementsByTagName("*");
            for (int index = 0; index < elements.getLength(); index++)
            {
                Element element = (Element) elements.item(index);
                String localName = element.getLocalName() != null ? element.getLocalName() : element.getNodeName().replaceFirst(".*:", "");
                if (localName.equals("id"))
                {
                    identity.put(element.getAttribute("name"), element.getAttribute("value"));
                }
            }
        }
        return identity;
    }

    /** the clients whose hostname another client has too (two installs on one machine), worked out at most once a minute */
    private volatile java.util.Set<String> sharingHostnames = java.util.Set.of();
    private volatile long sharingHostnamesAt = 0L;

    /** whether another client has this client's hostname - so a page names it with its id, to tell them apart */
    public boolean sharesHostname(String clientID)
    {
        if (System.currentTimeMillis() - sharingHostnamesAt > 60_000L)
        {
            java.util.Map<String, List<String>> byHostname = new java.util.HashMap<String, List<String>>();
            try
            {
                for (String client : listClients())
                {
                    String hostname = getHostname(client);
                    if (hostname.isEmpty() == false)
                    {
                        byHostname.computeIfAbsent(hostname, name -> new ArrayList<String>()).add(client);
                    }
                }
            }
            catch (Exception exception)
            {
                return false;
            }
            java.util.Set<String> sharing = new java.util.HashSet<String>();
            byHostname.values().stream().filter(clients -> clients.size() > 1).forEach(sharing::addAll);
            sharingHostnames = sharing;
            sharingHostnamesAt = System.currentTimeMillis();
        }
        return sharingHostnames.contains(clientID);
    }

    /** hostnames read, by client: the tree asks for them at every paint; forgotten at each check-in */
    private final java.util.concurrent.ConcurrentHashMap<String, String> hostnames = new java.util.concurrent.ConcurrentHashMap<String, String>();

    /** the client's hostname, as its identity.xml has it ("" if it has none) */
    public String getHostname(String clientID)
    {
        return hostnames.computeIfAbsent(clientID, id -> {
            try
            {
                return getIdentity(id).getOrDefault("hostname", "");
            }
            catch (Exception exception)
            {
                return "";
            }
        });
    }

    // ===================================== releases =====================================

    /**
     * Publishes this server's own build - the jars in its lib directory, capo.jar among them - as a release. A
     * release's name can't be reused.
     */
    public void publish(String version) throws Exception
    {
        require(com.delcyon.capo.security.Permission.RELEASES_PUBLISH, null);
        if (version == null || version.matches(NAME_PATTERN) == false)
        {
            throw new IllegalArgumentException("A release name is letters, digits, '.', '-' and '_': " + version);
        }
        if (listReleases().contains(version))
        {
            throw new IllegalArgumentException("There's already a release " + version);
        }
        File libDirectory = buildLibDirectory();
        File[] jars = libDirectory.listFiles((directory, name) -> name.endsWith(".jar"));
        if (jars == null || jars.length == 0)
        {
            throw new IllegalStateException("No jars in " + libDirectory);
        }
        Arrays.sort(jars);
        ResourceDescriptor lib = node(RELEASES + "/" + version + "/lib");
        Document manifest = CapoApplication.getDocumentBuilder().newDocument();
        Element releaseElement = manifest.createElement("release");
        releaseElement.setAttribute("version", version);
        releaseElement.setAttribute("published", System.currentTimeMillis() + "");
        releaseElement.setAttribute("capoVersion", CapoApplication.getApplication().getVersion());
        releaseElement.setAttribute("from", libDirectory.getAbsolutePath());
        manifest.appendChild(releaseElement);
        for (File jar : jars)
        {
            byte[] content = Files.readAllBytes(jar.toPath());
            ResourceDescriptor stored = child(lib, jar.getName());
            stored.writeBlock(null, content);
            Element fileElement = manifest.createElement("file");
            fileElement.setAttribute("name", jar.getName());
            fileElement.setAttribute("size", content.length + "");
            fileElement.setAttribute("md5", md5(content));
            releaseElement.appendChild(fileElement);
        }
        writeDocument(RELEASES + "/" + version + "/" + MANIFEST, manifest);
        CapoApplication.logger.log(Level.INFO, "Published release " + version + ": " + jars.length + " jars from " + libDirectory);
        //while it's being worked on, the newest release is the one new and unpinned clients get
        if (isNewestTheDefault())
        {
            setAssignments(version, getTagReleases());
            CapoApplication.logger.log(Level.INFO, "Release " + version + " is the default release now (each new release becomes it)");
        }
    }

    /** whether publishing a release makes it the default (true unless turned off) */
    public boolean isNewestTheDefault() throws Exception
    {
        Document assignments = readDocument(RELEASES + "/" + ASSIGNMENTS);
        return assignments == null || assignments.getDocumentElement().getAttribute("newestIsDefault").equals("false") == false;
    }

    /** turns on or off publishing making a release the default */
    public void setNewestTheDefault(boolean newestIsDefault) throws Exception
    {
        require(com.delcyon.capo.security.Permission.RELEASES_ASSIGN, null);
        Document document = readDocument(RELEASES + "/" + ASSIGNMENTS);
        if (document == null)
        {
            setAssignments("", Map.of());
            document = readDocument(RELEASES + "/" + ASSIGNMENTS);
        }
        document.getDocumentElement().setAttribute("newestIsDefault", newestIsDefault + "");
        writeDocument(RELEASES + "/" + ASSIGNMENTS, document);
    }

    /** the jars a release is made from: this server's lib directory, next to (or holding) its capo jar */
    private File buildLibDirectory() throws Exception
    {
        List<File> candidates = new ArrayList<File>();
        File codeSource = new File(CapoApplication.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        File directory = codeSource.isFile() ? codeSource.getParentFile() : codeSource;
        if (directory.getName().equals("lib"))
        {
            candidates.add(directory);
        }
        candidates.add(new File(directory, "lib"));
        candidates.add(new File(new URI(CapoApplication.getDataManager().getResourceDirectory(PREFERENCE.CAPO_DIR.toString()).getResourceURI().getBaseURI()).getPath(), "lib"));
        for (File candidate : candidates)
        {
            File[] jars = candidate.listFiles((parent, name) -> name.endsWith(".jar"));
            if (jars != null && jars.length > 0 && new File(candidate, "capo.jar").isFile())
            {
                return candidate;
            }
        }
        throw new IllegalStateException("Couldn't find this server's lib directory with capo.jar in it; looked in " + candidates);
    }

    /** the published releases, by name */
    public List<String> listReleases() throws Exception
    {
        List<String> releases = new ArrayList<String>();
        for (ContentMetaData child : node(RELEASES).getResourceMetaData(null).getContainedResources())
        {
            String name = lastSegment(child.getResourceURI().getResourceURIString());
            if (exists(RELEASES + "/" + name + "/" + MANIFEST))
            {
                releases.add(name);
            }
        }
        Collections.sort(releases);
        return releases;
    }

    /** a release's manifest: &lt;release version published capoVersion&gt;&lt;file name size md5/&gt;...&lt;/release&gt; */
    public Element getManifest(String version) throws Exception
    {
        Document document = readDocument(RELEASES + "/" + version + "/" + MANIFEST);
        if (document == null)
        {
            throw new IllegalArgumentException("There's no release " + version);
        }
        return document.getDocumentElement();
    }

    /** one of a release's jars, by its name in the manifest */
    public byte[] readFile(String version, String name) throws Exception
    {
        if (version == null || version.matches(NAME_PATTERN) == false || name == null || name.matches(NAME_PATTERN) == false || getFiles(version).containsKey(name) == false)
        {
            throw new IllegalArgumentException("Release " + version + " has no file " + name);
        }
        ResourceDescriptor file = CapoApplication.getDataManager().getResourceDescriptor(null, RELEASES + "/" + version + "/lib/" + name);
        byte[] content = file.readBlock(null);
        file.close(null);
        return content;
    }

    /** file name -> MD5, from a release's manifest */
    public Map<String, String> getFiles(String version) throws Exception
    {
        Map<String, String> files = new LinkedHashMap<String, String>();
        NodeList fileElements = getManifest(version).getElementsByTagName("file");
        for (int index = 0; index < fileElements.getLength(); index++)
        {
            Element file = (Element) fileElements.item(index);
            files.put(file.getAttribute("name"), file.getAttribute("md5"));
        }
        return files;
    }

    // ===================================== assignments =====================================

    public String getDefaultRelease() throws Exception
    {
        Document assignments = readDocument(RELEASES + "/" + ASSIGNMENTS);
        return assignments == null ? "" : assignments.getDocumentElement().getAttribute("default");
    }

    /** tag -> release */
    public Map<String, String> getTagReleases() throws Exception
    {
        Map<String, String> tagReleases = new TreeMap<String, String>();
        Document assignments = readDocument(RELEASES + "/" + ASSIGNMENTS);
        if (assignments != null)
        {
            NodeList tagElements = assignments.getDocumentElement().getElementsByTagName("tag");
            for (int index = 0; index < tagElements.getLength(); index++)
            {
                Element tag = (Element) tagElements.item(index);
                tagReleases.put(tag.getAttribute("name"), tag.getAttribute("release"));
            }
        }
        return tagReleases;
    }

    /** the default release ("" for none) and tag -> release; releases that don't exist are refused */
    public void setAssignments(String defaultRelease, Map<String, String> tagReleases) throws Exception
    {
        require(com.delcyon.capo.security.Permission.RELEASES_ASSIGN, null);
        List<String> releases = listReleases();
        if (defaultRelease != null && defaultRelease.isEmpty() == false && releases.contains(defaultRelease) == false)
        {
            throw new IllegalArgumentException("There's no release " + defaultRelease);
        }
        boolean newestIsDefault = isNewestTheDefault();
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element assignments = document.createElement("assignments");
        assignments.setAttribute("default", defaultRelease == null ? "" : defaultRelease);
        assignments.setAttribute("newestIsDefault", newestIsDefault + "");
        document.appendChild(assignments);
        for (Map.Entry<String, String> tagRelease : new TreeMap<String, String>(tagReleases).entrySet())
        {
            if (tagRelease.getKey().matches(NAME_PATTERN) == false)
            {
                throw new IllegalArgumentException("A tag is letters, digits, '.', '-' and '_': " + tagRelease.getKey());
            }
            if (releases.contains(tagRelease.getValue()) == false)
            {
                throw new IllegalArgumentException("There's no release " + tagRelease.getValue());
            }
            Element tag = document.createElement("tag");
            tag.setAttribute("name", tagRelease.getKey());
            tag.setAttribute("release", tagRelease.getValue());
            assignments.appendChild(tag);
        }
        writeDocument(RELEASES + "/" + ASSIGNMENTS, document);
    }

    // ===================================== clients =====================================

    /** the clients the server knows, by id */
    public List<String> listClients() throws Exception
    {
        List<String> clients = new ArrayList<String>();
        for (ContentMetaData child : node("repo:/clients").getResourceMetaData(null).getContainedResources())
        {
            String name = lastSegment(child.getResourceURI().getResourceURIString());
            if (name.startsWith("by-") == false)
            {
                clients.add(name);
            }
        }
        Collections.sort(clients);
        return clients;
    }

    /** a client's tags: the ones it's given, and the one from its OS (el9, el10...) */
    public List<String> getTags(String clientID) throws Exception
    {
        List<String> tags = getGivenTags(clientID);
        for (String tag : getOSTags(clientID))
        {
            if (tags.contains(tag) == false)
            {
                tags.add(tag);
            }
        }
        return tags;
    }

    /** the tags someone gave the client (its Release tab) */
    public List<String> getGivenTags(String clientID) throws Exception
    {
        return tagList(clientID, "tags");
    }

    /** the tags the client has from its OS, as it last said at check-in - kept apart, so editing the given ones leaves them */
    public List<String> getOSTags(String clientID) throws Exception
    {
        return tagList(clientID, "osTags");
    }

    private List<String> tagList(String clientID, String attribute) throws Exception
    {
        Document settings = readDocument(clientNode(clientID) + "/" + CLIENT_RELEASE);
        List<String> tags = new ArrayList<String>();
        if (settings != null)
        {
            for (String tag : settings.getDocumentElement().getAttribute(attribute).split(","))
            {
                if (tag.trim().isEmpty() == false)
                {
                    tags.add(tag.trim());
                }
            }
        }
        return tags;
    }

    /**
     * The tag for an OS, from /etc/os-release's ID, ID_LIKE and VERSION_ID: el + the major version for Red Hat and its
     * rebuilds (rhel, centos, rocky, almalinux, ol, scientific... - el6, el9, el10), otherwise the ID and the major version (fedora43,
     * ubuntu24, debian12); "" when there's no ID.
     */
    public String osTag(String id, String idLike, String versionID)
    {
        String cleanID = id == null ? "" : id.trim().toLowerCase();
        if (cleanID.isEmpty())
        {
            return "";
        }
        String major = versionID == null ? "" : versionID.trim().replaceAll("[^0-9.].*$", "");
        major = major.contains(".") ? major.substring(0, major.indexOf('.')) : major;
        List<String> like = Arrays.asList((idLike == null ? "" : idLike.toLowerCase()).trim().split("\\s+"));
        boolean redHat = List.of("rhel", "centos", "rocky", "almalinux", "ol", "eurolinux", "circle", "navy", "scientific").contains(cleanID) || like.contains("rhel") || like.contains("centos");
        String tag = (redHat ? "el" : cleanID) + major;
        tag = tag.replaceAll("[^A-Za-z0-9._-]", "_");
        return tag.matches(NAME_PATTERN) ? tag : "";
    }

    /** the OS tags last recorded, by client: saves reading the repository at every check-in */
    private final java.util.concurrent.ConcurrentHashMap<String, String> recordedOSTags = new java.util.concurrent.ConcurrentHashMap<String, String>();

    /** what the client said of its OS at check-in: its OS tag, written when it's changed */
    public synchronized void recordOS(String clientID, String id, String idLike, String versionID) throws Exception
    {
        //its identity (and hostname) may have just been written
        hostnames.remove(clientID);
        sharingHostnamesAt = 0L;
        String tag = osTag(id, idLike, versionID);
        if (tag.equals(recordedOSTags.get(clientID)))
        {
            return;
        }
        if (String.join(",", getOSTags(clientID)).equals(tag) == false)
        {
            writeClientRelease(clientID, getGivenTags(clientID), tag.isEmpty() ? List.of() : List.of(tag), getPinnedRelease(clientID));
            CapoApplication.logger.log(Level.INFO, clientID + "'s OS tag is now " + (tag.isEmpty() ? "none" : tag) + " (" + id + " " + versionID + ")");
        }
        recordedOSTags.put(clientID, tag);
    }

    /** "" when the client isn't pinned */
    public String getPinnedRelease(String clientID) throws Exception
    {
        Document settings = readDocument(clientNode(clientID) + "/" + CLIENT_RELEASE);
        return settings == null ? "" : settings.getDocumentElement().getAttribute("pinned");
    }

    /** a client's tags and pin ("" for none) */
    /**
     * Pinning a server's release takes Manage the capo client there; changing its tags is for admins, since tags decide
     * which roles reach it.
     */
    private void requireClientRelease(String clientID, List<String> tags, String pinnedRelease) throws Exception
    {
        require(com.delcyon.capo.security.Permission.CLIENT_RELEASE, clientID);
        TreeSet<String> given = new TreeSet<String>();
        tags.forEach(tag -> {
            if (tag.trim().isEmpty() == false)
            {
                given.add(tag.trim());
            }
        });
        if (given.equals(new TreeSet<String>(getTags(clientID))) == false)
        {
            requireAdmin("change " + clientID + "'s tags");
        }
    }

    public void setClientRelease(String clientID, List<String> tags, String pinnedRelease) throws Exception
    {
        requireClientRelease(clientID, tags, pinnedRelease);
        TreeSet<String> cleanTags = new TreeSet<String>();
        for (String tag : tags)
        {
            if (tag.trim().isEmpty() == false)
            {
                if (tag.trim().matches(NAME_PATTERN) == false)
                {
                    throw new IllegalArgumentException("A tag is letters, digits, '.', '-' and '_': " + tag.trim());
                }
                cleanTags.add(tag.trim());
            }
        }
        if (pinnedRelease != null && pinnedRelease.isEmpty() == false && listReleases().contains(pinnedRelease) == false)
        {
            throw new IllegalArgumentException("There's no release " + pinnedRelease);
        }
        writeClientRelease(clientID, new ArrayList<String>(cleanTags), getOSTags(clientID), pinnedRelease);
    }

    private void writeClientRelease(String clientID, List<String> givenTags, List<String> osTags, String pinnedRelease) throws Exception
    {
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element client = document.createElement("client");
        client.setAttribute("tags", String.join(",", givenTags));
        client.setAttribute("osTags", String.join(",", osTags));
        client.setAttribute("pinned", pinnedRelease == null ? "" : pinnedRelease);
        document.appendChild(client);
        writeDocument(clientNode(clientID) + "/" + CLIENT_RELEASE, document);
        writeTagNodes();
    }

    /** every tag any client has, and every tag with a release */
    public TreeSet<String> listTags() throws Exception
    {
        TreeSet<String> tags = new TreeSet<String>(getTagReleases().keySet());
        for (String clientID : listClients())
        {
            tags.addAll(getTags(clientID));
        }
        return tags;
    }

    /** which release a client should run, and why */
    public Resolution resolve(String clientID) throws Exception
    {
        return resolve(getTags(clientID), getPinnedRelease(clientID), getDefaultRelease(), getTagReleases());
    }

    /** the rule: a pin, else the release its tags are assigned (all the same one), else the default */
    public Resolution resolve(List<String> tags, String pinnedRelease, String defaultRelease, Map<String, String> tagReleases)
    {
        if (pinnedRelease != null && pinnedRelease.isEmpty() == false)
        {
            return new Resolution(pinnedRelease, "pinned", false);
        }
        Map<String, String> releaseByTag = new TreeMap<String, String>();
        for (String tag : tags)
        {
            if (tagReleases.containsKey(tag))
            {
                releaseByTag.put(tag, tagReleases.get(tag));
            }
        }
        if (new TreeSet<String>(releaseByTag.values()).size() > 1)
        {
            return new Resolution(null, "conflict: tags " + releaseByTag + " point at different releases", true);
        }
        if (releaseByTag.isEmpty() == false)
        {
            Map.Entry<String, String> first = releaseByTag.entrySet().iterator().next();
            return new Resolution(first.getValue(), "tag " + String.join(", ", releaseByTag.keySet()), false);
        }
        if (defaultRelease != null && defaultRelease.isEmpty() == false)
        {
            return new Resolution(defaultRelease, "default", false);
        }
        return new Resolution(null, "nothing assigned", false);
    }

    // ===================================== update results =====================================

    /** when each client last checked its release, when that's all that's new (the record isn't written again for it) */
    private final java.util.concurrent.ConcurrentHashMap<String, Long> lastChecked = new java.util.concurrent.ConcurrentHashMap<String, Long>();

    /**
     * what happened the last time a client checked its release - written when it's different from the last record, so
     * every check-in isn't a change to the repository (and to every page showing it); the time is kept either way
     */
    public void recordUpdate(String clientID, String running, String capoVersion, Resolution resolution, String result) throws Exception
    {
        lastChecked.put(clientID, System.currentTimeMillis());
        Element last = getLastUpdate(clientID);
        if (last != null && last.getAttribute("running").equals(running == null ? "" : running) && last.getAttribute("capoVersion").equals(capoVersion == null ? "" : capoVersion)
                && last.getAttribute("target").equals(resolution.release == null ? "" : resolution.release) && last.getAttribute("reason").equals(resolution.reason) && last.getAttribute("result").equals(result))
        {
            return;
        }
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element update = document.createElement("update");
        update.setAttribute("time", System.currentTimeMillis() + "");
        update.setAttribute("running", running == null ? "" : running);
        update.setAttribute("capoVersion", capoVersion == null ? "" : capoVersion);
        update.setAttribute("target", resolution.release == null ? "" : resolution.release);
        update.setAttribute("reason", resolution.reason);
        update.setAttribute("result", result);
        document.appendChild(update);
        writeDocument(clientNode(clientID) + "/" + CLIENT_UPDATE, document);
    }

    /** the client's last update record, or null if it hasn't had one */
    public Element getLastUpdate(String clientID) throws Exception
    {
        Document document = readDocument(clientNode(clientID) + "/" + CLIENT_UPDATE);
        if (document == null)
        {
            return null;
        }
        //checked since it was written, with the same result: then's the time
        Long checked = lastChecked.get(clientID);
        if (checked != null && checked > Long.parseLong("0" + document.getDocumentElement().getAttribute("time")))
        {
            document.getDocumentElement().setAttribute("time", checked + "");
        }
        return document.getDocumentElement();
    }

    /**
     * The release the client should run when it's running something else (as of its last check-in), or null when it's
     * on it, has nothing assigned, hasn't checked its release yet, or was given it and rolled it back.
     */
    public String behind(String clientID) throws Exception
    {
        Resolution resolution = resolve(clientID);
        Element update = getLastUpdate(clientID);
        if (resolution.release == null || update == null)
        {
            return null;
        }
        if (resolution.release.equals(update.getAttribute("running")))
        {
            return null;
        }
        //it was given that release and didn't take it (it stopped there and was rolled back): restarting won't change that
        if (resolution.release.equals(update.getAttribute("target")) && update.getAttribute("result").startsWith("not updated"))
        {
            return null;
        }
        return resolution.release;
    }

    /**
     * Updates a client to the release it should run, now rather than at its next check-in: restarts it, and a client
     * checks its release as it starts, so it switches (and restarts again) onto it. Returns the release it's moving to;
     * nothing is done if it's on it already.
     */
    public String updateNow(String clientID, OnDemandService onDemandService) throws Exception
    {
        require(com.delcyon.capo.security.Permission.CLIENT_RELEASE, clientID);
        String release = behind(clientID);
        if (release == null)
        {
            throw new IllegalStateException(clientID + " is already on the release it should run");
        }
        onDemandService.restart(clientID, 30000);
        CapoApplication.logger.log(java.util.logging.Level.INFO, "Updating " + clientID + " to release " + release + " now: restarted it");
        return release;
    }

    // ===================================== repository =====================================

    private String clientNode(String clientID)
    {
        if (clientID == null || clientID.matches(NAME_PATTERN) == false)
        {
            throw new IllegalArgumentException("Not a client id: " + clientID);
        }
        return "repo:/clients/" + clientID;
    }

    private String md5(byte[] content) throws Exception
    {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(content));
    }
}
