package com.delcyon.capo.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.integrity.IntegrityService;
import com.delcyon.capo.resources.PackageService;
import com.delcyon.capo.resources.PackageService.InstalledPackage;
import com.delcyon.capo.resources.PackageService.PackageList;

/**
 * How each client is doing, at a glance: the updates it's waiting for, the changes since its integrity baseline not
 * approved yet, and how many of its configuration files are in place (its conformance). Kept under
 * clients/&lt;id&gt;/health: updates.xml from the last updates check, configuration.xml from the last check of each
 * file. Both are recorded whenever anyone checks (a page, a group page) and by a daily check of every client standing
 * by, which only reads: the package manager's list of updates (questions answered no) and the configured files.
 */
public class ClientStatusService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    public static final String HEALTH = "health";
    public static final String UPDATES = "updates.xml";
    public static final String CONFIGURATION = "configuration.xml";
    /** its SELinux denials counted at its last check, since the one before */
    public static final String DENIALS = "selinux-denials.xml";
    /** denials are counted at least this often, whatever its configuration schedule */
    private static final long DENIALS_AT_LEAST_MILLIS = 24 * 60 * 60 * 1000L;
    /** the client's facts: what the machine is and how it's doing */
    public static final String SYSTEM = "system.xml";
    /** how often connected clients' facts (uptime, load, memory, disks) are asked for */
    private static final int FACTS_MINUTES = 10;
    /** a client that couldn't say (an older release) is asked again after this long */
    private static final long FACTS_RETRY_MILLIS = 6 * 60 * 60 * 1000L;
    private static final long FACTS_TIMEOUT_MILLIS = 60 * 1000L;
    /** a client never checked waits this long after the server starts, so a restart doesn't set every client checking */
    private static final long FIRST_CHECK_DELAY_MILLIS = 60 * 60 * 1000L;
    private static final int SCHEDULE_CHECK_MINUTES = 10;

    /** what a page shows for a client */
    public static class Summary
    {
        public final String clientID;
        public String hostname = "";
        /** the release it ran at its last check-in, the one it should run (and why), and when it last checked */
        public String release = "";
        public String releaseTarget = "";
        public String releaseReason = "";
        public long releaseChecked;
        public boolean standingBy;
        /** updates waiting, -1 when it's never been checked or couldn't be */
        public int updates = -1;
        public long updatesChecked;
        public String updatesProblem = "";
        public boolean tracked;
        /** changes since the baseline waiting for approval (its files' and its task baselines'), -1 when it isn't tracked */
        public int changes = -1;
        /** of them, its task baselines' (records added, gone or changed), and how many of those are high */
        public int taskChanges;
        public int taskHigh;
        public long lastScan;
        /** its configuration rules (one a path) */
        public int rules;
        /** of them, the ones whose last check found them in place */
        public int inPlace;
        /** of them, the ones checked at all (a check that couldn't ask doesn't count) */
        public int checked;
        /** of the ones not in place, those changed on the client since they last were */
        public int changedOnClient;
        /** held on the client (local overrides): not counted as checked */
        public int held;
        public long configurationChecked;
        /** its policies' tests: passed, failed, and couldn't be checked; all 0 when it has no policy or hasn't been checked */
        public int testsPassed;
        public int testsFailed;
        public int testsErrors;
        public long testsChecked;
        public String testsProblem = "";
        /** the conformance policies that apply to it */
        public int policies;
        /** its services as last listed: when (0: never), how many, how many running, and those that failed, by name */
        public long servicesListed;
        public int services;
        public int servicesRunning;
        public final List<String> servicesFailed = new ArrayList<String>();
        /** the services its configuration policies say something about (once listed), and of them those that are as they say */
        public int servicesWanted;
        public int servicesAsPolicy;
        /** the services that count - those its policies name, and any that failed - and of them those as they should be (as the policy says, and not failed) */
        public int servicesCounted;
        public int servicesOk;
        /** services held (changed by hand, not as their policy says: a reminder to put them back), by name */
        public final List<String> servicesHeld = new ArrayList<String>();

        /** services as they should be, as a percentage; -1 when none count (or never listed) */
        public int servicesConformance()
        {
            return servicesCounted == 0 ? -1 : (int) Math.floor(servicesOk * 100.0 / servicesCounted);
        }
        /** its SELinux denials since the check before its last; null when they've never been counted */
        public com.delcyon.capo.resources.SelinuxService.DenialCount denials;
        /** what the machine is and how it's doing, as it last said; null when it never has */
        public SystemFacts facts;

        Summary(String clientID)
        {
            this.clientID = clientID;
        }

        /** what people know it by: its hostname, or its id when it has none */
        public String name()
        {
            String known = hostname.isEmpty() && facts != null ? facts.hostname : hostname;
            return known.isEmpty() ? clientID : known;
        }

        /**
         * how much of what it should be, it is, as a percentage: configuration files in place and policy tests passed,
         * of the files and tests checked; -1 when nothing has been
         */
        public int conformance()
        {
            int of = checked + testsPassed + testsFailed;
            return of == 0 ? -1 : (int) Math.floor((inPlace + testsPassed) * 100.0 / of);
        }

        /** policy tests passed of those that could be checked, as a percentage; -1 when none */
        public int testsConformance()
        {
            int of = testsPassed + testsFailed;
            return of == 0 ? -1 : (int) Math.floor(testsPassed * 100.0 / of);
        }

        /** the tree's short form: ⬆12 Δ3 96% - only what's known */
        public String chips()
        {
            List<String> chips = new ArrayList<String>();
            if (updates > 0)
            {
                chips.add("\u2b06" + String.format("%,d", updates));
            }
            if (changes > 0)
            {
                chips.add("\u0394" + String.format("%,d", changes));
            }
            if (conformance() >= 0 && conformance() < 100)
            {
                chips.add(conformance() + "%");
            }
            if (chips.isEmpty() && (updates == 0 || changes == 0 || conformance() == 100))
            {
                chips.add("\u2713");
            }
            return String.join(" ", chips);
        }

        /** the chips in words */
        public String describe()
        {
            List<String> lines = new ArrayList<String>();
            lines.add(updates < 0 ? "Updates: not checked yet" + (updatesProblem.isEmpty() ? "" : " (" + updatesProblem + ")") : updates + (updates == 1 ? " update" : " updates") + " waiting");
            lines.add(tracked == false ? "Integrity: not tracked" : changes + (changes == 1 ? " change" : " changes") + " since the baseline to approve" + (taskChanges > 0 ? " (" + taskChanges + " in task results" + (taskHigh > 0 ? ", " + taskHigh + " high" : "") + ")" : ""));
            lines.add(rules == 0 ? "Configuration: no files" : checked == 0 && held == 0 ? "Configuration: " + rules + " files, not checked yet" : "Configuration: " + inPlace + " of " + checked + " files in place" + (changedOnClient > 0 ? ", " + changedOnClient + " changed on the client" : "") + (held > 0 ? ", " + held + " held" : "") + (checked + held < rules ? ", " + (rules - checked - held) + " not checked" : ""));
            int tests = testsPassed + testsFailed + testsErrors;
            lines.add(policies == 0 && tests == 0 ? "Policy tests: no policy applies" : testsChecked == 0 ? "Policy tests: not checked yet" : tests == 0 ? "Policy tests: none" + (testsProblem.isEmpty() ? "" : " (" + testsProblem + ")") : "Policy tests: " + testsPassed + " of " + tests + " passed" + (testsFailed > 0 ? ", " + testsFailed + " failed" : "") + (testsErrors > 0 ? ", " + testsErrors + " couldn't be checked" : ""));
            if (conformance() >= 0)
            {
                lines.add("Compliance: " + conformance() + "%");
            }
            return String.join("\n", lines);
        }
    }

    private final ReleaseService releaseService;
    private final PackageService packageService;
    private final ConfigurationService configurationService;
    private final IntegrityService integrityService;
    private final com.delcyon.capo.conformance.ConformanceService conformanceService;
    private final OnDemandService onDemandService;
    private final Map<String, Summary> summaries = new ConcurrentHashMap<String, Summary>();
    /** when a client's configuration files were last checked, kept here so a check that finds nothing new writes nothing */
    private final Map<String, Long> configurationChecked = new ConcurrentHashMap<String, Long>();
    /** kind|client -> when this server last ran that check on it */
    private final Map<String, Long> lastRun = new ConcurrentHashMap<String, Long>();
    /** clients' facts, as last reported; read from health/system.xml the first time */
    private final Map<String, java.util.Optional<SystemFacts>> facts = new ConcurrentHashMap<String, java.util.Optional<SystemFacts>>();
    /** when asking a client for its facts last failed */
    private final Map<String, Long> factsFailed = new ConcurrentHashMap<String, Long>();
    private final long started = System.currentTimeMillis();
    private final ScheduledExecutorService factsSchedule = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "client facts");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService schedule = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "client status");
        thread.setDaemon(true);
        return thread;
    });

    private final com.delcyon.capo.tasks.TaskBaselineService taskBaselineService;
    /** clients whose configuration files auto-update should look at: after a change, or for one that wasn't connected */
    private final java.util.Set<String> autoUpdatePending = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicBoolean autoUpdateScheduled = new java.util.concurrent.atomic.AtomicBoolean();
    /** seconds after a change before auto-update looks: several saves together make one pass */
    private static final int AUTO_UPDATE_DELAY_SECONDS = 10;
    private final ScheduledExecutorService autoUpdateSchedule = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "configuration auto-update");
        thread.setDaemon(true);
        return thread;
    });

    public ClientStatusService(ReleaseService releaseService, PackageService packageService, ConfigurationService configurationService, IntegrityService integrityService, com.delcyon.capo.conformance.ConformanceService conformanceService, OnDemandService onDemandService, com.delcyon.capo.tasks.TaskBaselineService taskBaselineService)
    {
        this.taskBaselineService = taskBaselineService;
        this.releaseService = releaseService;
        this.packageService = packageService;
        this.configurationService = configurationService;
        this.integrityService = integrityService;
        this.conformanceService = conformanceService;
        this.onDemandService = onDemandService;
        packageService.watch(new PackageService.Watcher()
        {
            @Override
            public void updatesFound(String clientID, List<InstalledPackage> updates)
            {
                recordUpdates(clientID, updates, "");
            }

            @Override
            public void packagesRead(PackageList packages)
            {
                dropInstalled(packages);
            }
        });
        configurationService.watchStatus(this::recordFile);
    }

    /** the daily checks start; summaries are read again when what they're made from changes */
    public void start(RepositoryChanges repositoryChanges)
    {
        repositoryChanges.subscribe(changes -> {
            if (changes.touches("/configuration", "/compliance"))
            {
                summaries.clear();
            }
            else
            {
                changes.getClients().forEach(summaries::remove);
            }
            //a library file, rule, value, hold or mode changed, or a client's imported copy: auto-update looks again
            if (changes.touches("/configuration"))
            {
                try
                {
                    autoUpdatePending.addAll(releaseService.listClients());
                }
                catch (Exception exception)
                {
                    CapoApplication.logger.log(Level.WARNING, "Couldn't list the clients for auto-update", exception);
                }
                scheduleAutoUpdate();
            }
            else
            {
                for (String clientID : changes.getClients())
                {
                    if (changes.touches("/clients/" + clientID + "/" + CapoApplication.getConfiguration().getValue(com.delcyon.capo.Configuration.PREFERENCE.RESOURCE_DIR)))
                    {
                        autoUpdatePending.add(clientID);
                        scheduleAutoUpdate();
                    }
                }
            }
        });
        schedule.scheduleWithFixedDelay(this::checkDueClients, SCHEDULE_CHECK_MINUTES, SCHEDULE_CHECK_MINUTES, TimeUnit.MINUTES);
        //facts on their own thread, so a long daily check doesn't hold them up
        factsSchedule.scheduleWithFixedDelay(this::refreshConnectedFacts, 1, FACTS_MINUTES, TimeUnit.MINUTES);
    }

    // ===================================== summaries =====================================

    public Summary summary(String clientID)
    {
        Summary summary = summaries.computeIfAbsent(clientID, this::read);
        summary.standingBy = onDemandService.isConnected(clientID);
        summary.facts = facts(clientID);
        return summary;
    }

    public List<Summary> summaries(List<String> clientIDs)
    {
        List<Summary> list = new ArrayList<Summary>();
        //only the clients whoever's looking may see
        for (String clientID : releaseService.visibleOnly(clientIDs))
        {
            list.add(summary(clientID));
        }
        return list;
    }

    /**
     * several clients' summaries as one: the updates and changes added up (of the clients they're known for), the
     * files in place of all the files checked
     */
    public Summary combined(String name, List<String> clientIDs)
    {
        Summary all = new Summary(name);
        for (Summary one : summaries(clientIDs))
        {
            if (one.updates >= 0)
            {
                all.updates = Math.max(all.updates, 0) + one.updates;
            }
            if (one.tracked)
            {
                all.tracked = true;
                all.changes = Math.max(all.changes, 0) + one.changes;
                all.taskChanges += one.taskChanges;
                all.taskHigh += one.taskHigh;
            }
            all.rules += one.rules;
            all.checked += one.checked;
            all.inPlace += one.inPlace;
            all.changedOnClient += one.changedOnClient;
            all.held += one.held;
            all.testsPassed += one.testsPassed;
            all.testsFailed += one.testsFailed;
            all.testsErrors += one.testsErrors;
            all.testsChecked = Math.max(all.testsChecked, one.testsChecked);
            all.servicesListed = Math.max(all.servicesListed, one.servicesListed);
            all.services += one.services;
            all.servicesRunning += one.servicesRunning;
            one.servicesFailed.forEach(failed -> all.servicesFailed.add(one.clientID + ": " + failed));
            all.servicesWanted += one.servicesWanted;
            all.servicesAsPolicy += one.servicesAsPolicy;
            all.servicesCounted += one.servicesCounted;
            all.servicesOk += one.servicesOk;
            one.servicesHeld.forEach(held -> all.servicesHeld.add(one.clientID + ": " + held));
            if (one.denials != null && one.denials.selinux && one.denials.problem.isEmpty())
            {
                if (all.denials == null)
                {
                    all.denials = new com.delcyon.capo.resources.SelinuxService.DenialCount();
                    all.denials.selinux = true;
                }
                all.denials.total += one.denials.total;
                all.denials.permissive += one.denials.permissive;
                all.denials.checked = Math.max(all.denials.checked, one.denials.checked);
                one.denials.byDomain.forEach((domain, classes) -> classes.forEach((kind, count) -> all.denials.byDomain.computeIfAbsent(domain, key -> new java.util.LinkedHashMap<String, Integer>()).merge(kind, count, Integer::sum)));
            }
        }
        return all;
    }

    private Summary read(String clientID)
    {
        Summary summary = new Summary(clientID);
        try
        {
            summary.hostname = releaseService.getHostname(clientID);
            try
            {
                Element update = releaseService.getLastUpdate(clientID);
                if (update != null)
                {
                    summary.release = update.getAttribute("running");
                    summary.releaseChecked = Long.parseLong("0" + update.getAttribute("time"));
                }
                ReleaseService.Resolution resolution = releaseService.resolve(clientID);
                summary.releaseTarget = resolution.release == null ? "" : resolution.release;
                summary.releaseReason = resolution.reason;
            }
            catch (Exception exception)
            {
                summary.releaseReason = "couldn't say: " + exception.getMessage();
            }
            Document updates = readDocument(healthURI(clientID) + "/" + UPDATES);
            if (updates != null)
            {
                Element root = updates.getDocumentElement();
                summary.updates = Integer.parseInt(root.getAttribute("count").isEmpty() ? "-1" : root.getAttribute("count"));
                summary.updatesChecked = number(root.getAttribute("time"));
                summary.updatesProblem = root.getAttribute("problem");
            }
            summary.tracked = integrityService.isTracked(clientID);
            if (summary.tracked)
            {
                summary.changes = integrityService.getPendingCount(clientID);
                summary.lastScan = number(integrityService.getTracking(clientID).getAttribute("lastScanTime"));
            }
            if (taskBaselineService != null && taskBaselineService.baselines(clientID).isEmpty() == false)
            {
                int[] pending = taskBaselineService.pending(clientID);
                summary.tracked = true;
                summary.changes = Math.max(summary.changes, 0) + pending[0];
                summary.taskChanges = pending[0];
                summary.taskHigh = pending[1];
            }
            Map<String, String> states = fileStates(clientID);
            for (ConfigurationService.Applied applied : configurationService.appliedFor(clientID))
            {
                summary.rules++;
                String recorded = states.get(applied.rule.name);
                String state = recorded == null ? null : recorded.split("\\|", 2)[0];
                String flag = recorded == null || recorded.contains("|") == false ? "" : recorded.split("\\|", 2)[1];
                if (flag.equals("held"))
                {
                    //a local override: neither in place nor not
                    summary.held++;
                    continue;
                }
                if (state != null && state.equals(ConfigurationService.Status.State.unknown.name()) == false)
                {
                    summary.checked++;
                    if (state.equals(ConfigurationService.Status.State.same.name()))
                    {
                        summary.inPlace++;
                    }
                    else if (flag.equals(ConfigurationService.Side.client.name()) || flag.equals(ConfigurationService.Side.both.name()))
                    {
                        summary.changedOnClient++;
                    }
                }
            }
            //what its policies say about its SELinux counts as configuration too, beside how it was last read
            for (com.delcyon.capo.resources.SelinuxService.SettingStatus setting : ((CapoServer) CapoApplication.getApplication()).getSelinuxService().policyStatus(clientID, false))
            {
                summary.rules++;
                if (setting.read == 0)
                {
                    continue;
                }
                summary.checked++;
                if (setting.inPlace)
                {
                    summary.inPlace++;
                }
            }
            Long checked = configurationChecked.get(clientID);
            Document configuration = readDocument(healthURI(clientID) + "/" + CONFIGURATION);
            summary.configurationChecked = checked != null ? checked : configuration == null ? 0 : number(configuration.getDocumentElement().getAttribute("time"));
            summary.policies = conformanceService.policiesFor(clientID).size();
            readServices(summary);
            summary.denials = readDenials(clientID);
            com.delcyon.capo.conformance.ConformanceService.Results results = conformanceService.getResults(clientID);
            if (results != null)
            {
                summary.testsChecked = results.time;
                summary.testsProblem = results.problem;
                summary.testsPassed = results.count("pass");
                summary.testsFailed = results.count("fail");
                summary.testsErrors = results.count("error");
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't read " + clientID + "'s status", exception);
        }
        return summary;
    }

    private long number(String text)
    {
        return text == null || text.isEmpty() ? 0 : Long.parseLong(text);
    }

    // ===================================== recording =====================================

    /** a client's updates as last checked (wherever that was), and when */
    public static final class RecordedUpdates
    {
        public final List<InstalledPackage> updates;
        public final long time;

        RecordedUpdates(List<InstalledPackage> updates, long time)
        {
            this.updates = updates;
            this.time = time;
        }
    }

    /** the updates a client's waiting for as last checked, those since installed gone; null when they weren't checked, or were before the whole of each was kept */
    public RecordedUpdates recordedUpdates(String clientID) throws Exception
    {
        Document document = readDocument(healthURI(clientID) + "/" + UPDATES);
        if (document == null || document.getDocumentElement().getAttribute("count").equals("-1"))
        {
            return null;
        }
        List<InstalledPackage> updates = new ArrayList<InstalledPackage>();
        NodeList elements = document.getDocumentElement().getElementsByTagName("package");
        for (int index = 0; index < elements.getLength(); index++)
        {
            String line = ((Element) elements.item(index)).getAttribute("line");
            if (line.isEmpty())
            {
                return null;
            }
            updates.add(new InstalledPackage(line));
        }
        return new RecordedUpdates(updates, number(document.getDocumentElement().getAttribute("time")));
    }

    /** its SELinux denials as last counted; null when they never have been */
    private com.delcyon.capo.resources.SelinuxService.DenialCount readDenials(String clientID) throws Exception
    {
        Document document = readDocument(healthURI(clientID) + "/" + DENIALS);
        if (document == null)
        {
            return null;
        }
        Element root = document.getDocumentElement();
        com.delcyon.capo.resources.SelinuxService.DenialCount count = new com.delcyon.capo.resources.SelinuxService.DenialCount();
        count.checked = number(root.getAttribute("time"));
        count.from = number(root.getAttribute("from"));
        count.selinux = "true".equals(root.getAttribute("selinux"));
        count.mode = root.getAttribute("mode");
        count.total = (int) number(root.getAttribute("count"));
        count.permissive = (int) number(root.getAttribute("permissive"));
        count.problem = root.getAttribute("problem");
        NodeList domains = root.getElementsByTagName("domain");
        for (int index = 0; index < domains.getLength(); index++)
        {
            Element domain = (Element) domains.item(index);
            Map<String, Integer> classes = new java.util.LinkedHashMap<String, Integer>();
            NodeList kinds = domain.getElementsByTagName("class");
            for (int each = 0; each < kinds.getLength(); each++)
            {
                Element kind = (Element) kinds.item(each);
                classes.put(kind.getAttribute("name"), (int) number(kind.getAttribute("count")));
            }
            count.byDomain.put(domain.getAttribute("name"), classes);
        }
        return count;
    }

    /** its SELinux denials, as just counted */
    private synchronized void recordDenials(String clientID, com.delcyon.capo.resources.SelinuxService.DenialCount count)
    {
        try
        {
            Document document = CapoApplication.getDocumentBuilder().newDocument();
            Element root = document.createElement("denials");
            document.appendChild(root);
            root.setAttribute("time", count.checked + "");
            root.setAttribute("from", count.from + "");
            root.setAttribute("selinux", count.selinux + "");
            root.setAttribute("mode", count.mode);
            root.setAttribute("count", count.total + "");
            root.setAttribute("permissive", count.permissive + "");
            if (count.problem.isEmpty() == false)
            {
                root.setAttribute("problem", count.problem);
            }
            count.byDomain.forEach((name, classes) -> {
                Element domain = document.createElement("domain");
                domain.setAttribute("name", name);
                domain.setAttribute("count", count.count(name) + "");
                classes.forEach((kind, number) -> {
                    Element element = document.createElement("class");
                    element.setAttribute("name", kind);
                    element.setAttribute("count", number + "");
                    domain.appendChild(element);
                });
                root.appendChild(domain);
            });
            writeDocument(healthURI(clientID) + "/" + DENIALS, document);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't record " + clientID + "'s SELinux denials", exception);
        }
    }

    /** counts its SELinux denials now, since its last count, and records them - only reading the machine; its summary */
    public Summary countDenialsNow(String clientID)
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        countDenials(clientID);
        summaries.remove(clientID);
        return summary(clientID);
    }

    /** counts its SELinux denials since its last count (the last day, the first time) and records them - only reading */
    private void countDenials(String clientID)
    {
        com.delcyon.capo.resources.SelinuxService.DenialCount last = summary(clientID).denials;
        long now = System.currentTimeMillis();
        long from = last != null && last.checked > 0 ? last.checked : now - DENIALS_AT_LEAST_MILLIS;
        com.delcyon.capo.resources.SelinuxService.DenialCount count;
        try
        {
            count = configurationService.asServer(() -> ((CapoServer) CapoApplication.getApplication()).getSelinuxService().countDenials(clientID, from));
        }
        catch (Exception exception)
        {
            count = new com.delcyon.capo.resources.SelinuxService.DenialCount();
            count.checked = now;
            count.from = from;
            //it was on, as far as is known; a client that couldn't say keeps that
            count.selinux = last == null || last.selinux;
            count.problem = exception.getMessage() == null ? exception.toString() : exception.getMessage();
        }
        recordDenials(clientID, count);
        lastRun.put("denials|" + clientID, now);
    }

    /** the updates a client's waiting for, as just found (problem: why they couldn't be, when they couldn't) */
    public synchronized void recordUpdates(String clientID, List<InstalledPackage> updates, String problem)
    {
        try
        {
            Document document = CapoApplication.getDocumentBuilder().newDocument();
            Element root = document.createElement("updates");
            document.appendChild(root);
            root.setAttribute("time", System.currentTimeMillis() + "");
            root.setAttribute("count", updates == null ? "-1" : updates.size() + "");
            if (problem.isEmpty() == false)
            {
                root.setAttribute("problem", problem);
            }
            for (InstalledPackage update : updates == null ? List.<InstalledPackage> of() : updates)
            {
                Element element = document.createElement("package");
                element.setAttribute("key", update.key());
                element.setAttribute("name", update.name);
                element.setAttribute("arch", update.arch);
                element.setAttribute("evr", update.evr());
                //all of it: the Packages tab lists them from here
                element.setAttribute("line", update.line());
                root.appendChild(element);
            }
            writeDocument(healthURI(clientID) + "/" + UPDATES, document);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't record " + clientID + "'s updates", exception);
        }
    }

    /**
     * a list of what's installed was read: updates it now has at (or past) the version waited for are no longer
     * waiting - so applying them shows at once, without checking for updates again
     */
    private synchronized void dropInstalled(PackageList packages)
    {
        try
        {
            Document document = readDocument(healthURI(packages.clientID) + "/" + UPDATES);
            if (document == null)
            {
                return;
            }
            Map<String, List<InstalledPackage>> installed = packages.byKey();
            NodeList elements = document.getDocumentElement().getElementsByTagName("package");
            List<Element> done = new ArrayList<Element>();
            for (int index = 0; index < elements.getLength(); index++)
            {
                Element element = (Element) elements.item(index);
                List<InstalledPackage> versions = installed.get(element.getAttribute("key"));
                if (versions != null && versions.stream().anyMatch(version -> packageService.compareVersionStrings(version.evr(), element.getAttribute("evr")) >= 0))
                {
                    done.add(element);
                }
            }
            if (done.isEmpty())
            {
                return;
            }
            for (Element element : done)
            {
                element.getParentNode().removeChild(element);
            }
            document.getDocumentElement().setAttribute("count", document.getDocumentElement().getElementsByTagName("package").getLength() + "");
            writeDocument(healthURI(packages.clientID) + "/" + UPDATES, document);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't update " + packages.clientID + "'s updates from its packages", exception);
        }
    }

    /** a configuration file was checked: written when its state changed, the time kept either way */
    private synchronized void recordFile(String clientID, ConfigurationService.Status status)
    {
        try
        {
            configurationChecked.put(clientID, System.currentTimeMillis());
            if (status.state == ConfigurationService.Status.State.unknown)
            {
                //couldn't ask: what was known stays
                summaries.remove(clientID);
                return;
            }
            Map<String, String> states = fileStates(clientID);
            //its state, and whether it's held or (when it isn't in place) which side changed it
            String flag = status.hold != null ? "held" : status.side == ConfigurationService.Side.none ? "" : status.side.name();
            String state = status.state.name() + (flag.isEmpty() ? "" : "|" + flag);
            if (state.equals(states.get(status.rule.name)))
            {
                summaries.remove(clientID);
                return;
            }
            states.put(status.rule.name, state);
            Document document = CapoApplication.getDocumentBuilder().newDocument();
            Element root = document.createElement("configuration");
            document.appendChild(root);
            root.setAttribute("time", System.currentTimeMillis() + "");
            for (Map.Entry<String, String> entry : states.entrySet())
            {
                Element element = document.createElement("file");
                element.setAttribute("rule", entry.getKey());
                String[] parts = entry.getValue().split("\\|", 2);
                element.setAttribute("state", parts[0]);
                if (parts.length > 1)
                {
                    element.setAttribute("flag", parts[1]);
                }
                root.appendChild(element);
            }
            writeDocument(healthURI(clientID) + "/" + CONFIGURATION, document);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't record " + clientID + "'s configuration status", exception);
        }
    }

    /** rule name -> its file's last state on the client (same, differs...; then |held, |client, |server...), as last checked */
    public Map<String, String> getFileStates(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        return fileStates(clientID);
    }

    /** rule name -> its last state on the client */
    private Map<String, String> fileStates(String clientID) throws Exception
    {
        Map<String, String> states = new java.util.TreeMap<String, String>();
        Document document = readDocument(healthURI(clientID) + "/" + CONFIGURATION);
        if (document != null)
        {
            NodeList files = document.getDocumentElement().getElementsByTagName("file");
            for (int index = 0; index < files.getLength(); index++)
            {
                Element file = (Element) files.item(index);
                states.put(file.getAttribute("rule"), file.getAttribute("state") + (file.getAttribute("flag").isEmpty() ? "" : "|" + file.getAttribute("flag")));
            }
        }
        return states;
    }

    // ===================================== facts =====================================

    /** a client's facts as it last reported them, or null */
    public SystemFacts facts(String clientID)
    {
        return facts.computeIfAbsent(clientID, id -> {
            try
            {
                Document document = readDocument(healthURI(id) + "/" + SYSTEM);
                return java.util.Optional.ofNullable(document == null ? null : new SystemFacts(document.getDocumentElement()));
            }
            catch (Exception exception)
            {
                return java.util.Optional.empty();
            }
        }).orElse(null);
    }

    /** asks a client for its facts now - only reading - and keeps them */
    public SystemFacts refreshFacts(String clientID) throws Exception
    {
        try
        {
            Element answer = onDemandService.ask(clientID, session -> session.facts(), FACTS_TIMEOUT_MILLIS);
            Document document = CapoApplication.getDocumentBuilder().newDocument();
            Element root = document.createElement("facts");
            root.setAttribute("time", System.currentTimeMillis() + "");
            document.appendChild(root);
            for (org.w3c.dom.Node child = answer.getFirstChild(); child != null; child = child.getNextSibling())
            {
                if (child instanceof Element && "content".equals(child.getNodeName()) == false)
                {
                    root.appendChild(document.importNode(child, true));
                }
            }
            writeDocument(healthURI(clientID) + "/" + SYSTEM, document);
            SystemFacts systemFacts = new SystemFacts(root);
            facts.put(clientID, java.util.Optional.of(systemFacts));
            factsFailed.remove(clientID);
            return systemFacts;
        }
        catch (Exception exception)
        {
            factsFailed.put(clientID, System.currentTimeMillis());
            throw exception;
        }
    }

    // ===================================== auto-update =====================================

    private void scheduleAutoUpdate()
    {
        if (autoUpdateScheduled.compareAndSet(false, true))
        {
            autoUpdateSchedule.schedule(this::autoUpdatePass, AUTO_UPDATE_DELAY_SECONDS, TimeUnit.SECONDS);
        }
    }

    /** the pending clients that are connected: their files with a mode other than manual checked, and pushed where it says */
    private void autoUpdatePass()
    {
        autoUpdateScheduled.set(false);
        try
        {
            if (configurationService.anyAutomatic() == false)
            {
                autoUpdatePending.clear();
                return;
            }
            for (String clientID : new ArrayList<String>(autoUpdatePending))
            {
                //one that isn't connected waits for it
                if (onDemandService.isConnected(clientID))
                {
                    autoUpdatePending.remove(clientID);
                    configurationService.asServer(() -> configurationService.autoUpdate(clientID));
                }
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Auto-update couldn't finish", exception);
        }
    }

    /** every connected client's facts, asked for together; one that couldn't say lately is left for a while */
    private void refreshConnectedFacts()
    {
        //a client that's back gets what auto-update held for it
        if (autoUpdatePending.isEmpty() == false && autoUpdatePending.stream().anyMatch(onDemandService::isConnected))
        {
            scheduleAutoUpdate();
        }
        long now = System.currentTimeMillis();
        List<String> due = new ArrayList<String>();
        for (String clientID : onDemandService.getConnectedClientIDs())
        {
            Long failed = factsFailed.get(clientID);
            if (failed == null || now - failed > FACTS_RETRY_MILLIS)
            {
                due.add(clientID);
            }
        }
        if (due.isEmpty())
        {
            return;
        }
        java.util.concurrent.ExecutorService pool = Executors.newFixedThreadPool(Math.min(8, due.size()));
        try
        {
            for (String clientID : due)
            {
                pool.submit(() -> {
                    try
                    {
                        refreshFacts(clientID);
                    }
                    catch (Exception exception)
                    {
                        CapoApplication.logger.log(Level.FINE, "Couldn't get " + clientID + "'s facts: " + exception.getMessage());
                    }
                });
            }
            pool.shutdown();
            pool.awaitTermination(FACTS_TIMEOUT_MILLIS * 2, TimeUnit.MILLISECONDS);
        }
        catch (InterruptedException exception)
        {
            Thread.currentThread().interrupt();
        }
        finally
        {
            pool.shutdownNow();
        }
    }

    // ===================================== checking =====================================

    /** hours between a client's checks; 0 turns the daily check off */
    public int getCheckHours()
    {
        return CapoApplication.getConfiguration().getIntValue(CapoServer.Preferences.STATUS_CHECK_HOURS);
    }

    /** checks a client now - its updates, its configuration files, then its policy tests - only reading; returns its summary */
    public Summary checkNow(String clientID)
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        return check(clientID, true, true, true, true);
    }

    /** its updates, its configuration (files and packages, written where their mode says), its policy tests: those asked */
    private Summary check(String clientID, boolean updates, boolean configuration, boolean compliance, boolean denials)
    {
        if (updates)
        {
            try
            {
                refreshFacts(clientID);
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.FINE, "Couldn't get " + clientID + "'s facts: " + exception.getMessage());
            }
            //what's installed read again first: the Packages tab's list (and the updates since installed) as of now
            try
            {
                packageService.refresh(clientID);
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.FINE, "Couldn't read " + clientID + "'s packages: " + exception.getMessage());
            }
            try
            {
                packageService.updates(clientID);
            }
            catch (Exception exception)
            {
                recordUpdates(clientID, null, exception.getMessage() == null ? exception.toString() : exception.getMessage());
            }
            lastRun.put("updates|" + clientID, System.currentTimeMillis());
        }
        if (configuration)
        {
            try
            {
                for (ConfigurationService.Rule rule : configurationService.rulesFor(clientID))
                {
                    //and written, as the server, where its update mode says
                    configurationService.autoUpdate(clientID, configurationService.status(clientID, rule));
                }
                //its policies' packages, where their mode says (as the server: whoever asked for the check needn't change packages)
                configurationService.asServer(() -> configurationService.autoUpdatePackages(clientID));
                //its services: as its policies say, where their mode says - what's held left alone; a policy says them only when it's told (Import services, Put in a policy)
                configurationService.asServer(() -> configurationService.autoUpdateServices(clientID));
                //its SELinux: read (where its policies say something about it), and put as they say where their mode says
                configurationService.asServer(() -> ((CapoServer) CapoApplication.getApplication()).getSelinuxService().autoUpdate(clientID));
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't check " + clientID + "'s configuration", exception);
            }
            //and listed as they are now, after that: which are running, which failed (the Status tab and its Services tab)
            try
            {
                servicesService().list(clientID);
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.FINE, "Couldn't list " + clientID + "'s services: " + exception.getMessage());
            }
            lastRun.put("configuration|" + clientID, System.currentTimeMillis());
        }
        if (compliance)
        {
            try
            {
                conformanceService.check(clientID);
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't check " + clientID + "'s policy tests", exception);
            }
            lastRun.put("compliance|" + clientID, System.currentTimeMillis());
        }
        if (denials)
        {
            countDenials(clientID);
        }
        summaries.remove(clientID);
        return summary(clientID);
    }

    /** how often each kind of check runs on a client - configuration, compliance, integrity - and where that comes from */
    public List<Schedule> schedulesFor(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        int defaultMinutes = Math.max(0, getCheckHours()) * 60;
        List<Schedule> schedules = new ArrayList<Schedule>();
        schedules.add(configurationService.scheduleFor(clientID, defaultMinutes));
        Schedule configuration = schedules.get(0);
        schedules.add(conformanceService.scheduleFor(clientID, defaultMinutes));
        schedules.add(denialsSchedule(configuration));
        if (integrityService != null && integrityService.isTracked(clientID))
        {
            schedules.add(integrityService.scheduleFor(clientID));
        }
        else
        {
            Schedule integrity = new Schedule("integrity");
            integrity.from = "not tracked";
            schedules.add(integrity);
        }
        return schedules;
    }

    /** SELinux denials are counted with its configuration checks, and at least daily */
    private Schedule denialsSchedule(Schedule configuration)
    {
        Schedule denials = new Schedule("denials");
        int daily = (int) (DENIALS_AT_LEAST_MILLIS / 60000);
        boolean withConfiguration = configuration.isScheduled() && configuration.minutes <= daily;
        denials.minutes = withConfiguration ? configuration.minutes : daily;
        denials.from = withConfiguration ? "with its configuration: " + configuration.from : "at least daily";
        return denials;
    }

    private void checkDueClients()
    {
        int hours = Math.max(0, getCheckHours());
        long now = System.currentTimeMillis();
        for (String clientID : onDemandService.getConnectedClientIDs())
        {
            try
            {
                Summary summary = summary(clientID);
                boolean updates = hours > 0 && due(now, last("updates", clientID, summary.updatesChecked), hours * 60 * 60000L);
                Schedule configurationSchedule = configurationService.scheduleFor(clientID, hours * 60);
                boolean configuration = configurationSchedule.isScheduled() && due(now, last("configuration", clientID, summary.configurationChecked), configurationSchedule.millis());
                Schedule complianceSchedule = conformanceService.scheduleFor(clientID, hours * 60);
                boolean compliance = complianceSchedule.isScheduled() && due(now, last("compliance", clientID, summary.testsChecked), complianceSchedule.millis());
                //its SELinux denials: as often as its configuration is checked, and at least daily
                Schedule denialsSchedule = denialsSchedule(configurationSchedule);
                boolean denials = due(now, last("denials", clientID, summary.denials == null ? 0 : summary.denials.checked), denialsSchedule.millis());
                if (updates || configuration || compliance || denials)
                {
                    List<String> doing = new ArrayList<String>();
                    if (updates)
                    {
                        doing.add("updates (every " + hours + " hours)");
                    }
                    if (configuration)
                    {
                        doing.add("configuration (" + configurationSchedule.describe() + ")");
                    }
                    if (compliance)
                    {
                        doing.add("policy tests (" + complianceSchedule.describe() + ")");
                    }
                    if (denials)
                    {
                        doing.add("SELinux denials (" + denialsSchedule.describe() + ")");
                    }
                    CapoApplication.logger.log(Level.INFO, "Checking " + clientID + "'s " + String.join(", ", doing));
                    check(clientID, updates, configuration, compliance, denials);
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't check " + clientID, exception);
            }
        }
    }

    /** when this kind of check last ran on the client: this run's record, else what's stored */
    private long last(String kind, String clientID, long stored)
    {
        return Math.max(lastRun.getOrDefault(kind + "|" + clientID, 0L), stored);
    }

    /** never checked: once the server has been up a while; else when the interval has passed */
    private boolean due(long now, long last, long interval)
    {
        return last == 0 ? now - started > FIRST_CHECK_DELAY_MILLIS : now - last > interval;
    }

    private com.delcyon.capo.resources.ServicesService servicesService()
    {
        return ((CapoServer) CapoApplication.getApplication()).getServicesService();
    }

    /** its services, from their last list: running, failed, and as its configuration policies say or not */
    private void readServices(Summary summary)
    {
        try
        {
            com.delcyon.capo.resources.ServicesService.ServiceList list = servicesService().latest(summary.clientID);
            if (list == null)
            {
                return;
            }
            summary.servicesListed = list.time();
            for (com.delcyon.capo.resources.ServicesService.ServiceState state : list.services)
            {
                summary.services++;
                summary.servicesRunning += state.isRunning() ? 1 : 0;
                //a disabled one that's failed is left over (a pid file), not down
                if (state.isDown())
                {
                    summary.servicesFailed.add(state.name);
                }
            }
            java.util.Set<String> named = new java.util.HashSet<String>();
            for (ConfigurationService.ServiceStatus status : configurationService.serviceStatus(configurationService.servicesAppliedFor(summary.clientID), list, ""))
            {
                String name = status.applied.wanted.name;
                if (named.add(name) == false)
                {
                    continue;
                }
                summary.servicesWanted++;
                summary.servicesAsPolicy += status.inPlace ? 1 : 0;
                if (status.hold != null && status.inPlace == false)
                {
                    summary.servicesHeld.add(name);
                }
                summary.servicesOk += status.inPlace && summary.servicesFailed.contains(name) == false ? 1 : 0;
            }
            for (String failed : summary.servicesFailed)
            {
                named.add(failed);
            }
            summary.servicesCounted = named.size();
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't read " + summary.clientID + "'s services: " + exception.getMessage());
        }
    }

    /** checks several clients at once (each waits on its own client), returning their summaries in the order given */
    public List<Summary> checkNow(List<String> clientIDs) throws Exception
    {
        java.util.concurrent.ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(8, clientIDs.size())));
        try
        {
            List<java.util.concurrent.Future<Summary>> futures = new ArrayList<java.util.concurrent.Future<Summary>>();
            for (String clientID : clientIDs)
            {
                futures.add(pool.submit(carry(() -> checkNow(clientID))));
            }
            List<Summary> checked = new ArrayList<Summary>();
            for (java.util.concurrent.Future<Summary> future : futures)
            {
                checked.add(future.get());
            }
            return checked;
        }
        finally
        {
            pool.shutdown();
        }
    }

    // ===================================== repository =====================================

    private String healthURI(String clientID)
    {
        if (clientID == null || clientID.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a client id: " + clientID);
        }
        return "repo:/clients/" + clientID + "/" + HEALTH;
    }
}
