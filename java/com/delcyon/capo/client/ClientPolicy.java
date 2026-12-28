package com.delcyon.capo.client;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.logging.Level;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.Configuration.PREFERENCE;

/**
 * What a capo client lets its server do, read from config/policy.xml (written from defaults/client_policy.xml the
 * first time). The client checks it wherever a server request lands - remote file operations and client-side controls
 * - so the server can't get past it by how it asks. Paths are checked by their real path, symlinks followed.
 */
public class ClientPolicy
{
    public static final String POLICY_FILE_NAME = "policy.xml";
    private static final String DEFAULT_POLICY_NAME = "client_policy.xml";
    private static final String CAPO_DIR_TOKEN = "${capo.dir}";

    /** the switches in policy.xml, each an element with an enabled attribute */
    public enum Permission
    {
        commands, tasks, selfUpdate, otherResources, environment, onDemand, packages, reboot, services, selinux
    }

    //each list is replaced whole when the policy's read again, never changed in place, so a check never sees half of one
    private volatile List<PathRule> neverRead = List.of();
    private volatile List<PathRule> allowWrite = List.of();
    /** exceptions to neverRead: a database's config and logs inside its never-read data directory, say */
    private volatile List<PathRule> allowRead = List.of();
    private final EnumMap<Permission, Boolean> permissions = new EnumMap<Permission, Boolean>(Permission.class);
    /** which tasks the server may run here, by name: &lt;tasks default="allow|deny"&gt; with allow and deny rules */
    private volatile boolean tasksByDefault = true;
    /** what in the file says tasks aren't allowed by default, for saying why one's refused */
    private volatile String tasksDefaultSaying = "<tasks default=\"deny\">";
    /** &lt;tasks readOnly="allow|deny" functional="allow|deny"&gt;: the two kinds of task, both allowed by default */
    private volatile boolean readOnlyAllowed = true;
    private volatile boolean functionalAllowed = true;
    private volatile List<TaskRule> taskRules = List.of();
    private final File policyFile;
    private String capoDir;
    /** its own parser: a policy is read before (and without) the rest of the client */
    private final javax.xml.parsers.DocumentBuilderFactory documentBuilderFactory = javax.xml.parsers.DocumentBuilderFactory.newDefaultInstance();
    {
        documentBuilderFactory.setNamespaceAware(true);
    }
    /** when the file was read: a change to it (an edit, capo-client policy update) is read again, no restart needed */
    private long loadedModified;

    /**
     * Loads the policy from the client's config directory, writing the default one there first if there isn't one.
     */
    public ClientPolicy() throws Exception
    {
        File configDir = directory(PREFERENCE.CONFIG_DIR);
        File capoDir = directory(PREFERENCE.CAPO_DIR);
        policyFile = new File(configDir, POLICY_FILE_NAME);
        if (policyFile.exists() == false)
        {
            try (InputStream defaultPolicy = ClassLoader.getSystemResourceAsStream("defaults/" + DEFAULT_POLICY_NAME))
            {
                Files.copy(defaultPolicy, policyFile.toPath());
            }
            log(Level.INFO, "Wrote the default client policy to " + policyFile);
        }
        this.capoDir = capoDir.getCanonicalPath();
        reload();
    }

    /** reads the file again when it's changed since it was read; a file that doesn't parse leaves the policy as it was */
    private synchronized void freshen()
    {
        if (policyFile != null && policyFile.lastModified() != loadedModified)
        {
            try
            {
                reload();
            }
            catch (Exception exception)
            {
                loadedModified = policyFile.lastModified();
                log(Level.WARNING, "Couldn't read the changed client policy " + policyFile + " - still using the one read before", exception);
            }
        }
    }

    private void reload() throws Exception
    {
        long modified = policyFile.lastModified();
        Document policyDocument = documentBuilderFactory.newDocumentBuilder().parse(policyFile);
        load(policyDocument, capoDir);
        loadedModified = modified;
        log(Level.INFO, "Client policy " + policyFile + ": " + neverRead.size() + " never-read paths, " + allowWrite.size() + " writable paths, tasks " + describeTasks() + ", " + permissions);
    }

    /** the policy in this file (read again when it changes), with this capo directory */
    public ClientPolicy(File policyFile, String capoDir) throws Exception
    {
        this.policyFile = policyFile;
        this.capoDir = capoDir;
        reload();
    }

