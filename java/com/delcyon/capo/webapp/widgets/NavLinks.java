package com.delcyon.capo.webapp.widgets;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WText;

/**
 * Going somewhere is a link, never a button - buttons are for actions. A link here looks like one (.capo-link) and
 * goes where it says when clicked.
 */
public interface NavLinks
{
    /** a link that goes somewhere on the page */
    default WText navLink(String label, String tip, Runnable go)
    {
        WText link = new WText(label, TextFormat.Plain);
        link.addStyleClass("capo-link");
        if (tip != null)
        {
            link.setToolTip(tip);
        }
        link.clicked().addListener(link, go::run);
        return link;
    }
}
