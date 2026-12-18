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
        commands, tasks, selfUpdate, otherResources, environment, onDemand, packages, reboot
    }

    private final List<PathRule> neverRead = new ArrayList<PathRule>();
    private final List<PathRule> allowWrite = new ArrayList<PathRule>();
    /** exceptions to neverRead: a database's config and logs inside its never-read data directory, say */
    private final List<PathRule> allowRead = new ArrayList<PathRule>();
    private final EnumMap<Permission, Boolean> permissions = new EnumMap<Permission, Boolean>(Permission.class);
    private final File policyFile;
    private String capoDir;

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
            CapoApplication.logger.log(Level.INFO, "Wrote the default client policy to " + policyFile);
        }
        Document policyDocument = CapoApplication.getDocumentBuilder().parse(policyFile);
        load(policyDocument, capoDir.getCanonicalPath());
        CapoApplication.logger.log(Level.INFO, "Client policy " + policyFile + ": " + neverRead.size() + " never-read paths, " + allowWrite.size() + " writable paths, " + permissions);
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
            //anything not in the file is off, except staying available (the point of a client) and package changes
            boolean enabled = permission == Permission.onDemand || permission == Permission.packages || permission == Permission.reboot;
            if (elements.getLength() > 0)
            {
                enabled = Boolean.parseBoolean(((Element) elements.item(0)).getAttribute("enabled"));
            }
            permissions.put(permission, enabled);
        }
    }

    private File directory(PREFERENCE preference) throws Exception
    {
        return new File(new URI(CapoApplication.getDataManager().getResourceDirectory(preference.toString()).getResourceURI().getBaseURI()));
    }

    public boolean isAllowed(Permission permission)
    {
        return Boolean.TRUE.equals(permissions.get(permission));
    }

    /**
     * false for anything on the never-read list - the file itself, or anything inside a never-read directory - unless
     * an allowRead rule names it
     */
    public boolean canRead(File file)
    {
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
            CapoApplication.logger.log(Level.FINE, "Couldn't resolve " + path + ": " + ioException);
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
