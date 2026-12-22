package com.delcyon.capo.webapp.widgets;

import java.util.function.BiConsumer;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.security.SecurityService;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.EchoMode;
import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/**
 * The page shown until someone logs in: a name, a password, and "keep me logged in" (a cookie, until they log out).
 * loggedIn is told the user's name and whether to keep them logged in.
 */
public class WLogin extends WContainerWidget
{
    private final WLineEdit name = new WLineEdit();
    private final WLineEdit password = new WLineEdit();
    private final WCheckBox keep = new WCheckBox("Keep me logged in");
    private final WText message = new WText("", TextFormat.Plain);
    private final BiConsumer<String, Boolean> loggedIn;

    public WLogin(BiConsumer<String, Boolean> loggedIn)
    {
        this.loggedIn = loggedIn;
        setAttributeValue("style", "max-width: 360px; margin: 80px auto; padding: 24px 28px; border: 1px solid #ddd; border-radius: 6px; background: #fafbfc;");
        WText title = new WText("Capo", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 26px; margin-bottom: 14px;");
        addWidget(title);
        name.setPlaceholderText("User");
        name.setAttributeValue("autocomplete", "username");
        password.setPlaceholderText("Password");
        password.setEchoMode(EchoMode.Password);
        password.setAttributeValue("autocomplete", "current-password");
        for (WLineEdit field : new WLineEdit[] { name, password })
        {
            field.setInline(false);
            field.setWidth(new WLength(100, eu.webtoolkit.jwt.LengthUnit.Percentage));
            field.setMargin(10, Side.Bottom);
            field.enterPressed().addListener(this, this::login);
            addWidget(field);
        }
        keep.setChecked(true);
        keep.setInline(false);
        keep.setToolTip("Stays logged in in this browser (through server restarts) until you log out");
        addWidget(keep);
        WPushButton button = new WPushButton("Log in");
        button.addStyleClass("btn-primary");
        button.setMargin(12, Side.Top);
        button.clicked().addListener(this, this::login);
        addWidget(button);
        message.setInline(false);
        message.setMargin(10, Side.Top);
        message.setAttributeValue("style", "color: #a94442;");
        addWidget(message);
        name.setFocus();
    }

    private void login()
    {
        try
        {
            SecurityService securityService = ((CapoServer) CapoApplication.getApplication()).getSecurityService();
            SecurityService.User user = securityService.login(name.getText(), password.getText(), WApplication.getInstance().getEnvironment().getClientAddress());
            password.setText("");
            if (user == null)
            {
                message.setText("Wrong user or password");
                return;
            }
            loggedIn.accept(user.name, keep.isChecked());
        }
        catch (SecurityException tooMany)
        {
            message.setText(tooMany.getMessage());
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(java.util.logging.Level.WARNING, "Couldn't log in", exception);
            message.setText("Couldn't log in: " + exception.getMessage());
        }
    }
}
