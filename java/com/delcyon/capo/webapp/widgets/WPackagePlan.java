package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.List;
import java.util.function.Consumer;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resources.PackageService;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/**
 * A package change to make on one client - installs, upgrades, downgrades and removals - with Preview and Apply, and
 * then how it's going: the package manager's output as it runs (following the end unless someone's scrolled up), its
 * questions put to whoever's on the page, and Save output. The Packages tab's updates, installs and removals use it,
 * and the Compare tab's Make ... match ....
 */
public class WPackagePlan extends WContainerWidget implements ClientNames
{
    /** told when a change that was shown finishes */
    public interface Finished
    {
        void finished(PackageService.PackagePlan plan, PackageService.PackageJob job);
    }

    private final Consumer<String> failed;
    private final Finished finished;
    private final eu.webtoolkit.jwt.WTimer jobTimer = new eu.webtoolkit.jwt.WTimer();
    /** the package manager's questions, put to whoever's on the page */
    private final WPackageQuestions questions = new WPackageQuestions(null);
    private final WContainerWidget planBox = new WContainerWidget();
    private PackageService.PackagePlan plan;
    private WContainerWidget planButtons;
    private WPushButton applyButton;
    //the job's widgets, made once per job and box so the output keeps its scroll
    private WContainerWidget shownJobBox;
    private PackageService.PackageJob shownJob;
    private WText jobState;
    private WText jobOutput;
    private eu.webtoolkit.jwt.WMemoryResource jobLog;
    private eu.webtoolkit.jwt.WAnchor jobSave;

    /**
     * @param failed what's said when it couldn't start
     * @param finished told when a change shown here is done
     */
    public WPackagePlan(Consumer<String> failed, Finished finished)
    {
        this.failed = failed;
        this.finished = finished;
        addWidget(questions);
        planBox.setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 8px 12px; margin: 6px 0;");
        planBox.setHidden(true);
        addWidget(planBox);
        jobTimer.setInterval(java.time.Duration.ofSeconds(2));
        jobTimer.timeout().addListener(this, this::showJob);
    }

