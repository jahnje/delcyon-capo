package com.delcyon.capo.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;

/**
 * A command (a package manager) run so a question it asks can be put to a person. Its stdin stays open; while it runs
 * it's watched for asking: it - or a process it started - is blocked reading its stdin, after writing a line it hasn't
 * ended (dnf's "Is this ok [y/N]: "). That's told by the kernel (/proc/&lt;pid&gt;/syscall: a read of fd 0, where fd 0
 * is the pipe this writes to - not a pipe of its own, as in a scriptlet's "aide ... | while read"), not guessed from
 * the output; where /proc can't say, an unended line ending in : or ? that's stayed put for a few seconds
 * counts. Its output and errors are kept as they come.
 */
public class PromptingProcess
{
    /** how long an unended line has to stay put to count as a question when /proc can't say */
    private static final long QUIET_MILLIS = 3000;
    private static final long POLL_MILLIS = 300;
    /** await's timeout for none: it waits until it finishes or asks */
    public static final long NO_LIMIT = Long.MAX_VALUE / 2;

    private final List<String> command;
    private final Process process;
    private final StringBuffer output;
    private final StringBuffer errors;
    private final int limit;
    private final OutputStream stdin;
    private final List<Thread> readers = new ArrayList<Thread>();
    private volatile long lastOutput = System.currentTimeMillis();
    /** the output's length when the last question was asked, so the same question isn't asked twice */
    private int answeredAt = -1;
    /** where output and errors stood at the last answer: a question is what's written after it */
    private int outputMark;
    private int errorsMark;

    /** what came of waiting on it: it finished (exit), or it's asking (question, and the lines before it as detail) */
    public static class Outcome
    {
        public final boolean finished;
        public final int exit;
        public final String question;
        public final String detail;

        Outcome(boolean finished, int exit, String question, String detail)
        {
            this.finished = finished;
            this.exit = exit;
            this.question = question;
            this.detail = detail;
        }
    }

    /**
     * Starts it. output and errors get what it writes (they can be the same buffer, for the two together), each kept to
     * its last limit characters (0: all of it).
     */
    public PromptingProcess(List<String> command, StringBuffer output, StringBuffer errors, int limit) throws IOException
    {
        this.command = command;
        this.output = output;
        this.errors = errors;
        this.limit = limit;
        ProcessBuilder processBuilder = new ProcessBuilder(command);
        processBuilder.environment().put("LANG", "C");
        processBuilder.environment().put("DEBIAN_FRONTEND", "noninteractive");
        process = processBuilder.start();
        stdin = process.getOutputStream();
        readers.add(reader(process.getInputStream(), output, "output"));
        readers.add(reader(process.getErrorStream(), errors, "errors"));
    }

    public List<String> getCommand()
    {
        return command;
    }

