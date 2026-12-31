package com.delcyon.capo.compare;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.logging.Level;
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
public class CompareService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    /** what's compared between two sides */
    public static final Set<String> COMPARED = new LinkedHashSet<String>(List.of("type", "mode", "owner", "group", "size", "target", "sha256"));
    /** how much of a snapshot is fetched at once: small, so a watched Compare's progress moves about once a second */
    private static final int CHUNK = 512 * 1024;
    /** the longest wait between asking a client how its snapshot's going */
    private static final long POLL_MILLIS = 1000;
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
        /** directories under it a listing needn't walk (a compare policy's whole leave-outs): stop points for the client */
        public final List<String> stops = new ArrayList<String>();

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

        /** relative (as a Difference has it) under this side's path */
        public String absolute(String relative)
        {
            return path.equals("/") ? relative : path + relative;
        }
    }

    /** how a comparison's going, read by whoever's watching; cancel() stops it */
    public static class Progress
    {
        public final SideProgress left = new SideProgress();
        public final SideProgress right = new SideProgress();
        private volatile boolean cancelled;

        public void cancel()
        {
            cancelled = true;
        }

        public boolean isCancelled()
        {
            return cancelled;
        }
    }

    /** how one side's loading is going */
    public static class SideProgress
    {
        /** what it's doing ("" until it starts, "done" once loaded) */
        public volatile String stage = "";
        public volatile long entries;
        public volatile String path = "";
        public volatile long size;
        public volatile long fetched;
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
        /** several paths put together (compareAll): a list, whatever each was */
        boolean several;
        private final CompareService compareService;
        /** text read from a live side when it's first wanted (a directory's snapshot carries none) */
        private final Map<String, byte[]> fetchedContent = new HashMap<String, byte[]>();

        Result(Side left, Side right, ScanArchive leftArchive, ScanArchive rightArchive, CompareService compareService)
        {
            this.left = left;
            this.right = right;
            this.leftArchive = leftArchive;
            this.rightArchive = rightArchive;
            this.compareService = compareService;
        }

        /** whether the sides are single files (not directories) */
        public boolean isFile()
        {
            if (several)
            {
                return false;
            }
            ScanEntry leftRoot = leftArchive.entries.get(left.path);
            ScanEntry rightRoot = rightArchive.entries.get(right.path);
            return (leftRoot == null || "directory".equals(leftRoot.type) == false) && (rightRoot == null || "directory".equals(rightRoot.type) == false);
        }

        public ScanEntry leftEntry(String relative)
        {
            return leftArchive.entries.get(left.absolute(relative));
        }

        public ScanEntry rightEntry(String relative)
        {
            return rightArchive.entries.get(right.absolute(relative));
        }

        /** the left side's text of relative: kept with it, or read from a live client now (null if it isn't text) */
        public byte[] leftContent(String relative)
        {
            return content(left, leftArchive, relative);
        }

        public byte[] rightContent(String relative)
        {
            return content(right, rightArchive, relative);
        }

        private byte[] content(Side side, ScanArchive archive, String relative)
        {
            String path = side.absolute(relative);
            byte[] kept = archive.content.get(path);
            ScanEntry entry = archive.entries.get(path);
            if (kept != null || side.source != Source.live || entry == null || "file".equals(entry.type) == false || entry.size > CONTENT_LIMIT)
            {
                return kept;
            }
            String key = side.clientID + ":" + path;
            synchronized (fetchedContent)
            {
                if (fetchedContent.containsKey(key))
                {
                    return fetchedContent.get(key);
                }
            }
            byte[] content = null;
            try
            {
                content = compareService.live(side.clientID, path).content.get(path);
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't read " + path + " from " + side.clientID, exception);
                return null;
            }
            synchronized (fetchedContent)
            {
                fetchedContent.put(key, content);
            }
            return content;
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
        return compare(left, right, new Progress());
    }

    /**
     * compares two sides, loading both at once; progress says how it's going and can cancel it (a
     * CancellationException, the clients' snapshots stopped and thrown away)
     */
    public Result compare(Side left, Side right, Progress progress) throws Exception
    {
        //read as whoever asked for the compare
        java.util.concurrent.Callable<ScanArchive> loadLeft = carry(() -> load(left, false, progress.left, progress));
        CompletableFuture<ScanArchive> leftLoad = CompletableFuture.supplyAsync(() -> {
            try
            {
                return loadLeft.call();
            }
            catch (Exception exception)
            {
                throw new java.util.concurrent.CompletionException(exception);
            }
        });
        //one side failed: the other needn't go on
        leftLoad.whenComplete((archive, failure) -> {
            if (failure != null)
            {
                progress.cancel();
            }
        });
        ScanArchive rightArchive;
        ScanArchive leftArchive;
        try
        {
            rightArchive = load(right, false, progress.right, progress);
            leftArchive = leftLoad.get();
        }
        catch (Exception exception)
        {
            progress.cancel();
            Throwable cause = exception instanceof ExecutionException ? exception.getCause() : exception;
            //the right side stopped because the left failed: the left's is the reason
            if (cause instanceof CancellationException && leftLoad.isCompletedExceptionally())
            {
                try
                {
                    leftLoad.get();
                }
                catch (ExecutionException leftFailure)
                {
                    cause = leftFailure.getCause();
                }
            }
            while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null)
            {
                cause = cause.getCause();
            }
            throw cause instanceof Exception ? (Exception) cause : exception;
        }
        return diff(left, leftArchive, right, rightArchive);
    }

    /**
     * Compares several paths, each the same on both sides (/etc, /usr/lib/systemd): one after another, the results put
     * together as one whose sides are at / - each difference by its absolute path - so it's looked at as one. A
     * single pair is compared as it is (its sides' paths may differ).
     */
    public Result compareAll(List<Side> lefts, List<Side> rights, Progress progress) throws Exception
    {
        if (lefts.size() != rights.size() || lefts.isEmpty())
        {
            throw new IllegalArgumentException("Give each side the same paths");
        }
        if (lefts.size() == 1)
        {
            return compare(lefts.get(0), rights.get(0), progress);
        }
        Side left = new Side(lefts.get(0).clientID, lefts.get(0).source, "/");
        Side right = new Side(rights.get(0).clientID, rights.get(0).source, "/");
        ScanArchive leftArchive = new ScanArchive();
        ScanArchive rightArchive = new ScanArchive();
        List<Difference> differences = new ArrayList<Difference>();
        int same = 0;
        for (int index = 0; index < lefts.size(); index++)
        {
            Side pairLeft = lefts.get(index);
            Side pairRight = rights.get(index);
            if (pairLeft.path.equals(pairRight.path) == false)
            {
                throw new IllegalArgumentException("With several paths both sides have the same ones: " + pairLeft.path + " isn't " + pairRight.path);
            }
            if (progress.isCancelled())
            {
                throw new CancellationException("Cancelled");
            }
            Result pair = compare(pairLeft, pairRight, progress);
            leftArchive.entries.putAll(pair.leftArchive.entries);
            leftArchive.content.putAll(pair.leftArchive.content);
            rightArchive.entries.putAll(pair.rightArchive.entries);
            rightArchive.content.putAll(pair.rightArchive.content);
            for (Difference difference : pair.differences)
            {
                differences.add(new Difference(pairLeft.absolute(difference.relative), difference.kind, difference.attributes, difference.left, difference.right));
            }
            same += pair.same;
        }
        Result result = new Result(left, right, leftArchive, rightArchive, this);
        differences.sort((first, second) -> first.relative.compareTo(second.relative));
        result.differences.addAll(differences);
        result.same = same;
        result.several = true;
        return result;
    }

    /** what differs between two sides already loaded */
    public Result diff(Side left, ScanArchive leftArchive, Side right, ScanArchive rightArchive)
    {
        Result result = new Result(left, right, leftArchive, rightArchive, this);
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

    // ===================================== groups =====================================

    /**
     * Copies a file from one client to another, at the same path: what's on the first machine now, written on the second
     * (where its policy allows, its old copy kept) and taken into its integrity baseline. Says what happened.
     */
    public String copy(String fromClient, String path, String toClient, long timeoutMillis) throws Exception
    {
        byte[] content = onDemandService.read(fromClient, path, OnDemandService.MAXIMUM_PUSH_BYTES, timeoutMillis);
        Element answer = onDemandService.write(toClient, path, content, timeoutMillis);
        ScanEntry written = new ScanEntry(answer.getAttribute("entry"));
        String baselined = integrityService.recordPush(toClient, written, content);
        return toClient + ": written (" + content.length + " bytes)" + (answer.getAttribute("backup").isEmpty() ? "" : ", the old copy at " + answer.getAttribute("backup")) + (baselined.isEmpty() ? "" : "; " + baselined);
    }


    /** how a group's comparison is going: the reference (left), and each client by its id; cancel() stops it */
    public static class GroupProgress extends Progress
    {
        public final Map<String, SideProgress> clients = new java.util.concurrent.ConcurrentHashMap<String, SideProgress>();
    }

    /** several clients each compared with one reference */
    public static class GroupResult
    {
        public final Side reference;
        public final List<String> clients;
        /** client -> its comparison with the reference */
        public final Map<String, Result> results = new java.util.LinkedHashMap<String, Result>();
        /** client -> why it couldn't be compared */
        public final Map<String, String> failed = new java.util.LinkedHashMap<String, String>();
        /** path (relative to the path compared) -> client -> how it differs from the reference; a client not there has it the same */
        public final java.util.TreeMap<String, Map<String, Difference>> rows = new java.util.TreeMap<String, Map<String, Difference>>();

        GroupResult(Side reference, List<String> clients)
        {
            this.reference = reference;
            this.clients = clients;
        }

    }

    /** the most clients read at once in a group's comparison */
    private static final int GROUP_READS = 4;

    /**
     * Compares each client's path with the reference's, the same source on each (now, last scan...): the reference is
     * read once, the clients a few at a time. A client that can't be read is in failed; the rest go on.
     */
    public GroupResult compareGroup(Side reference, List<String> clients, GroupProgress progress) throws Exception
    {
        GroupResult group = new GroupResult(reference, new ArrayList<String>(clients));
        ScanArchive referenceArchive = load(reference, false, progress.left, progress);
        java.util.concurrent.ExecutorService readers = java.util.concurrent.Executors.newFixedThreadPool(Math.max(1, Math.min(GROUP_READS, clients.size())));
        try
        {
            Map<String, java.util.concurrent.Future<Result>> pending = new java.util.LinkedHashMap<String, java.util.concurrent.Future<Result>>();
            for (String clientID : clients)
            {
                SideProgress sideProgress = new SideProgress();
                progress.clients.put(clientID, sideProgress);
                Side side = new Side(clientID, reference.source, reference.path);
                pending.put(clientID, readers.submit(carry(() -> diff(reference, referenceArchive, side, load(side, false, sideProgress, progress)))));
            }
            for (Map.Entry<String, java.util.concurrent.Future<Result>> client : pending.entrySet())
            {
                try
                {
                    group.results.put(client.getKey(), client.getValue().get());
                }
                catch (ExecutionException failure)
                {
                    if (progress.isCancelled())
                    {
                        throw new CancellationException("Cancelled");
                    }
                    Throwable cause = failure.getCause();
                    group.failed.put(client.getKey(), cause.getMessage() == null ? cause.toString() : cause.getMessage());
                }
            }
        }
        finally
        {
            readers.shutdownNow();
        }
        if (progress.isCancelled())
        {
            throw new CancellationException("Cancelled");
        }
        for (Map.Entry<String, Result> client : group.results.entrySet())
        {
            for (Difference difference : client.getValue().differences)
            {
                group.rows.computeIfAbsent(difference.relative, relative -> new java.util.LinkedHashMap<String, Difference>()).put(client.getKey(), difference);
            }
        }
        return group;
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

    private ScanArchive load(Side side, boolean keepText, SideProgress sideProgress, Progress progress) throws Exception
    {
        try
        {
            ScanArchive archive = loadSide(side, keepText, sideProgress, progress);
            sideProgress.stage = "done";
            return archive;
        }
        catch (CancellationException cancelled)
        {
            throw cancelled;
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

    private ScanArchive loadSide(Side side, boolean keepText, SideProgress sideProgress, Progress progress) throws Exception
    {
        switch (side.source)
        {
            case live:
                return snapshot(side, keepText, sideProgress, progress);
            case scan:
                sideProgress.stage = "reading its last scan";
                return integrityService.getArchive(side.clientID, false);
            case baseline:
                sideProgress.stage = "reading its baseline";
                return integrityService.getArchive(side.clientID, true);
            default:
                sideProgress.stage = "reading the repository copy";
                return repository(side);
        }
    }

    /** one path on a client as it is now - only it, not what's under a directory - and its text up to 256KB */
    public ScanArchive live(String clientID, String path) throws Exception
    {
        return load(new Side(clientID, Source.live, path), true, new SideProgress(), new Progress());
    }

    /**
     * the path on the client, now: a snapshot with a one-off rule that compares everything (with text, and only the
     * path itself, when keepText). It runs in the background on the client; this asks how it's going about once a
     * second and then fetches it in pieces, checking for a cancel in between.
     */
    private ScanArchive snapshot(Side side, boolean keepText, SideProgress sideProgress, Progress progress) throws Exception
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
        if (keepText)
        {
            rule.setAttribute("archive", "text");
            rule.setAttribute("archiveLimit", CONTENT_LIMIT + "");
            rule.setAttribute("recurse", "0");
        }
        else
        {
            //a directory's files' text is read when it's looked at, not with the snapshot
            rule.setAttribute("archive", "none");
        }
        //left out by the compare policy: not walked (a rule's stop points)
        for (String stop : side.stops)
        {
            if (keepText == false && (side.path.equals("/") || stop.startsWith(side.path + "/")))
            {
                Element stopElement = document.createElement("stop");
                stopElement.setAttribute("path", stop);
                rule.appendChild(stopElement);
            }
        }
        policy.appendChild(rule);
        document.appendChild(policy);
        String id = "compare-" + System.currentTimeMillis() + "-" + Long.toHexString(Double.doubleToLongBits(Math.random()));
        String clientID = side.clientID;
        sideProgress.stage = "asking " + clientID;
        Element answer = onDemandService.ask(clientID, session -> session.snapshot(id, "start", policy, 0, 0), TIMEOUT);
        boolean finished = false;
        try
        {
            if (answer.hasAttribute("status") == false)
            {
                //a client from before: the whole snapshot, in one answer
                if (answer.getAttribute("error").isEmpty() == false)
                {
                    throw new IllegalArgumentException(answer.getAttribute("error"));
                }
                finished = true;
                return new ScanArchive(Base64.getDecoder().decode(answer.getElementsByTagName("content").item(0).getTextContent().trim()));
            }
            //wait for it: soon at first (one file's done at once, so a few files' reads aren't mostly waiting), then about once a second
            long wait = 25;
            while ("running".equals(answer.getAttribute("status")))
            {
                sideProgress.stage = "reading";
                sideProgress.entries = number(answer, "entries");
                sideProgress.path = answer.getAttribute("path");
                checkCancelled(progress);
                Thread.sleep(wait);
                wait = Math.min(wait * 2, POLL_MILLIS);
                checkCancelled(progress);
                answer = onDemandService.ask(clientID, session -> session.snapshot(id, "status", null, 0, 0), TIMEOUT);
            }
            if ("done".equals(answer.getAttribute("status")) == false)
            {
                throw new IllegalStateException("the snapshot " + answer.getAttribute("status") + (answer.getAttribute("error").isEmpty() ? "" : ": " + answer.getAttribute("error")));
            }
            //fetch it
            long size = number(answer, "size");
            String sha256 = answer.getAttribute("sha256");
            sideProgress.entries = number(answer, "entries");
            sideProgress.path = "";
            sideProgress.size = size;
            sideProgress.stage = "fetching";
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream((int) Math.min(size, Integer.MAX_VALUE - 8));
            while (bytes.size() < size)
            {
                checkCancelled(progress);
                long offset = bytes.size();
                Element chunk = onDemandService.ask(clientID, session -> session.snapshot(id, "fetch", null, offset, CHUNK), TIMEOUT);
                if (chunk.getAttribute("error").isEmpty() == false)
                {
                    throw new IllegalStateException(chunk.getAttribute("error"));
                }
                byte[] piece = Base64.getDecoder().decode(chunk.getElementsByTagName("content").item(0).getTextContent().trim());
                if (piece.length == 0)
                {
                    throw new IllegalStateException("the snapshot ended at " + offset + " of " + size + " bytes");
                }
                bytes.write(piece);
                sideProgress.fetched = bytes.size();
            }
            byte[] zip = bytes.toByteArray();
            if (HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(zip)).equals(sha256) == false)
            {
                throw new IllegalStateException("the fetched snapshot doesn't match the client's SHA-256");
            }
            sideProgress.stage = "comparing";
            return new ScanArchive(zip);
        }
        finally
        {
            if (finished == false)
            {
                //fetched, failed or cancelled: the client throws it away (stopping it if it's still running)
                try
                {
                    onDemandService.ask(clientID, session -> session.snapshot(id, progress.isCancelled() ? "cancel" : "discard", null, 0, 0), TIMEOUT);
                }
                catch (Exception exception)
                {
                    CapoApplication.logger.log(Level.INFO, "Couldn't tell " + clientID + " to throw away snapshot " + id + " (it does so itself within the hour): " + exception);
                }
            }
        }
    }

    private void checkCancelled(Progress progress)
    {
        if (progress.isCancelled())
        {
            throw new CancellationException("Cancelled");
        }
    }

    private long number(Element answer, String attribute)
    {
        String value = answer.getAttribute(attribute);
        return value.isEmpty() ? 0 : Long.parseLong(value);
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

    // ===================================== where the left's files came from =====================================

    /**
     * Where one of the left side's paths came from: kind installed (just as its package installed it), changed (from
     * its package: why is the package manager's flags), unpackaged (no installed package has it) or unknown; its
     * packages; and what it's for - group: "service x" when a service's name is part of its path, else "package x",
     * else "no package: " its first two directories.
     */
    public record Origin(String kind, String packages, String why, boolean config, String group) {}

    /** the group of a path only on the right: "only right: package x", "only right: no package" */
    public static final String ONLY_RIGHT = "only right: ";

    /** the start of the group of what a tool makes from other files (alternatives, SELinux's compiled policy) */
    public static final String GENERATED = "generated: ";

    /** where the left side's differing paths came from, and the services and packages they're for that the right lacks */
    public static class Origins
    {
        /** by absolute path on the left */
        public final Map<String, Origin> byPath = new HashMap<String, Origin>();

        /** a row's: its left path's, or (only on the right) its right path's beside the right's own packages; null if unchecked */
        public Origin of(Result result, Difference difference)
        {
            return difference.left != null ? byPath.get(result.left.absolute(difference.relative)) : byPath.get(result.right.absolute(difference.relative));
        }
        /** the left's services, enabled or running there, that the right hasn't got or doesn't enable: "name (why)" */
        public final List<String> servicesNotOnRight = new ArrayList<String>();
        /** the packages whose files the left changed that the right hasn't got installed, by name */
        public final List<String> packagesNotOnRight = new ArrayList<String>();
        /** where the left's services live outside what was compared: "service: directory" (its init script or unit links there) */
        public final List<String> elsewhere = new ArrayList<String>();
    }

    /**
     * For moving what's set up on one machine to another: where each path only on the left, or different, came from -
     * its package manager says which of its packages' files are just as installed (package-verify, a read-only task
     * that has to be allowed there) - and what they're for. Only reads.
     */
    public Origins origins(Result result, String by, com.delcyon.capo.integrity.PackageFiles.Progress progress) throws Exception
    {
        com.delcyon.capo.server.CapoServer server = (com.delcyon.capo.server.CapoServer) CapoApplication.getApplication();
        String left = result.left.clientID;
        String right = result.right.clientID;
        List<String> paths = new ArrayList<String>();
        //each as the left's listing found it: its digests are what's checked against its package
        Map<String, ScanEntry> entries = new java.util.LinkedHashMap<String, ScanEntry>();
        for (Difference difference : result.differences)
        {
            if (difference.left != null)
            {
                String path = result.left.absolute(difference.relative);
                paths.add(path);
                entries.put(path, result.leftArchive.entries.getOrDefault(path, difference.left));
            }
        }
        Map<String, com.delcyon.capo.integrity.PackageFiles.Found> found = paths.isEmpty() ? Map.of() : integrityService.getPackageFiles().verify(left, entries, server.getTaskService(), by, progress);
        Origins origins = new Origins();
        //the left's services, longest name first (so gal-web is found before gal), and which the right lacks
        List<String> services = new ArrayList<String>();
        Map<String, com.delcyon.capo.resources.ServicesService.ServiceState> rightServices = new HashMap<String, com.delcyon.capo.resources.ServicesService.ServiceState>();
        try
        {
            for (com.delcyon.capo.resources.ServicesService.ServiceState state : server.getServicesService().latestOrList(right).services)
            {
                rightServices.put(serviceName(state.name), state);
            }
            for (com.delcyon.capo.resources.ServicesService.ServiceState state : server.getServicesService().latestOrList(left).services)
            {
                String name = serviceName(state.name);
                services.add(name);
                if (state.isEnabled() || state.isRunning())
                {
                    com.delcyon.capo.resources.ServicesService.ServiceState there = rightServices.get(name);
                    if (there == null || there.isGone())
                    {
                        origins.servicesNotOnRight.add(name + " (not there)");
                    }
                    else if (there.isEnabled() == false)
                    {
                        origins.servicesNotOnRight.add(name + " (there, not enabled)");
                    }
                }
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.INFO, "Couldn't list " + left + "'s or " + right + "'s services to compare them", exception);
        }
        services.sort((first, second) -> second.length() - first.length());
        Set<String> rightPackages = new java.util.HashSet<String>();
        try
        {
            for (com.delcyon.capo.resources.PackageService.InstalledPackage installed : server.getPackageService().latestOrRead(right).packages)
            {
                rightPackages.add(installed.name);
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.INFO, "Couldn't read " + right + "'s packages to compare them", exception);
        }
        Set<String> needed = new TreeSet<String>();
        for (String path : paths)
        {
            com.delcyon.capo.integrity.PackageFiles.Found one = found.get(path);
            String kind = one == null ? "installed" : one.kind == com.delcyon.capo.integrity.PackageFiles.Kind.unpackaged ? "unpackaged" : one.kind == com.delcyon.capo.integrity.PackageFiles.Kind.differs ? "changed" : "unknown";
            List<String> names = new ArrayList<String>();
            for (String each : (one == null ? "" : one.packages).split(","))
            {
                if (each.isBlank() == false)
                {
                    names.add(packageName(each));
                }
            }
            if (kind.equals("changed") && rightPackages.isEmpty() == false)
            {
                names.stream().filter(name -> rightPackages.contains(name) == false).forEach(needed::add);
            }
            origins.byPath.put(path, new Origin(kind, one == null ? "" : one.packages, one == null ? "" : one.why, one != null && one.config, group(path, names.isEmpty() ? "" : names.get(0), services)));
        }
        origins.packagesNotOnRight.addAll(needed);
        //what's only on the right, beside the right's own packages: its stock files are left out like the left's
        Map<String, ScanEntry> rightOnly = new java.util.LinkedHashMap<String, ScanEntry>();
        for (Difference difference : result.differences)
        {
            if (difference.kind == Difference.Kind.onlyRight)
            {
                String path = result.right.absolute(difference.relative);
                rightOnly.put(path, result.rightArchive.entries.getOrDefault(path, difference.right));
            }
        }
        if (rightOnly.isEmpty() == false)
        {
            try
            {
                progress.clientID = right;
                Map<String, com.delcyon.capo.integrity.PackageFiles.Found> rightFound = integrityService.getPackageFiles().verify(right, rightOnly, server.getTaskService(), by, progress);
                for (String path : rightOnly.keySet())
                {
                    com.delcyon.capo.integrity.PackageFiles.Found one = rightFound.get(path);
                    String kind = one == null ? "installed" : one.kind == com.delcyon.capo.integrity.PackageFiles.Kind.unpackaged ? "unpackaged" : one.kind == com.delcyon.capo.integrity.PackageFiles.Kind.differs ? "changed" : "unknown";
                    String packages = one == null ? "" : one.packages;
                    String name = packages.isEmpty() ? "" : packageName(packages.split(",")[0]);
                    origins.byPath.put(path, new Origin(kind, packages, one == null ? "" : one.why, one != null && one.config, ONLY_RIGHT + (name.isEmpty() ? "no package" : "package " + name)));
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.INFO, "Couldn't check what's only on " + right + " against its packages", exception);
            }
        }
        //a service's init script or unit that links somewhere not compared: where it lives (gal-web: /var/jetty-6.1.15)
        Set<String> elsewhere = new LinkedHashSet<String>();
        for (Difference difference : result.differences)
        {
            String path = result.left.absolute(difference.relative);
            if (difference.left != null && "symlink".equals(difference.left.type) && path.matches("/etc/(rc\\.d/)?init\\.d/[^/]+|/(etc|usr/lib|lib)/systemd/system/[^/]+\\.service"))
            {
                String home = home(path, difference.left.target);
                //not compared: the left's listing has nothing under it
                if (home != null && result.leftArchive.entries.keySet().stream().noneMatch(listed -> isAtOrUnder(listed, home)))
                {
                    elsewhere.add(serviceName(path.substring(path.lastIndexOf('/') + 1)) + ": " + home);
                }
            }
        }
        origins.elsewhere.addAll(elsewhere);
        return origins;
    }

    /**
     * the directory a service's linked init script or unit lives in - its link's target's directory, or the one above a
     * bin - or null when the link goes nowhere useful (into /etc, /usr, /lib: a package's)
     */
    String home(String link, String target)
    {
        if (target == null || target.isEmpty())
        {
            return null;
        }
        String absolute = target.startsWith("/") ? target : link.substring(0, link.lastIndexOf('/') + 1) + target;
        java.nio.file.Path normal = java.nio.file.Paths.get(absolute).normalize().getParent();
        if (normal == null)
        {
            return null;
        }
        if (normal.getFileName() != null && normal.getFileName().toString().matches("bin|sbin|scripts?|init\\.d") && normal.getParent() != null && normal.getParent().getNameCount() > 1)
        {
            normal = normal.getParent();
        }
        String home = normal.toString();
        return home.matches("/(etc|usr|lib|lib64|bin|sbin)(/.*)?") ? null : home;
    }

    /** a service's name without .service */
    private String serviceName(String name)
    {
        return name.endsWith(".service") ? name.substring(0, name.length() - ".service".length()) : name;
    }

    /** a package's name from name-version-release.arch (or name as it is, when it hasn't those) */
    String packageName(String nevra)
    {
        String[] parts = nevra.split("-");
        return parts.length >= 3 ? String.join("-", java.util.Arrays.copyOf(parts, parts.length - 2)) : nevra;
    }

    /** what a path is for: a service whose name is one of its names (or starts one: smb.conf, gal-web.xml), its package, or where it is */
    String group(String path, String packageName, List<String> services)
    {
        //made by a tool from other files: alternatives' links, SELinux's compiled policy (its .local files are people's)
        if (path.startsWith("/etc/alternatives/"))
        {
            return GENERATED + "alternatives";
        }
        if (path.matches("/etc/selinux/[^/]+/(modules|policy|active)/.*|/etc/selinux/[^/]+/contexts/files/file_contexts(\\.(bin|homedirs|homedirs\\.bin|subs_dist))?|/var/lib/selinux/.*") && path.endsWith(".local") == false)
        {
            return GENERATED + "SELinux's compiled policy";
        }
        String[] names = path.split("/");
        for (String service : services)
        {
            for (String each : names)
            {
                //a SysV run level's link names its service after its order: S99gal-web, K05jexec
                String name = each.replaceFirst("^[SK][0-9]{2}(?=.)", "");
                if (name.equals(service) || name.startsWith(service + ".") || name.startsWith(service + "-") || name.startsWith(service + "_"))
                {
                    return "service " + service;
                }
            }
        }
        if (packageName.isEmpty() == false)
        {
            return "package " + packageName;
        }
        StringBuilder where = new StringBuilder();
        for (int index = 1; index < names.length - 1 && index <= 2; index++)
        {
            where.append("/").append(names[index]);
        }
        return "no package: " + (where.length() == 0 ? "/" : where);
    }

    // ===================================== compare policies =====================================

    /** where compare policies are kept */
    public static final String POLICIES = "repo:/compare/policies";

    /** the compare policies this user can see (both their clients), by name */
    public List<ComparePolicy> policies() throws Exception
    {
        List<ComparePolicy> policies = new ArrayList<ComparePolicy>();
        if (exists(POLICIES) == false)
        {
            return policies;
        }
        for (String fileName : childNames(POLICIES))
        {
            try
            {
                ComparePolicy policy = new ComparePolicy(readDocument(POLICIES + "/" + fileName).getDocumentElement());
                if (canSee(policy))
                {
                    policies.add(policy);
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't read compare policy " + fileName, exception);
            }
        }
        policies.sort((one, other) -> one.getName().compareToIgnoreCase(other.getName()));
        return policies;
    }

    /** one by name, or null */
    public ComparePolicy policy(String name) throws Exception
    {
        String uri = POLICIES + "/" + new ComparePolicy(name).fileName();
        if (exists(uri) == false)
        {
            return null;
        }
        ComparePolicy policy = new ComparePolicy(readDocument(uri).getDocumentElement());
        requireSee(policy);
        return policy;
    }

    /** keeps it (needs View on both its clients) */
    public void savePolicy(ComparePolicy policy) throws Exception
    {
        requireSee(policy);
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        document.appendChild(policy.toElement(document));
        writeDocument(POLICIES + "/" + policy.fileName(), document);
    }

    public void deletePolicy(String name) throws Exception
    {
        ComparePolicy policy = policy(name);
        if (policy == null)
        {
            throw new IllegalArgumentException("There's no compare policy " + name);
        }
        delete(POLICIES + "/" + policy.fileName());
    }

    private boolean canSee(ComparePolicy policy)
    {
        try
        {
            requireSee(policy);
            return true;
        }
        catch (Exception exception)
        {
            return false;
        }
    }

    private void requireSee(ComparePolicy policy) throws Exception
    {
        for (String client : List.of(policy.left, policy.right))
        {
            if (client.isEmpty() == false)
            {
                require(com.delcyon.capo.security.Permission.VIEW, client);
            }
        }
    }
}
