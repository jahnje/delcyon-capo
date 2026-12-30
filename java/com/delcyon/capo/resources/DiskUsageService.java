package com.delcyon.capo.resources;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.tasks.TaskService;
import com.delcyon.capo.tasks.TaskService.Run;

/**
 * Where a client's filesystem space goes: the Files tab's Sizes. The shipped read-only task disk-usage sizes a
 * directory and everything under it on its filesystem (du -x), says its filesystem's figures (df) and the files deleted
 * but still held open there; this keeps the newest sizing of each directory, so every directory under one sized shows
 * its children's sizes at once while the next is found. Kept while the server runs. No client change: it's a task.
 */
public class DiskUsageService implements com.delcyon.capo.security.Secured
{
    public static final String TASK = "disk-usage";
    /** du's figures kept: a directory of less than this isn't listed (it's under 1 MB) */
    public static final long SMALLEST = 1024 * 1024;

    /** a file deleted but still open: its space isn't freed until the process lets go */
    public static class Held
    {
        public long size;
        public String pid = "";
        public String command = "";
        public String path = "";
    }

    /** one sizing of a directory: running, done or failed */
    public static class Sizing
    {
        public String clientID = "";
        public String path = "";
        public String runID = "";
        public String by = "";
        public long started;
        public long finished;
        /** running, done or failed */
        public String status = "running";
        public String problem = "";
        /** its filesystem (df): the device, where it's mounted, and its size, used and free in bytes */
        public String device = "";
        public String mount = "";
        public long size;
        public long used;
        public long available;
        /** each directory under it (and itself) of 1 MB or more, on its filesystem: what it holds in all, in bytes */
        public final Map<String, Long> directories = new LinkedHashMap<String, Long>();
        public final List<Held> held = new ArrayList<Held>();

        public boolean isRunning()
        {
            return status.equals("running");
        }

        /** whether it sized this directory (it, or one above it) */
        public boolean covers(String directory)
        {
            return directory.equals(path) || path.equals("/") || directory.startsWith(path + "/");
        }

        /** what a directory under it holds: its bytes; 0 under 1 MB (or on another filesystem); -1 when it isn't under it */
        public long sizeOf(String directory)
        {
            if (covers(directory) == false)
            {
                return -1;
            }
            return directories.getOrDefault(directory, 0L);
        }

        /** the space held by deleted files still open */
        public long heldBytes()
        {
            return held.stream().mapToLong(one -> one.size).sum();
        }
    }

    private final TaskService taskService;
    /** each client's sizings, by the directory sized: the newest of each */
    private final Map<String, Map<String, Sizing>> sizings = new ConcurrentHashMap<String, Map<String, Sizing>>();

    public DiskUsageService(TaskService taskService)
    {
        this.taskService = taskService;
        if (taskService != null)
        {
            taskService.addFinishedListener(run -> {
                if (TASK.equals(run.task))
                {
                    finished(run);
                }
            });
        }
    }

    /** sizes a directory and everything under it on its filesystem, in the background, as whoever asked (View will do) */
    public Sizing start(String clientID, String path, String by) throws Exception
    {
        String directory = normal(path);
        Sizing running = running(clientID);
        if (running != null)
        {
            return running;
        }
        Run run = taskService.run(clientID, TASK, Map.of("PATH", directory), by);
        Sizing sizing = new Sizing();
        sizing.clientID = clientID;
        sizing.path = directory;
        sizing.runID = run.id;
        sizing.by = by == null ? "" : by;
        sizing.started = System.currentTimeMillis();
        if (run.isFinished() && "done".equals(run.status) == false)
        {
            sizing.status = "failed";
            sizing.problem = run.status + (run.message.isEmpty() ? "" : ": " + run.message);
            sizing.finished = System.currentTimeMillis();
        }
        sizings.computeIfAbsent(clientID, key -> new ConcurrentHashMap<String, Sizing>()).put(directory, sizing);
        if (run.isFinished())
        {
            finished(run);
        }
        return sizing;
    }

