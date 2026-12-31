package com.delcyon.capo.client;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.integrity.IntegrityPolicy;
import com.delcyon.capo.integrity.IntegrityScanner;
import com.delcyon.capo.integrity.ScanArchive;

/**
 * A client's integrity scans: the server starts one with its effective policy (client:scan), the scan runs here in the
 * background, and the server asks how it's going and fetches the result in pieces - so a long scan never holds a
 * connection open. Scans are kept in ${capo.dir}/integrity/&lt;id&gt;.zip; the last finished one stays, for its hashes.
 */
public class ClientIntegrity
{
    public static final String INTEGRITY_DIRECTORY = "integrity";

    public enum Status
    {
        running, done, failed, cancelled, unknown
    }

    private final File directory;
    private final ClientPolicy clientPolicy;
    private String scanID;
    private volatile Status status = Status.unknown;
    private volatile long entries;
    private volatile String currentPath = "";
    private volatile String error = "";
    private volatile long started;
    private volatile long finished;
    private volatile String sha256 = "";
    /** the running (or last) scan, for its progress */
    private volatile IntegrityScanner scanner;
    /** the running scan is to stop */
    private volatile boolean cancel;

    public ClientIntegrity(File directory, ClientPolicy clientPolicy)
    {
        this.directory = directory;
        this.clientPolicy = clientPolicy;
    }

    /** starts a scan in the background; refused while another is running */
    public synchronized void start(String id, IntegrityPolicy policy)
    {
        if (id == null || id.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a scan id: " + id);
        }
        if (status == Status.running)
        {
            throw new IllegalStateException("Scan " + scanID + " is still running");
        }
        scanID = id;
        cancel = false;
        status = Status.running;
        entries = 0;
        error = "";
        sha256 = "";
        started = System.currentTimeMillis();
        finished = 0;
        Thread thread = new Thread(() -> run(id, policy), "integrity scan " + id);
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private void run(String id, IntegrityPolicy policy)
    {
        try
        {
            directory.mkdirs();
            File previousFile = lastFinishedScan(id);
            ScanArchive previous = null;
            if (previousFile != null)
            {
                try
                {
                    previous = new ScanArchive(Files.readAllBytes(previousFile.toPath()));
                }
                catch (IOException ioException)
                {
                    CapoApplication.logger.log(Level.WARNING, "Couldn't read the previous scan " + previousFile + "; hashing everything", ioException);
                }
            }
            IntegrityScanner scanner = new IntegrityScanner(policy, path -> clientPolicy.canRead(path.toFile()), previous);
            scanner.setMd5(CapoApplication.getApplication() instanceof CapoClient client && client.getPackages().usesMd5Digests());
            scanner.skip(directory.getCanonicalFile().toPath());
            //and the copies client:write keeps of what it replaced
            scanner.skip(new File(directory.getCanonicalFile().getParentFile(), com.delcyon.capo.controller.elements.WriteElement.BACKUPS).toPath());
            //and the live snapshots the server asks for
            scanner.skip(new File(directory.getCanonicalFile().getParentFile(), ClientSnapshots.SNAPSHOTS_DIRECTORY).toPath());
            this.scanner = scanner;
            ScanArchive scan = scanner.scan((count, path) -> {
                entries = count;
                currentPath = path;
            }, () -> cancel);
            if (cancel)
            {
                CapoApplication.logger.log(Level.INFO, "Integrity scan " + id + " cancelled after " + scanner.getEntries() + " paths");
                error = "cancelled";
                finished = System.currentTimeMillis();
                status = Status.cancelled;
                return;
            }
            scan.info.setProperty("id", id);
            File partial = new File(directory, id + ".zip.partial");
            try (FileOutputStream outputStream = new FileOutputStream(partial))
            {
                scan.write(outputStream);
            }
            File file = scanFile(id);
            Files.move(partial.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            sha256 = sha256(file);
            entries = scan.entries.size();
            finished = System.currentTimeMillis();
            status = Status.done;
            CapoApplication.logger.log(Level.INFO, "Integrity scan " + id + ": " + scan.entries.size() + " paths, " + scan.info.getProperty("hashed") + " hashed, " + scan.info.getProperty("hashesReused") + " hashes reused, in "
                    + (finished - started) / 1000 + " s");
        }
        catch (Throwable throwable)
        {
            CapoApplication.logger.log(Level.WARNING, "Integrity scan " + id + " failed", throwable);
            error = throwable.toString();
            finished = System.currentTimeMillis();
            status = Status.failed;
        }
    }

    /** stops scan id, if it's the one running; nothing of it is kept */
    public void cancel(String id)
    {
        if (id.equals(scanID) && status == Status.running)
        {
            cancel = true;
        }
    }

    /** how scan id is going: unknown for one this client hasn't run (or since restarted from) */
    public Status getStatus(String id)
    {
        if (id.equals(scanID))
        {
            return status;
        }
        return scanFile(id).isFile() ? Status.done : Status.unknown;
    }

    public long getEntries()
    {
        return entries;
    }

    public String getCurrentPath()
    {
        return currentPath;
    }

    /** the running (or last) scan's scanner, for how far it's got; null before the first */
    public IntegrityScanner getScanner()
    {
        return scanner;
    }

    public String getError()
    {
        return error;
    }

    public long getElapsed()
    {
        return (finished == 0 ? System.currentTimeMillis() : finished) - started;
    }

    /** a finished scan's size (bytes) */
    public long getSize(String id)
    {
        return scanFile(id).length();
    }

    public String getSha256(String id) throws IOException
    {
        return id.equals(scanID) && sha256.isEmpty() == false ? sha256 : sha256(scanFile(id));
    }

    /** up to length bytes of a finished scan, from offset */
    public byte[] read(String id, long offset, int length) throws IOException
    {
        if (getStatus(id) != Status.done)
        {
            throw new IllegalStateException("Scan " + id + " isn't finished");
        }
        try (RandomAccessFile file = new RandomAccessFile(scanFile(id), "r"))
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

    /** the server has scan id: removes every other scan, keeping that one for the next scan's hashes */
    public void keepOnly(String id)
    {
        File[] files = directory.listFiles((parent, name) -> name.endsWith(".zip") || name.endsWith(".zip.partial"));
        if (files != null && scanFile(id).isFile())
        {
            for (File file : files)
            {
                if (file.getName().equals(id + ".zip") == false && (status != Status.running || file.getName().startsWith(scanID) == false))
                {
                    file.delete();
                }
            }
        }
    }

    /** the newest finished scan other than id, or null */
    private File lastFinishedScan(String id)
    {
        File[] files = directory.listFiles((parent, name) -> name.endsWith(".zip") && name.equals(id + ".zip") == false);
        File newest = null;
        if (files != null)
        {
            for (File file : files)
            {
                if (newest == null || file.lastModified() > newest.lastModified())
                {
                    newest = file;
                }
            }
        }
        return newest;
    }

    private File scanFile(String id)
    {
        return new File(directory, id + ".zip");
    }

    private String sha256(File file) throws IOException
    {
        try (InputStream inputStream = Files.newInputStream(file.toPath()))
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1 << 16];
            int count;
            while ((count = inputStream.read(buffer)) >= 0)
            {
                digest.update(buffer, 0, count);
            }
            return HexFormat.of().formatHex(digest.digest());
        }
        catch (java.security.NoSuchAlgorithmException noSuchAlgorithmException)
        {
            throw new IOException(noSuchAlgorithmException);
        }
    }
}
