package com.delcyon.capo.client;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;

/**
 * A client's package changes: the server starts one (client:packages action="change"), it runs here in the background -
 * dnf, yum or apt-get, one command after another - and the server asks how it's going (action="status"), getting what
 * the package manager has written so far. So a change that takes minutes doesn't hold the connection the client answers
 * everything else on. One at a time.
 */
public class ClientPackages
{
    public enum Status
    {
        running, done, unknown
    }

    /** how long one command may run */
    private static final long COMMAND_TIMEOUT_MINUTES = 30;
    /** the most output kept (characters): the end of it */
    private static final int MAXIMUM_OUTPUT = 400000;

    private String changeID;
    private volatile Status status = Status.unknown;
    private final StringBuffer output = new StringBuffer();
    private volatile int exit;
    private volatile String manager = "";

    /**
     * Starts a change: the commands, in order; a failure stops the rest, except a preview's (dnf --assumeno ends 1 when
     * it had something to do).
     */
    public synchronized void start(String id, String manager, boolean preview, List<List<String>> commands)
    {
        if (status == Status.running)
        {
            throw new IllegalStateException("a package change (" + changeID + ") is still running here");
        }
        changeID = id;
        this.manager = manager;
        status = Status.running;
        exit = 0;
        output.setLength(0);
        Thread thread = new Thread(() -> {
            try
            {
                for (List<String> command : commands)
                {
                    output.append("$ ").append(String.join(" ", command)).append('\n');
                    int result = run(command, output);
                    output.append("(exit ").append(result).append(")\n\n");
                    if (result != 0 && (preview == false || manager.equals("apt-get")))
                    {
                        exit = result;
                        break;
                    }
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Package change " + id + " failed", exception);
                output.append("\n").append(exception).append('\n');
                exit = -1;
            }
            finally
            {
                status = Status.done;
            }
        }, "package change " + id);
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Runs a package manager command, what it writes (stdout and stderr) appended to output as it comes, in plain English.
     * Returns its exit code, -1 when it ran out of time.
     */
    public int run(List<String> command, StringBuffer output) throws Exception
    {
        //nothing on stdin: a question (import this repository's key?) is answered no at once rather than waited on for good
        ProcessBuilder processBuilder = new ProcessBuilder(command).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        processBuilder.environment().put("LANG", "C");
        processBuilder.environment().put("DEBIAN_FRONTEND", "noninteractive");
        Process process = processBuilder.start();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)))
        {
            String line;
            while ((line = reader.readLine()) != null)
            {
                output.append(line).append('\n');
                if (output.length() > MAXIMUM_OUTPUT)
                {
                    output.delete(0, output.length() - MAXIMUM_OUTPUT);
                }
            }
        }
        if (process.waitFor(COMMAND_TIMEOUT_MINUTES, TimeUnit.MINUTES) == false)
        {
            process.destroyForcibly();
            output.append("(stopped: it took longer than ").append(COMMAND_TIMEOUT_MINUTES).append(" minutes)\n");
            return -1;
        }
        return process.exitValue();
    }

    /** how a change is going: unknown for one this client isn't running and hasn't just run (it restarted since, say) */
    public Status getStatus(String id)
    {
        return id.equals(changeID) ? status : Status.unknown;
    }

    /** what the package manager has written so far */
    public String getOutput()
    {
        return output.toString();
    }

    /**
     * Whether the Java this client runs on has been replaced since it started (a package change updated the JDK in
     * place): it keeps running on the old one until it restarts.
     */
    public boolean isJavaReplaced()
    {
        long started = java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime();
        java.io.File home = new java.io.File(System.getProperty("java.home"));
        if (home.isDirectory() == false)
        {
            return true;
        }
        for (String part : List.of("lib/modules", "lib/jspawnhelper", "lib/server/libjvm.so"))
        {
            java.io.File file = new java.io.File(home, part);
            if (file.exists() && file.lastModified() > started)
            {
                return true;
            }
        }
        return false;
    }

    public int getExit()
    {
        return exit;
    }

    public String getManager()
    {
        return manager;
    }
}
