package com.delcyon.capo.resources;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import org.w3c.dom.Element;

import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Clients' installed packages, a resource capo manages: read from a client (client:packages, a fixed read-only query),
 * kept in the repository as snapshots (clients/&lt;client&gt;/packages/&lt;time&gt;.tsv, the last few), and compared
 * between clients by name and architecture - a package installed in more than one version (kernels) compared as its
 * set of versions.
 */
public class PackageService implements RepositoryDocuments
{
    public static final String PACKAGES = "packages";
    private static final int KEPT = 10;
    private static final long TIMEOUT = 180000;

    /** one installed package */
    public static class InstalledPackage
    {
        public final String name;
        public final String epoch;
        public final String version;
        public final String release;
        public final String arch;
        public final String vendor;
        /** seconds, 0 when the package manager doesn't say */
        public final long installTime;
        public final String summary;

        InstalledPackage(String line)
        {
            String[] fields = line.split("\t", -1);
            if (fields.length < 8)
            {
                throw new IllegalArgumentException("Not a package line: " + line);
            }
            name = fields[0];
            epoch = fields[1];
            version = fields[2];
            release = fields[3];
            arch = fields[4];
            vendor = fields[5];
            installTime = fields[6].isEmpty() ? 0 : Long.parseLong(fields[6].trim());
            summary = fields[7];
        }

        /** name and architecture: what two machines' packages are matched by */
        public String key()
        {
            return arch.isEmpty() ? name : name + "." + arch;
        }

        /** epoch:version-release, as the package manager would write it */
        public String evr()
        {
            return (epoch.isEmpty() || epoch.equals("0") ? "" : epoch + ":") + version + (release.isEmpty() ? "" : "-" + release);
        }

        /** name-version-release.arch: what installs exactly this one */
        public String nevra()
        {
            return name + "-" + evr() + (arch.isEmpty() ? "" : "." + arch);
        }
    }

    /** a client's list, when it was read and with what */
    public static class PackageList
    {
        public final String clientID;
        public final String id;
        public final String manager;
        public final List<InstalledPackage> packages;

        PackageList(String clientID, String id, String manager, List<InstalledPackage> packages)
        {
            this.clientID = clientID;
            this.id = id;
            this.manager = manager;
            this.packages = packages;
        }

        /** key -> the versions installed, sorted */
        public Map<String, List<InstalledPackage>> byKey()
        {
            Map<String, List<InstalledPackage>> byKey = new TreeMap<String, List<InstalledPackage>>();
            for (InstalledPackage installed : packages)
            {
                byKey.computeIfAbsent(installed.key(), key -> new ArrayList<InstalledPackage>()).add(installed);
            }
            return byKey;
        }
    }

    /** one package compared between two clients */
    public static class PackageDifference
    {
        public enum Kind
        {
            onlyLeft, onlyRight, differentVersion
        }

        public final String key;
        public final Kind kind;
        public final List<InstalledPackage> left;
        public final List<InstalledPackage> right;

        PackageDifference(String key, Kind kind, List<InstalledPackage> left, List<InstalledPackage> right)
        {
            this.key = key;
            this.kind = kind;
            this.left = left;
            this.right = right;
        }
    }

    private final OnDemandService onDemandService;

    public PackageService(OnDemandService onDemandService)
    {
        this.onDemandService = onDemandService;
    }

    /** reads a client's packages now, keeps the list, and returns it */
    public PackageList refresh(String clientID) throws Exception
    {
        Element answer = onDemandService.ask(clientID, session -> session.packages("list"), TIMEOUT);
        String text = new String(Base64.getDecoder().decode(answer.getElementsByTagName("content").item(0).getTextContent().trim()), StandardCharsets.UTF_8);
        String id = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        String manager = answer.getAttribute("manager");
        writeBytes(clientURI(clientID) + "/" + id + "." + manager + ".tsv", text.getBytes(StandardCharsets.UTF_8));
        List<String> kept = snapshots(clientID);
        for (int index = 0; index < kept.size() - KEPT; index++)
        {
            delete(clientURI(clientID) + "/" + kept.get(index));
        }
        return new PackageList(clientID, id, manager, parse(text));
    }

    /** the client's last list read, or null if none has been */
    public PackageList latest(String clientID) throws Exception
    {
        List<String> kept = snapshots(clientID);
        if (kept.isEmpty())
        {
            return null;
        }
        String file = kept.get(kept.size() - 1);
        String[] parts = file.split("\\.");
        byte[] bytes = readBytes(clientURI(clientID) + "/" + file);
        return new PackageList(clientID, parts[0], parts.length > 2 ? parts[1] : "", parse(bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8)));
    }

    /** the client's last list, read now if it has none yet */
    public PackageList latestOrRead(String clientID) throws Exception
    {
        PackageList list = latest(clientID);
        return list != null ? list : refresh(clientID);
    }

    /** how two lists differ: what's only on one side, and what's on both in different versions */
    public List<PackageDifference> compare(PackageList left, PackageList right)
    {
        Map<String, List<InstalledPackage>> leftByKey = left.byKey();
        Map<String, List<InstalledPackage>> rightByKey = right.byKey();
        TreeSet<String> keys = new TreeSet<String>(leftByKey.keySet());
        keys.addAll(rightByKey.keySet());
        List<PackageDifference> differences = new ArrayList<PackageDifference>();
        for (String key : keys)
        {
            List<InstalledPackage> mine = leftByKey.get(key);
            List<InstalledPackage> theirs = rightByKey.get(key);
            if (theirs == null)
            {
                differences.add(new PackageDifference(key, PackageDifference.Kind.onlyLeft, mine, List.of()));
            }
            else if (mine == null)
            {
                differences.add(new PackageDifference(key, PackageDifference.Kind.onlyRight, List.of(), theirs));
            }
            else if (versions(mine).equals(versions(theirs)) == false)
            {
                differences.add(new PackageDifference(key, PackageDifference.Kind.differentVersion, mine, theirs));
            }
        }
        return differences;
    }

    private TreeSet<String> versions(List<InstalledPackage> packages)
    {
        TreeSet<String> versions = new TreeSet<String>();
        for (InstalledPackage installed : packages)
        {
            versions.add(installed.evr());
        }
        return versions;
    }

    private List<InstalledPackage> parse(String text)
    {
        List<InstalledPackage> packages = new ArrayList<InstalledPackage>();
        for (String line : text.split("\n"))
        {
            if (line.isBlank() == false)
            {
                packages.add(new InstalledPackage(line));
            }
        }
        packages.sort((first, second) -> first.key().equals(second.key()) ? first.evr().compareTo(second.evr()) : first.key().compareTo(second.key()));
        return packages;
    }

    /** the kept lists' file names, oldest first */
    private List<String> snapshots(String clientID) throws Exception
    {
        List<String> files = new ArrayList<String>();
        for (String name : childNames(clientURI(clientID)))
        {
            if (name.endsWith(".tsv"))
            {
                files.add(name);
            }
        }
        return files;
    }

    private String clientURI(String clientID)
    {
        if (clientID == null || clientID.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a client id: " + clientID);
        }
        return "repo:/clients/" + clientID + "/" + PACKAGES;
    }
}
