package com.delcyon.capo.webapp.widgets;

import eu.webtoolkit.jwt.WPushButton;

/** buttons that change things ask first: pressed once, the button asks "Really ...?" for a few seconds */
public interface PressTwice
{
    /** true on the second press; the first turns the button's text into really, back after 8 seconds */
    default boolean confirmed(WPushButton button, String really)
    {
        if (button.getText().toString().startsWith("Really"))
        {
            button.removeStyleClass("btn-danger");
            return true;
        }
        String was = button.getText().toString();
        button.setText(really);
        button.addStyleClass("btn-danger");
        eu.webtoolkit.jwt.WTimer timer = new eu.webtoolkit.jwt.WTimer();
        timer.setSingleShot(true);
        timer.setInterval(java.time.Duration.ofSeconds(8));
        timer.timeout().addListener(button, () -> {
            if (button.getText().toString().startsWith("Really"))
            {
                button.setText(was);
                button.removeStyleClass("btn-danger");
            }
        });
        timer.start();
        return false;
    }
}