    private Thread reader(InputStream inputStream, StringBuffer buffer, String name)
    {
        Thread thread = new Thread(() -> {
            char[] chunk = new char[4096];
            try (Reader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8))
            {
                int count;
                while ((count = reader.read(chunk)) >= 0)
                {
                    synchronized (buffer)
                    {
                        buffer.append(chunk, 0, count);
                        if (limit > 0 && buffer.length() > limit)
                        {
                            buffer.delete(0, buffer.length() - limit);
                            answeredAt = -1;
                        }
                    }
                    lastOutput = System.currentTimeMillis();
                }
            }
            catch (IOException ioException)
            {
                //the process ended under it
            }
        }, "package manager " + name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    /** waits until it finishes or asks something, at most timeoutMillis (then it's stopped); NO_LIMIT: no limit */
    public Outcome await(long timeoutMillis) throws Exception
    {
        long until = timeoutMillis >= NO_LIMIT ? Long.MAX_VALUE : System.currentTimeMillis() + timeoutMillis;
        while (true)
        {
            if (process.waitFor(POLL_MILLIS, TimeUnit.MILLISECONDS))
            {
                for (Thread reader : readers)
                {
                    reader.join(5000);
                }
                return new Outcome(true, process.exitValue(), null, null);
            }
            Outcome asking = asking();
            if (asking != null)
            {
                return asking;
            }
            if (System.currentTimeMillis() > until)
            {
                stop();
                throw new TimeoutException(command.get(0) + " took longer than " + timeoutMillis / 1000 + " s");
            }
        }
    }

    /** writes the answer and a newline to its stdin */
    public synchronized void answer(String text) throws IOException
    {
        CapoApplication.logger.log(Level.INFO, command.get(0) + " asked a question; answering '" + text + "'");
        outputMark = output.length();
        errorsMark = errors.length();
        stdin.write((text + "\n").getBytes(StandardCharsets.UTF_8));
        stdin.flush();
        lastOutput = System.currentTimeMillis();
    }

    public void stop()
    {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    public boolean isAlive()
    {
        return process.isAlive();
    }

    /** the question it's asking now, or null */
    private synchronized Outcome asking()
    {
        String unended = unendedLine(output, outputMark);
        if (unended == null && output != errors)
        {
            unended = unendedLine(errors, errorsMark);
        }
        Boolean reading = readingStdin();
        boolean quiet = System.currentTimeMillis() - lastOutput > QUIET_MILLIS;
        boolean asks = reading != null ? reading.booleanValue() && (unended != null || quiet) : unended != null && quiet && unended.trim().matches(".*[:?]$");
        int length = output.length() + (output == errors ? 0 : errors.length());
        if (asks == false || length == answeredAt)
        {
            return null;
        }
        answeredAt = length;
        String question = unended != null ? unended.trim() : "(it's waiting for input)";
        String detail = output == errors ? lastLines(output, outputMark, 20) : lastLines(errors, errorsMark, 20);
        return new Outcome(false, 0, question, detail.isEmpty() ? lastLines(output == errors ? output : errors, 0, 20) : detail);
    }

    /** the text after the last newline (and after from), if it's not blank (a prompt not ended yet) */
    private String unendedLine(StringBuffer buffer, int from)
    {
        synchronized (buffer)
        {
            int end = Math.max(buffer.lastIndexOf("\n") + 1, Math.min(from, buffer.length()));
            String last = buffer.substring(end);
            return last.isBlank() ? null : last;
        }
    }

    /** the last count lines written after from */
    private String lastLines(StringBuffer buffer, int from, int count)
    {
        String text;
        synchronized (buffer)
        {
            text = buffer.substring(Math.min(from, buffer.length()));
        }
        String[] lines = text.split("\n");
        List<String> kept = new ArrayList<String>();
        for (int index = Math.max(0, lines.length - count); index < lines.length; index++)
        {
            kept.add(lines[index]);
        }
        return String.join("\n", kept).trim();
    }

    /**
     * Whether it or anything it started is blocked reading fd 0 (its stdin, which only this writes to): from
     * /proc/&lt;pid&gt;/syscall - the read system call (0 on x86_64, 63 on aarch64) with 0x0 as its first argument - and
     * only where that fd 0 is this one's stdin pipe (/proc/&lt;pid&gt;/fd/0): a process started with a pipe of its own
     * as its stdin, reading it, is waiting on that other process, not on a person. Null when /proc can't say (not
     * Linux, or not allowed to look).
     */
    private Boolean readingStdin()
    {
        String readCall = "aarch64".equals(System.getProperty("os.arch")) ? "63" : "0";
        String ourStdin = stdinOf(process.pid());
        List<Long> pids = new ArrayList<Long>();
        pids.add(process.pid());
        process.descendants().forEach(handle -> pids.add(handle.pid()));
        boolean known = false;
        for (long pid : pids)
        {
            try
            {
                String[] call = Files.readString(Path.of("/proc", pid + "", "syscall")).trim().split("\\s+");
                known = true;
                if (call.length > 1 && call[0].equals(readCall) && call[1].equals("0x0") && (ourStdin == null || ourStdin.equals(stdinOf(pid))))
                {
                    return true;
                }
            }
            catch (Exception exception)
            {
                //gone, or not ours to look at
            }
        }
        return known ? Boolean.FALSE : null;
    }

    /** what a process's fd 0 is (pipe:[inode], a file, /dev/null), or null when it can't be told */
    private String stdinOf(long pid)
    {
        try
        {
            return Files.readSymbolicLink(Path.of("/proc", pid + "", "fd", "0")).toString();
        }
        catch (Exception exception)
        {
            return null;
        }
    }
}
