package com.delcyon.capo.resources;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Clients' installed packages, a resource capo manages: read from a client (client:packages, a fixed read-only query),
 * kept in the repository as snapshots (clients/&lt;client&gt;/packages/&lt;time&gt;.tsv, the last few), and compared
 * between clients by name and architecture - a package installed in more than one version (kernels) compared as its
 * set of versions.
 */
public class PackageService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    public static final String PACKAGES = "packages";
    private static final int KEPT = 10;
    private static final long TIMEOUT = 180000;
    /**
     * how long a query of a client's repositories may take (a search, or what updates there are): the package manager
     * may refresh their metadata first, which takes minutes on a slow mirror or a big repository
     */
    private static final long REPOSITORY_TIMEOUT = 15 * 60 * 1000L;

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

        /** from its line: name, epoch, version, release, arch, vendor, install time and summary, tab separated */
        public InstalledPackage(String line)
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

        /** its line, as it was read: what makes it again */
        public String line()
        {
            return String.join("\t", name, epoch, version, release, arch, vendor, installTime == 0 ? "" : installTime + "", summary);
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
    /** told each client's updates when they're asked for, and each list of installed packages read */
    private final List<Watcher> watchers = new java.util.concurrent.CopyOnWriteArrayList<Watcher>();

    /** what the client status keeps up to date from */
    public interface Watcher
    {
        void updatesFound(String clientID, List<InstalledPackage> updates);

        void packagesRead(PackageList packages);
    }

    public PackageService(OnDemandService onDemandService)
    {
        this.onDemandService = onDemandService;
    }

    public void watch(Watcher watcher)
    {
        watchers.add(watcher);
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
        PackageList read = new PackageList(clientID, id, manager, parse(text));
        for (Watcher watcher : watchers)
        {
            watcher.packagesRead(read);
        }
        return read;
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

    /**
     * several lists each compared with a reference's: package key -> client -> how it differs (onlyLeft: the client
     * hasn't it; onlyRight: only the client has it); a client not in a key's row has it as the reference does
     */
    public TreeMap<String, Map<String, PackageDifference>> compareGroup(PackageList reference, List<PackageList> lists)
    {
        TreeMap<String, Map<String, PackageDifference>> rows = new TreeMap<String, Map<String, PackageDifference>>();
        for (PackageList list : lists)
        {
            for (PackageDifference difference : compare(reference, list))
            {
                rows.computeIfAbsent(difference.key, key -> new LinkedHashMap<String, PackageDifference>()).put(list.clientID, difference);
            }
        }
        return rows;
    }

    // ===================================== making one client's packages match another's =====================================

    /** what making a target's packages match a source's takes: name lists to install, upgrade, downgrade and remove */
    public static class PackagePlan
    {
        public final String source;
        public final String target;
        public final List<String> install = new ArrayList<String>();
        public final List<String> upgrade = new ArrayList<String>();
        public final List<String> downgrade = new ArrayList<String>();
        public final List<String> remove = new ArrayList<String>();
        /** what it leaves alone, and why */
        public final List<String> leftAlone = new ArrayList<String>();

        PackagePlan(String source, String target)
        {
            this.source = source;
            this.target = target;
        }

        public boolean isEmpty()
        {
            return install.isEmpty() && upgrade.isEmpty() && downgrade.isEmpty() && remove.isEmpty();
        }

        /** kind -> names, for the client */
        public Map<String, List<String>> changes()
        {
            Map<String, List<String>> changes = new java.util.LinkedHashMap<String, List<String>>();
            if (install.isEmpty() == false)
            {
                changes.put("install", install);
            }
            if (upgrade.isEmpty() == false)
            {
                changes.put("upgrade", upgrade);
            }
            if (downgrade.isEmpty() == false)
            {
                changes.put("downgrade", downgrade);
            }
            if (remove.isEmpty() == false)
            {
                changes.put("remove", remove);
            }
            return changes;
        }
    }

    /**
     * Puts a question a client's package manager asks (import this repository's key? [y/N]) to a person, and gives
     * their answer. It waits for them - it's called from the work waiting for the answer, not the page.
     */
    public interface Questions
    {
        /** clientID's package manager asks question (detail: what it wrote before it); the answer to write it */
        String ask(String clientID, String question, String detail) throws Exception;
    }

    /** packages a client's repositories offer: by name (part of one, or a glob), or by a file or capability they provide */
    public List<InstalledPackage> search(String clientID, String term, boolean provides) throws Exception
    {
        return search(clientID, term, provides, null);
    }

    /** a search whose package manager's questions are put to questions (null: answered no) */
    public List<InstalledPackage> search(String clientID, String term, boolean provides, Questions questions) throws Exception
    {
        List<InstalledPackage> found;
        try
        {
            found = new ArrayList<InstalledPackage>(query(clientID, session -> session.availablePackages(term, provides), REPOSITORY_TIMEOUT, questions));
        }
        catch (Exception exception)
        {
            //yum (EL6/7) fails a search that finds nothing: that's an answer, not a failure
            if (String.valueOf(exception.getMessage()).contains("No matching Packages") == false)
            {
                throw exception;
            }
            found = new ArrayList<InstalledPackage>();
        }
        //and what the capo server makes available, by its name
        if (provides == false)
        {
            String[] words = term.toLowerCase().replace("*", " ").trim().split("\\s+");
            for (InstalledPackage onServer : fromServer(clientID))
            {
                if (java.util.Arrays.stream(words).allMatch(word -> onServer.name.toLowerCase().contains(word)))
                {
                    found.add(onServer);
                }
            }
        }
        return found;
    }

    /** the newer versions a client's repositories have of its installed packages: one per package (the newest) */
    public List<InstalledPackage> updates(String clientID) throws Exception
    {
        return updates(clientID, null);
    }

    /** what updates there are, the package manager's questions put to questions (null: answered no) */
    public List<InstalledPackage> updates(String clientID, Questions questions) throws Exception
    {
        List<InstalledPackage> updates = query(clientID, session -> session.packageUpdates(), REPOSITORY_TIMEOUT, questions);
        for (Watcher watcher : watchers)
        {
            watcher.updatesFound(clientID, updates);
        }
        return updates;
    }

    /**
     * Asks a client, and while its package manager asks something back, puts that to questions and sends the answer:
     * the answer the client ends with. With no questions, a question is answered n.
     */
    private Element askAnswering(String clientID, OnDemandService.ClientWork<Element> work, long timeoutMillis, Questions questions) throws Exception
    {
        Element answer = onDemandService.ask(clientID, work, timeoutMillis);
        while (answer.hasAttribute("questionId"))
        {
            String id = answer.getAttribute("questionId");
            String reply = questions == null ? "n" : questions.ask(clientID, answer.getAttribute("question"), answer.getAttribute("questionDetail"));
            CapoApplication.logger.log(java.util.logging.Level.INFO, clientID + "'s package manager asked '" + answer.getAttribute("question") + "'; answered '" + reply + "'");
            answer = onDemandService.ask(clientID, session -> session.packageAnswer(id, reply), timeoutMillis);
        }
        return answer;
    }

    /** whether a client's machine needs a reboot: "true", "false" or "unknown", then why */
    public String[] rebootNeeded(String clientID) throws Exception
    {
        Element answer = onDemandService.ask(clientID, session -> session.reboot("check"), TIMEOUT);
        return new String[] { answer.getAttribute("needed"), answer.getAttribute("reason") };
    }

    /** a client's old kernels: what's older than its newest installed one, and the kernel it's running */
    public static class OldKernels
    {
        public final String running;
        /** it's running one of the old ones: it needs a reboot into the newest before they go */
        public final boolean runningOld;
        public final List<String> packages;

        OldKernels(String running, boolean runningOld, List<String> packages)
        {
            this.running = running;
            this.runningOld = runningOld;
            this.packages = packages;
        }
    }

    /** the old kernels a client has installed (dnf repoquery --installonly --latest-limit=-1) */
    public OldKernels oldKernels(String clientID) throws Exception
    {
        return oldKernels(clientID, null);
    }

    /** the old kernels, the package manager's questions put to questions (null: answered no) */
    public OldKernels oldKernels(String clientID, Questions questions) throws Exception
    {
        Element answer = askAnswering(clientID, session -> session.oldKernels(), REPOSITORY_TIMEOUT, questions);
        String text = new String(Base64.getDecoder().decode(answer.getElementsByTagName("content").item(0).getTextContent().trim()), StandardCharsets.UTF_8);
        List<String> packages = new ArrayList<String>();
        for (String line : text.split("\n"))
        {
            if (line.isBlank() == false)
            {
                packages.add(line.trim());
            }
        }
        return new OldKernels(answer.getAttribute("running"), "true".equals(answer.getAttribute("runningOld")), packages);
    }

    /** how long a reboot may take before it's given up on */
    private static final long REBOOT_TIMEOUT = 20 * 60 * 1000L;

    /**
     * Reboots a client's machine (a few seconds after it answers) and waits for it to come back: until it answers with a
     * different boot time - or, from a release that doesn't say, answers again after it's been gone. Returns whether it
     * needs a reboot now, as rebootNeeded does.
     */
    public String[] rebootAndWait(String clientID) throws Exception
    {
        Element answer = onDemandService.ask(clientID, session -> session.reboot("now"), TIMEOUT);
        String booted = answer.getAttribute("booted");
        long asked = System.currentTimeMillis();
        boolean gone = false;
        Thread.sleep(10000);
        while (System.currentTimeMillis() - asked < REBOOT_TIMEOUT)
        {
            try
            {
                Element check = onDemandService.ask(clientID, session -> session.reboot("check"), 20000);
                if ((booted.isEmpty() == false && booted.equals(check.getAttribute("booted")) == false) || (booted.isEmpty() && gone))
                {
                    //back: its package list may have changed (a kernel came into use)
                    refresh(clientID);
                    return new String[] { check.getAttribute("needed"), check.getAttribute("reason") };
                }
            }
            catch (Exception exception)
            {
                gone = true;
            }
            Thread.sleep(5000);
        }
        throw new java.util.concurrent.TimeoutException(clientID + " hasn't come back " + REBOOT_TIMEOUT / 60000 + " minutes after rebooting");
    }

    /** a plan for one client: update these to the version given (name-version-release.arch) */
    public PackagePlan planUpdates(String clientID, java.util.Collection<String> upgrade)
    {
        PackagePlan plan = new PackagePlan(clientID, clientID);
        plan.upgrade.addAll(upgrade);
        return plan;
    }

    private List<InstalledPackage> query(String clientID, OnDemandService.ClientWork<Element> work, long timeoutMillis, Questions questions) throws Exception
    {
        Element answer = askAnswering(clientID, work, timeoutMillis, questions);
        String text = new String(Base64.getDecoder().decode(answer.getElementsByTagName("content").item(0).getTextContent().trim()), StandardCharsets.UTF_8);
        List<InstalledPackage> found = new ArrayList<InstalledPackage>();
        for (String line : text.split("\n"))
        {
            String[] fields = line.split("\t", -1);
            if (fields.length >= 7)
            {
                //name, epoch, version, release, arch, repo (where a package keeps its vendor), no install time, summary
                found.add(new InstalledPackage(String.join("\t", fields[0], fields[1], fields[2], fields[3], fields[4], fields[5], "0", fields[6])));
            }
        }
        return found;
    }

    /** a plan for one client: install these (name-version-release.arch, or a name), remove these (name.arch) */
    public PackagePlan planFor(String clientID, java.util.Collection<String> install, java.util.Collection<String> remove)
    {
        PackagePlan plan = new PackagePlan(clientID, clientID);
        plan.install.addAll(install);
        plan.remove.addAll(remove);
        return plan;
    }

    /**
     * What makes the target's packages match the source's, for the differences chosen (by key): what the source has
     * and the target doesn't is installed at the source's exact version, what only the target has is removed, and a
     * different version is upgraded or downgraded to the source's. A package installed in several versions (kernels)
     * only gets the source's versions it's missing - none of its installed ones is removed.
     */
    public PackagePlan plan(PackageList source, PackageList target, java.util.Collection<String> keys)
    {
        PackagePlan plan = new PackagePlan(source.clientID, target.clientID);
        Map<String, List<InstalledPackage>> sourceByKey = source.byKey();
        Map<String, List<InstalledPackage>> targetByKey = target.byKey();
        for (String key : new TreeSet<String>(keys))
        {
            List<InstalledPackage> wanted = sourceByKey.getOrDefault(key, List.of());
            List<InstalledPackage> there = targetByKey.getOrDefault(key, List.of());
            if (wanted.isEmpty() && there.isEmpty())
            {
                continue;
            }
            if (wanted.isEmpty())
            {
                plan.remove.add(key);
                continue;
            }
            if (there.isEmpty())
            {
                for (InstalledPackage installed : wanted)
                {
                    plan.install.add(installed.nevra());
                }
                continue;
            }
            if (wanted.size() > 1 || there.size() > 1)
            {
                TreeSet<String> have = versions(there);
                for (InstalledPackage installed : wanted)
                {
                    if (have.contains(installed.evr()) == false)
                    {
                        plan.install.add(installed.nevra());
                    }
                }
                plan.leftAlone.add(key + ": installed in several versions - " + target.clientID + "'s are kept, " + source.clientID + "'s missing ones added");
                continue;
            }
            InstalledPackage want = wanted.get(0);
            int comparison = compareVersions(want, there.get(0));
            if (comparison > 0)
            {
                plan.upgrade.add(want.nevra());
            }
            else if (comparison < 0)
            {
                plan.downgrade.add(want.nevra());
            }
        }
        return plan;
    }

    /** which of two installed packages' versions is newer: epoch, then version, then release, each as rpm compares them */
    public int compareVersions(InstalledPackage first, InstalledPackage second)
    {
        int epochs = Long.compare(first.epoch.isEmpty() ? 0 : Long.parseLong(first.epoch), second.epoch.isEmpty() ? 0 : Long.parseLong(second.epoch));
        if (epochs != 0)
        {
            return epochs;
        }
        int versions = compareVersionStrings(first.version, second.version);
        return versions != 0 ? versions : compareVersionStrings(first.release, second.release);
    }

    /**
     * rpm's version comparison (rpmvercmp): split into runs of digits and runs of letters; digits beat letters, numbers
     * compare as numbers, letters as text, '~' sorts before anything (even the end), and the one with more left wins.
     */
    public int compareVersionStrings(String first, String second)
    {
        if (first.equals(second))
        {
            return 0;
        }
        int one = 0;
        int two = 0;
        while (one < first.length() || two < second.length())
        {
            //skip what isn't a letter, digit or tilde
            while (one < first.length() && Character.isLetterOrDigit(first.charAt(one)) == false && first.charAt(one) != '~')
            {
                one++;
            }
            while (two < second.length() && Character.isLetterOrDigit(second.charAt(two)) == false && second.charAt(two) != '~')
            {
                two++;
            }
            boolean tildeOne = one < first.length() && first.charAt(one) == '~';
            boolean tildeTwo = two < second.length() && second.charAt(two) == '~';
            if (tildeOne || tildeTwo)
            {
                if (tildeOne == false)
                {
                    return 1;
                }
                if (tildeTwo == false)
                {
                    return -1;
                }
                one++;
                two++;
                continue;
            }
            if (one >= first.length() || two >= second.length())
            {
                break;
            }
            boolean numeric = Character.isDigit(first.charAt(one));
            int startOne = one;
            int startTwo = two;
            while (one < first.length() && (numeric ? Character.isDigit(first.charAt(one)) : Character.isLetter(first.charAt(one))))
            {
                one++;
            }
            while (two < second.length() && (numeric ? Character.isDigit(second.charAt(two)) : Character.isLetter(second.charAt(two))))
            {
                two++;
            }
            String partOne = first.substring(startOne, one);
            String partTwo = second.substring(startTwo, two);
            if (partTwo.isEmpty())
            {
                //a number beats letters
                return numeric ? 1 : -1;
            }
            if (numeric)
            {
                partOne = partOne.replaceFirst("^0+(?=.)", "");
                partTwo = partTwo.replaceFirst("^0+(?=.)", "");
                if (partOne.length() != partTwo.length())
                {
                    return partOne.length() > partTwo.length() ? 1 : -1;
                }
            }
            int comparison = partOne.compareTo(partTwo);
            if (comparison != 0)
            {
                return comparison > 0 ? 1 : -1;
            }
        }
        boolean moreOne = one < first.length();
        boolean moreTwo = two < second.length();
        return moreOne == moreTwo ? 0 : moreOne ? 1 : -1;
    }

    /** a package change running, or the last one, on a client */
    public static class PackageJob
    {
        public final PackagePlan plan;
        public final boolean preview;
        public final long started;
        /** picked up after the server restarted while the client was running it */
        public final boolean resumed;
        public volatile boolean running = true;
        public volatile boolean failed;
        /** a real change the package manager finished: there's nothing left to apply */
        public volatile boolean changed;
        public volatile String output = "";
        public volatile String summary = "";
        /**
         * who's asked when the package manager asks something (set it once apply has given the job); without one the
         * client answers no itself after a while
         */
        public volatile Questions questions;
        /** the question last put to questions, so it isn't asked twice */
        private volatile String askedID;
        /** the plan it was asked to run (plan is a copy of it, the server's packages taken out): what a page knows it by */
        public volatile PackagePlan asked;

        /** whether it's running this plan, as it was asked */
        public boolean isFor(PackagePlan wanted)
        {
            return wanted != null && (wanted == plan || wanted == asked);
        }

        /** what's installed from the capo server (by the install-server-package task), first: not in plan.install */
        public final List<ServerPackages.ServerPackage> fromServer = new ArrayList<ServerPackages.ServerPackage>();

        PackageJob(PackagePlan plan, boolean preview, long started, boolean resumed)
        {
            this.plan = plan;
            this.preview = preview;
            this.started = started;
            this.resumed = resumed;
        }

        /** the id the client runs it under */
        String id()
        {
            return new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date(started)) + (preview ? "-preview" : "-change");
        }
    }

    private final Map<String, PackageJob> jobs = new java.util.concurrent.ConcurrentHashMap<String, PackageJob>();
    private final java.util.concurrent.ExecutorService runner = java.util.concurrent.Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "package change");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * Runs a plan on its target in the background - or, as a preview, asks its package manager what it would do. When a
     * real change finishes the target's package list is read again. One at a time per client.
     */
    public synchronized PackageJob apply(PackagePlan plan, boolean preview)
    {
        require(com.delcyon.capo.security.Permission.PACKAGES_CHANGE, plan.target);
        PackageJob running = jobs.get(plan.target);
        if (running != null && running.running)
        {
            throw new IllegalStateException(plan.target + " is already changing packages");
        }
        //a copy: the server's packages come out of it, and the page asking may run the same plan again (Preview, then Apply)
        PackagePlan given = plan;
        plan = new PackagePlan(given.source, given.target);
        plan.install.addAll(given.install);
        plan.upgrade.addAll(given.upgrade);
        plan.downgrade.addAll(given.downgrade);
        plan.remove.addAll(given.remove);
        plan.leftAlone.addAll(given.leftAlone);
        PackageJob job = new PackageJob(plan, preview, System.currentTimeMillis(), false);
        job.asked = given;
        //a package the server makes available comes from it, not the client's repositories
        String arch = clientArch(plan.target);
        for (String name : new ArrayList<String>(plan.install))
        {
            ServerPackages.ServerPackage serverPackage = serverPackages().find(name, arch);
            if (serverPackage != null)
            {
                plan.install.remove(name);
                job.fromServer.add(serverPackage);
            }
        }
        if (plan.isEmpty() && job.fromServer.isEmpty())
        {
            throw new IllegalArgumentException("There's nothing to change");
        }
        jobs.put(plan.target, job);
        recordInflight(job);
        //followed (and started) as whoever asked for it
        runner.submit(carry(() -> follow(job)));
        return job;
    }

    /** the server's stopping: what's running stays recorded, for the next start to pick up */
    private volatile boolean stopping;

    /** the server's stopping (called first thing as it shuts down) */
    public void stopping()
    {
        stopping = true;
    }

    /** how long a change picked up after a restart waits for its client to connect again */
    private static final long RECONNECT_TIMEOUT = 10 * 60 * 1000L;
    public static final String INFLIGHT = "inflight.xml";

    /**
     * Picks up the package changes clients were running when the server stopped: the client carries on with a change
     * by itself, so following it again (by its id) gets its output and its end - and reads its package list after.
     */
    public void resumeInterrupted()
    {
        try
        {
            for (String clientID : childNames("repo:/clients"))
            {
                if (clientID.startsWith("by-") || clientID.matches("[A-Za-z0-9._-]+") == false)
                {
                    continue;
                }
                Document inflight = readDocument(clientURI(clientID) + "/" + INFLIGHT);
                if (inflight == null)
                {
                    continue;
                }
                Element root = inflight.getDocumentElement();
                PackagePlan plan = new PackagePlan(root.getAttribute("source"), clientID);
                for (Map.Entry<String, List<String>> kind : Map.of("install", plan.install, "upgrade", plan.upgrade, "downgrade", plan.downgrade, "remove", plan.remove).entrySet())
                {
                    NodeList names = root.getElementsByTagName(kind.getKey());
                    for (int index = 0; index < names.getLength(); index++)
                    {
                        kind.getValue().add(names.item(index).getTextContent());
                    }
                }
                PackageJob job = new PackageJob(plan, "true".equals(root.getAttribute("preview")), Long.parseLong(root.getAttribute("started")), true);
                jobs.put(clientID, job);
                CapoApplication.logger.log(java.util.logging.Level.INFO, "Picking up the package " + (job.preview ? "preview" : "change") + " " + job.id() + " on " + clientID + " the server was following when it stopped");
                runner.submit(() -> follow(job));
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(java.util.logging.Level.WARNING, "Couldn't pick up the package changes running when the server stopped", exception);
        }
    }

    /** what's running on a client, kept until it's done: so a restart can pick it up */
    private void recordInflight(PackageJob job)
    {
        try
        {
            Document document = CapoApplication.getDocumentBuilder().newDocument();
            Element root = document.createElement("packageChange");
            document.appendChild(root);
            root.setAttribute("id", job.id());
            root.setAttribute("started", job.started + "");
            root.setAttribute("preview", job.preview + "");
            root.setAttribute("source", job.plan.source);
            for (Map.Entry<String, List<String>> kind : job.plan.changes().entrySet())
            {
                for (String name : kind.getValue())
                {
                    Element element = document.createElement(kind.getKey());
                    element.setTextContent(name);
                    root.appendChild(element);
                }
            }
            writeDocument(clientURI(job.plan.target) + "/" + INFLIGHT, document);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(java.util.logging.Level.WARNING, "Couldn't record the package change on " + job.plan.target + "; a restart won't pick it up", exception);
        }
    }

    /** follows a change on its client to its end (starting it there first, unless it's being picked up) */
    private void follow(PackageJob job)
    {
        PackagePlan plan = job.plan;
        boolean preview = job.preview;
        try
        {
            String fromServer = installFromServer(job);
            boolean serverWorked = job.failed == false;
            job.output = fromServer;
            //the client runs it in the background; asking how it's going keeps its connection free for everything else
            String id = job.id();
            if (job.resumed == false && plan.isEmpty() == false)
            {
                onDemandService.ask(plan.target, session -> session.packages("change", id, preview, plan.changes()), TIMEOUT);
            }
            Element answer = null;
            boolean first = true;
            while (plan.isEmpty() == false)
            {
                Thread.sleep(3000);
                //picked up after a restart: its client may take a while to connect again
                answer = onDemandService.ask(plan.target, session -> session.packageStatus(id), first && job.resumed ? RECONNECT_TIMEOUT : TIMEOUT);
                first = false;
                job.output = fromServer + new String(Base64.getDecoder().decode(answer.getElementsByTagName("content").item(0).getTextContent().trim()), StandardCharsets.UTF_8);
                if ("unknown".equals(answer.getAttribute("status")))
                {
                    throw new IllegalStateException(plan.target + " isn't running this change any more (it restarted?) - read its list to see where it got to");
                }
                if ("done".equals(answer.getAttribute("status")))
                {
                    break;
                }
                //its package manager is asking something: put to whoever's following the job, and answered
                String questionID = answer.getAttribute("questionId");
                Questions questions = job.questions;
                if (questionID.isEmpty() == false && questionID.equals(job.askedID) == false && questions != null)
                {
                    job.askedID = questionID;
                    String reply = questions.ask(plan.target, answer.getAttribute("question"), answer.getAttribute("questionDetail"));
                    CapoApplication.logger.log(java.util.logging.Level.INFO, plan.target + "'s package manager asked '" + answer.getAttribute("question") + "' during a change; answered '" + reply + "'");
                    onDemandService.ask(plan.target, session -> session.packageAnswer(questionID, reply), TIMEOUT);
                }
            }
            String exit = answer == null ? (serverWorked ? "0" : "1") : answer.getAttribute("exit");
            boolean worked = serverWorked && "0".equals(exit);
            job.failed = worked == false && preview == false;
            job.changed = worked && preview == false;
            if (preview)
            {
                job.summary = "Preview" + (answer == null ? "" : " from " + answer.getAttribute("manager")) + " on " + plan.target + " - nothing was changed";
                return;
            }
            StringBuilder summary = new StringBuilder(worked ? "Done on " + plan.target : "It stopped with an error on " + plan.target + (serverWorked ? " (exit " + exit + ")" : " installing from the capo server"));
            //the change is done whatever happens next: reading the list again is apart from it
            try
            {
                refresh(plan.target);
                summary.append("; its package list was read again");
            }
            catch (Exception exception)
            {
                summary.append(", but its package list couldn't be read again: ").append(exception.getMessage());
            }
            //what's left to update, recorded as a Check for updates is (its Status tab, the tree's count), and whether it needs a reboot now
            try
            {
                int left = updates(plan.target, job.questions).size();
                summary.append("; checked for updates again: ").append(left == 0 ? "none left" : left + " left");
                String[] needed = rebootNeeded(plan.target);
                if ("true".equals(needed[0]))
                {
                    summary.append("; it needs a reboot").append(needed[1].isEmpty() ? "" : " (" + needed[1] + ")");
                }
            }
            catch (Exception exception)
            {
                summary.append(", but it couldn't be checked for updates again: ").append(exception.getMessage());
            }
            if (answer != null && "true".equals(answer.getAttribute("javaReplaced")))
            {
                //it updated the Java capo's client runs on: restart it onto the new one
                try
                {
                    onDemandService.restart(plan.target, TIMEOUT);
                    summary.append(". Java was updated, so capo's client there was restarted onto it - it checks in again in a moment");
                }
                catch (Exception exception)
                {
                    summary.append(". Java was updated, but capo's client there couldn't be restarted onto it (").append(exception.getMessage()).append(") - reboot it");
                }
            }
            job.summary = summary.toString();
        }
        catch (Exception exception)
        {
            job.failed = true;
            job.summary = "Couldn't: " + exception.getMessage();
            CapoApplication.logger.log(java.util.logging.Level.WARNING, "Package change on " + plan.target + " failed", exception);
        }
        finally
        {
            if (job.resumed)
            {
                job.summary = "Picked up after the server restarted - " + job.summary;
            }
            job.running = false;
            try
            {
                if (stopping == false)
                {
                    delete(clientURI(plan.target) + "/" + INFLIGHT);
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(java.util.logging.Level.WARNING, "Couldn't clear " + plan.target + "'s package change record", exception);
            }
        }
    }

    /** the packages the server makes available (its public files' packages/) */
    public ServerPackages serverPackages()
    {
        ServerPackages known = serverPackages;
        if (known == null)
        {
            known = new ServerPackages(((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getPublicFiles());
            serverPackages = known;
        }
        return known;
    }

    private volatile ServerPackages serverPackages;

    /** a client's architecture, from its packages as last read (most of them have it): "" when they haven't been */
    public String clientArch(String clientID)
    {
        try
        {
            PackageList list = latest(clientID);
            if (list == null)
            {
                return "";
            }
            Map<String, Integer> counts = new java.util.HashMap<String, Integer>();
            for (InstalledPackage installed : list.packages)
            {
                if (installed.arch.isEmpty() == false && installed.arch.equals("noarch") == false && installed.arch.startsWith("i") == false)
                {
                    counts.merge(installed.arch, 1, Integer::sum);
                }
            }
            return counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
        }
        catch (Exception unknown)
        {
            return "";
        }
    }

    /** the server's packages a client can have (its architecture's and noarch), as a repository's search gives them */
    public List<InstalledPackage> fromServer(String clientID)
    {
        List<InstalledPackage> found = new ArrayList<InstalledPackage>();
        serverPackages().forArch(clientArch(clientID)).forEach(serverPackage -> found.add(serverPackage.info()));
        return found;
    }

    /**
     * Installs a job's packages from the capo server, one at a time, by the install-server-package task (run as the
     * server: Packages > Install is what was asked for), waiting for each. Its output, to go before the package
     * manager's; job.failed when one didn't install. A preview says what it would do.
     */
    private String installFromServer(PackageJob job)
    {
        StringBuilder output = new StringBuilder();
        for (ServerPackages.ServerPackage serverPackage : job.fromServer)
        {
            output.append("== ").append(serverPackage.nevra()).append(": from the capo server (packages/").append(serverPackage.file()).append(")\n");
            job.output = output.toString();
            if (job.preview)
            {
                output.append("Would be fetched from the server, checked against its SHA-256 and installed with dnf or yum (task ").append(ServerPackages.TASK).append(")\n\n");
                continue;
            }
            try
            {
                if (serverPackage.file().matches("[A-Za-z0-9._+-]+") == false)
                {
                    throw new IllegalArgumentException("its file name has characters a task can't be given");
                }
                com.delcyon.capo.server.CapoServer server = (com.delcyon.capo.server.CapoServer) CapoApplication.getApplication();
                String sha256 = server.getPublicFiles().sha256(entryFor(serverPackage));
                Map<String, String> values = new LinkedHashMap<String, String>();
                values.put("FILE", serverPackage.file());
                values.put("SHA256", sha256);
                values.put("WEB_PORT", CapoApplication.getConfiguration().getValue(com.delcyon.capo.server.CapoServer.Preferences.WEB_PORT));
                values.put("HTTP_PORT", CapoApplication.getConfiguration().getValue(com.delcyon.capo.server.CapoServer.Preferences.PUBLIC_HTTP_PORT));
                com.delcyon.capo.security.SecurityService security = security();
                String actor = security == null ? null : security.getActor();
                String by = actor == null || actor.isEmpty() ? "packages" : actor;
                com.delcyon.capo.tasks.TaskService tasks = server.getTaskService();
                com.delcyon.capo.tasks.TaskService.Run run = asServer(() -> tasks.run(job.plan.target, ServerPackages.TASK, values, by));
                output.append("Task run ").append(run.id).append("\n");
                long until = System.currentTimeMillis() + 65 * 60 * 1000L;
                while (run.isFinished() == false && System.currentTimeMillis() < until)
                {
                    Thread.sleep(3000);
                    String runID = run.id;
                    run = asServer(() -> tasks.status(job.plan.target, runID));
                    job.output = output + run.output;
                }
                output.append(run.output);
                if (run.output.endsWith("\n") == false)
                {
                    output.append("\n");
                }
                if ("done".equals(run.status) == false)
                {
                    job.failed = true;
                    output.append("Not installed: the task ").append(run.isFinished() ? run.status : "didn't finish").append(run.message.isEmpty() ? "" : " - " + run.message).append("\n\n");
                    break;
                }
                output.append("Installed.\n\n");
            }
            catch (Exception exception)
            {
                job.failed = true;
                output.append("Couldn't: ").append(exception.getMessage()).append("\n\n");
                break;
            }
        }
        return output.toString();
    }

    /** a server package's public file, as sha256 takes it */
    private com.delcyon.capo.server.PublicFiles.Entry entryFor(ServerPackages.ServerPackage serverPackage)
    {
        com.delcyon.capo.server.PublicFiles.Entry entry = new com.delcyon.capo.server.PublicFiles.Entry();
        entry.name = serverPackage.file();
        entry.path = serverPackage.path();
        entry.size = serverPackage.size();
        entry.modified = serverPackage.modified();
        return entry;
    }

    /** the package change running on a client, or its last one; null if none since the server started */
    public PackageJob getJob(String clientID)
    {
        return jobs.get(clientID);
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
