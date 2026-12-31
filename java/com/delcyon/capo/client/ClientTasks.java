package com.delcyon.capo.client;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;

/**
 * The tasks the server runs here (client:runTask): each one's steps - commands, run by /bin/sh one after another -
 * in the background, so a task that takes minutes doesn't hold the connection the client answers everything else
 * on; the server asks how it's going (status) and gets what it has written so far. The policy has already said the
 * task's name may run. A step that doesn't end as it should stops the rest.
 */
public class ClientTasks
{
    public enum Status
    {
        running, done, failed, cancelled, unknown
    }

    /** a step: its command, the exit it should end with, and how long it may take */
    public static class Step
    {
        public final String title;
        public final String exec;
        public final int exit;
        public final long timeoutSeconds;
        /** what the step's command gets in its environment beyond the client's own: the server's vault values (CAPO_VAULT_...), never written out */
        public final java.util.Map<String, String> environment = new java.util.LinkedHashMap<String, String>();

        public Step(String title, String exec, int exit, long timeoutSeconds)
        {
            this.title = title;
            this.exec = exec;
            this.exit = exit;
            this.timeoutSeconds = timeoutSeconds;
        }

        /** what it writes with its environment's values blanked out: a vault value doesn't come back even if the command prints it */
        String hide(String text)
        {
            for (java.util.Map.Entry<String, String> entry : environment.entrySet())
            {
                if (entry.getValue().length() >= 4)
                {
                    text = text.replace(entry.getValue(), "(" + entry.getKey() + ")");
                    //and each of its lines, for a value that's several lines (a key file)
                    for (String line : entry.getValue().split("\n"))
                    {
                        if (line.trim().length() >= 8)
                        {
                            text = text.replace(line.trim(), "(" + entry.getKey() + ")");
                        }
                    }
                }
            }
            return text;
        }
    }

    /** one run: what it's written, how it's going */
    public static class Run
    {
        public final String id;
        public final String name;
        public volatile Status status = Status.running;
        /** the step running now (or the one it stopped at), from 0 */
        public volatile int step;
        public volatile int exit;
        final StringBuffer output = new StringBuffer();
        /** each step's own output, just what its command wrote (for the server to make records of) */
        final List<StringBuffer> stepOutputs = new java.util.concurrent.CopyOnWriteArrayList<StringBuffer>();
        volatile Process process;
        volatile boolean cancelled;

        Run(String id, String name)
        {
            this.id = id;
            this.name = name;
        }

        public String getOutput()
        {
            return output.toString();
        }

        /** what each step's command wrote, in order */
        public List<String> getStepOutputs()
        {
            List<String> outputs = new java.util.ArrayList<String>();
            stepOutputs.forEach(stepOutput -> outputs.add(stepOutput.toString()));
            return outputs;
        }
    }

    /** the most output kept (characters): the end of it */
    private static final int MAXIMUM_OUTPUT = 400000;
    /** how many finished runs are kept for the server to ask about */
    private static final int KEPT = 30;

    private final Map<String, Run> runs = new LinkedHashMap<String, Run>();

    /** starts a run in the background */
    public synchronized Run start(String id, String name, List<Step> steps)
    {
        if (runs.containsKey(id))
        {
            return runs.get(id);
        }
        Run run = new Run(id, name);
        runs.put(id, run);
        //forget the oldest finished ones
        runs.values().removeIf(old -> runs.size() > KEPT && old.status != Status.running && old != run);
        Thread thread = new Thread(() -> {
            try
            {
                for (int index = 0; index < steps.size() && run.cancelled == false; index++)
                {
                    Step step = steps.get(index);
                    run.step = index;
                    append(run, (step.title.isEmpty() ? "" : "# " + step.title + "\n") + "$ " + step.exec + "\n");
                    run.stepOutputs.add(new StringBuffer());
                    int exit = run(run, step);
                    //on a line of its own, whether or not the step's output ended with one
                    append(run, (run.output.length() == 0 || run.output.charAt(run.output.length() - 1) == '\n' ? "" : "\n") + "(exit " + exit + ")\n\n");
                    run.exit = exit;
                    if (run.cancelled)
                    {
                        break;
                    }
                    if (exit != step.exit)
                    {
                        append(run, "(it should have ended " + step.exit + ": stopped here)\n");
                        run.status = Status.failed;
                        return;
                    }
                }
                run.status = run.cancelled ? Status.cancelled : Status.done;
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Task " + name + " (" + id + ") failed", exception);
                append(run, "\n" + exception + "\n");
                run.exit = -1;
                run.status = Status.failed;
            }
            finally
            {
                CapoApplication.logger.log(Level.INFO, "Task " + name + " (" + id + "): " + run.status + ", exit " + run.exit);
            }
        }, "task " + name);
        thread.setDaemon(true);
        thread.start();
        return run;
    }

    /** runs one step's command, what it writes appended as it comes; its exit, -1 when it ran out of time */
    private int run(Run run, Step step) throws Exception
    {
        ProcessBuilder builder = new ProcessBuilder("/bin/sh", "-c", step.exec).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
        builder.environment().putAll(step.environment);
        Process process = builder.start();
        run.process = process;
        Thread reader = new Thread(() -> {
            try (InputStream inputStream = process.getInputStream())
            {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = inputStream.read(buffer)) >= 0)
                {
                    String text = step.hide(new String(buffer, 0, read, StandardCharsets.UTF_8));
                    append(run, text);
                    StringBuffer stepOutput = run.stepOutputs.get(run.stepOutputs.size() - 1);
                    stepOutput.append(text);
                    if (stepOutput.length() > MAXIMUM_OUTPUT)
                    {
                        stepOutput.delete(0, stepOutput.length() - MAXIMUM_OUTPUT);
                    }
                }
            }
            catch (IOException exception)
            {
                //it ended
            }
        }, "task output");
        reader.setDaemon(true);
        reader.start();
        boolean finished = process.waitFor(step.timeoutSeconds, TimeUnit.SECONDS);
        if (finished == false)
        {
            stop(process);
            reader.join(2000);
            append(run, "\n(stopped: it took longer than " + step.timeoutSeconds + " s)\n");
            return -1;
        }
        reader.join(2000);
        run.process = null;
        return process.exitValue();
    }

    private void stop(Process process)
    {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private void append(Run run, String text)
    {
        run.output.append(text);
        if (run.output.length() > MAXIMUM_OUTPUT)
        {
            run.output.delete(0, run.output.length() - MAXIMUM_OUTPUT);
        }
    }

    /** the run with this id, or null when this client isn't running it and hasn't just (it restarted since, say) */
    public synchronized Run get(String id)
    {
        return runs.get(id);
    }

    /** stops a run: the step running now is killed, and no more start */
    public synchronized Run cancel(String id)
    {
        Run run = runs.get(id);
        if (run != null && run.status == Status.running)
        {
            run.cancelled = true;
            Process process = run.process;
            if (process != null)
            {
                stop(process);
            }
        }
        return run;
    }
}
