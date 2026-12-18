package com.delcyon.capo.compare;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.integrity.IntegrityService;
import com.delcyon.capo.integrity.ScanArchive;
import com.delcyon.capo.integrity.ScanEntry;
import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Compares a file or a directory between two sides - each a client, a source and a path: what's on the machine now
 * (a snapshot), its last integrity scan, its baseline, or the copy kept in the repository (clients/&lt;client&gt;/resources,
 * where Import puts files). Paths are matched relative to each side's path, so the same directory on two machines, or a
 * machine's file and its kept copy, line up. What's compared is what matters across machines: type, permissions,
 * owner, group, size, symlink target and content - not times, inodes or link counts, which always differ.
 */
public class CompareService implements RepositoryDocuments
{
    /** what's compared between two sides */
    public static final Set<String> COMPARED = new LinkedHashSet<String>(List.of("type", "mode", "owner", "group", "size", "target", "sha256"));
    /** the most paths a live snapshot takes */
    public static final long MAXIMUM_ENTRIES = 60000;
    /** the largest text file whose content a snapshot keeps (bytes) */
    private static final long CONTENT_LIMIT = 256 * 1024;
    private static final long TIMEOUT = 120000;

    /** where a side's files come from */
    public enum Source
    {
        live("now"), scan("last scan"), baseline("baseline"), repository("repository copy");

        public final String label;

        Source(String label)
        {
            this.label = label;
        }
    }

    /** one side of a comparison */
    public static class Side
    {
        public final String clientID;
        public final Source source;
        public final String path;

        public Side(String clientID, Source source, String path)
        {
            if (path == null || path.startsWith("/") == false)
            {
                throw new IllegalArgumentException("Give an absolute path: " + path);
            }
            this.clientID = clientID;
            this.source = source;
            this.path = path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        }

        @Override
        public String toString()
        {
            return clientID + " " + path + " (" + source.label + ")";
        }
    }

    /** one path that differs */
    public static class Difference
    {
        public enum Kind
        {
            onlyLeft, onlyRight, different
        }

        /** relative to each side's path ("" for the path itself) */
        public final String relative;
        public final Kind kind;
        public final List<String> attributes;
        public final ScanEntry left;
        public final ScanEntry right;

        Difference(String relative, Kind kind, List<String> attributes, ScanEntry left, ScanEntry right)
        {
            this.relative = relative;
            this.kind = kind;
            this.attributes = attributes;
            this.left = left;
            this.right = right;
        }
    }

    /** a comparison: its sides as found, and how they differ */
    public static class Result
    {
        public final Side left;
        public final Side right;
        public final ScanArchive leftArchive;
        public final ScanArchive rightArchive;
        public final List<Difference> differences = new ArrayList<Difference>();
        /** paths on both sides that are the same */
        public int same;
        /** a side's snapshot stopped at MAXIMUM_ENTRIES */
        public boolean truncated;

        Result(Side left, Side right, ScanArchive leftArchive, ScanArchive rightArchive)
        {
            this.left = left;
            this.right = right;
            this.leftArchive = leftArchive;
            this.rightArchive = rightArchive;
        }

        /** whether the sides are single files (not directories) */
        public boolean isFile()
        {
            ScanEntry leftRoot = leftArchive.entries.get(left.path);
            ScanEntry rightRoot = rightArchive.entries.get(right.path);
            return (leftRoot == null || "directory".equals(leftRoot.type) == false) && (rightRoot == null || "directory".equals(rightRoot.type) == false);
        }

        public ScanEntry leftEntry(String relative)
        {
            return leftArchive.entries.get(left.path + relative);
        }

        public ScanEntry rightEntry(String relative)
        {
            return rightArchive.entries.get(right.path + relative);
        }

        public byte[] leftContent(String relative)
        {
            return leftArchive.content.get(left.path + relative);
        }

        public byte[] rightContent(String relative)
        {
            return rightArchive.content.get(right.path + relative);
        }
    }

    private final OnDemandService onDemandService;
    private final IntegrityService integrityService;

    public CompareService(OnDemandService onDemandService, IntegrityService integrityService)
    {
        this.onDemandService = onDemandService;
        this.integrityService = integrityService;
    }

    /** compares two sides */
    public Result compare(Side left, Side right) throws Exception
    {
        boolean[] leftTruncated = new boolean[1];
        boolean[] rightTruncated = new boolean[1];
        Result result = new Result(left, right, load(left, leftTruncated), load(right, rightTruncated));
        result.truncated = leftTruncated[0] || rightTruncated[0];
        TreeSet<String> relatives = new TreeSet<String>();
        for (String path : result.leftArchive.entries.keySet())
        {
            if (isAtOrUnder(path, left.path))
            {
                relatives.add(path.substring(left.path.equals("/") ? 0 : left.path.length()));
            }
        }
        for (String path : result.rightArchive.entries.keySet())
        {
            if (isAtOrUnder(path, right.path))
            {
                relatives.add(path.substring(right.path.equals("/") ? 0 : right.path.length()));
            }
        }
        for (String relative : relatives)
        {
            ScanEntry leftEntry = result.leftArchive.entries.get(left.path.equals("/") ? relative : left.path + relative);
            ScanEntry rightEntry = result.rightArchive.entries.get(right.path.equals("/") ? relative : right.path + relative);
            if (rightEntry == null)
            {
                result.differences.add(new Difference(relative, Difference.Kind.onlyLeft, List.of(), leftEntry, null));
            }
            else if (leftEntry == null)
            {
                result.differences.add(new Difference(relative, Difference.Kind.onlyRight, List.of(), null, rightEntry));
            }
            else
            {
                List<String> differing = differences(leftEntry, rightEntry);
                if (differing.isEmpty())
                {
                    result.same++;
                }
                else
                {
                    result.differences.add(new Difference(relative, Difference.Kind.different, differing, leftEntry, rightEntry));
                }
            }
        }
        return result;
    }

