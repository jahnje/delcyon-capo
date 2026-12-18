package com.delcyon.capo.integrity;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import com.delcyon.capo.integrity.IntegrityPolicy.Decision;
import com.delcyon.capo.integrity.IntegrityPolicy.Rule;

/**
 * Scans a machine by an integrity policy: walks each rule's start point, never following symlinks, records each
 * watched path's details, hashes (SHA-256) the files whose criteria compares content, and keeps small text files'
 * content when the rule archives it. Secrets, and anything the client's own policy never reads, are recorded but not
 * read. A file that's the same size, times and inode as in the previous scan keeps its previous hash rather than being
 * read again.
 */
public class IntegrityScanner
{
    /** told how far the scan has got */
    public interface Progress
    {
        void scanned(long entries, String path);
    }

    private final IntegrityPolicy policy;
    private final Predicate<Path> readable;
    private final ScanArchive previous;
    /** never scanned: the client's own working files (its scans) */
    private final java.util.List<Path> skipped = new java.util.ArrayList<Path>();
    private final ScanArchive scan = new ScanArchive();
    private final Set<String> visitedDirectories = new HashSet<String>();
    //how far it's got, read by another thread while it runs
    private volatile long hashed;
    private volatile long reused;
    private volatile long errors;
    private volatile long bytesHashed;
    private volatile long recorded;
    private volatile int ruleIndex;
    private volatile int ruleCount;
    private volatile String currentRule = "";
    private volatile String currentPath = "";

    /**
     * @param readable whether the client's own policy lets it read a file (false: recorded, never read)
     * @param previous the last scan, for its hashes; null for none
     */
    public IntegrityScanner(IntegrityPolicy policy, Predicate<Path> readable, ScanArchive previous)
    {
        this.policy = policy;
        this.readable = readable;
        this.previous = previous;
        skipVirtualFilesystems(Path.of("/proc/self/mounts"));
    }

    /** the kernel's own filesystems: not files at all, and reading some of them never ends */
    private static final java.util.Set<String> VIRTUAL_FILESYSTEMS = java.util.Set.of("proc", "sysfs", "devtmpfs", "devpts", "cgroup", "cgroup2", "tracefs", "debugfs", "securityfs", "pstore", "bpf", "configfs",
            "fusectl", "mqueue", "hugetlbfs", "autofs", "binfmt_misc", "efivarfs", "selinuxfs", "rpc_pipefs", "nsfs", "fuse.gvfsd-fuse", "fuse.portal");

