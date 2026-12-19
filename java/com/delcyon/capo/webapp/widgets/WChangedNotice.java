package com.delcyon.capo.webapp.widgets;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/**
 * A small notice in the top corner when something being worked on changed on the server and reloading it now would lose
 * that work (an unsaved edit, ticked rows): what changed, Reload, and a cross to dismiss it. It moves nothing on the
 * page. One per page; a newer notice replaces the one showing.
 */
public class WChangedNotice extends WContainerWidget
{
    private final WText text = new WText("", TextFormat.Plain);
    private final WPushButton reload = new WPushButton("Reload");
    private Runnable reloading;

    public WChangedNotice()
    {
        setAttributeValue("style", "position: fixed; top: 48px; right: 16px; z-index: 2000; background: #fff8e1; border: 1px solid #f0c36d; border-radius: 4px; padding: 6px 10px; box-shadow: 0 2px 6px rgba(0,0,0,0.15); font-size: 13px;");
        text.setMargin(8, eu.webtoolkit.jwt.Side.Right);
        addWidget(text);
        reload.addStyleClass("btn-xs");
        reload.clicked().addListener(this, () -> {
            setHidden(true);
            if (reloading != null)
            {
                reloading.run();
            }
        });
        addWidget(reload);
        WText close = new WText("\u2715", TextFormat.Plain);
        close.setAttributeValue("style", "cursor: pointer; margin-left: 10px; color: #777;");
        close.setToolTip("Dismiss: keep what's showing");
        close.clicked().addListener(this, () -> setHidden(true));
        addWidget(close);
        setHidden(true);
        WApplication.getInstance().addGlobalWidget(this);
    }

    /** shows what changed, with Reload doing reload */
    public void show(String what, Runnable reload)
    {
        text.setText(what);
        reloading = reload;
        setHidden(false);
    }

    /** takes it away (what it was about has been reloaded, or moved away from) */
    public void dismiss()
    {
        setHidden(true);
        reloading = null;
    }
}