    /** what differs between two entries, by what both of them compare */
    private List<String> differences(ScanEntry left, ScanEntry right)
    {
        List<String> differing = new ArrayList<String>();
        for (String attribute : COMPARED)
        {
            if (left.attributes.contains(attribute) == false || right.attributes.contains(attribute) == false)
            {
                continue;
            }
            String a = left.value(attribute);
            String b = right.value(attribute);
            //a hash only one side has (a secret, a file it doesn't hash) isn't a difference
            if (attribute.equals("sha256") && (a.isEmpty() || b.isEmpty()))
            {
                continue;
            }
            if (a.equals(b) == false)
            {
                differing.add(attribute);
            }
        }
        return differing;
    }

    // ===================================== the sides =====================================

    private ScanArchive load(Side side, boolean[] truncated) throws Exception
    {
        try
        {
            return loadSide(side, truncated);
        }
        catch (SecurityException refused)
        {
            //an older release refuses what it doesn't know as if it were a command
            throw new IllegalStateException(side.clientID + " refused: " + refused.getMessage() + " (a client on an older release refuses what it doesn't know - update it on its Release tab)", refused);
        }
        catch (java.util.concurrent.TimeoutException | IllegalArgumentException | IllegalStateException problem)
        {
            throw new IllegalStateException(side.clientID + ": " + problem.getMessage(), problem);
        }
    }

    private ScanArchive loadSide(Side side, boolean[] truncated) throws Exception
    {
        switch (side.source)
        {
            case live:
                return snapshot(side, truncated);
            case scan:
                return integrityService.getArchive(side.clientID, false);
            case baseline:
                return integrityService.getArchive(side.clientID, true);
            default:
                return repository(side);
        }
    }

    /** one path on a client as it is now: its entry, and its text up to 256KB, as a snapshot records them */
    public ScanArchive live(String clientID, String path) throws Exception
    {
        return load(new Side(clientID, Source.live, path), new boolean[1]);
    }

    /** the path on the client, now: a snapshot with a one-off rule that compares everything and keeps text */
    private ScanArchive snapshot(Side side, boolean[] truncated) throws Exception
    {
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element policy = document.createElement("policy");
        policy.setAttribute("name", "snapshot");
        Element criteria = document.createElement("criteria");
        criteria.setAttribute("name", "All");
        criteria.setAttribute("attributes", "type mode owner group size mtime ctime inode links target sha256");
        policy.appendChild(criteria);
        Element rule = document.createElement("rule");
        rule.setAttribute("start", side.path);
        rule.setAttribute("criteria", "All");
        rule.setAttribute("archive", "text");
        rule.setAttribute("archiveLimit", CONTENT_LIMIT + "");
        policy.appendChild(rule);
        document.appendChild(policy);
        byte[] zip = onDemandService.ask(side.clientID, session -> session.snapshot(policy, MAXIMUM_ENTRIES, truncated), TIMEOUT);
        return new ScanArchive(zip);
    }

    /** the copy kept in the repository: clients/&lt;client&gt;/resources/&lt;path&gt; - files' size and content only */
    private ScanArchive repository(Side side) throws Exception
    {
        ScanArchive archive = new ScanArchive();
        String root = "repo:/clients/" + side.clientID + "/resources" + (side.path.equals("/") ? "" : side.path);
        if (exists(root) == false)
        {
            return archive;
        }
        addRepository(archive, root, side.path, 0);
        return archive;
    }

    private void addRepository(ScanArchive archive, String uri, String path, int depth) throws Exception
    {
        List<String> children = childNames(uri);
        ScanEntry entry = new ScanEntry();
        entry.path = path;
        if (children.isEmpty() == false || depth > 40)
        {
            entry.type = "directory";
            entry.attributes.add("type");
            archive.entries.put(path, entry);
            for (String child : children)
            {
                addRepository(archive, uri + "/" + child, (path.equals("/") ? "" : path) + "/" + child, depth + 1);
            }
            return;
        }
        byte[] content = readBytes(uri);
        content = content == null ? new byte[0] : content;
        entry.type = "file";
        entry.size = content.length;
        entry.sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        entry.attributes.addAll(List.of("type", "size", "sha256"));
        archive.entries.put(path, entry);
        if (content.length <= CONTENT_LIMIT && onDemandService.isText(content))
        {
            archive.content.put(path, content);
            entry.archived = true;
        }
    }

    private boolean isAtOrUnder(String path, String directory)
    {
        return path.equals(directory) || directory.equals("/") || path.startsWith(directory + "/");
    }
}