    private PackageService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getPackageService();
    }

    /** where the package manager's questions are put, for asking it things off a plan (updates, a search) */
    public WPackageQuestions getQuestions()
    {
        return questions;
    }

    /** the plan shown, or null */
    public PackageService.PackagePlan getPlan()
    {
        return plan;
    }

    /** nothing shown */
    public void clear()
    {
        jobTimer.stop();
        plan = null;
        planBox.clear();
        planBox.setHidden(true);
    }

    /** a plan, with Preview and Apply (and its target's change, if one of this plan's is running) */
    public void show(PackageService.PackagePlan shown, String heading)
    {
        plan = shown;
        boolean matching = plan.source.equals(plan.target) == false;
        planBox.clear();
        planBox.setHidden(false);
        WText title = new WText(heading, TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-weight: bold;");
        planBox.addWidget(title);
        if (plan.isEmpty())
        {
            planBox.addWidget(line("Nothing to change for what's checked."));
        }
        group(matching ? "Install (at " + plan.source + "'s version)" : "Install", plan.install);
        group(matching ? "Upgrade to " + plan.source + "'s version" : "Update", plan.upgrade);
        group("Downgrade to " + plan.source + "'s version", plan.downgrade);
        group(matching ? "Remove (" + plan.source + " hasn't got them)" : "Remove (and anything that needs them - Preview shows what)", plan.remove);
        for (String alone : plan.leftAlone)
        {
            planBox.addWidget(line("Note: " + alone));
        }
        if (plan.isEmpty() == false)
        {
            WContainerWidget buttons = new WContainerWidget();
            buttons.setMargin(8, Side.Top);
            WPushButton preview = new WPushButton("Preview on " + plan.target);
            preview.setToolTip("Ask " + plan.target + "'s package manager what it would do, changing nothing");
            preview.clicked().addListener(this, () -> run(false));
            WPushButton apply = new WPushButton("Apply on " + plan.target);
            apply.setMargin(6, Side.Left);
            apply.setToolTip("Install, upgrade, downgrade and remove these on " + plan.target + " now (as root)");
            apply.clicked().addListener(this, () -> {
                if (apply.getText().toString().startsWith("Apply"))
                {
                    apply.setText("Really change " + plan.target + "'s packages?");
                    apply.addStyleClass("btn-danger");
                    revertLater(apply, "Apply on " + plan.target);
                    return;
                }
                run(true);
            });
            buttons.addWidget(preview);
            buttons.addWidget(apply);
            planBox.addWidget(buttons);
            planButtons = buttons;
            applyButton = apply;
        }
        else
        {
            planButtons = null;
            applyButton = null;
        }
        WContainerWidget jobBox = new WContainerWidget();
        jobBox.setObjectName("job");
        planBox.addWidget(jobBox);
        showJob();
        //it may be above where the button was pressed: bring it into view
        planBox.doJavaScript(planBox.getJsRef() + ".scrollIntoView({behavior: 'smooth', block: 'start'});");
    }

    /**
     * a change running on a client that this page didn't start - picked up after the server restarted, or started
     * elsewhere: its plan and its progress, followed here (and its questions put here, if nobody else is answering
     * them). False when there's none to follow.
     */
    public boolean follow(String clientID)
    {
        PackageService.PackageJob job = service().getJob(clientID);
        //one picked up after a restart is shown when it's done as well: nobody was watching it finish
        if (job == null || (job.running == false && job.resumed == false) || job.isFor(plan))
        {
            return false;
        }
        if (job.questions == null)
        {
            job.questions = questions;
        }
        show(job.plan, (job.resumed ? "Picked up after the server restarted: " : "Running now: ") + (job.preview ? "a preview" : "a package change") + " on " + nameOf(clientID) + (job.running ? "" : " (finished)"));
        if (planButtons != null)
        {
            planButtons.setHidden(true);
        }
        jobTimer.start();
        return true;
    }

    private void group(String title, List<String> names)
    {
        if (names.isEmpty())
        {
            return;
        }
        planBox.addWidget(line(title + " - " + names.size() + ":"));
        WText list = new WText(String.join("  ", names), TextFormat.Plain);
        list.setInline(false);
        list.setAttributeValue("style", "font-family: monospace; font-size: 12px; margin: 2px 0 6px 12px; max-height: 120px; overflow: auto; word-break: break-all;");
        planBox.addWidget(list);
    }

    private WText line(String text)
    {
        WText line = new WText(text, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", "margin: 2px 0;");
        return line;
    }

    /** a button asking "Really ...?" goes back to what it said if it isn't pressed again in a few seconds */
    private void revertLater(WPushButton button, String text)
    {
        eu.webtoolkit.jwt.WTimer timer = new eu.webtoolkit.jwt.WTimer();
        timer.setSingleShot(true);
        timer.setInterval(java.time.Duration.ofSeconds(8));
        timer.timeout().addListener(this, () -> {
            if (button.getText().toString().startsWith("Really"))
            {
                button.setText(text);
                button.removeStyleClass("btn-danger");
            }
        });
        timer.start();
    }

    private void run(boolean forReal)
    {
        try
        {
            service().apply(plan, forReal == false).questions = questions;
            //running: its progress takes the buttons' place
            if (planButtons != null)
            {
                planButtons.setHidden(true);
                applyButton.setText("Apply on " + plan.target);
                applyButton.removeStyleClass("btn-danger");
            }
            jobTimer.start();
            showJob();
        }
        catch (Exception exception)
        {
            if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false && exception instanceof SecurityException == false)
            {
                CapoApplication.logger.log(java.util.logging.Level.WARNING, "Couldn't start a package change on " + plan.target, exception);
            }
            failed.accept("Couldn't start it: " + exception.getMessage());
        }
    }

    /** how the plan's target's change is going: its output, kept up to date while it runs */
    private void showJob()
    {
        if (plan == null)
        {
            jobTimer.stop();
            return;
        }
        WContainerWidget jobBox = (WContainerWidget) planBox.find("job");
        if (jobBox == null)
        {
            return;
        }
        PackageService.PackageJob job = service().getJob(plan.target);
        if (job == null || job.isFor(plan) == false)
        {
            jobBox.clear();
            jobTimer.stop();
            return;
        }
        if (jobBox != shownJobBox || job != shownJob)
        {
            jobBox.clear();
            shownJobBox = jobBox;
            shownJob = job;
            jobState = new WText("", TextFormat.Plain);
            jobState.setInline(false);
            jobBox.addWidget(jobState);
            jobOutput = new WText("", TextFormat.Plain);
            jobOutput.setInline(false);
            jobOutput.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; max-height: 420px; border: 1px solid #ddd; background: #fff; padding: 6px; margin-top: 4px;");
            jobOutput.setHidden(true);
            jobBox.addWidget(jobOutput);
            //follows the end unless someone's scrolled up to read
            jobOutput.doJavaScript("var e = " + jobOutput.getJsRef() + "; e.onscroll = function() { e.dataset.follow = (e.scrollHeight - e.scrollTop - e.clientHeight < 40) ? 'yes' : 'no'; };");
            jobLog = new eu.webtoolkit.jwt.WMemoryResource("text/plain; charset=UTF-8");
            jobLog.suggestFileName(plan.target + "-packages-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date(job.started)) + (job.preview ? "-preview" : "") + ".log");
            jobSave = new eu.webtoolkit.jwt.WAnchor(new eu.webtoolkit.jwt.WLink(jobLog), "Save output");
            jobSave.addStyleClass("btn btn-default");
            jobSave.setToolTip("Download what the package manager wrote, as a text file");
            jobSave.setAttributeValue("style", "margin-top: 6px;");
            jobSave.setHidden(true);
            jobBox.addWidget(jobSave);
        }
        jobState.setText(job.running ? (job.preview ? "Asking " : "Changing packages on ") + plan.target + " - " + (System.currentTimeMillis() - job.started) / 1000 + " s" : job.summary);
        jobState.setAttributeValue("style", "font-weight: bold; margin-top: 8px;" + (job.running ? "" : job.failed ? " color: #a94442;" : " color: #3c763d;"));
        if (job.output.isEmpty() == false)
        {
            if (job.output.equals(jobOutput.getText().toString()) == false)
            {
                jobOutput.setText(job.output);
                jobOutput.doJavaScript("var e = " + jobOutput.getJsRef() + "; if (e.dataset.follow !== 'no') { e.scrollTop = e.scrollHeight; }");
            }
            jobOutput.setHidden(false);
            //what it wrote, as a file - so far, while it's running
            String started = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date(job.started));
            jobLog.setData(((job.preview ? "Preview" : "Package change") + " on " + plan.target + ", started " + started + "\n" + (job.running ? "(still running when saved)" : job.summary) + "\n\n" + job.output).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            jobSave.setHidden(false);
        }
        if (job.running == false)
        {
            jobTimer.stop();
            //a real change that's done leaves nothing to apply; after a preview, or a failure, they're back to go on or try again
            if (planButtons != null)
            {
                planButtons.setHidden(job.changed);
            }
            finished.finished(plan, job);
        }
    }
}
