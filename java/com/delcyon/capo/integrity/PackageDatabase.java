package com.delcyon.capo.integrity;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.zip.GZIPInputStream;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.ClientPackages;
import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Each client's package database - every file every installed package has, with its digest, mode, owner, group, link
 * target and what rpm -V checks of it - kept on the server, so which package a path is from, and whether it's as that
 * package installed it, is a lookup here rather than rpm run on the client again for every batch of paths.
 * <p>
 * The client sends it once (client:packages action="files", a gzipped dump fetched in pieces) and again only when what's
 * installed has changed: its fingerprint - each package and when it was installed - is asked for, at most every ten
 * minutes, and the dump fetched only when it differs. It's kept in the repository (clients/&lt;id&gt;/package-files.gz)
 * so a restart doesn't fetch it again, and in memory while there's room. A client without rpm, or from before this,
 * has none: callers then ask it the old way.
 */
public class PackageDatabase implements RepositoryDocuments
{
    public static final String FILE = "package-files.gz";
    /** how often what's installed is asked about, at most */
    static final long CHECK_MILLIS = 10 * 60 * 1000L;
    /** how long a client that can't send one isn't asked again */
    private static final long UNSUPPORTED_MILLIS = 60 * 60 * 1000L;
    /** making the dump lists every package's files: minutes on an old machine */
    private static final long DUMP_TIMEOUT = 25 * 60 * 1000L;
    private static final long FETCH_TIMEOUT = 120000;
    private static final int CHUNK = 2 * 1024 * 1024;

    /** one client's files: its lines sorted by path, in one block of bytes, and its #link directories */
    public static class Database
    {
        public final String fingerprint;
        /** when it was fetched from the client (ms) */
        public final long fetched;
        /** when what's installed was last found to be this (ms) */
        volatile long checked;
        private final byte[] text;
        /** where each line starts, in path order */
        private final int[] starts;
        /** a directory the database has as a symlink -> where it really is (/bin -> /usr/bin) */
        private final TreeMap<String, String> links = new TreeMap<String, String>();
        private final int packages;

        /** reads a dump (ClientPackages.packageFiles), gzipped */
        public Database(byte[] gzipped, long fetched) throws Exception
        {
            this.fetched = fetched;
            this.checked = fetched;
            byte[] raw;
            try (GZIPInputStream inputStream = new GZIPInputStream(new ByteArrayInputStream(gzipped)))
            {
                raw = inputStream.readAllBytes();
            }
            //each line's path and where it is in raw
            record Line(String path, int start, int end) {}
            List<Line> lines = new ArrayList<Line>();
            String header = null;
            java.util.Set<String> nevras = new java.util.HashSet<String>();
            int start = 0;
            while (start < raw.length)
            {
                int end = start;
                while (end < raw.length && raw[end] != '\n')
                {
                    end++;
                }
                if (end > start)
                {
                    String line = new String(raw, start, end - start, StandardCharsets.UTF_8);
                    if (line.startsWith(ClientPackages.PACKAGE_FILES_HEADER))
                    {
                        header = line;
                    }
                    else if (line.startsWith(ClientPackages.PACKAGE_FILES_LINK + "\t"))
                    {
                        String[] fields = line.split("\t", -1);
                        if (fields.length >= 3)
                        {
                            links.put(fields[1], fields[2]);
                        }
                    }
                    else if (line.startsWith("/"))
                    {
                        int tab = line.indexOf('\t');
                        if (tab > 0)
                        {
                            lines.add(new Line(line.substring(0, tab), start, end));
                            int next = line.indexOf('\t', tab + 1);
                            nevras.add(next > 0 ? line.substring(tab + 1, next) : "");
                        }
                    }
                }
                start = end + 1;
            }
            if (header == null)
            {
                throw new IllegalArgumentException("Not a package files dump: it has no " + ClientPackages.PACKAGE_FILES_HEADER + " line");
            }
            String[] headerFields = header.split("\t");
            fingerprint = headerFields.length > 1 ? headerFields[1] : "";
            packages = nevras.size();
            lines.sort((one, other) -> one.path().compareTo(other.path()));
            ByteArrayOutputStream sorted = new ByteArrayOutputStream(raw.length);
            starts = new int[lines.size()];
            for (int index = 0; index < lines.size(); index++)
            {
                Line line = lines.get(index);
                starts[index] = sorted.size();
                sorted.write(raw, line.start(), line.end() - line.start());
                sorted.write('\n');
            }
            text = sorted.toByteArray();
        }

        /** how many files (a file two packages have counts twice) */
        public int files()
        {
            return starts.length;
        }

        public int packages()
        {
            return packages;
        }

        public long checked()
        {
            return checked;
        }

        /**
         * the packages' lines for a path - path (as asked), package, header digest, algorithm, digest, mode, user, group,
         * config, link target, verify flags, ghost - none for a path no package has. A path under a directory the
         * database has as a symlink is looked for where it really is too.
         */
        public List<String[]> lines(String path)
        {
            List<String[]> found = linesAt(path, path);
            if (found.isEmpty())
            {
                for (String candidate = parent(path); candidate != null; candidate = parent(candidate))
                {
                    String real = links.get(candidate);
                    if (real != null)
                    {
                        found = linesAt(real + path.substring(candidate.length()), path);
                        break;
                    }
                }
            }
            return found;
        }

        private String parent(String path)
        {
            int slash = path.lastIndexOf('/');
            return slash <= 0 ? null : path.substring(0, slash);
        }

