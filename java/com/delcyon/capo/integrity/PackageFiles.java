package com.delcyon.capo.integrity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.regex.Pattern;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.RepositoryDocuments;
import com.delcyon.capo.util.PathGlobs;

/**
 * A client's files beside what its packages say they should be - to find what people made or edited there, to take
 * into the library. Its last integrity scan (every file it watches, with its sha256, mode and owner), under the
 * directories asked about, against the client's package database (asked which package each file is from, and what
 * that package installed it as): files no package has, files changed from their package, and those that can't be
 * told (a package that gives no sha256, or a file the scan didn't hash). Files just as their package has them are
 * only counted. Runs in the background; the last result is kept as integrity/clients/&lt;id&gt;/package-files.xml.
 */
public class PackageFiles implements RepositoryDocuments, PathGlobs, com.delcyon.capo.security.Secured
{
    public static final String FILE = "package-files.xml";
    /** where people usually make or edit files */
    public static final String DEFAULT_UNDER = "/etc, /opt, /usr/local, /srv, /root, /home, /var/spool/cron, /var/www";

    public enum Kind
    {
        /** no installed package has it: made here */
        unpackaged,
        /** from a package, but not as it installed it: edited, or its mode or owner changed */
        differs,
        /** from a package that can't say (dpkg's, or no sha256), or the scan didn't hash it */
        unknown
    }

    /** a file that isn't just as its package has it */
    public static class Found
    {
        public String path = "";
        public Kind kind = Kind.unknown;
        /** its packages, name-version-release.arch, comma separated */
        public String packages = "";
        /** what differs, or why it can't be told */
        public String why = "";
        /** its package calls it a config file: expected to be edited */
        public boolean config;
        public String type = "";
        public String mode = "";
        public String owner = "";
        public String group = "";
        public long size;
    }

    public static class Result
    {
        public long when;
        public String scan = "";
        public String under = "";
        /** files looked at, and how many of them are just as their package has them */
        public int looked;
        public int matched;
        public final List<Found> found = new ArrayList<Found>();
        /** why it couldn't look ("" when it did) */
        public String problem = "";

        public long count(Kind kind)
        {
            return found.stream().filter(one -> one.kind == kind).count();
        }
    }

    /** how a look that's running is going */
    public static class Progress
    {
        public final long started = System.currentTimeMillis();
        public volatile String doing = "starting";
        public volatile int done;
        public volatile int total;
    }

    private final IntegrityService integrity;
    private final Map<String, Progress> running = new ConcurrentHashMap<String, Progress>();

    public PackageFiles(IntegrityService integrity)
    {
        this.integrity = integrity;
    }

    /** the look running on a client now, or null */
    public Progress getProgress(String clientID)
    {
        return running.get(clientID);
    }

    /** starts looking, in the background: under is the directories (or globs), comma separated */
    public synchronized Progress start(String clientID, String under)
    {
        if (running.containsKey(clientID))
        {
            throw new IllegalStateException("Already looking at " + clientID + "'s files");
        }
        Progress progress = new Progress();
        running.put(clientID, progress);
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        Thread thread = new Thread(carry(() -> {
            Result result;
            try
            {
                result = look(clientID, under, progress);
            }
            catch (Exception exception)
            {
                result = new Result();
                result.when = System.currentTimeMillis();
                result.under = under;
                result.problem = exception.getMessage() == null ? exception.toString() : exception.getMessage();
                if (exception instanceof IllegalStateException == false)
                {
                    CapoApplication.logger.log(Level.WARNING, "Couldn't compare " + clientID + "'s files with its packages", exception);
                }
            }
            try
            {
                write(clientID, result);
                CapoApplication.logger.log(Level.INFO, "Files vs packages on " + clientID + ": " + (result.problem.isEmpty() ? result.looked + " files, " + result.count(Kind.unpackaged) + " from no package, " + result.count(Kind.differs) + " changed from theirs, " + result.count(Kind.unknown) + " can't tell" : result.problem));
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't keep " + clientID + "'s files vs packages", exception);
            }
            finally
            {
                running.remove(clientID);
            }
        }), "package files " + clientID);
        thread.setDaemon(true);
        thread.start();
        return progress;
    }

    private Result look(String clientID, String under, Progress progress) throws Exception
    {
        progress.doing = "reading its last scan";
        ScanArchive scan = integrity.getArchive(clientID, false);
        List<Pattern> patterns = underPatterns(under);
        List<ScanEntry> files = new ArrayList<ScanEntry>();
        for (ScanEntry entry : scan.entries.values())
        {
            if ("directory".equals(entry.type) == false && (patterns.isEmpty() || patterns.stream().anyMatch(pattern -> pattern.matcher(entry.path).matches())))
            {
                files.add(entry);
            }
        }
        progress.total = files.size();
        progress.doing = "asking it which packages they're from";
        List<String> paths = files.stream().map(entry -> entry.path).toList();
        Map<String, List<String[]>> owners = integrity.owners(clientID, paths, done -> progress.done = done);
        progress.doing = "comparing";
        Result result = compare(files, owners);
        result.when = System.currentTimeMillis();
        result.under = under;
        result.scan = integrity.getTracking(clientID).getAttribute("lastScan");
        return result;
    }

