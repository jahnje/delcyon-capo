package com.delcyon.capo.tasks;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.regex.Pattern;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Files a task keeps on the server for a client - its AIDE database, say - so a copy the client can't change is here
 * to put back and to check the client's against. A task's &lt;store path&gt; reads the file from the client when its
 * steps have all ended as they should; &lt;restore path&gt; puts the stored copy back before its first step. Each
 * client's are under repo:/clients/&lt;id&gt;/stored, by their path, as versions (the ones before are kept), with a
 * note of each one's digest, size and when it was stored.
 */
public class StoredFiles implements RepositoryDocuments
{
    /** the largest file stored (bytes): an AIDE database of a big machine */
    public static final long MAXIMUM_BYTES = 128L * 1024 * 1024;
    private static final long TIMEOUT_MILLIS = 10 * 60 * 1000;
    private static final Pattern CLIENT = Pattern.compile("[A-Za-z0-9._-]+");
    private static final Pattern PATH = Pattern.compile("(/[A-Za-z0-9._+@-]+)+");

    private final OnDemandService onDemandService;

    public StoredFiles(OnDemandService onDemandService)
    {
        this.onDemandService = onDemandService;
    }

    /** what's stored for a path: its digest (sha256), size, and when */
    public static class Stored
    {
        public String path = "";
        public String sha256 = "";
        public long size;
        public long time;
        public String from = "";
    }

    String uri(String clientID, String path)
    {
        if (CLIENT.matcher(clientID).matches() == false)
        {
            throw new IllegalArgumentException("no client " + clientID);
        }
        if (PATH.matcher(path).matches() == false || ("/" + path + "/").contains("/../") || ("/" + path + "/").contains("/./"))
        {
            throw new IllegalArgumentException("can't store " + path + ": a full path of letters, digits and . _ + @ -");
        }
        return "repo:/clients/" + clientID + "/stored" + path;
    }

    private String noteURI(String clientID, String path)
    {
        return uri(clientID, path) + ".stored.xml";
    }

    public String sha256(byte[] content) throws Exception
    {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    /** what's stored for path, or null if nothing is */
    public Stored stored(String clientID, String path) throws Exception
    {
        if (exists(noteURI(clientID, path)) == false)
        {
            return null;
        }
        Element root = readDocument(noteURI(clientID, path)).getDocumentElement();
        Stored stored = new Stored();
        stored.path = path;
        stored.sha256 = root.getAttribute("sha256");
        stored.size = Long.parseLong(root.getAttribute("size"));
        stored.time = Long.parseLong(root.getAttribute("time"));
        stored.from = root.getAttribute("from");
        return stored;
    }

    /** the stored copy's content, or null */
    public byte[] content(String clientID, String path) throws Exception
    {
        return stored(clientID, path) == null ? null : readBytes(uri(clientID, path));
    }

    /** reads path from the client and keeps it here as a new version; from says what stored it (a task run) */
    public Stored store(String clientID, String path, String from) throws Exception
    {
        byte[] content = onDemandService.read(clientID, path, MAXIMUM_BYTES, TIMEOUT_MILLIS);
        writeVersioned(uri(clientID, path), content);
        Stored stored = new Stored();
        stored.path = path;
        stored.sha256 = sha256(content);
        stored.size = content.length;
        stored.time = System.currentTimeMillis();
        stored.from = from == null ? "" : from;
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element root = document.createElement("stored");
        root.setAttribute("path", path);
        root.setAttribute("sha256", stored.sha256);
        root.setAttribute("size", stored.size + "");
        root.setAttribute("time", stored.time + "");
        root.setAttribute("from", stored.from);
        document.appendChild(root);
        writeDocument(noteURI(clientID, path), document);
        return stored;
    }

    /** the client's copy of path now: its sha256, or null when it has none */
    public String clientSha256(String clientID, String path) throws Exception
    {
        try
        {
            return sha256(onDemandService.read(clientID, path, MAXIMUM_BYTES, TIMEOUT_MILLIS));
        }
        catch (IllegalArgumentException missing)
        {
            if (String.valueOf(missing.getMessage()).matches("(?is).*(no such|doesn't exist|does not exist|not found|isn't there).*"))
            {
                return null;
            }
            throw missing;
        }
    }

    /** puts the stored copy of path back on the client (owner root, mode 0600 if it has to be made) */
    public Stored restore(String clientID, String path) throws Exception
    {
        Stored stored = stored(clientID, path);
        if (stored == null)
        {
            throw new IllegalStateException("nothing is stored for " + path + " on " + clientID + " yet");
        }
        byte[] content = readBytes(uri(clientID, path));
        if (sha256(content).equals(stored.sha256) == false)
        {
            throw new IllegalStateException("the stored " + path + " doesn't match its note: not put back");
        }
        onDemandService.write(clientID, path, content, "", "", "", MAXIMUM_BYTES, TIMEOUT_MILLIS);
        return stored;
    }
}