    /** never scans the mounts of the kernel's own filesystems (/proc, /sys, /dev...) listed in mounts, a /proc/self/mounts */
    void skipVirtualFilesystems(Path mounts)
    {
        try
        {
            for (String line : java.nio.file.Files.readAllLines(mounts))
            {
                String[] fields = line.split(" ");
                if (fields.length > 2 && VIRTUAL_FILESYSTEMS.contains(fields[2]))
                {
                    //spaces and the like are written as octal escapes
                    java.util.regex.Matcher escape = java.util.regex.Pattern.compile("\\\\([0-7]{3})").matcher(fields[1]);
                    StringBuilder mountPoint = new StringBuilder();
                    while (escape.find())
                    {
                        escape.appendReplacement(mountPoint, java.util.regex.Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(escape.group(1), 8))));
                    }
                    escape.appendTail(mountPoint);
                    if (mountPoint.toString().equals("/") == false)
                    {
                        skip(Path.of(mountPoint.toString()));
                    }
                }
            }
        }
        catch (java.io.IOException | RuntimeException noMounts)
        {
            //not Linux, or no /proc: nothing to skip
        }
    }

    /** paths recorded so far */
    public long getEntries()
    {
        return recorded;
    }

    public long getHashed()
    {
        return hashed;
    }

    public long getReused()
    {
        return reused;
    }

    /** bytes read to hash files so far */
    public long getBytesHashed()
    {
        return bytesHashed;
    }

    /** which rule's start point it's walking: 1 to getRuleCount() */
    public int getRuleIndex()
    {
        return ruleIndex;
    }

    public int getRuleCount()
    {
        return ruleCount;
    }

    public String getCurrentRule()
    {
        return currentRule;
    }

    public String getCurrentPath()
    {
        return currentPath;
    }

    /** never scans path or anything under it - the client's own scans, which change with every scan */
    public void skip(Path path)
    {
        skipped.add(path.toAbsolutePath().normalize());
    }

    private boolean isSkipped(Path path)
    {
        for (Path skippedPath : skipped)
        {
            if (path.startsWith(skippedPath))
            {
                return true;
            }
        }
        return false;
    }

    /** scans; stops early (and says so in the scan's info) when cancelled says to */
    public ScanArchive scan(Progress progress, BooleanSupplier cancelled) throws IOException
    {
        long started = System.currentTimeMillis();
        scan.info.setProperty("policy", policy.getName());
        scan.info.setProperty("started", started + "");
        java.util.List<Rule> rules = policy.getRules();
        ruleCount = rules.size();
        for (Rule rule : rules)
        {
            ruleIndex++;
            currentRule = rule.start;
            Path start = Path.of(rule.start);
            if (Files.exists(start, LinkOption.NOFOLLOW_LINKS) == false)
            {
                continue;
            }
            Files.walkFileTree(start, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE, new SimpleFileVisitor<Path>()
            {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
                {
                    if (cancelled.getAsBoolean())
                    {
                        return FileVisitResult.TERMINATE;
                    }
                    String path = directory.toString();
                    //walked already, from a start point above this one
                    if (isSkipped(directory) || visitedDirectories.add(path) == false)
                    {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    Decision decision = policy.decide(path, true);
                    if (decision.watched)
                    {
                        record(directory, attributes, decision);
                        if (scan.entries.size() % 1000 == 0)
                        {
                            progress.scanned(scan.entries.size(), path);
                        }
                    }
                    return decision.descend ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                {
                    if (isSkipped(file))
                    {
                        return FileVisitResult.CONTINUE;
                    }
                    Decision decision = policy.decide(file.toString(), attributes.isDirectory());
                    if (decision.watched)
                    {
                        record(file, attributes, decision);
                        if (scan.entries.size() % 1000 == 0)
                        {
                            progress.scanned(scan.entries.size(), file.toString());
                        }
                    }
                    return cancelled.getAsBoolean() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exception)
                {
                    errors++;
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        scan.info.setProperty("finished", System.currentTimeMillis() + "");
        scan.info.setProperty("entries", scan.entries.size() + "");
        scan.info.setProperty("hashed", hashed + "");
        scan.info.setProperty("hashesReused", reused + "");
        scan.info.setProperty("archived", scan.content.size() + "");
        scan.info.setProperty("unreadable", errors + "");
        //paths the client leaves out itself, so the server drops them from the baseline rather than calling them removed
        scan.info.setProperty("skipped", String.join(";", skipped.stream().map(Path::toString).toList()));
        if (cancelled.getAsBoolean())
        {
            scan.info.setProperty("cancelled", "true");
        }
        progress.scanned(scan.entries.size(), "done");
        return scan;
    }

    private void record(Path file, BasicFileAttributes basic, Decision decision)
    {
        ScanEntry entry = new ScanEntry();
        entry.path = file.toString();
        currentPath = entry.path;
        entry.type = basic.isSymbolicLink() ? "symlink" : basic.isDirectory() ? "directory" : basic.isRegularFile() ? "file" : "other";
        entry.size = basic.isDirectory() ? 0 : basic.size();
        entry.mtime = basic.lastModifiedTime().toMillis();
        entry.criteria = decision.criteria.name;
        entry.attributes.addAll(decision.criteria.attributes);
        entry.growing = decision.criteria.growing;
        entry.severity = decision.severity;
        entry.autoApprove = decision.autoApprove;
        entry.secret = decision.secret;
        try
        {
            Map<String, Object> unix = Files.readAttributes(file, "unix:mode,uid,gid,owner,group,ctime,ino,nlink", LinkOption.NOFOLLOW_LINKS);
            entry.mode = String.format("%04o", ((Integer) unix.get("mode")) & 07777);
            entry.uid = unix.get("uid") + "";
            entry.gid = unix.get("gid") + "";
            entry.owner = unix.get("owner") == null ? "" : ((java.security.Principal) unix.get("owner")).getName();
            entry.group = unix.get("group") == null ? "" : ((java.security.Principal) unix.get("group")).getName();
            entry.ctime = ((FileTime) unix.get("ctime")).toMillis();
            entry.inode = unix.get("ino") + "";
            entry.links = (Integer) unix.get("nlink");
        }
        catch (UnsupportedOperationException | IllegalArgumentException | IOException exception)
        {
            //no unix view (not Linux): what the basic view has
        }
        try
        {
            if (basic.isSymbolicLink())
            {
                entry.target = Files.readSymbolicLink(file).toString();
            }
            else if (basic.isRegularFile() && entry.secret == false)
            {
                if (readable.test(file) == false)
                {
                    entry.secret = true; //the client's own policy never reads it
                }
                else if (entry.attributes.contains("sha256"))
                {
                    hash(file, entry, decision);
                }
            }
        }
        catch (IOException exception)
        {
            errors++;
        }
        scan.entries.put(entry.path, entry);
        recorded = scan.entries.size();
    }

    /** the file's hash - its previous one when it looks unchanged - and its content when it's archived */
    private void hash(Path file, ScanEntry entry, Decision decision) throws IOException
    {
        ScanEntry before = previous == null ? null : previous.entries.get(entry.path);
        boolean archive = decision.archive && entry.size <= decision.archiveLimit;
        if (before != null && before.sha256.isEmpty() == false && before.size == entry.size && before.mtime == entry.mtime && before.ctime == entry.ctime && before.inode.equals(entry.inode)
                && (archive == false || previous.content.containsKey(entry.path) || before.archived == false))
        {
            entry.sha256 = before.sha256;
            if (archive && previous.content.containsKey(entry.path))
            {
                scan.content.put(entry.path, previous.content.get(entry.path));
                entry.archived = true;
            }
            reused++;
            return;
        }
        MessageDigest digest;
        try
        {
            digest = MessageDigest.getInstance("SHA-256");
        }
        catch (java.security.NoSuchAlgorithmException noSuchAlgorithmException)
        {
            throw new IOException(noSuchAlgorithmException);
        }
        java.io.ByteArrayOutputStream kept = archive ? new java.io.ByteArrayOutputStream() : null;
        try (InputStream inputStream = Files.newInputStream(file))
        {
            byte[] buffer = new byte[1 << 16];
            int count;
            while ((count = inputStream.read(buffer)) >= 0)
            {
                digest.update(buffer, 0, count);
                bytesHashed += count;
                if (kept != null)
                {
                    kept.write(buffer, 0, count);
                    if (kept.size() > decision.archiveLimit)
                    {
                        kept = null; //it grew past the limit while being read
                    }
                }
            }
        }
        entry.sha256 = HexFormat.of().formatHex(digest.digest());
        hashed++;
        if (kept != null && isText(kept.toByteArray()))
        {
            scan.content.put(entry.path, kept.toByteArray());
            entry.archived = true;
        }
    }

    /** text: UTF-8 without NUL bytes */
    private boolean isText(byte[] content)
    {
        for (byte value : content)
        {
            if (value == 0)
            {
                return false;
            }
        }
        try
        {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content));
            return true;
        }
        catch (CharacterCodingException characterCodingException)
        {
            return false;
        }
    }
}
