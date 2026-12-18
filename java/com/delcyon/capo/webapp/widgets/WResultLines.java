package com.delcyon.capo.webapp.widgets;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WText;

/**
 * What an action did on each host, one short line each: a green check or a red cross, the host and what it did. The
 * whole story (where the old copy went, the error) is the line's tooltip, so it's there without being read.
 */
public class WResultLines extends WContainerWidget
{
    public WResultLines()
    {
        setMargin(6, eu.webtoolkit.jwt.Side.Top);
    }

    /** e.g. add(true, "GPU", "/etc/hosts", "Wrote /etc/hosts on capo.client.5 (...)") */
    public void add(boolean worked, String host, String what, String detail)
    {
        WText line = new WText((worked ? "\u2714 " : "\u2718 ") + host + (what == null || what.isEmpty() ? "" : "  " + what), TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", "font-weight: bold; color: " + (worked ? "#3c763d" : "#a94442") + ";");
        if (detail != null && detail.isEmpty() == false)
        {
            line.setToolTip(detail);
        }
        addWidget(line);
    }

    public void clearLines()
    {
        clear();
    }
}