    /** the sizing running on a client (followed: it's read when it's done), or null */
    public Sizing running(String clientID)
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        for (Sizing sizing : sizings.getOrDefault(clientID, Map.of()).values())
        {
            if (sizing.isRunning())
            {
                try
                {
                    Run run = taskService.status(clientID, sizing.runID);
                    if (run != null && run.isFinished())
                    {
                        finished(run);
                    }
                }
                catch (Exception exception)
                {
                    CapoApplication.logger.log(Level.FINE, "Couldn't follow " + clientID + "'s sizing of " + sizing.path, exception);
                }
                if (sizing.isRunning())
                {
                    return sizing;
                }
            }
        }
        return null;
    }

    /** the newest finished sizing that covers a directory (it, or one above it), or null */
    public Sizing covering(String clientID, String path)
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        String directory = normal(path);
        Sizing newest = null;
        for (Sizing sizing : sizings.getOrDefault(clientID, Map.of()).values())
        {
            if (sizing.isRunning() == false && sizing.covers(directory) && (newest == null || sizing.finished > newest.finished))
            {
                newest = sizing;
            }
        }
        return newest;
    }

    /** /var/log/ -> /var/log */
    private String normal(String path)
    {
        String directory = path == null || path.isBlank() ? "/" : path.trim().replaceAll("/+", "/");
        return directory.length() > 1 && directory.endsWith("/") ? directory.substring(0, directory.length() - 1) : directory;
    }

    /** a sizing's run is done: its output read */
    private void finished(Run run)
    {
        for (Sizing sizing : sizings.getOrDefault(run.clientID, Map.of()).values())
        {
            if (sizing.runID.equals(run.id) && sizing.isRunning())
            {
                sizing.finished = run.finished > 0 ? run.finished : System.currentTimeMillis();
                String output = run.stepOutput(1);
                if ("done".equals(run.status) == false || output == null || output.contains("== done") == false)
                {
                    sizing.status = "failed";
                    sizing.problem = run.status + (run.message.isEmpty() ? "" : ": " + run.message) + (output == null || output.isBlank() ? "" : " - " + output.strip().lines().reduce((first, second) -> second).orElse(""));
                    return;
                }
                read(sizing, output);
                sizing.status = "done";
            }
        }
    }

    /** the task's output: "== df" its filesystem's line, "== du" bytes TAB directory, "== held" bytes TAB pid TAB command TAB path */
    public void read(Sizing sizing, String output)
    {
        String section = "";
        for (String line : output.split("\n"))
        {
            if (line.startsWith("== "))
            {
                section = line.substring(3).trim();
                continue;
            }
            if (line.isBlank())
            {
                continue;
            }
            try
            {
                switch (section)
                {
                    case "df" -> {
                        //Filesystem 1-blocks Used Available Capacity Mounted-on (a long device name may wrap: the numbers are the last five)
                        String[] fields = line.trim().split("\\s+");
                        if (fields.length >= 6)
                        {
                            int at = fields.length - 5;
                            sizing.device = String.join(" ", java.util.Arrays.copyOfRange(fields, 0, at));
                            sizing.size = Long.parseLong(fields[at]);
                            sizing.used = Long.parseLong(fields[at + 1]);
                            sizing.available = Long.parseLong(fields[at + 2]);
                            sizing.mount = fields[at + 4];
                        }
                    }
                    case "du" -> {
                        String[] fields = line.split("\t", 2);
                        if (fields.length == 2)
                        {
                            sizing.directories.put(normal(fields[1]), Long.parseLong(fields[0].trim()));
                        }
                    }
                    case "held" -> {
                        String[] fields = line.split("\t", 4);
                        if (fields.length == 4)
                        {
                            Held held = new Held();
                            held.size = Long.parseLong(fields[0].trim());
                            held.pid = fields[1];
                            held.command = fields[2];
                            held.path = fields[3];
                            sizing.held.add(held);
                        }
                    }
                    default -> {
                    }
                }
            }
            catch (NumberFormatException notANumber)
            {
                //a line that isn't one of its figures (du's own complaint): left out
            }
        }
        sizing.held.sort((one, other) -> Long.compare(other.size, one.size));
    }
}
