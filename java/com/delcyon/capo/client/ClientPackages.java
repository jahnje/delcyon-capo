package com.delcyon.capo.client;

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

    /**
     * how long a check (needs-restarting) may run; a change has no limit - stopping dnf part way through a transaction
     * leaves the rpm database half changed, so a change runs to its end
     */
    private static final long COMMAND_TIMEOUT_MINUTES = 30;
    /** the most output kept (characters): the end of it */
    private static final int MAXIMUM_OUTPUT = 400000;
    /** how long a question waits for a person's answer before it's answered no */
    public static final long QUESTION_WAIT_MINUTES = 15;

    /** what a change's command is asking, waiting for answerChange: its id, the question and the lines before it */
    private volatile String questionID;
    private volatile String question;
    private volatile String questionDetail;
    private final java.util.concurrent.BlockingQueue<String> answers = new java.util.concurrent.LinkedBlockingQueue<String>();

    /** a query's process that asked something, held (its output so far with it) until the server answers it */
    public static class HeldQuery
    {
        public final PromptingProcess process;
        public final StringBuffer output;
        public final StringBuffer errors;
        /** the request it was answering (its action, term...), to answer again once it's done */
        public final org.w3c.dom.Element request;
        final long since = System.currentTimeMillis();

        public HeldQuery(PromptingProcess process, StringBuffer output, StringBuffer errors, org.w3c.dom.Element request)
        {
            this.process = process;
            this.output = output;
            this.errors = errors;
            this.request = request;
        }
    }

    private final java.util.Map<String, HeldQuery> heldQueries = new java.util.concurrent.ConcurrentHashMap<String, HeldQuery>();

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
                    int result = run(command, output, 0);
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
     * Returns its exit code, -1 when it ran out of time (COMMAND_TIMEOUT_MINUTES).
     */
    public int run(List<String> command, StringBuffer output) throws Exception
    {
        return run(command, output, COMMAND_TIMEOUT_MINUTES);
    }

    /** as run, at most limitMinutes (0: no limit - a change, left to finish) */
    private int run(List<String> command, StringBuffer output, long limitMinutes) throws Exception
    {
        PromptingProcess process = new PromptingProcess(command, output, output, MAXIMUM_OUTPUT);
        long until = limitMinutes == 0 ? PromptingProcess.NO_LIMIT : System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(limitMinutes);
        while (true)
        {
            PromptingProcess.Outcome outcome;
            try
            {
                outcome = process.await(limitMinutes == 0 ? PromptingProcess.NO_LIMIT : Math.max(1000, until - System.currentTimeMillis()));
            }
            catch (java.util.concurrent.TimeoutException timeoutException)
            {
                output.append("(stopped: it took longer than ").append(limitMinutes).append(" minutes)\n");
                return -1;
            }
            if (outcome.finished)
            {
                return outcome.exit;
            }
            //it's asking: the server sees the question in the change's status, and a person answers it (answerChange)
            answers.clear();
            questionDetail = outcome.detail;
            question = outcome.question;
            questionID = java.util.UUID.randomUUID().toString();
            String reply;
            try
            {
                reply = answers.poll(QUESTION_WAIT_MINUTES, TimeUnit.MINUTES);
            }
            finally
            {
                questionID = null;
                question = null;
                questionDetail = null;
            }
            if (reply == null)
            {
                reply = "n";
                output.append("\n(no answer in ").append(QUESTION_WAIT_MINUTES).append(" minutes: answered n)\n");
            }
            else
            {
                output.append(reply).append('\n');
            }
            process.answer(reply);
        }
    }

    /** the question a change is asking now (null when it isn't): id, question, the lines before it */
    public String[] getQuestion()
    {
        String id = questionID;
        return id == null ? null : new String[] { id, question, questionDetail };
    }

    /** answers the change's question with this id */
    public void answerChange(String id, String reply)
    {
        if (id.equals(questionID) == false)
        {
            throw new IllegalStateException("that question isn't being asked any more");
        }
        answers.offer(reply);
    }

    /** holds a query that's asking something, for the server's answer; returns the id to answer it by */
    public String hold(HeldQuery query)
    {
        //a question nobody answered: answered no, and the query let go
        heldQueries.entrySet().removeIf(each -> {
            if (System.currentTimeMillis() - each.getValue().since > TimeUnit.MINUTES.toMillis(QUESTION_WAIT_MINUTES))
            {
                try
                {
                    each.getValue().process.answer("n");
                }
                catch (Exception exception)
                {
                    each.getValue().process.stop();
                }
                return true;
            }
            return false;
        });
        String id = java.util.UUID.randomUUID().toString();
        heldQueries.put(id, query);
        return id;
    }

    /**
     * Answers no to the queries of this package manager (executable) still held for an answer, and lets them go: a new
     * one is starting, and a package manager left asking holds its lock, so the new one would only wait behind it.
     */
    public void letHeldGo(String executable)
    {
        heldQueries.entrySet().removeIf(each -> {
            if (each.getValue().process.getCommand().get(0).equals(executable) == false)
            {
                return false;
            }
            CapoApplication.logger.log(Level.INFO, "A package query is starting; the one still asking '" + String.join(" ", each.getValue().process.getCommand()) + "' is answered no");
            try
            {
                each.getValue().process.answer("n");
            }
            catch (Exception exception)
            {
                each.getValue().process.stop();
            }
            return true;
        });
    }

    /** the query held with this id, taken out (null if there isn't one) */
    public HeldQuery takeHeld(String id)
    {
        return heldQueries.remove(id);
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
