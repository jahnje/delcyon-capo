package com.delcyon.capo.webapp.widgets;

import com.delcyon.capo.security.SecurityService;
import com.delcyon.capo.webapp.servlets.CapoWebApplication;

import eu.webtoolkit.jwt.EchoMode;
import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WDialog;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/** The logged in user changes their own password: the one they have now, and the new one twice */
public class WChangePassword extends WDialog
{
    private final WLineEdit current = field("Your password now", "current-password");
    private final WLineEdit password = field("New password (at least " + SecurityService.MINIMUM_PASSWORD_LENGTH + " characters)", "new-password");
    private final WLineEdit again = field("The new password again", "new-password");
    private final WText message = new WText("", TextFormat.Plain);

    public WChangePassword(String userName)
    {
        super("Change " + userName + "'s password");
        setClosable(true);
        rejectWhenEscapePressed();
        for (WLineEdit field : new WLineEdit[] { current, password, again })
        {
            getContents().addWidget(field);
        }
        message.setInline(false);
        message.setAttributeValue("style", "color: #a94442;");
        getContents().addWidget(message);
        WText note = new WText("Other browsers you're kept logged in on are logged out.", TextFormat.Plain);
        note.setInline(false);
        note.setAttributeValue("style", "color: #777; font-size: 12px;");
        getContents().addWidget(note);
        WPushButton change = new WPushButton("Change it");
        change.addStyleClass("btn-primary");
        change.clicked().addListener(this, this::change);
        getFooter().addWidget(change);
        WPushButton cancel = new WPushButton("Cancel");
        cancel.clicked().addListener(this, () -> reject());
        getFooter().addWidget(cancel);
        finished().addListener(this, result -> removeFromParent());
    }

    private WLineEdit field(String placeholder, String autocomplete)
    {
        WLineEdit field = new WLineEdit();
        field.setPlaceholderText(placeholder);
        field.setEchoMode(EchoMode.Password);
        field.setAttributeValue("autocomplete", autocomplete);
        field.setInline(false);
        field.setWidth(new WLength(320));
        field.setMargin(8, Side.Bottom);
        return field;
    }

    private void change()
    {
        if (password.getText().equals(again.getText()) == false)
        {
            message.setText("The new password and the one again aren't the same");
            return;
        }
        try
        {
            ((CapoWebApplication) WApplication.getInstance()).changePassword(current.getText(), password.getText());
            accept();
        }
        catch (Exception exception)
        {
            message.setText(exception.getMessage());
        }
    }
}
