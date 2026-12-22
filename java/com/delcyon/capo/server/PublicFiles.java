package com.delcyon.capo.server;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.Configuration.PREFERENCE;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.resourcemanager.types.ContentMetaData;
import com.delcyon.capo.security.Permission;
import com.delcyon.capo.security.Secured;

/**
 * The public files: the repository's public node (the tree's "public", the server's WEB_DIR), which anyone may download
 * at /public - over https, and over plain http for machines too old for current TLS. Packages new clients need (the
 * BellSoft Java rpm) are under packages/, and the install script is install-client.sh. Changed from the tree (upload,
 * new, delete), under Library > Public files.
 */
public class PublicFiles implements RepositoryDocuments, Secured
{
    /** the folder new clients' packages are in */
    public static final String PACKAGES = "packages";
    /** the install script, as it's shipped: written over on each start, so it's always this release's */
    public static final String INSTALL_SCRIPT = "install-client.sh";
    private static final String SCRIPT_RESOURCE = "install/install-client.sh";

    /** a file or folder in it */
    public static class Entry
    {
        public String name = "";
        /** its path under public, no leading / */
        public String path = "";
        public boolean folder;
        public long size;
        public long modified;
        public String md5 = "";
    }

    private final Map<String, String> sha256s = new java.util.concurrent.ConcurrentHashMap<String, String>();
    private final Map<String, Long> lengths = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private String root;

    /** repo:/public, or wherever WEB_DIR is */
    public synchronized String root() throws Exception
    {
        if (root == null)
        {
            root = CapoApplication.getDataManager().getResourceDirectory(PREFERENCE.WEB_DIR.toString()).getResourceURI().getResourceURIString().replaceFirst("/+$", "");
        }
        return root;
    }

    /** a path under public as a repository URI: refused if it tries to leave it */
    public String uri(String path) throws Exception
    {
        String clean = path == null ? "" : path.replaceFirst("^/+", "").replaceFirst("/+$", "");
        for (String part : clean.split("/"))
        {
            if (part.equals("..") || part.equals(".") || (clean.isEmpty() == false && part.isEmpty()))
            {
                throw new IllegalArgumentException("Not a public path: " + path);
            }
        }
        return clean.isEmpty() ? root() : root() + "/" + clean;
    }

    /** the resource at a path, or null if there's nothing there */
    public ResourceDescriptor find(String path) throws Exception
    {
        ResourceDescriptor resource = CapoApplication.getDataManager().getResourceDescriptor(null, uri(path));
        return resource.getResourceMetaData(null).exists() ? resource : null;
    }

    public boolean isFolder(ResourceDescriptor resource) throws Exception
    {
        //a folder is a node marked container (made as one, or given something in it); a file isn't
        return Boolean.TRUE.equals(resource.getResourceMetaData(null).isContainer());
    }

    /** what's in a folder: folders first, then files, each by name */
    public List<Entry> list(String path) throws Exception
    {
        List<Entry> entries = new ArrayList<Entry>();
        String base = path == null ? "" : path.replaceFirst("^/+", "").replaceFirst("/+$", "");
        for (String name : childNames(uri(base)))
        {
            if (name.startsWith(".") || name.contains(":"))
            {
                continue;
            }
            String childPath = base.isEmpty() ? name : base + "/" + name;
            ResourceDescriptor child = find(childPath);
            if (child == null)
            {
                continue;
            }
            Entry entry = new Entry();
            entry.name = name;
            entry.path = childPath;
            entry.folder = isFolder(child);
            if (entry.folder == false)
            {
                ContentMetaData metaData = child.getResourceMetaData(null);
                entry.size = number(() -> metaData.getLength());
                entry.modified = number(() -> metaData.getLastModified());
                try
                {
                    entry.md5 = metaData.getMD5() == null ? "" : metaData.getMD5();
                }
                catch (Exception none)
                {
                    entry.md5 = "";
                }
                if (entry.size == 0)
                {
                    entry.size = lengths.computeIfAbsent(childPath + ":" + entry.md5, key -> length(childPath));
                }
            }
            entries.add(entry);
        }
        entries.sort((one, other) -> one.folder != other.folder ? (one.folder ? -1 : 1) : one.name.compareTo(other.name));
        return entries;
    }

    /** a size or time from the repository's metadata: 0 if it hasn't one (it's kept as text, and may not be there) */
    private long number(java.util.concurrent.Callable<Long> value)
    {
        try
        {
            Long number = value.call();
            return number == null ? 0 : number;
        }
        catch (Exception none)
        {
            return 0;
        }
    }

    /** a file's length, counted (once per version: see lengths), when the metadata hasn't it */
    private long length(String path)
    {
        long length = 0;
        try (InputStream input = open(path))
        {
            byte[] buffer = new byte[1 << 16];
            int count;
            while (input != null && (count = input.read(buffer)) >= 0)
            {
                length += count;
            }
        }
        catch (Exception unreadable)
        {
            return 0;
        }
        return length;
    }

    /** a file's content, streamed: closed by the caller */
    public InputStream open(String path) throws Exception
    {
        ResourceDescriptor resource = find(path);
        if (resource == null || isFolder(resource))
        {
            return null;
        }
        return resource.getInputStream(null);
    }

