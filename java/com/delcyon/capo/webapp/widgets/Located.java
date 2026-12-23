package com.delcyon.capo.webapp.widgets;

import com.delcyon.capo.webapp.servlets.CapoWebApplication;

/**
 * A page that says in the address where it is and what it shows (?tab=Compare&view=...&item=/etc/x&with=...), so the
 * address can be copied, reported and opened again. Saying one level clears those below it (a new view has no item yet).
 */
public interface Located
{
    /** says this level (tab, view, item, with) of where the page is; null or "" clears it */
    default void located(String key, String value)
    {
        if (eu.webtoolkit.jwt.WApplication.getInstance() instanceof CapoWebApplication application && showing())
        {
            application.setLocation(key, value);
        }
    }

    /** whether this is on the page and showing: one on a tab that isn't current, or not put anywhere yet, says nothing */
    default boolean showing()
    {
        if (this instanceof eu.webtoolkit.jwt.WWidget widget)
        {
            eu.webtoolkit.jwt.WWidget top = widget;
            while (top.getParent() != null)
            {
                if (top.isHidden())
                {
                    return false;
                }
                top = top.getParent();
            }
            return top == eu.webtoolkit.jwt.WApplication.getInstance().getRoot() || top == eu.webtoolkit.jwt.WApplication.getInstance().getDomRoot();
        }
        return true;
    }

    /** what the address opened with asked for at this level, for this tab - once; null when it didn't */
    default String requested(String tab, String key)
    {
        if (eu.webtoolkit.jwt.WApplication.getInstance() instanceof CapoWebApplication application)
        {
            return application.takeRequested(tab, key);
        }
        return null;
    }

    /** says again where it is below the tab (its view, its item): the tab was just said, which cleared them */
    default void reportLocation()
    {
    }
}