    /** the files beside their packages' lines (path -> lines: path, package, header, algorithm, digest, mode, user, group, config) */
    Result compare(Collection<ScanEntry> files, Map<String, List<String[]>> owners) throws Exception
    {
        Document scratch = javax.xml.parsers.DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().newDocument();
        Result result = new Result();
        for (ScanEntry entry : files)
        {
            result.looked++;
            List<String[]> lines = owners.get(entry.path);
            Found found = new Found();
            found.path = entry.path;
            found.type = entry.type;
            found.mode = entry.mode;
            found.owner = entry.owner;
            found.group = entry.group;
            found.size = entry.size;
            if (lines == null || lines.isEmpty())
            {
                found.kind = Kind.unpackaged;
                found.why = "no installed package has it";
                result.found.add(found);
                continue;
            }
            //what judge looks at: the file as the scan found it
            Element change = scratch.createElement("change");
            change.setAttribute("kind", "changed");
            change.setAttribute("type", entry.type);
            change.setAttribute("now.sha256", entry.sha256);
            change.setAttribute("now.mode", entry.mode);
            change.setAttribute("now.owner", entry.owner);
            change.setAttribute("now.group", entry.group);
            //a path shared by packages is as it should be if it's as any of them has it
            IntegrityService.PackageMatch best = null;
            String why = "";
            List<String> names = new ArrayList<String>();
            for (String[] line : lines)
            {
                names.add(line[1]);
                found.config |= "true".equals(line[8]);
                String[] judged = integrity.judge(change, line);
                IntegrityService.PackageMatch match = IntegrityService.PackageMatch.valueOf(judged[0]);
                if (best == null || match.ordinal() < best.ordinal())
                {
                    best = match;
                    why = judged[1];
                }
            }
            if (best == IntegrityService.PackageMatch.matches)
            {
                result.matched++;
                continue;
            }
            found.kind = best == IntegrityService.PackageMatch.differs ? Kind.differs : Kind.unknown;
            found.packages = String.join(",", names);
            found.why = why;
            result.found.add(found);
        }
        return result;
    }

    /** the directories (a plain path: it and everything under it) or globs, comma separated; none is everything */
    public List<Pattern> underPatterns(String under)
    {
        List<Pattern> patterns = new ArrayList<Pattern>();
        for (String one : (under == null ? "" : under).split(","))
        {
            one = one.trim();
            if (one.isEmpty())
            {
                continue;
            }
            if (one.matches(".*[*?].*") == false && one.startsWith("/"))
            {
                String directory = one.replaceAll("/+$", "");
                patterns.add(pathPattern((directory.isEmpty() ? "" : directory) + "/**"));
            }
            else
            {
                patterns.add(pathPattern(one));
            }
        }
        return patterns;
    }

    // ===================================== kept =====================================

    private String uri(String clientID)
    {
        if (clientID == null || clientID.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a client id: " + clientID);
        }
        return IntegrityService.CLIENTS + "/" + clientID + "/" + FILE;
    }

    /** the last look at a client's files, or null when there's been none */
    public Result latest(String clientID) throws Exception
    {
        if (exists(uri(clientID)) == false)
        {
            return null;
        }
        Document document = readDocument(uri(clientID));
        if (document == null)
        {
            return null;
        }
        Element root = document.getDocumentElement();
        Result result = new Result();
        result.when = number(root.getAttribute("when"));
        result.scan = root.getAttribute("scan");
        result.under = root.getAttribute("under");
        result.looked = (int) number(root.getAttribute("looked"));
        result.matched = (int) number(root.getAttribute("matched"));
        result.problem = root.getAttribute("problem");
        NodeList nodes = root.getElementsByTagName("file");
        for (int index = 0; index < nodes.getLength(); index++)
        {
            Element element = (Element) nodes.item(index);
            Found found = new Found();
            found.path = element.getAttribute("path");
            try
            {
                found.kind = Kind.valueOf(element.getAttribute("kind"));
            }
            catch (IllegalArgumentException unknown)
            {
                found.kind = Kind.unknown;
            }
            found.packages = element.getAttribute("packages");
            found.why = element.getAttribute("why");
            found.config = "true".equals(element.getAttribute("config"));
            found.type = element.getAttribute("type");
            found.mode = element.getAttribute("mode");
            found.owner = element.getAttribute("owner");
            found.group = element.getAttribute("group");
            found.size = number(element.getAttribute("size"));
            result.found.add(found);
        }
        return result;
    }

    private void write(String clientID, Result result) throws Exception
    {
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element root = document.createElement("packageFiles");
        document.appendChild(root);
        root.setAttribute("when", result.when + "");
        root.setAttribute("scan", result.scan);
        root.setAttribute("under", result.under);
        root.setAttribute("looked", result.looked + "");
        root.setAttribute("matched", result.matched + "");
        if (result.problem.isEmpty() == false)
        {
            root.setAttribute("problem", result.problem);
        }
        for (Found found : result.found)
        {
            Element element = document.createElement("file");
            element.setAttribute("path", found.path);
            element.setAttribute("kind", found.kind.toString());
            if (found.packages.isEmpty() == false)
            {
                element.setAttribute("packages", found.packages);
            }
            element.setAttribute("why", found.why);
            if (found.config)
            {
                element.setAttribute("config", "true");
            }
            element.setAttribute("type", found.type);
            element.setAttribute("mode", found.mode);
            element.setAttribute("owner", found.owner);
            element.setAttribute("group", found.group);
            element.setAttribute("size", found.size + "");
            root.appendChild(element);
        }
        writeDocument(uri(clientID), document);
    }

    private long number(String text)
    {
        try
        {
            return text.isEmpty() ? 0 : Long.parseLong(text);
        }
        catch (NumberFormatException notOne)
        {
            return 0;
        }
    }
}
