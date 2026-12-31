package com.delcyon.capo.integrity;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.integrity.ScanComparison.Change;
import com.delcyon.capo.server.OnDemandService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Tracks clients' file integrity. Bringing a client in (startTracking) scans it with its effective policy and makes
 * that scan its baseline; after that it's scanned every intervalHours, each scan compared with the baseline: changes the
 * policy auto-approves go into the baseline, the rest wait as pending until someone approves them. Everything is kept
 * under /integrity/clients/&lt;client&gt;: tracking.xml, baseline.zip, changes.xml and the last few scans/.
 * <p>
 * A scan runs on the client in the background; this asks it how it's going every few seconds and then fetches the
 * result in pieces, all through OnDemandService, so no connection is held open while the client works.
 */
public class IntegrityService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    public static final String CLIENTS = IntegrityPolicyService.INTEGRITY + "/clients";
    public static final String TRACKING = "tracking.xml";
    public static final String BASELINE = "baseline.zip";
    public static final String CHANGES = "changes.xml";
    public static final String SCANS = "scans";
    public static final int DEFAULT_INTERVAL_HOURS = 24;
    /** scans kept per client */
    private static final int KEPT_SCANS = 5;
    private static final int CHUNK = 2 * 1024 * 1024;
    private static final long ASK_TIMEOUT = 120000;
    private static final long POLL_MILLIS = 2000;
    /** how long a scan may take before it's given up on */
    private static final long MAXIMUM_SCAN_MILLIS = 12 * 60 * 60 * 1000L;
    private static final long SCHEDULE_CHECK_MINUTES = 10;
    /** how soon a tracked client with no baseline yet is tried again */
    private static final long FIRST_SCAN_RETRY_MINUTES = 30;

    /** what a client's scan is doing right now, or did last */
    public static class Progress
    {
        public final String scanID;
        public final long started = System.currentTimeMillis();
        /** starting, scanning, fetching, comparing, done, failed */
        public volatile String stage = "starting";
        public volatile String message = "";
        public volatile boolean running = true;
        public volatile boolean failed = false;
        /** someone's asked for it to stop */
        public volatile boolean cancelRequested = false;
        public volatile long finished;
        //while scanning, from the client
        public volatile long entries;
        /** how many paths the last scan had (0: no idea yet - the first scan) */
        public volatile long expectedEntries;
        public volatile long hashed;
        public volatile long reused;
        public volatile long bytesHashed;
        public volatile int ruleIndex;
        public volatile int ruleCount;
        public volatile String rule = "";
        public volatile String path = "";
        /** the client's own time on it (ms) */
        public volatile long clientElapsed;
        //while fetching
        public volatile long fetched;
        public volatile long size;

        Progress(String scanID)
        {
            this.scanID = scanID;
        }

        /** 0-100: scanning is most of it (by paths against the last scan, or rules for a first scan), then fetching */
        public int getPercent()
        {
            switch (stage)
            {
                case "starting":
                    return 0;
                case "scanning":
                    double scanned;
                    if (expectedEntries > 0)
                    {
                        scanned = Math.min(0.99, entries / (double) expectedEntries);
                    }
                    else
                    {
                        scanned = ruleCount == 0 ? 0 : Math.max(0, ruleIndex - 1) / (double) ruleCount;
                    }
                    return (int) (scanned * 90);
                case "fetching":
                    return 90 + (int) (size == 0 ? 0 : 8 * fetched / (double) size);
                case "comparing":
                    return 98;
                default:
                    return 100;
            }
        }

        /** roughly how long is left (ms), or -1 when there's no telling */
        public long getRemaining()
        {
            int percent = getPercent();
            long elapsed = System.currentTimeMillis() - started;
            if (running == false || percent < 3 || elapsed < 3000 || (stage.equals("scanning") && expectedEntries == 0))
            {
                return -1;
            }
            return (long) (elapsed * (100 - percent) / (double) percent);
        }

        /** a line saying where it's got to */
        public String describe()
        {
            StringBuilder description = new StringBuilder();
            switch (stage)
            {
                case "scanning":
                    description.append("Scanning ").append(rule.isEmpty() ? "" : rule + " (rule " + ruleIndex + " of " + ruleCount + ")").append(" - ");
                    description.append(String.format("%,d", entries)).append(expectedEntries > 0 ? String.format(" of about %,d", expectedEntries) : "").append(" paths, ");
                    description.append(String.format("%,d files hashed (%s)", hashed, bytes(bytesHashed)));
                    description.append(String.format(", %,d unchanged", reused));
                    break;
                case "fetching":
                    description.append("Fetching the scan - ").append(bytes(fetched)).append(" of ").append(bytes(size));
                    break;
                default:
                    description.append(stage.substring(0, 1).toUpperCase()).append(stage.substring(1)).append(message.isEmpty() ? "" : " - " + message);
            }
            if (running)
            {
                description.append(" - ").append(seconds(System.currentTimeMillis() - started));
                long remaining = getRemaining();
                if (remaining >= 0)
                {
                    description.append(", about ").append(seconds(remaining)).append(" left");
                }
            }
            return description.toString();
        }

        private String seconds(long milliseconds)
        {
            long seconds = milliseconds / 1000;
            return seconds < 120 ? seconds + " s" : seconds / 60 + " min " + seconds % 60 + " s";
        }

        private String bytes(long bytes)
        {
            return bytes < 1024 * 1024 ? bytes / 1024 + " KB" : String.format("%.1f MB", bytes / (1024.0 * 1024));
        }

        @Override
        public String toString()
        {
            return describe();
        }
    }

    private final IntegrityPolicyService policyService;
    private final OnDemandService onDemandService;
    private final Map<String, Progress> progress = new ConcurrentHashMap<String, Progress>();
    private final ExecutorService scans = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "integrity scan");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService schedule = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "integrity schedule");
        thread.setDaemon(true);
        return thread;
    });
    /** repository writes from the scan threads, one at a time */
    private final Object repositoryLock = new Object();

    public IntegrityService(IntegrityPolicyService policyService, OnDemandService onDemandService)
    {
        this.policyService = policyService;
        this.onDemandService = onDemandService;
    }

    /** starts the daily scans of tracked clients */
    public void start()
    {
        schedule.execute(this::resumeInterrupted);
        schedule.scheduleWithFixedDelay(this::scanDueClients, 2, SCHEDULE_CHECK_MINUTES, TimeUnit.MINUTES);
    }

    // ===================================== tracking =====================================

    /** brings a client in: tracked from now, scanned now, and that scan its baseline */
    public void startTracking(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.INTEGRITY_TRACK, clientID);
        Document tracking = trackingDocument(clientID);
        Element element = tracking.getDocumentElement();
        element.setAttribute("tracked", "true");
        element.setAttribute("since", System.currentTimeMillis() + "");
        if (element.getAttribute("intervalHours").isEmpty())
        {
            element.setAttribute("intervalHours", DEFAULT_INTERVAL_HOURS + "");
        }
        writeTracking(clientID, tracking);
        scan(clientID, true);
    }

    /** no more scheduled scans; the baseline and history stay */
    public void stopTracking(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.INTEGRITY_TRACK, clientID);
        Document tracking = trackingDocument(clientID);
        tracking.getDocumentElement().setAttribute("tracked", "false");
        writeTracking(clientID, tracking);
    }

    /** scans a client now (its first scan becomes its baseline) */
    public void scanNow(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        scan(clientID, false);
    }

    public boolean isTracked(String clientID) throws Exception
    {
        return "true".equals(trackingDocument(clientID).getDocumentElement().getAttribute("tracked"));
    }

    /** a client's tracking record: tracked, since, intervalHours, baseline, baselineTime, lastScan, lastScanTime, lastResult */
    public Element getTracking(String clientID) throws Exception
    {
        return trackingDocument(clientID).getDocumentElement();
    }

    /** stops the client's running scan (it keeps nothing of it); false if none is running */
    public boolean cancelScan(String clientID)
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        Progress current = progress.get(clientID);
        if (current == null || current.running == false)
        {
            return false;
        }
        current.cancelRequested = true;
        current.message = "cancelling";
        return true;
    }

    /** the client's current or last scan, or null if there's been none since the server started */
    public Progress getProgress(String clientID)
    {
        return progress.get(clientID);
    }

    /** the changes waiting for approval, from the last scan: &lt;change path kind attributes severity firstSeen .../&gt; */
    /** how many changes since the baseline wait to be approved - from the count kept with them, not reading them all */
    public int getPendingCount(String clientID) throws Exception
    {
        Document document = readDocument(clientURI(clientID) + "/" + CHANGES);
        if (document == null)
        {
            return 0;
        }
        String pending = document.getDocumentElement().getAttribute("pending");
        return pending.isEmpty() ? getPendingChanges(clientID).size() : Integer.parseInt(pending);
    }

    public List<Element> getPendingChanges(String clientID) throws Exception
    {
        List<Element> changes = new ArrayList<Element>();
        Document document = readDocument(clientURI(clientID) + "/" + CHANGES);
        if (document != null)
        {
            NodeList nodes = document.getDocumentElement().getElementsByTagName("change");
            for (int index = 0; index < nodes.getLength(); index++)
            {
                changes.add((Element) nodes.item(index));
            }
        }
        return changes;
    }

    // ===================================== scanning =====================================

    private synchronized void scan(String clientID, boolean newBaseline) throws Exception
    {
        Progress current = progress.get(clientID);
        if (current != null && current.running)
        {
            throw new IllegalStateException(clientID + " is already being scanned (" + current + ")");
        }
        //checks the policy works out before anything starts
        policyService.getEffectivePolicy(clientID);
        String scanID = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        Progress started = new Progress(scanID);
        progress.put(clientID, started);
        recordInflight(clientID, scanID, newBaseline);
        scans.submit(carry(() -> runScan(clientID, started, newBaseline, false)));
    }

    /** a scan the server's following, kept until it's done: so a restart can pick it up */
    public static final String INFLIGHT = "inflight.xml";
    /** the server's stopping: a scan that stops with it stays recorded (not failed), for the next start to pick up */
    private volatile boolean stopping;

    /** the server's stopping (called first thing as it shuts down) */
    public void stopping()
    {
        stopping = true;
    }

    /** how long a scan picked up after a restart waits for its client to connect again */
    private static final long RECONNECT_TIMEOUT = 10 * 60 * 1000L;

    private void recordInflight(String clientID, String scanID, boolean newBaseline)
    {
        try
        {
            Document document = CapoApplication.getDocumentBuilder().newDocument();
            Element scan = document.createElement("scan");
            document.appendChild(scan);
            scan.setAttribute("id", scanID);
            scan.setAttribute("newBaseline", newBaseline + "");
            scan.setAttribute("started", System.currentTimeMillis() + "");
            synchronized (repositoryLock)
            {
                writeDocument(clientURI(clientID) + "/" + INFLIGHT, document);
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't record " + clientID + "'s scan; a restart won't pick it up", exception);
        }
    }

    /**
     * Picks up the scans that were running when the server stopped. The client carries on with a scan by itself, and
     * keeps one that's done until the server has it - so it's followed again by its id: waited for, fetched and
     * compared. One the client no longer has (it restarted too) is started again.
     */
    private void resumeInterrupted()
    {
        try
        {
            for (String clientID : childNames(CLIENTS))
            {
                Document inflight = readDocument(clientURI(clientID) + "/" + INFLIGHT);
                if (inflight == null)
                {
                    continue;
                }
                String scanID = inflight.getDocumentElement().getAttribute("id");
                boolean newBaseline = "true".equals(inflight.getDocumentElement().getAttribute("newBaseline"));
                Progress resumed = new Progress(scanID);
                resumed.message = "picked up after the server restarted";
                progress.put(clientID, resumed);
                CapoApplication.logger.log(Level.INFO, "Picking up integrity scan " + scanID + " of " + clientID + " the server was following when it stopped");
                scans.submit(() -> runScan(clientID, resumed, newBaseline, true));
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't pick up the scans running when the server stopped", exception);
        }
    }

    private void runScan(String clientID, Progress progress, boolean newBaseline, boolean resuming)
    {
        try
        {
            IntegrityPolicy policy = policyService.getEffectivePolicy(clientID);
            Document document = CapoApplication.getDocumentBuilder().newDocument();
            Element policyElement = policy.toElement(document, false);
            String lastEntries = getTracking(clientID).getAttribute("lastEntries");
            progress.expectedEntries = lastEntries.isEmpty() ? 0 : Long.parseLong(lastEntries);
            Element answer = null;
            if (resuming)
            {
                //the client carries on without the server: where's it got to?
                progress.stage = "picking it up after the server restarted";
                answer = onDemandService.ask(clientID, session -> session.scan(progress.scanID, "status", null, 0, 0), RECONNECT_TIMEOUT);
                if ("running".equals(answer.getAttribute("status")) == false && "done".equals(answer.getAttribute("status")) == false)
                {
                    CapoApplication.logger.log(Level.INFO, clientID + " no longer has scan " + progress.scanID + " (" + answer.getAttribute("status") + "); starting it again");
                    answer = null;
                }
            }
            if (answer == null)
            {
                progress.stage = "asking the client to start";
                answer = onDemandService.ask(clientID, session -> session.scan(progress.scanID, "start", policyElement, 0, 0), ASK_TIMEOUT);
            }
            check(answer);

            //wait for it
            progress.stage = "scanning";
            long giveUp = System.currentTimeMillis() + MAXIMUM_SCAN_MILLIS;
            while ("running".equals(answer.getAttribute("status")))
            {
                if (System.currentTimeMillis() > giveUp)
                {
                    throw new TimeoutException("the scan took longer than " + MAXIMUM_SCAN_MILLIS / 3600000 + " hours");
                }
                Thread.sleep(POLL_MILLIS);
                if (progress.cancelRequested)
                {
                    onDemandService.ask(clientID, session -> session.scan(progress.scanID, "cancel", null, 0, 0), ASK_TIMEOUT);
                    throw new java.util.concurrent.CancellationException("cancelled");
                }
                try
                {
                    answer = onDemandService.ask(clientID, session -> session.scan(progress.scanID, "status", null, 0, 0), ASK_TIMEOUT);
                    check(answer);
                    progress.entries = number(answer, "entries");
                    progress.hashed = number(answer, "hashed");
                    progress.reused = number(answer, "reused");
                    progress.bytesHashed = number(answer, "bytes");
                    progress.ruleIndex = (int) number(answer, "ruleIndex");
                    progress.ruleCount = (int) number(answer, "rules");
                    progress.rule = answer.getAttribute("rule");
                    progress.path = answer.getAttribute("path");
                    progress.clientElapsed = number(answer, "elapsed");
                    progress.message = "";
                }
                catch (TimeoutException timeoutException)
                {
                    progress.message = "waiting for the client: " + timeoutException.getMessage();
                }
            }
            if ("done".equals(answer.getAttribute("status")) == false)
            {
                throw new IllegalStateException("the client's scan " + answer.getAttribute("status") + (answer.getAttribute("error").isEmpty() ? "" : ": " + answer.getAttribute("error")));
            }

            //fetch it
            long size = Long.parseLong(answer.getAttribute("size"));
            progress.size = size;
            progress.entries = number(answer, "entries");
            String sha256 = answer.getAttribute("sha256");
            progress.stage = "fetching";
            ByteArrayOutputStream bytes = new ByteArrayOutputStream((int) Math.min(size, Integer.MAX_VALUE - 8));
            while (bytes.size() < size)
            {
                if (progress.cancelRequested)
                {
                    throw new java.util.concurrent.CancellationException("cancelled");
                }
                long offset = bytes.size();
                Element chunk = onDemandService.ask(clientID, session -> session.scan(progress.scanID, "fetch", null, offset, CHUNK), ASK_TIMEOUT);
                check(chunk);
                byte[] piece = Base64.getDecoder().decode(chunk.getElementsByTagName("content").item(0).getTextContent().trim());
                if (piece.length == 0)
                {
                    throw new IllegalStateException("the client's scan ended at " + offset + " of " + size + " bytes");
                }
                bytes.write(piece);
                progress.fetched = bytes.size();
            }
            byte[] zip = bytes.toByteArray();
            if (HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(zip)).equals(sha256) == false)
            {
                throw new IllegalStateException("the fetched scan doesn't match the client's SHA-256");
            }
            onDemandService.ask(clientID, session -> session.scan(progress.scanID, "keep", null, 0, 0), ASK_TIMEOUT);

            progress.stage = "comparing";
            progress.message = "";
            ScanArchive scan = new ScanArchive(zip);
            String result;
            synchronized (repositoryLock)
            {
                writeBytes(clientURI(clientID) + "/" + SCANS + "/" + progress.scanID + ".zip", zip);
                pruneScans(clientID);
                result = compare(clientID, progress.scanID, scan, zip, policy, newBaseline);
            }
            progress.stage = "done";
            progress.message = result;
            CapoApplication.logger.log(Level.INFO, "Integrity scan " + progress.scanID + " of " + clientID + ": " + result);
        }
        catch (java.util.concurrent.CancellationException cancelled)
        {
            progress.failed = true;
            progress.stage = "cancelled";
            progress.message = "nothing of it was kept";
            CapoApplication.logger.log(Level.INFO, "Integrity scan " + progress.scanID + " of " + clientID + " cancelled");
            try
            {
                synchronized (repositoryLock)
                {
                    recordScan(clientID, progress.scanID, "cancelled");
                }
            }
            catch (Exception recordException)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't record the cancelled scan of " + clientID, recordException);
            }
        }
        catch (Exception exception)
        {
            if (stopping)
            {
                CapoApplication.logger.log(Level.INFO, "Integrity scan " + progress.scanID + " of " + clientID + " stopped with the server; it's picked up when it starts");
                return;
            }
            progress.failed = true;
            progress.stage = "failed";
            progress.message = exception.getMessage() == null ? exception.toString() : exception.getMessage();
            CapoApplication.logger.log(Level.WARNING, "Integrity scan " + progress.scanID + " of " + clientID + " failed", exception);
            try
            {
                synchronized (repositoryLock)
                {
                    recordScan(clientID, progress.scanID, "failed: " + progress.message);
                }
            }
            catch (Exception recordException)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't record the failed scan of " + clientID, recordException);
            }
        }
        finally
        {
            progress.finished = System.currentTimeMillis();
            progress.running = false;
            try
            {
                if (stopping == false)
                {
                    synchronized (repositoryLock)
                    {
                        delete(clientURI(clientID) + "/" + INFLIGHT);
                    }
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't clear " + clientID + "'s scan record", exception);
            }
        }
    }

    /** compares a scan with the baseline (or makes it the baseline), records the changes, and returns a summary */
    private String compare(String clientID, String scanID, ScanArchive scan, byte[] zip, IntegrityPolicy policy, boolean newBaseline) throws Exception
    {
        String baselineURI = clientURI(clientID) + "/" + BASELINE;
        byte[] baselineBytes = readBytes(baselineURI);
        String result;
        List<Change> pending = new ArrayList<Change>();
        if (newBaseline || baselineBytes == null || baselineBytes.length == 0)
        {
            writeBytes(baselineURI, zip);
            Document tracking = trackingDocument(clientID);
            tracking.getDocumentElement().setAttribute("baseline", scanID);
            tracking.getDocumentElement().setAttribute("baselineTime", System.currentTimeMillis() + "");
            writeTracking(clientID, tracking);
            result = "baseline: " + scan.entries.size() + " paths (" + scan.info.getProperty("hashed", "0") + " hashed, " + scan.content.size() + " archived)";
        }
        else
        {
            ScanArchive baseline = new ScanArchive(baselineBytes);
            ScanComparison comparison = new ScanComparison(baseline, scan, policy);
            List<Change> autoApproved = comparison.getAutoApproved();
            pending = new ArrayList<Change>();
            //what was asked to be watched and baselined goes into the baseline
            List<String> adopt = adoptPaths(clientID);
            List<Change> adopted = new ArrayList<Change>();
            for (Change change : comparison.getPending())
            {
                if (adopt.stream().anyMatch(path -> isAtOrUnder(change.path, path)))
                {
                    adopted.add(change);
                }
                else
                {
                    pending.add(change);
                }
            }
            if (adopted.isEmpty() == false)
            {
                recordApprovals(clientID, scanID, adopted, baseline, "watched and baselined " + String.join(", ", adopt));
            }
            if (adopt.isEmpty() == false)
            {
                clearAdoptPaths(clientID);
            }
            List<Change> intoBaseline = new ArrayList<Change>(autoApproved);
            intoBaseline.addAll(adopted);
            if (intoBaseline.isEmpty() == false || comparison.dropped.isEmpty() == false)
            {
                ScanArchive promoted = comparison.promote(baseline, scan, intoBaseline);
                promoted.info.setProperty("promoted", scanID);
                writeBytes(baselineURI, promoted.toBytes());
            }
            int high = 0;
            for (Change change : pending)
            {
                if (change.getSeverity() >= 7000)
                {
                    high++;
                }
            }
            result = (adopted.isEmpty() ? "" : adopted.size() + " baselined as asked, ") + pending.size() + " pending" + (high > 0 ? " (" + high + " at severity 7000+)" : "") + ", " + autoApproved.size() + " auto-approved" + (comparison.dropped.isEmpty() ? "" : ", " + comparison.dropped.size() + " no longer watched") + "; " + scan.entries.size()
                    + " paths";
        }
        writeChanges(clientID, scanID, pending);
        if (pending.isEmpty() == false)
        {
            try
            {
                String packages = lookUpPackages(clientID);
                result += "; " + packages;
                result += "; " + verifyPackages(clientID);
            }
            catch (Exception exception)
            {
                //an older client can't say: the changes are there all the same
                CapoApplication.logger.log(Level.INFO, "Couldn't find which packages " + clientID + "'s changes are from: " + exception.getMessage());
            }
        }
        recordScan(clientID, scanID, result);
        Document tracking = trackingDocument(clientID);
        tracking.getDocumentElement().setAttribute("lastEntries", scan.entries.size() + "");
        writeTracking(clientID, tracking);
        return result;
    }

    // ===================================== approving and re-judging =====================================

    /** one path in the baseline and in the last scan, with whatever text of each was archived */
    public static class ChangeDetail
    {
        public final ScanEntry before;
        public final ScanEntry after;
        public final byte[] beforeContent;
        public final byte[] afterContent;

        public ChangeDetail(ScanEntry before, ScanEntry after, byte[] beforeContent, byte[] afterContent)
        {
            this.before = before;
            this.after = after;
            this.beforeContent = beforeContent;
            this.afterContent = afterContent;
        }
    }

    /** the last scans, kept while they're the last (they're a few MB): a few, as two clients get compared */
    private final Map<String, ScanArchive> cachedScans = new java.util.LinkedHashMap<String, ScanArchive>(8, 0.75f, true)
    {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ScanArchive> eldest)
        {
            return size() > 4;
        }
    };

    // ===================================== comparing two clients =====================================

    /** a client's last scan, or its baseline (an error if it has none yet) */
    public ScanArchive getArchive(String clientID, boolean baselineSide) throws Exception
    {
        ScanArchive archive = baselineSide ? baseline(clientID) : lastScan(clientID);
        if (archive == null)
        {
            throw new IllegalStateException(clientID + " has no " + (baselineSide ? "baseline" : "scan") + " yet - start tracking it");
        }
        return archive;
    }

    /** a path as the baseline has it and as the last scan found it */
    public ChangeDetail getChangeDetail(String clientID, String path) throws Exception
    {
        ScanArchive baseline = baseline(clientID);
        ScanArchive scan = lastScan(clientID);
        return new ChangeDetail(baseline == null ? null : baseline.entries.get(path), scan == null ? null : scan.entries.get(path), baseline == null ? null : baseline.content.get(path), scan == null ? null : scan.content.get(path));
    }

    /** approves pending changes: they go into the baseline as the last scan found them */
    public String approve(String clientID, java.util.Collection<String> paths) throws Exception
    {
        return approve(clientID, paths, paths.size() == 1 ? "approved" : "approved " + paths.size() + " changes");
    }

    /** approves pending changes, saying how ("approved all") in the approval's record */
    public String approve(String clientID, java.util.Collection<String> paths, String how) throws Exception
    {
        java.util.Set<String> chosen = new java.util.HashSet<String>(paths);
        return judge(clientID, chosen::contains, how);
    }

    /** approves some changes and everything at or under some directories, as one approval */
    public String approve(String clientID, java.util.Collection<String> paths, java.util.Collection<String> directories, String how) throws Exception
    {
        require(com.delcyon.capo.security.Permission.INTEGRITY_APPROVE, clientID);
        java.util.Set<String> chosen = new java.util.HashSet<String>(paths);
        List<String> under = new ArrayList<String>(directories);
        return judge(clientID, path -> chosen.contains(path) || under.stream().anyMatch(directory -> isAtOrUnder(path, directory)), how);
    }

    /** approves every pending change at or under a directory: it and its contents become the baseline */
    public String approveUnder(String clientID, String directory) throws Exception
    {
        require(com.delcyon.capo.security.Permission.INTEGRITY_APPROVE, clientID);
        return judge(clientID, path -> isAtOrUnder(path, directory), "approved everything under " + directory);
    }

    /**
     * Watches a path from now on and baselines it with everything under it: a rule for it (unless the policy already
     * watches it) in the client's or a tag's modification, then a scan whose findings under the path go straight into
     * the baseline. A rule is more specific than its parent's stop points, so a directory inside an ignored one can be
     * watched. Returns what it did.
     */
    public String watchAndBaseline(String clientID, String path, String criteria, IntegrityPolicyService.Target target, String targetName) throws Exception
    {
        require(com.delcyon.capo.security.Permission.INTEGRITY_TRACK, clientID);
        String done;
        IntegrityPolicy.Decision decision = policyService.getEffectivePolicy(clientID).decide(path, true);
        if (decision.watched && decision.rule != null && criteria.equals(decision.criteria.name))
        {
            done = path + " is already watched (" + decision.reason + ")";
        }
        else
        {
            policyService.addToModification(target, targetName, "rule", Map.of("start", path, "criteria", criteria));
            done = "Added a rule for " + path + " (" + criteria + ") to " + target + " " + targetName + "'s modification";
        }
        synchronized (repositoryLock)
        {
            Document tracking = trackingDocument(clientID);
            Element adopt = tracking.createElement("adopt");
            adopt.setAttribute("path", path);
            adopt.setAttribute("time", System.currentTimeMillis() + "");
            tracking.getDocumentElement().appendChild(adopt);
            writeTracking(clientID, tracking);
        }
        scan(clientID, false);
        return done + "; scanning now - what it finds under it goes into the baseline";
    }

    /** paths whose findings go straight into the baseline at the next scan */
    private List<String> adoptPaths(String clientID) throws Exception
    {
        List<String> paths = new ArrayList<String>();
        NodeList adopts = trackingDocument(clientID).getDocumentElement().getElementsByTagName("adopt");
        for (int index = 0; index < adopts.getLength(); index++)
        {
            paths.add(((Element) adopts.item(index)).getAttribute("path"));
        }
        return paths;
    }

    private void clearAdoptPaths(String clientID) throws Exception
    {
        Document tracking = trackingDocument(clientID);
        NodeList adopts = tracking.getDocumentElement().getElementsByTagName("adopt");
        for (int index = adopts.getLength() - 1; index >= 0; index--)
        {
            adopts.item(index).getParentNode().removeChild(adopts.item(index));
        }
        writeTracking(clientID, tracking);
    }

    private boolean isAtOrUnder(String path, String directory)
    {
        String trimmed = directory.length() > 1 && directory.endsWith("/") ? directory.substring(0, directory.length() - 1) : directory;
        return path.equals(trimmed) || trimmed.equals("/") || path.startsWith(trimmed + "/");
    }

    /**
     * Judges the last scan again with the client's policy as it is now - after an ignore, an auto-approve or a new
     * criteria set for a path - so the pending changes follow the policy without waiting for the next scan.
     */
    public String reconsider(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.INTEGRITY_APPROVE, clientID);
        return judge(clientID, path -> false, "");
    }

    private String judge(String clientID, java.util.function.Predicate<String> approve, String how) throws Exception
    {
        synchronized (repositoryLock)
        {
            ScanArchive baseline = baseline(clientID);
            ScanArchive last = lastScan(clientID);
            if (baseline == null || last == null)
            {
                throw new IllegalStateException(clientID + " has no baseline and scan to compare yet");
            }
            IntegrityPolicy policy = policyService.getEffectivePolicy(clientID);
            ScanArchive scan = rejudge(last, policy);
            ScanComparison comparison = new ScanComparison(baseline, scan, policy);
            List<Change> approved = new ArrayList<Change>(comparison.getAutoApproved());
            List<Change> byPerson = new ArrayList<Change>();
            List<Change> pending = new ArrayList<Change>();
            for (Change change : comparison.getPending())
            {
                if (approve.test(change.path))
                {
                    byPerson.add(change);
                }
                else
                {
                    pending.add(change);
                }
            }
            approved.addAll(byPerson);
            if (approved.isEmpty() == false || comparison.dropped.isEmpty() == false)
            {
                ScanArchive promoted = comparison.promote(baseline, scan, approved);
                promoted.info.setProperty("promoted", last.info.getProperty("id", ""));
                writeBytes(clientURI(clientID) + "/" + BASELINE, promoted.toBytes());
            }
            recordApprovals(clientID, last.info.getProperty("id", ""), byPerson, baseline, how);
            writeChanges(clientID, getTracking(clientID).getAttribute("lastScan"), pending);
            return (byPerson.isEmpty() ? "" : byPerson.size() + " approved, ") + pending.size() + " pending" + (comparison.getAutoApproved().isEmpty() ? "" : ", " + comparison.getAutoApproved().size() + " auto-approved")
                    + (comparison.dropped.isEmpty() ? "" : ", " + comparison.dropped.size() + " no longer watched");
        }
    }

    /** a scan judged by a policy: what it no longer watches left out, and the rest compared as it says now */
    private ScanArchive rejudge(ScanArchive scan, IntegrityPolicy policy)
    {
        ScanArchive judged = new ScanArchive();
        judged.info.putAll(scan.info);
        for (ScanEntry entry : scan.entries.values())
        {
            IntegrityPolicy.Decision decision = policy.decide(entry.path, "directory".equals(entry.type));
            if (decision.watched == false)
            {
                continue;
            }
            ScanEntry copy = new ScanEntry(entry.toLine());
            copy.criteria = decision.criteria.name;
            copy.attributes = new java.util.LinkedHashSet<String>(decision.criteria.attributes);
            copy.growing = decision.criteria.growing;
            copy.severity = decision.severity;
            copy.autoApprove = decision.autoApprove;
            copy.secret = entry.secret || decision.secret;
            judged.entries.put(copy.path, copy);
            if (scan.content.containsKey(entry.path) && copy.secret == false)
            {
                judged.content.put(entry.path, scan.content.get(entry.path));
            }
        }
        return judged;
    }

    // ===================================== approvals, and undoing them =====================================

    public static final String APPROVALS = "approvals.xml";
    public static final String APPROVAL_BATCHES = "approvals";
    /** a path the baseline didn't have before it was approved */
    private static final String ABSENT = "absent";
    /** how many recent batches a path's history looks through */
    private static final int HISTORY_BATCHES = 40;

    /**
     * Records an approval - one file, a directory, everything, a Watch &amp; baseline - as a batch that keeps what the
     * baseline held for each path before (approvals/&lt;id&gt;.zip), so it can be undone, and lists it in approvals.xml.
     */
    private void recordApprovals(String clientID, String scanID, List<Change> approved, ScanArchive baseline, String how) throws Exception
    {
        if (approved.isEmpty())
        {
            return;
        }
        String id = System.currentTimeMillis() + "";
        ScanArchive before = new ScanArchive();
        for (Change change : approved)
        {
            ScanEntry was = baseline.entries.get(change.path);
            if (was == null)
            {
                was = new ScanEntry();
                was.path = change.path;
                was.type = ABSENT;
            }
            before.entries.put(change.path, was);
            if (baseline.content.containsKey(change.path))
            {
                before.content.put(change.path, baseline.content.get(change.path));
            }
        }
        before.info.setProperty("id", id);
        before.info.setProperty("how", how);
        before.info.setProperty("scan", scanID);
        writeBytes(clientURI(clientID) + "/" + APPROVAL_BATCHES + "/" + id + ".zip", before.toBytes());
        Document document = approvalsDocument(clientID);
        Element batch = document.createElement("batch");
        batch.setAttribute("id", id);
        batch.setAttribute("time", id);
        batch.setAttribute("how", how);
        batch.setAttribute("scan", scanID);
        batch.setAttribute("count", approved.size() + "");
        //a few paths, to say what it was without opening it
        batch.setAttribute("sample", String.join(", ", approved.stream().limit(3).map(change -> change.path).toList()) + (approved.size() > 3 ? ", ..." : ""));
        document.getDocumentElement().appendChild(batch);
        writeDocument(clientURI(clientID) + "/" + APPROVALS, document);
    }

    private Document approvalsDocument(String clientID) throws Exception
    {
        Document document = readDocument(clientURI(clientID) + "/" + APPROVALS);
        if (document == null)
        {
            document = CapoApplication.getDocumentBuilder().newDocument();
            document.appendChild(document.createElement("approvals"));
        }
        return document;
    }

    /** the approval batches, newest first: &lt;batch id time how scan count sample [undone]&gt; */
    public List<Element> getApprovalBatches(String clientID) throws Exception
    {
        List<Element> batches = new ArrayList<Element>();
        NodeList nodes = approvalsDocument(clientID).getDocumentElement().getElementsByTagName("batch");
        for (int index = nodes.getLength() - 1; index >= 0; index--)
        {
            batches.add((Element) nodes.item(index));
        }
        return batches;
    }

    /** the paths in a batch, as the baseline had them before (type "absent": it wasn't there) */
    public ScanArchive getApprovalBatch(String clientID, String batchID) throws Exception
    {
        byte[] bytes = readBytes(clientURI(clientID) + "/" + APPROVAL_BATCHES + "/" + checkID(batchID) + ".zip");
        if (bytes == null)
        {
            throw new IllegalArgumentException("There's no approval " + batchID + " to undo (approvals from before undo was possible kept nothing to undo with)");
        }
        return new ScanArchive(bytes);
    }

    /** the paths of a batch already undone */
    public java.util.Set<String> getUndonePaths(Element batch)
    {
        java.util.Set<String> undone = new java.util.LinkedHashSet<String>();
        NodeList nodes = batch.getElementsByTagName("undone");
        for (int index = 0; index < nodes.getLength(); index++)
        {
            undone.add(((Element) nodes.item(index)).getAttribute("path"));
        }
        return undone;
    }

    /**
     * A file the server pushed to a client goes into its baseline as the client now has it - recorded as an approval
     * ("pushed from the repository"), so it can be undone - and stops waiting as a change. Nothing happens for a client
     * that isn't tracked, or a path its policy doesn't watch. Returns what it did.
     */
    /** a file capo removed from a client (cleaning up after a policy): gone from its baseline, recorded as approved */
    public String recordRemoval(String clientID, String path) throws Exception
    {
        synchronized (repositoryLock)
        {
            ScanArchive baseline = baseline(clientID);
            if (baseline == null || baseline.entries.containsKey(path) == false)
            {
                return "";
            }
            ScanEntry was = baseline.entries.get(path);
            recordApprovals(clientID, getTracking(clientID).getAttribute("lastScan"), List.of(new Change(path, ScanComparison.Kind.removed, List.of(), was, null)), baseline, "removed by capo (cleaning up after a policy)");
            baseline.entries.remove(path);
            baseline.content.remove(path);
            writeBytes(clientURI(clientID) + "/" + BASELINE, baseline.toBytes());
            clearPendingChange(clientID, path);
            return "it's out of the baseline now";
        }
    }

    /** a path's waiting change, gone: capo made it */
    private void clearPendingChange(String clientID, String path) throws Exception
    {
        Document changes = readDocument(clientURI(clientID) + "/" + CHANGES);
        if (changes != null)
        {
            NodeList nodes = changes.getDocumentElement().getElementsByTagName("change");
            for (int index = nodes.getLength() - 1; index >= 0; index--)
            {
                if (((Element) nodes.item(index)).getAttribute("path").equals(path))
                {
                    nodes.item(index).getParentNode().removeChild(nodes.item(index));
                }
            }
            changes.getDocumentElement().setAttribute("pending", changes.getDocumentElement().getElementsByTagName("change").getLength() + "");
            writeDocument(clientURI(clientID) + "/" + CHANGES, changes);
        }
    }

    /** a file capo wrote on a client: its baseline takes it (content null: what it holds isn't archived) */
    public String recordPush(String clientID, ScanEntry written, byte[] content) throws Exception
    {
        synchronized (repositoryLock)
        {
            ScanArchive baseline = baseline(clientID);
            if (baseline == null)
            {
                return "";
            }
            IntegrityPolicy.Decision decision = policyService.getEffectivePolicy(clientID).decide(written.path, false);
            if (decision.watched == false)
            {
                return "";
            }
            written.criteria = decision.criteria.name;
            written.attributes = new java.util.LinkedHashSet<String>(decision.criteria.attributes);
            written.growing = decision.criteria.growing;
            written.severity = decision.severity;
            written.autoApprove = decision.autoApprove;
            written.secret = decision.secret;
            if (written.secret || written.attributes.contains("sha256") == false)
            {
                written.sha256 = written.secret ? "" : written.sha256;
            }
            ScanEntry was = baseline.entries.get(written.path);
            Change change = new Change(written.path, was == null ? ScanComparison.Kind.added : ScanComparison.Kind.changed, was == null ? List.of() : written.differences(was), was, written);
            recordApprovals(clientID, getTracking(clientID).getAttribute("lastScan"), List.of(change), baseline, "pushed from the repository");
            baseline.entries.put(written.path, written);
            if (decision.archive && written.secret == false && content != null && content.length <= decision.archiveLimit)
            {
                baseline.content.put(written.path, content);
            }
            else
            {
                baseline.content.remove(written.path);
            }
            writeBytes(clientURI(clientID) + "/" + BASELINE, baseline.toBytes());
            //it no longer waits as a change
            clearPendingChange(clientID, written.path);
            return "it's the baseline now (undo on the client's Integrity tab, Approved)";
        }
    }

    /** the batches that approved a path, newest first (of the last few dozen) */
    public List<Element> getApprovalHistory(String clientID, String path) throws Exception
    {
        List<Element> history = new ArrayList<Element>();
        int looked = 0;
        for (Element batch : getApprovalBatches(clientID))
        {
            if (looked++ >= HISTORY_BATCHES)
            {
                break;
            }
            byte[] bytes = readBytes(clientURI(clientID) + "/" + APPROVAL_BATCHES + "/" + batch.getAttribute("id") + ".zip");
            if (bytes != null && new ScanArchive(bytes).entries.containsKey(path))
            {
                history.add(batch);
            }
        }
        return history;
    }

    /**
     * Undoes an approval, for all its paths (paths null) or some: the baseline gets back what it had for each, and the
     * last scan is judged again, so they wait for approval once more. A path approved again since is left as it is.
     */
    public String unapprove(String clientID, String batchID, java.util.Collection<String> paths) throws Exception
    {
        require(com.delcyon.capo.security.Permission.INTEGRITY_APPROVE, clientID);
        synchronized (repositoryLock)
        {
            ScanArchive before = getApprovalBatch(clientID, batchID);
            ScanArchive baseline = baseline(clientID);
            if (baseline == null)
            {
                throw new IllegalStateException(clientID + " has no baseline");
            }
            Document document = approvalsDocument(clientID);
            Element batch = null;
            List<Element> newer = new ArrayList<Element>();
            NodeList nodes = document.getDocumentElement().getElementsByTagName("batch");
            for (int index = 0; index < nodes.getLength(); index++)
            {
                Element candidate = (Element) nodes.item(index);
                if (candidate.getAttribute("id").equals(batchID))
                {
                    batch = candidate;
                }
                else if (batch != null)
                {
                    newer.add(candidate);
                }
            }
            if (batch == null)
            {
                throw new IllegalArgumentException("There's no approval " + batchID);
            }
            java.util.Set<String> alreadyUndone = getUndonePaths(batch);
            //paths approved again by a later batch keep that approval
            java.util.Set<String> approvedSince = new java.util.HashSet<String>();
            for (Element later : newer)
            {
                byte[] bytes = readBytes(clientURI(clientID) + "/" + APPROVAL_BATCHES + "/" + later.getAttribute("id") + ".zip");
                if (bytes != null)
                {
                    java.util.Set<String> undoneLater = getUndonePaths(later);
                    for (String laterPath : new ScanArchive(bytes).entries.keySet())
                    {
                        if (undoneLater.contains(laterPath) == false)
                        {
                            approvedSince.add(laterPath);
                        }
                    }
                }
            }
            int restored = 0;
            int kept = 0;
            for (ScanEntry was : before.entries.values())
            {
                if ((paths != null && paths.contains(was.path) == false) || alreadyUndone.contains(was.path))
                {
                    continue;
                }
                if (approvedSince.contains(was.path))
                {
                    kept++;
                    continue;
                }
                if (ABSENT.equals(was.type))
                {
                    baseline.entries.remove(was.path);
                    baseline.content.remove(was.path);
                }
                else
                {
                    baseline.entries.put(was.path, was);
                    if (before.content.containsKey(was.path))
                    {
                        baseline.content.put(was.path, before.content.get(was.path));
                    }
                    else
                    {
                        baseline.content.remove(was.path);
                    }
                }
                Element undone = document.createElement("undone");
                undone.setAttribute("path", was.path);
                undone.setAttribute("time", System.currentTimeMillis() + "");
                batch.appendChild(undone);
                restored++;
            }
            if (restored > 0)
            {
                writeBytes(clientURI(clientID) + "/" + BASELINE, baseline.toBytes());
                writeDocument(clientURI(clientID) + "/" + APPROVALS, document);
            }
            String reconsidered = reconsider(clientID);
            return "Unapproved " + restored + (kept > 0 ? " (" + kept + " kept: approved again since)" : "") + "; " + reconsidered;
        }
    }

    private String checkID(String id)
    {
        if (id == null || id.matches("[0-9]+") == false)
        {
            throw new IllegalArgumentException("Not an approval: " + id);
        }
        return id;
    }

    private ScanArchive baseline(String clientID) throws Exception
    {
        byte[] bytes = readBytes(clientURI(clientID) + "/" + BASELINE);
        return bytes == null || bytes.length == 0 ? null : new ScanArchive(bytes);
    }

    private synchronized ScanArchive lastScan(String clientID) throws Exception
    {
        String scanID = getTracking(clientID).getAttribute("lastScan");
        if (scanID.isEmpty())
        {
            return null;
        }
        String key = clientID + "/" + scanID;
        ScanArchive scan = cachedScans.get(key);
        if (scan == null)
        {
            byte[] bytes = readBytes(clientURI(clientID) + "/" + SCANS + "/" + scanID + ".zip");
            if (bytes == null)
            {
                return null;
            }
            scan = new ScanArchive(bytes);
            cachedScans.put(key, scan);
        }
        return scan;
    }

    /** the pending changes, remembering when each was first seen */
    /** what a change knows of its package, kept while the same scan's changes are written again */
    private static final List<String> PACKAGE_ATTRIBUTES = List.of("packages", "packageHeaders", "packageMatch", "packageWhy", "packageConfig", "packageVerified", "packageVerifiedWhy");

    private void writeChanges(String clientID, String scanID, List<Change> pending) throws Exception
    {
        Map<String, String> firstSeen = new HashMap<String, String>();
        //the same scan's changes written again (some approved): what was found about their packages still holds
        Map<String, Element> sameScan = new HashMap<String, Element>();
        Document earlierDocument = readDocument(clientURI(clientID) + "/" + CHANGES);
        boolean rewriting = earlierDocument != null && scanID != null && scanID.equals(earlierDocument.getDocumentElement().getAttribute("scan"));
        for (Element earlier : getPendingChanges(clientID))
        {
            firstSeen.put(earlier.getAttribute("kind") + " " + earlier.getAttribute("path"), earlier.getAttribute("firstSeen"));
            if (rewriting)
            {
                sameScan.put(earlier.getAttribute("kind") + " " + earlier.getAttribute("path"), earlier);
            }
        }
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element changes = document.createElement("changes");
        changes.setAttribute("scan", scanID);
        changes.setAttribute("time", System.currentTimeMillis() + "");
        changes.setAttribute("pending", pending.size() + "");
        document.appendChild(changes);
        for (Change change : pending)
        {
            Element element = document.createElement("change");
            element.setAttribute("path", change.path);
            element.setAttribute("kind", change.kind.toString());
            element.setAttribute("attributes", String.join(" ", change.attributes));
            element.setAttribute("severity", change.getSeverity() + "");
            //when it was first seen (ms; older records hold the scan's id)
            element.setAttribute("firstSeen", firstSeen.getOrDefault(change.kind + " " + change.path, System.currentTimeMillis() + ""));
            Element earlier = sameScan.get(change.kind + " " + change.path);
            if (earlier != null)
            {
                for (String attribute : PACKAGE_ATTRIBUTES)
                {
                    if (earlier.hasAttribute(attribute))
                    {
                        element.setAttribute(attribute, earlier.getAttribute(attribute));
                    }
                }
            }
            ScanEntry entry = change.after != null ? change.after : change.before;
            element.setAttribute("type", entry.type);
            if (change.after != null)
            {
                //as it is now, to set beside what its package installed
                change.after.setNow(element);
            }
            element.setAttribute("criteria", entry.criteria);
            for (String attribute : change.attributes)
            {
                String name = attribute.replace(" (shrank)", "");
                element.setAttribute("before." + name, change.before.value(name));
                element.setAttribute("after." + name, change.after.value(name));
            }
            changes.appendChild(element);
        }
        writeDocument(clientURI(clientID) + "/" + CHANGES, document);
    }

    // ===================================== packages =====================================

    /** how many paths to ask a client about at once */
    private static final int OWNERS_PER_ASK = 2000;

    private final PackageSignatures signatures = new PackageSignatures();
    /** a client's packages being checked now: what it's got to */
    private final Map<String, String> verifying = new ConcurrentHashMap<String, String>();
    private final ExecutorService verifier = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "package signatures");
        thread.setDaemon(true);
        return thread;
    });
    /** how many packages to ask a client where it got at once */
    private static final int LOCATIONS_PER_ASK = 300;

    /**
     * path as package (name-version-release.arch, as the client's package database gave it) installed it: from its
     * repository, signed, checked against the signed digest (see PackageSignatures.original); the client only says
     * where its repository has it
     */
    public byte[] packageOriginal(String clientID, String nevra, String path, long maximumBytes) throws Exception
    {
        String url = null;
        Element answer = onDemandService.ask(clientID, session -> session.packageLocations(List.of(nevra)), ASK_TIMEOUT);
        Element content = (Element) answer.getElementsByTagName("content").item(0);
        String text = content == null ? "" : new String(Base64.getDecoder().decode(content.getTextContent().trim()), java.nio.charset.StandardCharsets.UTF_8);
        for (String line : text.split("\n"))
        {
            String[] fields = line.split("\t");
            if (fields.length == 2 && fields[0].equals(nevra))
            {
                url = fields[1];
            }
        }
        return getPackageSignatures().original(nevra, url, path, maximumBytes);
    }

    public PackageSignatures getPackageSignatures()
    {
        return signatures;
    }

    /** where checking a client's packages has got to, or null when it isn't */
    public String getVerifying(String clientID)
    {
        return verifying.get(clientID);
    }

    /** looks up the packages, then checks their signatures in the background */
    public String lookUpAndVerifyPackages(String clientID) throws Exception
    {
        String found = lookUpPackages(clientID);
        if (verifying.containsKey(clientID))
        {
            return found + "; their signatures are being checked already";
        }
        verifying.put(clientID, "starting");
        verifier.submit(() -> {
            try
            {
                String result = verifyPackages(clientID);
                CapoApplication.logger.log(Level.INFO, "Package signatures for " + clientID + ": " + result);
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Couldn't check " + clientID + "'s package signatures", exception);
            }
            finally
            {
                verifying.remove(clientID);
            }
        });
        return found + "; checking their signatures now";
    }

    /**
     * Checks each waiting change's package against what its distribution signed: where the client's repositories
     * have it (the client says - the address needn't be trusted, what's there is checked), its header fetched by
     * range and its signature checked with the keys trusted here, then the change's file set beside the signed file
     * list. Marks each change packageVerified (true: just as signed) and packageVerifiedWhy, and - as the integrity
     * policy says (packages autoApprove, true when left out) - approves those that are. The client's own package
     * database only says which package; a database that differs from the signed header is said so.
     */
    public String verifyPackages(String clientID) throws Exception
    {
        verifying.put(clientID, "finding its packages");
        try
        {
            Document document = readDocument(clientURI(clientID) + "/" + CHANGES);
            if (document == null)
            {
                return "no changes waiting";
            }
            NodeList nodes = document.getDocumentElement().getElementsByTagName("change");
            //package -> the client's header digest for it
            Map<String, String> packages = new java.util.TreeMap<String, String>();
            for (int index = 0; index < nodes.getLength(); index++)
            {
                Element change = (Element) nodes.item(index);
                String[] names = change.getAttribute("packages").split(",");
                String[] headers = change.getAttribute("packageHeaders").split(",", -1);
                for (int one = 0; one < names.length; one++)
                {
                    if (names[one].isEmpty() == false)
                    {
                        packages.putIfAbsent(names[one], one < headers.length ? headers[one] : "");
                    }
                }
            }
            if (packages.isEmpty())
            {
                return "no package files waiting";
            }
            if (signatures.trustedKeys().isEmpty())
            {
                return "no package signing keys trusted yet - trust them under Integrity";
            }
            Map<String, PackageSignatures.Checked> checked = new ConcurrentHashMap<String, PackageSignatures.Checked>();
            List<String> toFetch = new ArrayList<String>();
            for (Map.Entry<String, String> entry : packages.entrySet())
            {
                PackageSignatures.Checked known = signatures.known(entry.getKey(), entry.getValue());
                if (known != null)
                {
                    checked.put(entry.getKey(), known);
                }
                else
                {
                    toFetch.add(entry.getKey());
                }
            }
            Map<String, String> urls = new HashMap<String, String>();
            for (int start = 0; start < toFetch.size(); start += LOCATIONS_PER_ASK)
            {
                verifying.put(clientID, "asking where " + toFetch.size() + " packages come from (" + start + " so far)");
                List<String> some = toFetch.subList(start, Math.min(toFetch.size(), start + LOCATIONS_PER_ASK));
                Element answer = onDemandService.ask(clientID, session -> session.packageLocations(some), ASK_TIMEOUT);
                Element content = (Element) answer.getElementsByTagName("content").item(0);
                String text = content == null ? "" : new String(Base64.getDecoder().decode(content.getTextContent().trim()), java.nio.charset.StandardCharsets.UTF_8);
                for (String line : text.split("\n"))
                {
                    String[] fields = line.split("\t");
                    if (fields.length == 2)
                    {
                        urls.put(fields[0], fields[1]);
                    }
                }
            }
            ExecutorService fetchers = Executors.newFixedThreadPool(6);
            java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
            try
            {
                List<java.util.concurrent.Future<?>> futures = new ArrayList<java.util.concurrent.Future<?>>();
                for (String nevra : toFetch)
                {
                    futures.add(fetchers.submit(() -> {
                        checked.put(nevra, signatures.check(nevra, urls.get(nevra), packages.get(nevra)));
                        verifying.put(clientID, "checking signed headers: " + done.incrementAndGet() + " of " + toFetch.size());
                        return null;
                    }));
                }
                for (java.util.concurrent.Future<?> future : futures)
                {
                    future.get();
                }
            }
            finally
            {
                fetchers.shutdown();
            }
            verifying.put(clientID, "comparing files with what was signed");
            //read again: approvals may have changed it while headers were fetched
            document = readDocument(clientURI(clientID) + "/" + CHANGES);
            nodes = document.getDocumentElement().getElementsByTagName("change");
            List<String> verified = new ArrayList<String>();
            int differ = 0;
            for (int index = 0; index < nodes.getLength(); index++)
            {
                Element change = (Element) nodes.item(index);
                change.removeAttribute("packageVerified");
                change.removeAttribute("packageVerifiedWhy");
                if (change.getAttribute("packages").isEmpty())
                {
                    continue;
                }
                String[] verdict = judgeSigned(change, checked);
                change.setAttribute("packageVerified", verdict[0]);
                change.setAttribute("packageVerifiedWhy", verdict[1]);
                if ("true".equals(verdict[0]))
                {
                    verified.add(change.getAttribute("path"));
                }
                else if (verdict[1].startsWith("differs"))
                {
                    differ++;
                }
            }
            long verifiedPackages = checked.values().stream().filter(one -> one.verified).count();
            document.getDocumentElement().setAttribute("packagesVerified", System.currentTimeMillis() + "");
            writeDocument(clientURI(clientID) + "/" + CHANGES, document);
            String result = verifiedPackages + " of " + packages.size() + " packages' signed headers checked, " + verified.size() + " files just as signed" + (differ > 0 ? ", " + differ + " not as signed" : "");
            IntegrityPolicy policy = policyService.getEffectivePolicy(clientID);
            if (verified.isEmpty() == false && policy.approveSignedPackageFiles)
            {
                verifying.put(clientID, "approving " + verified.size() + " files just as signed");
                java.util.Set<String> chosen = new java.util.HashSet<String>(verified);
                judge(clientID, chosen::contains, "auto-approved " + verified.size() + " just as their signed package installed them");
                result += ", auto-approved";
            }
            return result;
        }
        finally
        {
            verifying.remove(clientID);
        }
    }

    /** a change beside its packages' signed headers: ["true"|"false", why] */
    String[] judgeSigned(Element change, Map<String, PackageSignatures.Checked> checked)
    {
        String path = change.getAttribute("path");
        String[] names = change.getAttribute("packages").split(",");
        String[] headers = change.getAttribute("packageHeaders").split(",", -1);
        String why = "";
        for (int one = 0; one < names.length; one++)
        {
            PackageSignatures.Checked signed = checked.get(names[one]);
            if (signed == null || signed.verified == false)
            {
                why = why.isEmpty() ? names[one] + ": " + (signed == null ? "not checked" : signed.why) : why;
                continue;
            }
            if (one < headers.length && headers[one].isEmpty() == false && headers[one].equalsIgnoreCase(signed.headerDigest) == false)
            {
                return new String[] { "false", "differs: the client's package database doesn't hold what " + names[one] + "'s signer signed (its header digest is " + headers[one] + ")" };
            }
            PackageSignatures.SignedFile file = signed.files.get(path);
            if (file == null)
            {
                why = names[one] + "'s signed header doesn't list it";
                continue;
            }
            if ("removed".equals(change.getAttribute("kind")))
            {
                return new String[] { "false", "differs: it's gone, and " + names[one] + " installed it" };
            }
            if (change.hasAttribute("now.mode") == false)
            {
                return new String[] { "false", "scanned before capo kept how it is now; the next scan says" };
            }
            List<String> differs = new ArrayList<String>();
            String type = change.getAttribute("type");
            if ("directory".equals(type) == false && "symlink".equals(type) == false && file.digest.isEmpty() == false)
            {
                if (file.algorithm != 8 || change.getAttribute("now.sha256").isEmpty())
                {
                    return new String[] { "false", "its contents can't be compared (" + (file.algorithm != 8 ? "signed as md5" : "not hashed") + ")" };
                }
                if (file.digest.equalsIgnoreCase(change.getAttribute("now.sha256")) == false)
                {
                    differs.add("contents");
                }
            }
            if ("symlink".equals(type) == false && file.mode.isEmpty() == false && file.mode.equals(change.getAttribute("now.mode")) == false)
            {
                differs.add("mode " + change.getAttribute("now.mode") + ", signed " + file.mode);
            }
            if (file.owner.isEmpty() == false && file.owner.equals(change.getAttribute("now.owner")) == false)
            {
                differs.add("owner " + change.getAttribute("now.owner") + ", signed " + file.owner);
            }
            if (file.group.isEmpty() == false && file.group.equals(change.getAttribute("now.group")) == false)
            {
                differs.add("group " + change.getAttribute("now.group") + ", signed " + file.group);
            }
            if (differs.isEmpty())
            {
                return new String[] { "true", "just as " + names[one] + " was signed (" + signed.key.substring(Math.max(0, signed.key.length() - 16)) + ")" };
            }
            return new String[] { "false", "differs from what " + names[one] + " signed: " + String.join("; ", differs) + (file.config ? " (a config file)" : "") };
        }
        return new String[] { "false", why };
    }

    /** what a change is to its package */
    public enum PackageMatch
    {
        /** it's as its package installed it: the same contents (sha256), mode, owner and group */
        matches,
        /** it's from a package, but not as installed: edited, its mode or owner changed, or gone */
        differs,
        /** from a package that doesn't say (dpkg's), or the scan didn't hash it */
        unknown
    }

    /**
     * Asks the client which installed package each waiting change's path is from, as its package database says, and
     * marks each change: packages (name-version-release.arch, comma separated), packageMatch (PackageMatch),
     * packageWhy (what differs) and packageConfig (a config file, expected to be edited). Kept in the changes file
     * until the next scan, which looks again. Returns what it found.
     */
    public String lookUpPackages(String clientID) throws Exception
    {
        Document document = readDocument(clientURI(clientID) + "/" + CHANGES);
        if (document == null)
        {
            return "no changes waiting";
        }
        NodeList nodes = document.getDocumentElement().getElementsByTagName("change");
        Map<String, List<Element>> byPath = new java.util.LinkedHashMap<String, List<Element>>();
        for (int index = 0; index < nodes.getLength(); index++)
        {
            Element change = (Element) nodes.item(index);
            byPath.computeIfAbsent(change.getAttribute("path"), path -> new ArrayList<Element>()).add(change);
        }
        Map<String, List<String[]>> owners = owners(clientID, new ArrayList<String>(byPath.keySet()), null);
        int fromPackages = 0;
        int matching = 0;
        //changes recorded before they kept how the file is now: the last scan has it
        ScanArchive lastScan = null;
        for (Element change : byPath.values().stream().flatMap(List::stream).toList())
        {
            if (change.hasAttribute("now.mode") == false && "removed".equals(change.getAttribute("kind")) == false && owners.containsKey(change.getAttribute("path")))
            {
                try
                {
                    lastScan = lastScan != null ? lastScan : getArchive(clientID, false);
                }
                catch (Exception none)
                {
                    break;
                }
                ScanEntry now = lastScan.entries.get(change.getAttribute("path"));
                if (now != null)
                {
                    now.setNow(change);
                }
            }
        }
        for (Map.Entry<String, List<Element>> entry : byPath.entrySet())
        {
            List<String[]> lines = owners.get(entry.getKey());
            for (Element change : entry.getValue())
            {
                for (String attribute : List.of("packages", "packageHeaders", "packageMatch", "packageWhy", "packageConfig"))
                {
                    change.removeAttribute(attribute);
                }
                if (lines == null)
                {
                    continue;
                }
                fromPackages++;
                List<String> names = new ArrayList<String>();
                List<String> headers = new ArrayList<String>();
                for (String[] line : lines)
                {
                    names.add(line[1]);
                    headers.add(line[2]);
                }
                change.setAttribute("packages", String.join(",", names));
                change.setAttribute("packageHeaders", String.join(",", headers));
                //a path shared by packages (a directory) matches if it's as any of them has it
                PackageMatch best = null;
                String why = "";
                boolean config = false;
                for (String[] line : lines)
                {
                    config |= "true".equals(line[8]);
                    String[] judged = judge(change, line);
                    PackageMatch match = PackageMatch.valueOf(judged[0]);
                    if (best == null || match.ordinal() < best.ordinal())
                    {
                        best = match;
                        why = judged[1];
                    }
                }
                change.setAttribute("packageMatch", best.toString());
                change.setAttribute("packageWhy", why);
                change.setAttribute("packageConfig", config + "");
                if (best == PackageMatch.matches)
                {
                    matching++;
                }
            }
        }
        document.getDocumentElement().setAttribute("packagesLookedUp", System.currentTimeMillis() + "");
        writeDocument(clientURI(clientID) + "/" + CHANGES, document);
        return fromPackages + " from packages, " + matching + " as their package installed them";
    }

    /**
     * Which installed packages these paths are from, as the client's package database says, asked a batch at a time:
     * path -> its packages' lines (path, package, header digest, algorithm, digest, mode, user, group, config). done,
     * when given, is told how many paths have been asked about so far.
     */
    Map<String, List<String[]>> owners(String clientID, List<String> paths, java.util.function.IntConsumer done) throws Exception
    {
        Map<String, List<String[]>> owners = new HashMap<String, List<String[]>>();
        //its package database's files, kept here: a lookup each (fetched first if what's installed has changed)
        PackageDatabase.Database database = getPackageDatabase().get(clientID);
        if (database != null)
        {
            for (String path : paths)
            {
                List<String[]> lines = database.lines(path);
                if (lines.isEmpty() == false)
                {
                    owners.put(path, lines);
                }
            }
            if (done != null)
            {
                done.accept(paths.size());
            }
            return owners;
        }
        for (int start = 0; start < paths.size(); start += OWNERS_PER_ASK)
        {
            List<String> some = paths.subList(start, Math.min(paths.size(), start + OWNERS_PER_ASK));
            Element answer = onDemandService.ask(clientID, session -> session.packageOwners(some), ASK_TIMEOUT);
            Element content = (Element) answer.getElementsByTagName("content").item(0);
            String text = content == null ? "" : new String(Base64.getDecoder().decode(content.getTextContent().trim()), java.nio.charset.StandardCharsets.UTF_8);
            for (String line : text.split("\n"))
            {
                String[] fields = line.split("\t", -1);
                if (fields.length >= 9)
                {
                    owners.computeIfAbsent(fields[0], path -> new ArrayList<String[]>()).add(fields);
                }
            }
            if (done != null)
            {
                done.accept(Math.min(paths.size(), start + OWNERS_PER_ASK));
            }
        }
        return owners;
    }

    /** each client's package database's files, kept here */
    private PackageDatabase packageDatabase;

    public synchronized PackageDatabase getPackageDatabase()
    {
        if (packageDatabase == null)
        {
            packageDatabase = new PackageDatabase(onDemandService);
        }
        return packageDatabase;
    }

    /** files beside what their packages say they should be: a client's whole scan, not just what's changed */
    private PackageFiles packageFiles;

    public synchronized PackageFiles getPackageFiles()
    {
        if (packageFiles == null)
        {
            packageFiles = new PackageFiles(this);
        }
        return packageFiles;
    }

    /** a change beside one package's line for its path: [PackageMatch, what differs] */
    String[] judge(Element change, String[] line)
    {
        if ("removed".equals(change.getAttribute("kind")))
        {
            return new String[] { PackageMatch.differs.toString(), "it's gone, and " + line[1] + " installed it" };
        }
        if (change.hasAttribute("now.mode") == false)
        {
            return new String[] { PackageMatch.unknown.toString(), "scanned before capo kept how it is now; the next scan says" };
        }
        //a %ghost file: its package says it's there, not what's in it (rpm -V leaves it be)
        if (line.length > 11 && "true".equals(line[11]))
        {
            return new String[] { PackageMatch.matches.toString(), "a file " + line[1] + " leaves to the machine (%ghost)" };
        }
        //what rpm -V checks of it (%verify): digest 1, link target 4, user 8, group 16, mode 64; -1 or none, everything
        long verify = line.length > 10 && line[10].matches("-?[0-9]+") ? Long.parseLong(line[10]) : -1;
        java.util.function.LongPredicate checks = bit -> verify < 0 || (verify & bit) != 0;
        List<String> differs = new ArrayList<String>();
        boolean unknown = false;
        String digest = line[4];
        //a package's digest is sha256 (8), or md5 (1: EL6's), which a scan there hashes too
        String now = "1".equals(line[3]) ? change.getAttribute("now.md5") : change.getAttribute("now.sha256");
        String sha256 = now;
        if ("directory".equals(change.getAttribute("type")) == false && "symlink".equals(change.getAttribute("type")) == false && digest.isEmpty() == false && checks.test(1))
        {
            if ("8".equals(line[3]) == false && "1".equals(line[3]) == false)
            {
                unknown = true;
            }
            else if (now.isEmpty())
            {
                unknown = true;
            }
            else if (now.equalsIgnoreCase(digest) == false)
            {
                differs.add("contents");
            }
        }
        //a symlink where its package put a file or directory, or the other way round (rpm -V: L, and M for the type)
        if (line.length > 9 && change.hasAttribute("now.mode"))
        {
            boolean symlinkNow = "symlink".equals(change.getAttribute("type"));
            boolean installedSymlink = line[9].isEmpty() == false;
            if (symlinkNow && installedSymlink == false)
            {
                differs.add("a symlink now" + (change.hasAttribute("now.target") ? " (to " + change.getAttribute("now.target") + ")" : "") + ", installed as a " + (digest.isEmpty() ? "directory" : "file"));
            }
            else if (symlinkNow == false && installedSymlink)
            {
                differs.add("a " + change.getAttribute("type") + " now, installed as a symlink to " + line[9]);
            }
        }
        if ("symlink".equals(change.getAttribute("type")) && line.length > 9 && line[9].isEmpty() == false && change.hasAttribute("now.target") && checks.test(4)
                && line[9].equals(change.getAttribute("now.target")) == false)
        {
            differs.add("points to " + change.getAttribute("now.target") + ", installed " + line[9]);
        }
        else if (line[3].isEmpty() && line[5].isEmpty())
        {
            //dpkg: only which package
            unknown = true;
        }
        if (line[5].isEmpty() == false && checks.test(64) && "symlink".equals(change.getAttribute("type")) == false && line[5].equals(change.getAttribute("now.mode")) == false)
        {
            differs.add("mode " + change.getAttribute("now.mode") + ", installed " + line[5]);
        }
        if (line[6].isEmpty() == false && checks.test(8) && line[6].equals(change.getAttribute("now.owner")) == false)
        {
            differs.add("owner " + change.getAttribute("now.owner") + ", installed " + line[6]);
        }
        if (line[7].isEmpty() == false && checks.test(16) && line[7].equals(change.getAttribute("now.group")) == false)
        {
            differs.add("group " + change.getAttribute("now.group") + ", installed " + line[7]);
        }
        if (differs.isEmpty() == false)
        {
            return new String[] { PackageMatch.differs.toString(), String.join("; ", differs) + " (" + line[1] + ")" };
        }
        if (unknown)
        {
            return new String[] { PackageMatch.unknown.toString(), "1".equals(line[3]) && sha256.isEmpty() ? "from " + line[1] + ", which gives an md5 for it, and the scan didn't take one (a client before 0.1.18.74, or it wasn't hashed)"
                    : "from " + line[1] + ", which doesn't give a digest capo can check for it" + (sha256.isEmpty() ? " or the scan didn't hash it" : "") };
        }
        return new String[] { PackageMatch.matches.toString(), "as " + line[1] + " installed it" };
    }

    private void recordScan(String clientID, String scanID, String result) throws Exception
    {
        Document tracking = trackingDocument(clientID);
        tracking.getDocumentElement().setAttribute("lastScan", scanID);
        tracking.getDocumentElement().setAttribute("lastScanTime", System.currentTimeMillis() + "");
        tracking.getDocumentElement().setAttribute("lastResult", result);
        writeTracking(clientID, tracking);
    }

    private void pruneScans(String clientID) throws Exception
    {
        List<String> kept = childNames(clientURI(clientID) + "/" + SCANS);
        for (int index = 0; index < kept.size() - KEPT_SCANS; index++)
        {
            delete(clientURI(clientID) + "/" + SCANS + "/" + kept.get(index));
        }
    }

    private long number(Element answer, String attribute)
    {
        String value = answer.getAttribute(attribute);
        return value.isEmpty() ? 0 : Long.parseLong(value);
    }

    private void check(Element answer)
    {
        if (answer.getAttribute("error").isEmpty() == false && "failed".equals(answer.getAttribute("status")) == false)
        {
            throw new IllegalStateException("the client said: " + answer.getAttribute("error"));
        }
    }

    /** how often a tracked client is scanned: as its policies say, else its tracking's interval (a day) */
    public com.delcyon.capo.server.Schedule scheduleFor(String clientID) throws Exception
    {
        return scheduleFor(clientID, getTracking(clientID));
    }

    private com.delcyon.capo.server.Schedule scheduleFor(String clientID, Element tracking) throws Exception
    {
        int hours = tracking.getAttribute("intervalHours").isEmpty() ? DEFAULT_INTERVAL_HOURS : Integer.parseInt(tracking.getAttribute("intervalHours"));
        return policyService.scheduleFor(clientID, hours * 60, "its tracking's interval");
    }

    /** scans every tracked client whose last scan is older than its schedule */
    private void scanDueClients()
    {
        try
        {
            for (String clientID : childNames(CLIENTS))
            {
                Element tracking = getTracking(clientID);
                if ("true".equals(tracking.getAttribute("tracked")) == false)
                {
                    continue;
                }
                Progress current = progress.get(clientID);
                if (current != null && current.running)
                {
                    continue;
                }
                com.delcyon.capo.server.Schedule schedule = scheduleFor(clientID, tracking);
                if (schedule.isScheduled() == false && tracking.getAttribute("baseline").isEmpty() == false)
                {
                    continue;
                }
                long interval = schedule.isScheduled() ? schedule.millis() : Long.MAX_VALUE;
                long last = tracking.getAttribute("lastScanTime").isEmpty() ? 0 : Long.parseLong(tracking.getAttribute("lastScanTime"));
                //no baseline yet (its first scan failed - not connected, say): try again before long
                if (tracking.getAttribute("baseline").isEmpty())
                {
                    interval = Math.min(interval, FIRST_SCAN_RETRY_MINUTES * 60000L);
                }
                if (System.currentTimeMillis() - last >= interval)
                {
                    CapoApplication.logger.log(Level.INFO, "Scheduled integrity scan of " + clientID);
                    scan(clientID, false);
                }
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't check which clients are due an integrity scan", exception);
        }
    }

    // ===================================== storage =====================================

    private Document trackingDocument(String clientID) throws Exception
    {
        Document document = readDocument(clientURI(clientID) + "/" + TRACKING);
        if (document == null)
        {
            document = CapoApplication.getDocumentBuilder().newDocument();
            document.appendChild(document.createElement("tracking"));
        }
        return document;
    }

    private void writeTracking(String clientID, Document tracking) throws Exception
    {
        writeDocument(clientURI(clientID) + "/" + TRACKING, tracking);
    }

    private String clientURI(String clientID)
    {
        if (clientID == null || clientID.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a client id: " + clientID);
        }
        return CLIENTS + "/" + clientID;
    }

    // ===================================== filesystems =====================================

    /**
     * A filesystem mounted on a client, as its integrity policy treats it: type and source (findmnt's), whether it's on
     * another machine (network), whether a rule above it walks into it (watched) - what the policy says (said: true,
     * false, or null to leave it to its kind) and whose say it is (from) - whether any rule reaches it at all, and the
     * rules that start inside it (watched whatever's said of the filesystem, unless it's said false).
     */
    public record Filesystem(String path, String type, String source, boolean network, boolean watched, Boolean said, String from, boolean reached, List<String> rulesInside) {}

    /** the shipped read-only task that lists what's mounted */
    public static final String MOUNTS_TASK = "mounts";

    /** a client's mounted filesystems - read now with the mounts task (findmnt) - beside its effective policy; the kernel's own and tmpfs left out */
    public List<Filesystem> filesystems(String clientID, String by) throws Exception
    {
        com.delcyon.capo.tasks.TaskService tasks = ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getTaskService();
        com.delcyon.capo.tasks.TaskService.Run run = tasks.run(clientID, MOUNTS_TASK, Map.of(), by);
        long until = System.currentTimeMillis() + 120000;
        while (run != null && run.isFinished() == false && System.currentTimeMillis() < until)
        {
            Thread.sleep(500);
            run = tasks.status(clientID, run.id);
        }
        if (run == null || "done".equals(run.status) == false)
        {
            throw new IllegalStateException("Couldn't list what's mounted on " + clientID + (run == null ? "" : ": " + run.status + (run.message.isEmpty() ? "" : " - " + run.message)));
        }
        String output = run.stepOutput(1);
        return filesystems(output == null ? run.output : output, policyService.getEffectivePolicy(clientID));
    }

    /** findmnt -rn -o TARGET,FSTYPE,SOURCE,OPTIONS's lines beside a policy */
    List<Filesystem> filesystems(String findmnt, IntegrityPolicy policy)
    {
        List<Filesystem> filesystems = new ArrayList<Filesystem>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (String line : findmnt.split("\n"))
        {
            String[] fields = line.trim().split(" ");
            if (fields.length < 3 || fields[0].startsWith("/") == false)
            {
                continue;
            }
            //findmnt -r writes a space and the like as \x20
            String path = java.util.regex.Pattern.compile("\\\\x([0-9a-fA-F]{2})").matcher(fields[0]).replaceAll(match -> java.util.regex.Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(match.group(1), 16))));
            String type = fields[1];
            if (IntegrityScanner.VIRTUAL_FILESYSTEMS.contains(type) || type.equals("tmpfs") || type.equals("devtmpfs") || seen.add(path) == false)
            {
                continue;
            }
            boolean network = IntegrityScanner.NETWORK_FILESYSTEMS.contains(type) || type.startsWith("nfs");
            Boolean said = policy.watchesFilesystem(path);
            boolean reached = false;
            List<String> inside = new ArrayList<String>();
            for (IntegrityPolicy.Rule rule : policy.getRules())
            {
                if (path.equals("/") ? rule.start.startsWith("/") : rule.start.equals(path) || rule.start.startsWith(path + "/"))
                {
                    inside.add(rule.start);
                }
                if (rule.start.equals("/") || path.startsWith(rule.start + "/") || rule.start.equals(path))
                {
                    reached = true;
                }
            }
            reached |= inside.isEmpty() == false;
            filesystems.add(new Filesystem(path, type, fields[2], network, said != null ? said : network == false, said, said == null ? "" : policy.getFilesystemSources().getOrDefault(path, ""), reached, path.equals("/") ? List.of() : inside));
        }
        return filesystems;
    }
}
