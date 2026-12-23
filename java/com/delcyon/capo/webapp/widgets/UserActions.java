package com.delcyon.capo.webapp.widgets;

import com.delcyon.capo.webapp.servlets.CapoWebApplication;

/** what someone did on the page, logged with who and where (the server's log: "Web action: ...") */
public interface UserActions
{
    default void logAction(String what)
    {
        if (eu.webtoolkit.jwt.WApplication.getInstance() instanceof CapoWebApplication application)
        {
            application.logAction(what);
        }
    }

    /** how something someone did ended: what it said, or why it didn't */
    default void logOutcome(String doing, Object said, Exception failure)
    {
        if (failure != null)
        {
            logAction((doing.isEmpty() ? "" : doing + " - ") + (failure instanceof SecurityException ? "refused: " : "failed: ") + failure.getMessage());
        }
        else
        {
            logAction((doing.isEmpty() ? "" : doing + " - ") + "done" + (said instanceof String text && text.isBlank() == false ? ": " + text : ""));
        }
    }
}