    /** a policy from a document, for tests */
    public ClientPolicy(Document policyDocument, String capoDir)
    {
        policyFile = null;
        load(policyDocument, capoDir);
    }

    private void load(Document policyDocument, String capoDir)
    {
        this.capoDir = capoDir;
        List<PathRule> neverRead = new ArrayList<PathRule>();
        List<PathRule> allowRead = new ArrayList<PathRule>();
        List<PathRule> allowWrite = new ArrayList<PathRule>();
        List<TaskRule> taskRules = new ArrayList<TaskRule>();
        Element root = policyDocument.getDocumentElement();
        NodeList neverReadElements = root.getElementsByTagName("neverRead");
        for (int index = 0; index < neverReadElements.getLength(); index++)
        {
            neverRead.add(new PathRule(((Element) neverReadElements.item(index)).getAttribute("path"), capoDir));
        }
        NodeList allowReadElements = root.getElementsByTagName("allowRead");
        for (int index = 0; index < allowReadElements.getLength(); index++)
        {
            allowRead.add(new PathRule(((Element) allowReadElements.item(index)).getAttribute("path"), capoDir));
        }
        NodeList allowWriteElements = root.getElementsByTagName("allowWrite");
        for (int index = 0; index < allowWriteElements.getLength(); index++)
        {
            allowWrite.add(new PathRule(((Element) allowWriteElements.item(index)).getAttribute("path"), capoDir));
        }
        for (Permission permission : Permission.values())
        {
            NodeList elements = root.getElementsByTagName(permission.toString());
            //anything not in the file is off, except staying available (the point of a client), package changes, reboots, services and SELinux
            boolean enabled = permission == Permission.onDemand || permission == Permission.packages || permission == Permission.reboot || permission == Permission.services || permission == Permission.selinux;
            if (elements.getLength() > 0)
            {
                enabled = Boolean.parseBoolean(((Element) elements.item(0)).getAttribute("enabled"));
            }
            permissions.put(permission, enabled);
        }
        //tasks: allowed unless the policy says otherwise; an old policy's <tasks enabled="false"/> is every task denied
        boolean tasksByDefault = true;
        boolean readOnlyAllowed = true;
        boolean functionalAllowed = true;
        String tasksDefaultSaying = "<tasks default=\"deny\">";
        NodeList tasksElements = root.getElementsByTagName("tasks");
        if (tasksElements.getLength() > 0)
        {
            Element tasks = (Element) tasksElements.item(0);
            if (tasks.hasAttribute("default"))
            {
                tasksByDefault = tasks.getAttribute("default").equals("deny") == false;
            }
            else if (tasks.hasAttribute("enabled"))
            {
                tasksByDefault = Boolean.parseBoolean(tasks.getAttribute("enabled"));
                tasksDefaultSaying = "<tasks enabled=\"" + tasks.getAttribute("enabled") + "\"/>";
            }
            readOnlyAllowed = tasks.getAttribute("readOnly").equals("deny") == false;
            functionalAllowed = tasks.getAttribute("functional").equals("deny") == false;
            for (org.w3c.dom.Node node = tasks.getFirstChild(); node != null; node = node.getNextSibling())
            {
                if (node instanceof Element rule && (rule.getLocalName() == null ? rule.getNodeName() : rule.getLocalName()).matches("allow|deny"))
                {
                    taskRules.add(new TaskRule((rule.getLocalName() == null ? rule.getNodeName() : rule.getLocalName()).equals("allow"), rule.getAttribute("name"), rule.getAttribute("match")));
                }
            }
        }
        permissions.put(Permission.tasks, tasksByDefault || taskRules.stream().anyMatch(rule -> rule.allow));
        this.neverRead = List.copyOf(neverRead);
        this.allowRead = List.copyOf(allowRead);
        this.allowWrite = List.copyOf(allowWrite);
        this.taskRules = List.copyOf(taskRules);
        this.tasksByDefault = tasksByDefault;
        this.tasksDefaultSaying = tasksDefaultSaying;
        this.readOnlyAllowed = readOnlyAllowed;
        this.functionalAllowed = functionalAllowed;
    }

    /**
     * Whether the server may run the task with this name here: a deny rule naming it (exactly, or by its regular
     * expression) says no, whatever else does; then an allow rule says yes; otherwise the policy's default (allow).
     */
    public boolean isTaskAllowed(String name)
    {
        return taskRefusal(name) == null;
    }