        private List<String[]> linesAt(String path, String asked)
        {
            int low = 0;
            int high = starts.length - 1;
            int first = -1;
            while (low <= high)
            {
                int middle = (low + high) >>> 1;
                int comparison = pathAt(middle).compareTo(path);
                if (comparison < 0)
                {
                    low = middle + 1;
                }
                else
                {
                    if (comparison == 0)
                    {
                        first = middle;
                    }
                    high = middle - 1;
                }
            }
            if (first < 0)
            {
                return List.of();
            }
            List<String[]> found = new ArrayList<String[]>();
            for (int index = first; index < starts.length && pathAt(index).equals(path); index++)
            {
                int end = index + 1 < starts.length ? starts[index + 1] - 1 : text.length - 1;
                String[] fields = new String(text, starts[index], end - starts[index], StandardCharsets.UTF_8).split("\t", -1);
                fields[0] = asked;
                found.add(fields);
            }
            return found;
        }

        private String pathAt(int index)
        {
            int end = starts[index];
            while (text[end] != '\t' && text[end] != '\n')
            {
                end++;
            }
            return new String(text, starts[index], end - starts[index], StandardCharsets.UTF_8);
        }
    }

    private final OnDemandService onDemandService;
    private final Map<String, java.lang.ref.SoftReference<Database>> loaded = new ConcurrentHashMap<String, java.lang.ref.SoftReference<Database>>();
    /** clients that couldn't send one, and when they said so */
    private final Map<String, Long> unsupported = new ConcurrentHashMap<String, Long>();
    private final Map<String, Object> locks = new ConcurrentHashMap<String, Object>();

    public PackageDatabase(OnDemandService onDemandService)
    {
        this.onDemandService = onDemandService;
    }

    /**
     * A client's package files, up to date: fetched when there's none, or when what's installed has changed since
     * (asked at most every ten minutes). null for a client that can't send them (no rpm, or a release from before
     * this) - or that isn't connected and hasn't sent them before.
     */
    public Database get(String clientID) throws Exception
    {
        synchronized (locks.computeIfAbsent(clientID, id -> new Object()))
        {
            Database database = kept(clientID);
            if (database != null && System.currentTimeMillis() - database.checked < CHECK_MILLIS)
            {
                return database;
            }
            Long refused = unsupported.get(clientID);
            if (refused != null && System.currentTimeMillis() - refused < UNSUPPORTED_MILLIS)
            {
                return null;
            }
            String have = database == null ? "" : database.fingerprint;
            Element answer;
            try
            {
                answer = onDemandService.ask(clientID, session -> session.packageFiles(have, "", 0, 0), DUMP_TIMEOUT);
            }
            catch (IllegalArgumentException cannot)
            {
                //an older client (unknown package action), or no rpm
                CapoApplication.logger.log(Level.INFO, clientID + " can't send its package files (" + cannot.getMessage() + "); asking it path by path");
                unsupported.put(clientID, System.currentTimeMillis());
                return null;
            }
            catch (Exception exception)
            {
                //not connected: what was fetched before, if anything
                CapoApplication.logger.log(Level.INFO, "Couldn't ask " + clientID + " whether its packages have changed: " + exception);
                return database;
            }
            if ("true".equals(answer.getAttribute("unchanged")) && database != null)
            {
                database.checked = System.currentTimeMillis();
                return database;
            }
            String fingerprint = answer.getAttribute("fingerprint");
            long size = Long.parseLong(answer.getAttribute("size"));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream((int) Math.min(size, Integer.MAX_VALUE - 8));
            while (bytes.size() < size)
            {
                long offset = bytes.size();
                Element chunk = onDemandService.ask(clientID, session -> session.packageFiles("", fingerprint, offset, CHUNK), FETCH_TIMEOUT);
                Element content = (Element) chunk.getElementsByTagName("content").item(0);
                byte[] piece = content == null ? new byte[0] : Base64.getDecoder().decode(content.getTextContent().trim());
                if (piece.length == 0)
                {
                    throw new IllegalStateException(clientID + "'s package files ended at " + offset + " of " + size + " bytes");
                }
                bytes.write(piece);
            }
            byte[] gzipped = bytes.toByteArray();
            if (HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(gzipped)).equals(answer.getAttribute("sha256")) == false)
            {
                throw new IllegalStateException(clientID + "'s package files don't match the SHA-256 it gave");
            }
            database = new Database(gzipped, System.currentTimeMillis());
            writeBytes(uri(clientID), gzipped);
            loaded.put(clientID, new java.lang.ref.SoftReference<Database>(database));
            unsupported.remove(clientID);
            CapoApplication.logger.log(Level.INFO, "Fetched " + clientID + "'s package files: " + database.files() + " files of " + database.packages() + " packages, " + gzipped.length + " bytes");
            return database;
        }
    }

    /** what's kept of a client's, without asking it anything; null for none */
    public Database kept(String clientID) throws Exception
    {
        java.lang.ref.SoftReference<Database> reference = loaded.get(clientID);
        Database database = reference == null ? null : reference.get();
        if (database == null && exists(uri(clientID)))
        {
            //checked: not since it was read back
            try
            {
                database = new Database(readBytes(uri(clientID)), 0);
            }
            catch (IllegalArgumentException olderFormat)
            {
                //kept by an earlier release: fetched again
                return null;
            }
            database.checked = 0;
            loaded.put(clientID, new java.lang.ref.SoftReference<Database>(database));
        }
        return database;
    }

    private String uri(String clientID)
    {
        if (clientID == null || clientID.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a client id: " + clientID);
        }
        return IntegrityService.CLIENTS + "/" + clientID + "/" + FILE;
    }
}
