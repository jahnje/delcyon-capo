package com.delcyon.capo.controller.elements;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs a command on the client, as the client elements that act on the machine do (services, SELinux): its output in
 * plain English (LC_ALL=C), stdout and stderr together, kept up to a size, and stopped after a time.
 */
public interface RunsCommands
{
    /** the most of a command's output kept */
    int MAXIMUM_OUTPUT = 256 * 1024;

    /** what a command did: its output, its exit status (-1 when it was stopped), whether it took too long */
    class Ran
    {
        public String output = "";
        public int exit;
        public boolean timedOut;
    }

    /** runs a command, nothing on its stdin (it can't wait on a question); stopped after seconds */
    default Ran run(List<String> command, long seconds) throws Exception
    {
        return run(command, seconds, null);
    }

    /**
     * runs a command and keeps only the lines wanted - the newest, up to maximum characters, when there are more (a
     * search through a long log: the older are let go); stopped after seconds. Its output ends with "(N older lines
     * left out)" when some were
     */
    default Ran lines(List<String> command, long seconds, java.util.function.Predicate<String> wanted, int maximum) throws Exception
    {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
        builder.environment().put("LC_ALL", "C");
        Process process = builder.start();
        java.util.ArrayDeque<String> kept = new java.util.ArrayDeque<String>();
        long[] size = new long[2];
        Thread reader = new Thread(() -> {
            try (java.io.BufferedReader input = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)))
            {
                String line;
                while ((line = input.readLine()) != null)
                {
                    if (wanted.test(line) == false)
                    {
                        continue;
                    }
                    synchronized (kept)
                    {
                        kept.addLast(line);
                        size[0] += line.length() + 1;
                        while (size[0] > maximum && kept.size() > 1)
                        {
                            size[0] -= kept.removeFirst().length() + 1;
                            size[1]++;
                        }
                    }
                }
            }
            catch (java.io.IOException exception)
            {
                //it ended
            }
        }, "command lines");
        reader.setDaemon(true);
        reader.start();
        Ran ran = new Ran();
        if (process.waitFor(seconds, TimeUnit.SECONDS) == false)
        {
            process.destroyForcibly();
            ran.timedOut = true;
            ran.exit = -1;
        }
        else
        {
            ran.exit = process.exitValue();
        }
        reader.join(5000);
        synchronized (kept)
        {
            ran.output = String.join("\n", kept) + (kept.isEmpty() ? "" : "\n") + (size[1] > 0 ? "(" + size[1] + " older lines left out)\n" : "") + (ran.timedOut ? "(stopped: it took longer than " + seconds + " seconds)\n" : "");
        }
        return ran;
    }

    /** runs a command with input on its stdin (null: nothing - it can't wait on a question); stopped after seconds */
    default Ran run(List<String> command, long seconds, String input) throws Exception
    {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        if (input == null)
        {
            builder.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
        }
        builder.environment().put("LC_ALL", "C");
        builder.environment().put("SYSTEMD_PAGER", "");
        Process process = builder.start();
        if (input != null)
        {
            Thread writer = new Thread(() -> {
                try (java.io.OutputStream stdin = process.getOutputStream())
                {
                    stdin.write(input.getBytes(StandardCharsets.UTF_8));
                }
                catch (java.io.IOException exception)
                {
                    //it stopped reading
                }
            }, "command input");
            writer.setDaemon(true);
            writer.start();
        }
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (java.io.InputStream inputStream = process.getInputStream())
            {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = inputStream.read(buffer)) >= 0)
                {
                    synchronized (output)
                    {
                        if (output.size() < MAXIMUM_OUTPUT)
                        {
                            output.write(buffer, 0, Math.min(read, MAXIMUM_OUTPUT - output.size()));
                        }
                    }
                }
            }
            catch (java.io.IOException exception)
            {
                //it ended
            }
        }, "command output");
        reader.setDaemon(true);
        reader.start();
        Ran ran = new Ran();
        if (process.waitFor(seconds, TimeUnit.SECONDS) == false)
        {
            process.destroyForcibly();
            ran.timedOut = true;
            ran.exit = -1;
        }
        else
        {
            ran.exit = process.exitValue();
        }
        reader.join(2000);
        synchronized (output)
        {
            ran.output = output.toString(StandardCharsets.UTF_8) + (ran.timedOut ? "\n(stopped: it took longer than " + seconds + " seconds)\n" : "");
        }
        return ran;
    }
}