    /** why the task with this name may not run here, or null when it may (its kind not known: taken as functional) */
    public String taskRefusal(String name)
    {
        return taskRefusal(name, "");
    }

    /**
     * Why the task may not run here, or null when it may. Its kind - read-only (it only looks) or functional (it
     * changes things; a task whose kind isn't said is taken as one) - is allowed or denied by &lt;tasks readOnly
     * functional&gt; (both allowed when left out). A deny rule naming the task says no, whatever else does; then an
     * allow rule says yes, whatever its kind; then its kind; then the policy's default.
     */
    public synchronized String taskRefusal(String name, String kind)
    {
        freshen();
        boolean readOnly = "read-only".equals(kind);
        for (TaskRule rule : taskRules)
        {
            if (rule.allow == false && rule.matches(name))
            {
                return "this client's policy denies the task " + name + " (" + rule + " in " + policyFile + ")";
            }
        }
        for (TaskRule rule : taskRules)
        {
            if (rule.allow && rule.matches(name))
            {
                return null;
            }
        }
        if (readOnly ? readOnlyAllowed == false : functionalAllowed == false)
        {
            return "this client's policy doesn't allow " + (readOnly ? "read-only" : "functional") + " tasks (<tasks " + (readOnly ? "readOnly" : "functional") + "=\"deny\"> in " + policyFile + "), and no <allow> names " + name + (readOnly || kind.equals("functional") ? "" : " - a task that doesn't say it's read-only is taken as functional");
        }
        return tasksByDefault ? null : "this client's policy doesn't allow the task " + name + " (" + tasksDefaultSaying + " in " + policyFile + ", and no <allow> names it)";
    }

    /** "all", "all but 2", "only 3" */
    public synchronized String describeTasks()
    {
        long allows = taskRules.stream().filter(rule -> rule.allow).count();
        long denies = taskRules.size() - allows;
        String kinds = readOnlyAllowed && functionalAllowed ? "" : readOnlyAllowed ? "read-only only, " : functionalAllowed ? "functional only, " : "neither read-only nor functional, ";
        return kinds + (tasksByDefault ? (denies == 0 ? "all allowed" : "all allowed but " + denies + " denied") : (allows == 0 ? "none allowed" : "only " + allows + " allowed"));
    }

    /** an allow or deny rule for tasks: an exact name, or a regular expression the whole name matches */
    private class TaskRule
    {
        final boolean allow;
        final String name;
        final java.util.regex.Pattern match;

        TaskRule(boolean allow, String name, String match)
        {
            this.allow = allow;
            this.name = name == null ? "" : name;
            java.util.regex.Pattern pattern = null;
            if (match != null && match.isEmpty() == false)
            {
                try
                {
                    pattern = java.util.regex.Pattern.compile(match);
                }
                catch (java.util.regex.PatternSyntaxException exception)
                {
                    //a rule that can't match: an allow that allows nothing; a deny that can't be read denies everything, to be safe
                    log(Level.WARNING, "The client policy's task rule match=\"" + match + "\" isn't a regular expression: " + exception.getMessage());
                    pattern = allow ? java.util.regex.Pattern.compile("(?!)") : java.util.regex.Pattern.compile(".*");
                }
            }
            this.match = pattern;
        }

        boolean matches(String taskName)
        {
            return (name.isEmpty() == false && name.equals(taskName)) || (match != null && match.matcher(taskName).matches());
        }

        @Override
        public String toString()
        {
            return "<" + (allow ? "allow" : "deny") + (name.isEmpty() ? "" : " name=\"" + name + "\"") + (match == null ? "" : " match=\"" + match.pattern() + "\"") + "/>";
        }
    }

    /** capo's log, or this class's own where there isn't one (in tests) */
    private void log(Level level, String message, Throwable... thrown)
    {
        java.util.logging.Logger logger = CapoApplication.logger != null ? CapoApplication.logger : java.util.logging.Logger.getLogger(ClientPolicy.class.getName());
        logger.log(level, message, thrown.length == 0 ? null : thrown[0]);
    }

    private File directory(PREFERENCE preference) throws Exception
    {
        return new File(new URI(CapoApplication.getDataManager().getResourceDirectory(preference.toString()).getResourceURI().getBaseURI()));
    }

