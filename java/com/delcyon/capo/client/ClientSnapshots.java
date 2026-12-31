package com.delcyon.capo.client;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.integrity.IntegrityPolicy;
import com.delcyon.capo.integrity.IntegrityScanner;
import com.delcyon.capo.integrity.ScanArchive;
import com.delcyon.capo.integrity.ScanEntry;
import java.util.List;

/**
 * Live snapshots the server asks for (a Compare's "now" side): each runs here in the background and is written to
 * ${capo.dir}/snapshots/&lt;id&gt;.zip, and the server asks how it's going, fetches it in pieces and then discards it -
 * so a snapshot of a whole filesystem never holds a connection open, and can be cancelled. Snapshots nobody fetched
 * are removed an hour after they finish, and all of them when the client starts.
 */
public class ClientSnapshots
{
    public static final String SNAPSHOTS_DIRECTORY = "snapshots";
    private static final long ABANDONED_MILLIS = 60 * 60 * 1000L;
    /**
     * what the last snapshots found (entries only, no content), so a file that's the same size, times and inode keeps
     * its hash instead of being read again; kept across restarts
     */
    static final String HASHES = "hashes.zip";
    /** the most paths remembered; past it, only the last snapshot's */
    private static final int MAXIMUM_REMEMBERED = 3000000;
    private final Object hashesLock = new Object();
    /** a listing smaller than this (a file looked at) isn't worth remembering */
    private static final int REMEMBER_FROM = 100;
    /** the remembered hashes as last read or written, and the file's time then */
    private java.lang.ref.SoftReference<ScanArchive> rememberedCache = new java.lang.ref.SoftReference<ScanArchive>(null);
    private long rememberedTime;

    public enum Status
    {
        running, done, failed, cancelled, unknown
    }

    /** one snapshot, running or finished */
    public class Snapshot
    {
        public final String id;
        private volatile Status status = Status.running;
        private volatile IntegrityScanner scanner;
        private volatile boolean cancel;
        private volatile String error = "";
        private volatile long entries;
        private volatile String sha256 = "";
        private final long started = System.currentTimeMillis();
        private volatile long finished;

        Snapshot(String id)
        {
            this.id = id;
        }

        public Status getStatus()
        {
            return status;
        }

        public String getError()
        {
            return error;
        }

        /** paths so far, or in all once done */
        public long getEntries()
        {
            IntegrityScanner running = scanner;
            return status == Status.running && running != null ? running.getEntries() : entries;
        }

        public String getCurrentPath()
        {
            IntegrityScanner running = scanner;
            return status == Status.running && running != null ? running.getCurrentPath() : "";
        }

        public long getElapsed()
        {
            return (finished == 0 ? System.currentTimeMillis() : finished) - started;
        }

        public long getSize()
        {
            return file(id).length();
        }

        public String getSha256()
        {
            return sha256;
        }
    }

    private final File directory;
    private final File integrityDirectory;
    private final ClientPolicy clientPolicy;
    private final ConcurrentHashMap<String, Snapshot> snapshots = new ConcurrentHashMap<String, Snapshot>();

    public ClientSnapshots(File integrityDirectory, ClientPolicy clientPolicy)
    {
        this.integrityDirectory = integrityDirectory;
        this.directory = new File(integrityDirectory.getAbsoluteFile().getParentFile(), SNAPSHOTS_DIRECTORY);
        this.clientPolicy = clientPolicy;
        //what a previous run left behind is nobody's
        File[] leftOver = directory.listFiles();
        if (leftOver != null)
        {
            for (File file : leftOver)
            {
                if (file.getName().equals(HASHES) == false)
                {
                    file.delete();
                }
            }
        }
    }

    /** where snapshots are kept: not part of the machine, so scans skip it */
    public File getDirectory()
    {
        return directory;
    }

    /** starts snapshot id of what policy covers, in the background */
    public Snapshot start(String id, IntegrityPolicy policy)
    {
        if (id == null || id.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a snapshot id: " + id);
        }
        removeAbandoned();
        Snapshot snapshot = new Snapshot(id);
        if (snapshots.putIfAbsent(id, snapshot) != null)
        {
            throw new IllegalStateException("Snapshot " + id + " already exists");
        }
        Thread thread = new Thread(() -> run(snapshot, policy), "snapshot " + id);
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
        return snapshot;
    }