    /** a file's SHA-256, worked out once per version of it (some are big) */
    public String sha256(Entry entry) throws Exception
    {
        String key = entry.path + ":" + entry.size + ":" + entry.modified + ":" + entry.md5;
        String known = sha256s.get(key);
        if (known == null)
        {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            try (InputStream input = open(entry.path))
            {
                byte[] buffer = new byte[1 << 16];
                int count;
                while (input != null && (count = input.read(buffer)) >= 0)
                {
                    digest.update(buffer, 0, count);
                }
            }
            known = java.util.HexFormat.of().formatHex(digest.digest());
            sha256s.put(key, known);
        }
        return known;
    }

    /** a file's MD5, from the repository's own, or worked out */
    public String md5(Entry entry) throws Exception
    {
        if (entry.md5.isEmpty() == false)
        {
            return entry.md5;
        }
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("MD5");
        try (InputStream input = open(entry.path))
        {
            byte[] buffer = new byte[1 << 16];
            int count;
            while (input != null && (count = input.read(buffer)) >= 0)
            {
                digest.update(buffer, 0, count);
            }
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    /**
     * A script's values for where it was fetched from: the server's address, its web URL (http for a script fetched
     * over the plain http port, so an old machine never needs current TLS), the client port and the default release.
     */
    public String fill(String script, String scheme, String host, int port) throws Exception
    {
        String webURL = scheme + "://" + host + ((scheme.equals("https") && port == 443) || (scheme.equals("http") && port == 80) ? "" : ":" + port);
        return script.replace("@@SERVER@@", host)
                .replace("@@WEB_URL@@", webURL)
                .replace("@@PORT@@", CapoApplication.getConfiguration().getValue(PREFERENCE.PORT))
                .replace("@@RELEASE@@", ((CapoServer) CapoApplication.getApplication()).getReleaseService().getDefaultRelease());
    }

    /** writes a file (made with its folders if they aren't there): Library > Public files */
    public void save(String path, InputStream content) throws Exception
    {
        require(Permission.LIBRARY_PUBLIC, null);
        String target = uri(path);
        if (target.equals(root()))
        {
            throw new IllegalArgumentException("A file needs a name");
        }
        String parent = target.substring(0, target.lastIndexOf('/'));
        ResourceDescriptor file = child(node(parent), lastSegment(target));
        try (OutputStream output = file.getOutputStream(null))
        {
            content.transferTo(output);
        }
        file.close(null);
    }

    /** a new folder (and any above it that aren't there): Library > Public files */
    public void makeFolder(String path) throws Exception
    {
        require(Permission.LIBRARY_PUBLIC, null);
        String target = uri(path);
        if (target.equals(root()) || lastSegment(target).matches("[A-Za-z0-9._+@-]+") == false)
        {
            throw new IllegalArgumentException("A folder's name is letters, digits, . _ + @ and -");
        }
        ResourceDescriptor folder = node(target);
        folder.getResourceMetaData(null).setValue(ContentMetaData.Attributes.container.toString(), true + "");
        //saved, so /public (another session) sees it as a folder too
        folder.performAction(null, ResourceDescriptor.Action.COMMIT);
    }

    /** removes a file, or a folder and all that's in it: Library > Public files */
    public void delete(String path) throws Exception
    {
        require(Permission.LIBRARY_PUBLIC, null);
        if (uri(path).equals(root()))
        {
            throw new IllegalArgumentException("The public folder itself stays");
        }
        ResourceDescriptor resource = find(path);
        if (resource != null)
        {
            resource.performAction(null, ResourceDescriptor.Action.DELETE);
        }
    }

    /**
     * On start: the install script as this release ships it, and the packages from the server's old packages/
     * directory that aren't in public/packages yet (they're copied: the directory is left as it was).
     */
    public void start() throws Exception
    {
        node(root());
        try (InputStream script = getClass().getClassLoader().getResourceAsStream(SCRIPT_RESOURCE))
        {
            if (script != null)
            {
                byte[] shipped = script.readAllBytes();
                byte[] there = readBytes(uri(INSTALL_SCRIPT));
                if (there == null || java.util.Arrays.equals(there, shipped) == false)
                {
                    writeBytes(uri(INSTALL_SCRIPT), shipped);
                }
            }
        }
        File directory = new File(new java.net.URI(CapoApplication.getDataManager().getResourceDirectory(PREFERENCE.CAPO_DIR.toString()).getResourceURI().getBaseURI()).getPath(), PACKAGES);
        File[] files = directory.listFiles(File::isFile);
        if (files != null)
        {
            for (File file : files)
            {
                if (file.getName().startsWith(".") == false && find(PACKAGES + "/" + file.getName()) == null)
                {
                    CapoApplication.logger.log(Level.INFO, "Copying " + file + " into the public files, " + PACKAGES + "/" + file.getName());
                    try (InputStream input = java.nio.file.Files.newInputStream(file.toPath()))
                    {
                        asServer(() -> {
                            save(PACKAGES + "/" + file.getName(), input);
                            return null;
                        });
                    }
                }
            }
        }
    }
}