    public synchronized boolean isAllowed(Permission permission)
    {
        freshen();
        return Boolean.TRUE.equals(permissions.get(permission));
    }

    /**
     * false for anything on the never-read list - the file itself, or anything inside a never-read directory - unless
     * an allowRead rule names it
     */
    public boolean canRead(File file)
    {
        freshen();
        Path path = realPath(file);
        for (PathRule rule : allowRead)
        {
            if (rule.matches(path))
            {
                return true;
            }
        }
        for (PathRule rule : neverRead)
        {
            if (rule.matches(path))
            {
                return false;
            }
        }
        return true;
    }

    /**
     * whether a directory can be listed: one it can read, or one on the way down to an allowRead path inside a
     * never-read directory (its names are listed; what it holds is still read only where allowed)
     */
    public boolean canList(File directory)
    {
        if (canRead(directory))
        {
            return true;
        }
        Path path = realPath(directory);
        for (PathRule rule : allowRead)
        {
            if (rule.isAbove(path))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * true only for a path on the writable list that isn't also never-read - or, when self-update is on, anything in
     * this client's own releases directory, where the server sends new releases
     */
    public boolean canWrite(File file)
    {
        if (canRead(file) == false)
        {
            return false;
        }
        Path path = realPath(file);
        if (isAllowed(Permission.selfUpdate) && path.startsWith(realPath(getReleasesDirectory())))
        {
            return true;
        }
        for (PathRule rule : allowWrite)
        {
            if (rule.matches(path))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The file's real path, symlinks followed, so a link can't lead around the list. A file that doesn't exist yet is
     * checked by its real parent.
     */
    public Path realPath(File file)
    {
        Path path = file.toPath().toAbsolutePath().normalize();
        try
        {
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS))
            {
                return path.toRealPath();
            }
            Path parent = path.getParent();
            if (parent != null && Files.exists(parent))
            {
                return parent.toRealPath().resolve(path.getFileName());
            }
        }
        catch (IOException ioException)
        {
            log(Level.FINE, "Couldn't resolve " + path + ": " + ioException);
        }
        return path;
    }

    /**
     * The file a file: URI names on this client: an absolute path as it is, a relative one (file:tasks/x) under the
     * capo directory, as the client's file resources resolve it.
     */
    public File fileFor(String fileURI)
    {
        String path = fileURI.replaceFirst("^file:(//)?", "");
        File file = new File(path);
        return file.isAbsolute() ? file : new File(capoDir, path);
    }

    /** where this client keeps its releases: ${capo.dir}/releases */
    public File getReleasesDirectory()
    {
        return new File(capoDir, ClientReleases.RELEASES_DIRECTORY);
    }

    /** where this client keeps its integrity scans: ${capo.dir}/integrity */
    public File getIntegrityDirectory()
    {
        return new File(capoDir, ClientIntegrity.INTEGRITY_DIRECTORY);
    }

    public File getPolicyFile()
    {
        return policyFile;
    }

    /** one glob from the policy; a pattern ending in /** also covers that directory itself */
    private static class PathRule
    {
        private final PathMatcher matcher;
        private final PathMatcher directoryMatcher;

        /** the glob, one entry per path segment, for isAbove */
        private final String[] segments;

        PathRule(String pattern, String capoDir)
        {
            String glob = pattern.replace(CAPO_DIR_TOKEN, capoDir);
            segments = glob.replaceAll("^/+", "").split("/+");
            matcher = FileSystems.getDefault().getPathMatcher("glob:" + glob);
            directoryMatcher = glob.endsWith("/**") ? FileSystems.getDefault().getPathMatcher("glob:" + glob.substring(0, glob.length() - 3)) : null;
        }

        boolean matches(Path path)
        {
            return matcher.matches(path) || (directoryMatcher != null && directoryMatcher.matches(path));
        }

        /** whether path is a directory above what this rule names: each of its names matches the rule's, in order */
        boolean isAbove(Path path)
        {
            int count = path.getNameCount();
            for (int index = 0; index < count; index++)
            {
                if (index >= segments.length)
                {
                    return false;
                }
                if (segments[index].contains("**"))
                {
                    return true;
                }
                if (FileSystems.getDefault().getPathMatcher("glob:" + segments[index]).matches(path.getName(index)) == false)
                {
                    return false;
                }
            }
            return count < segments.length;
        }
    }
}