    private void run(Snapshot snapshot, IntegrityPolicy policy)
    {
        File partial = new File(directory, snapshot.id + ".zip.partial");
        try
        {
            directory.mkdirs();
            IntegrityScanner scanner = new IntegrityScanner(policy, path -> clientPolicy.canRead(path.toFile()), rememberedHashes());
            scanner.setMd5(CapoApplication.getApplication() instanceof CapoClient client && client.getPackages().usesMd5Digests());
            //capo's own working files aren't part of the machine
            File integrity = integrityDirectory.getCanonicalFile();
            scanner.skip(integrity.toPath());
            scanner.skip(new File(integrity.getParentFile(), com.delcyon.capo.controller.elements.WriteElement.BACKUPS).toPath());
            scanner.skip(directory.getCanonicalFile().toPath());
            snapshot.scanner = scanner;
            ScanArchive archive = scanner.scan((count, path) -> {}, () -> snapshot.cancel);
            if (snapshot.cancel)
            {
                snapshot.status = Status.cancelled;
                return;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (OutputStream outputStream = new DigestOutputStream(new FileOutputStream(partial), digest))
            {
                archive.write(outputStream);
            }
            Files.move(partial.toPath(), file(snapshot.id).toPath(), StandardCopyOption.REPLACE_EXISTING);
            snapshot.sha256 = HexFormat.of().formatHex(digest.digest());
            remember(archive, policy);
            snapshot.entries = archive.entries.size();
            snapshot.status = snapshot.cancel ? Status.cancelled : Status.done;
        }
        catch (Throwable throwable)
        {
            CapoApplication.logger.log(Level.WARNING, "Snapshot " + snapshot.id + " failed", throwable);
            snapshot.error = throwable.toString();
            snapshot.status = Status.failed;
        }
        finally
        {
            snapshot.finished = System.currentTimeMillis();
            snapshot.scanner = null;
            partial.delete();
            if (snapshot.status == Status.cancelled)
            {
                file(snapshot.id).delete();
            }
        }
    }

    /** what earlier snapshots found, for their hashes; null for nothing (or unreadable) */
    ScanArchive rememberedHashes()
    {
        synchronized (hashesLock)
        {
            File file = new File(directory, HASHES);
            if (file.exists() == false)
            {
                return null;
            }
            ScanArchive cached = rememberedCache.get();
            if (cached != null && rememberedTime == file.lastModified())
            {
                return cached;
            }
            try
            {
                ScanArchive read = new ScanArchive(Files.readAllBytes(file.toPath()));
                rememberedCache = new java.lang.ref.SoftReference<ScanArchive>(read);
                rememberedTime = file.lastModified();
                return read;
            }
            catch (IOException ioException)
            {
                CapoApplication.logger.log(Level.INFO, "Couldn't read the remembered hashes; hashing everything", ioException);
                file.delete();
                return null;
            }
        }
    }

    /** what a finished snapshot found, beside what's remembered of the rest: what's under its rules is replaced */
    void remember(ScanArchive archive, IntegrityPolicy policy)
    {
        if (archive.entries.size() < REMEMBER_FROM)
        {
            return;
        }
        synchronized (hashesLock)
        {
            try
            {
                ScanArchive remembered = rememberedHashes();
                ScanArchive kept = new ScanArchive();
                if (remembered != null && remembered.entries.size() + archive.entries.size() <= MAXIMUM_REMEMBERED)
                {
                    List<String> starts = new java.util.ArrayList<String>();
                    for (IntegrityPolicy.Rule rule : policy.getRules())
                    {
                        starts.add(rule.start);
                    }
                    for (ScanEntry entry : remembered.entries.values())
                    {
                        if (starts.stream().noneMatch(start -> start.equals("/") || entry.path.equals(start) || entry.path.startsWith(start + "/")))
                        {
                            kept.entries.put(entry.path, entry);
                        }
                    }
                }
                for (ScanEntry entry : archive.entries.values())
                {
                    if (entry.sha256.isEmpty() == false)
                    {
                        kept.entries.put(entry.path, entry);
                    }
                }
                File partial = new File(directory, HASHES + ".partial");
                try (OutputStream outputStream = new FileOutputStream(partial))
                {
                    kept.write(outputStream);
                }
                File file = new File(directory, HASHES);
                Files.move(partial.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                rememberedCache = new java.lang.ref.SoftReference<ScanArchive>(kept);
                rememberedTime = file.lastModified();
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.INFO, "Couldn't remember the snapshot's hashes", exception);
            }
        }
    }

    /** snapshot id, or null for one this client doesn't have (never started, discarded, or since restarted) */
    public Snapshot get(String id)
    {
        return snapshots.get(id);
    }

    /** up to length bytes of finished snapshot id, from offset */
    public byte[] read(String id, long offset, int length) throws IOException
    {
        Snapshot snapshot = snapshots.get(id);
        if (snapshot == null || snapshot.status != Status.done)
        {
            throw new IllegalStateException("Snapshot " + id + " isn't finished");
        }
        try (RandomAccessFile file = new RandomAccessFile(file(id), "r"))
        {
            if (offset >= file.length())
            {
                return new byte[0];
            }
            byte[] chunk = new byte[(int) Math.min(length, file.length() - offset)];
            file.seek(offset);
            file.readFully(chunk);
            return chunk;
        }
    }

    /** stops snapshot id (if it's still running) and discards it */
    public void cancel(String id)
    {
        Snapshot snapshot = snapshots.get(id);
        if (snapshot != null)
        {
            snapshot.cancel = true;
            if (snapshot.status != Status.running)
            {
                discard(id);
            }
        }
    }

    /** the server has it (or doesn't want it): gone */
    public void discard(String id)
    {
        Snapshot snapshot = snapshots.remove(id);
        if (snapshot != null)
        {
            snapshot.cancel = true;
        }
        file(id).delete();
    }

    private void removeAbandoned()
    {
        long now = System.currentTimeMillis();
        for (Snapshot snapshot : snapshots.values())
        {
            if (snapshot.finished != 0 && now - snapshot.finished > ABANDONED_MILLIS)
            {
                discard(snapshot.id);
            }
        }
    }

    private File file(String id)
    {
        return new File(directory, id + ".zip");
    }
}
