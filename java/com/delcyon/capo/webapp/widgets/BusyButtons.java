package com.delcyon.capo.webapp.widgets;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WString;
import eu.webtoolkit.jwt.WTimer;

/**
 * Slow work a button starts (asking a client, which can take a while), run off the request: the button is disabled and
 * says what's going on, with the seconds so far, until the answer comes; then done gets it, on the session's own
 * thread, or failed the exception. One at a time per panel: another start while one runs tells notice instead.
 */
public class BusyButtons implements com.delcyon.capo.security.Secured, UserActions
{
    private final ExecutorService worker = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "busy button");
        thread.setDaemon(true);
        return thread;
    });
    private final WTimer timer = new WTimer();
    private final Consumer<String> notice;
    private Future<Object> work;
    private Consumer<Object> done;
    private Consumer<Exception> failed;
    private WPushButton button;
    private WString label;
    private String doing;
    private long started;
    /** called on each tick while the work runs (to show its progress), or null */
    private Runnable ticking;

    /** notice: where "still doing X" goes when something's started while another is running ("" clears it) */
    public BusyButtons(Consumer<String> notice)
    {
        this.notice = notice;
        timer.setInterval(java.time.Duration.ofMillis(700));
        timer.timeout().addListener(timer, this::tick);
    }

    public boolean isBusy()
    {
        return work != null;
    }

    public <T> void run(WPushButton button, String doing, Callable<T> work, Consumer<T> done, Consumer<Exception> failed)
    {
        run(button, doing, work, done, failed, null);
    }

    /** as run, and ticking is called about once a second while it runs - to show how it's going */
    @SuppressWarnings("unchecked")
    public <T> void run(WPushButton button, String doing, Callable<T> work, Consumer<T> done, Consumer<Exception> failed, Runnable ticking)
    {
        if (this.work != null)
        {
            notice.accept("Still " + this.doing.substring(0, 1).toLowerCase() + this.doing.substring(1) + " - wait for that first.");
            return;
        }
        //a new start clears the last notice or failure
        notice.accept("");
        this.button = button;
        this.label = button.getText();
        this.doing = doing;
        this.started = System.currentTimeMillis();
        this.done = value -> done.accept((T) value);
        this.failed = failed;
        this.ticking = ticking;
        logAction(doing + " (" + label + ")");
        button.setDisabled(true);
        button.setText(doing + "...");
        //as the page's user
        this.work = worker.submit(carry(() -> (Object) work.call()));
        timer.start();
    }

    private void tick()
    {
        if (work == null)
        {
            timer.stop();
            return;
        }
        if (work.isDone() == false)
        {
            button.setText(doing + "... " + (System.currentTimeMillis() - started) / 1000 + " s");
            if (ticking != null)
            {
                ticking.run();
            }
            return;
        }
        timer.stop();
        Future<Object> finished = work;
        work = null;
        button.setDisabled(false);
        button.setText(label);
        Object said;
        try
        {
            said = finished.get();
        }
        catch (ExecutionException exception)
        {
            Exception cause = exception.getCause() instanceof Exception ? (Exception) exception.getCause() : exception;
            logOutcome(doing, null, cause);
            failed.accept(cause);
            return;
        }
        catch (Exception exception)
        {
            logOutcome(doing, null, exception);
            failed.accept(exception);
            return;
        }
        logOutcome(doing, said, null);
        done.accept(said);
    }
}
