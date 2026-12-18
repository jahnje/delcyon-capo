package com.delcyon.capo.webapp.widgets;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import com.delcyon.capo.resources.PackageService;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WDialog;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/**
 * Puts a client's package manager's questions (import this repository's key? [y/N]) to the person on the page, as a
 * dialog: the host, what the package manager wrote before it, and the question - Yes and No for a yes/no question, a
 * box to type in for anything else. The work waiting for the answer calls ask (it waits), which shows the
 * dialog - pushed to the page as it's asked - one question at a time. Unanswered for long enough, it's answered no.
 */
public class WPackageQuestions extends WContainerWidget implements PackageService.Questions
{
    /** a little less than the client waits, so the answer gets there first */
    private static final long WAIT_MINUTES = 14;

    private final Function<String, String> label;
    private final ConcurrentLinkedQueue<Pending> waiting = new ConcurrentLinkedQueue<Pending>();
    /** the page it's on: the work asking isn't on the page's thread, so it shows the dialog through the page's update lock */
    private final eu.webtoolkit.jwt.WApplication application = eu.webtoolkit.jwt.WApplication.getInstance();
    private WDialog dialog;

    private class Pending
    {
        final String clientID;
        final String question;
        final String detail;
        final CompletableFuture<String> reply = new CompletableFuture<String>();

        Pending(String clientID, String question, String detail)
        {
            this.clientID = clientID;
            this.question = question;
            this.detail = detail;
        }
    }

    /** label: a client as the page names it (its hostname); null for its id */
    public WPackageQuestions(Function<String, String> label)
    {
        this.label = label;
    }

    @Override
    public String ask(String clientID, String question, String detail) throws Exception
    {
        Pending pending = new Pending(clientID, question, detail);
        waiting.add(pending);
        //shown now, pushed to the browser (the page has updates on)
        eu.webtoolkit.jwt.WApplication.UpdateLock lock = application.getUpdateLock();
        if (lock == null)
        {
            //the page has gone: nobody to ask
            waiting.remove(pending);
            return "n";
        }
        try
        {
            showNext();
            application.triggerUpdate();
        }
        finally
        {
            lock.release();
        }
        try
        {
            return pending.reply.get(WAIT_MINUTES, TimeUnit.MINUTES);
        }
        catch (java.util.concurrent.TimeoutException timeoutException)
        {
            return "n";
        }
        finally
        {
            waiting.remove(pending);
        }
    }

    /** the next question waiting, as a dialog - unless one's showing */
    private void showNext()
    {
        if (dialog != null)
        {
            return;
        }
        Pending pending = waiting.peek();
        if (pending == null || pending.reply.isDone())
        {
            return;
        }
        String host = label == null ? pending.clientID : label.apply(pending.clientID);
        dialog = new WDialog(host + "'s package manager asks");
        dialog.setModal(true);
        dialog.setResizable(true);
        dialog.setWidth(new eu.webtoolkit.jwt.WLength(720));
        if (pending.detail != null && pending.detail.isBlank() == false)
        {
            WText detail = new WText(pending.detail, TextFormat.Plain);
            detail.setInline(false);
            detail.setAttributeValue("style", "font-family: monospace; font-size: 12px; white-space: pre-wrap; max-height: 320px; overflow: auto; background: #f5f5f5; padding: 6px; margin-bottom: 8px;");
            dialog.getContents().addWidget(detail);
        }
        WText question = new WText(pending.question, TextFormat.Plain);
        question.setInline(false);
        question.setAttributeValue("style", "font-weight: bold; font-size: 15px;");
        dialog.getContents().addWidget(question);
        if (pending.question.matches("(?is).*(\\[y/n\\]|\\(y/n\\)|\\[y/n/.*\\]).*"))
        {
            WPushButton yes = new WPushButton("Yes", dialog.getFooter());
            yes.addStyleClass("btn-primary");
            yes.clicked().addListener(this, () -> answer(pending, "y"));
            WPushButton no = new WPushButton("No", dialog.getFooter());
            no.clicked().addListener(this, () -> answer(pending, "n"));
        }
        else
        {
            WLineEdit typed = new WLineEdit();
            typed.setAttributeValue("style", "width: 100%; margin-top: 6px;");
            dialog.getContents().addWidget(typed);
            typed.enterPressed().addListener(this, () -> answer(pending, typed.getText()));
            WPushButton send = new WPushButton("Answer", dialog.getFooter());
            send.addStyleClass("btn-primary");
            send.clicked().addListener(this, () -> answer(pending, typed.getText()));
            WPushButton no = new WPushButton("Answer no", dialog.getFooter());
            no.clicked().addListener(this, () -> answer(pending, "n"));
        }
        WText note = new WText("Unanswered for " + WAIT_MINUTES + " minutes, it's answered no.", TextFormat.Plain);
        note.setInline(false);
        note.setAttributeValue("style", "color: #777; font-size: 12px; margin-top: 8px;");
        dialog.getContents().addWidget(note);
        dialog.show();
    }

    private void answer(Pending pending, String reply)
    {
        pending.reply.complete(reply);
        waiting.remove(pending);
        if (dialog != null)
        {
            dialog.reject();
            dialog.remove();
            dialog = null;
        }
        showNext();
    }
}
