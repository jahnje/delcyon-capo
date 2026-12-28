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

    /** a link with one of the theme's standard icons before its words (icon: Bootstrap's name, "resize-full") */
    default WText navLink(String icon, String label, String tip, Runnable go)
    {
        WText link = navLink(label, tip, go);
        link.setTextFormat(TextFormat.XHTML);
        link.setText("<i class=\"icon-" + icon + "\" style=\"vertical-align: text-top; margin-right: 3px;\"></i>" + eu.webtoolkit.jwt.Utils.htmlEncode(label));
        return link;
    }

    /** just one of the theme's standard icons, looking like a small button; what it does is its tooltip */
    default WText iconLink(String icon, String tip, Runnable go)
    {
        WText link = new WText("<i class=\"icon-" + icon + "\"></i>", TextFormat.XHTML);
        link.addStyleClass("btn btn-mini");
        link.setToolTip(tip);
        link.clicked().addListener(link, go::run);
        return link;
    }

    /** a box's close: the same icon everywhere, at the right of the box's title bar (added first, so it floats there) */
    default WText closeLink(String tip, Runnable go)
    {
        WText link = iconLink("remove", tip, go);
        link.setAttributeValue("style", "float: right;");
        return link;
    }
}
