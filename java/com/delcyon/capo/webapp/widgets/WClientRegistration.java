package com.delcyon.capo.webapp.widgets;

import java.security.SecureRandom;
import java.util.function.Consumer;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.Configuration.PREFERENCE;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/**
 * The one-time password a new client registers with (CLIENT_VERIFICATION_PASSWORD): shown, and set here - saved, and
 * used from then on, over one given on the server's command line, until the server restarts. Empty: each
 * registration gets a random one, written to the server's log.
 */
public class WClientRegistration extends WContainerWidget
{
    private final WLineEdit password = new WLineEdit();
    private final WText state = new WText("", TextFormat.Plain);
    private final Consumer<String> changed;

    /** changed: told the password whenever it's saved (and once now) */
    public WClientRegistration(Consumer<String> changed)
    {
        this.changed = changed == null ? value -> {} : changed;
        setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 8px 12px; margin: 8px 0; max-width: 900px;");
        WText title = new WText("One-time password for new clients", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-weight: bold;");
        addWidget(title);
        WContainerWidget row = new WContainerWidget();
        row.setMargin(4, Side.Top);
        password.setWidth(new eu.webtoolkit.jwt.WLength(320));
        password.setAttributeValue("style", "font-family: monospace;");
        password.setPlaceholderText("empty: a random one for each registration (in the server's log)");
        password.enterPressed().addListener(this, this::save);
        row.addWidget(password);
        WPushButton save = new WPushButton("Save");
        save.addStyleClass("btn-primary");
        save.setMargin(6, Side.Left);
        save.clicked().addListener(this, this::save);
        row.addWidget(save);
        WPushButton generate = new WPushButton("Make a new one");
        generate.setMargin(6, Side.Left);
        generate.setToolTip("A random password, saved - the old one stops working for new registrations");
        generate.clicked().addListener(this, () -> {
            password.setText(randomPassword());
            save();
        });
        row.addWidget(generate);
        addWidget(row);
        state.setInline(false);
        state.setMargin(4, Side.Top);
        addWidget(state);
        WText note = new WText("A machine uses it once, to register; a client that's registered doesn't need it again. Anyone who has it can register a machine, so change it when it's been shared more widely than it should.", TextFormat.Plain);
        note.setInline(false);
        note.setAttributeValue("style", "margin-top: 4px; color: #6c757d; font-size: 12px;");
        addWidget(note);
        showPassword();
    }

    private void showPassword()
    {
        String value = CapoApplication.getConfiguration().getValue(PREFERENCE.CLIENT_VERIFICATION_PASSWORD);
        password.setText(value);
        String source = CapoApplication.getConfiguration().getSource(PREFERENCE.CLIENT_VERIFICATION_PASSWORD);
        state.setText(value.isEmpty() ? "None set: each registration gets a random one, written to the server's log." : "In use" + (source.equals("command line") ? " (from the server's command line - saving one here takes over until the server restarts, when the command line's applies again)" : source.equals("set here") ? " (set here)" : "") + ".");
        state.setAttributeValue("style", "margin-top: 4px; color: #31708f;");
        changed.accept(value);
    }

    private void save()
    {
        String value = password.getText().trim();
        if (value.matches("[\\x21-\\x7e]*") == false)
        {
            state.setText("Letters, digits and punctuation only - no spaces.");
            state.setAttributeValue("style", "margin-top: 4px; color: #a94442; font-weight: bold;");
            return;
        }
        CapoApplication.getConfiguration().setValue(PREFERENCE.CLIENT_VERIFICATION_PASSWORD, value);
        CapoApplication.logger.log(Level.INFO, "The one-time password for new clients was " + (value.isEmpty() ? "cleared" : "changed") + " from the web pages");
        showPassword();
        state.setText("Saved. " + state.getText());
        state.setAttributeValue("style", "margin-top: 4px; color: #3c763d; font-weight: bold;");
    }

    private String randomPassword()
    {
        String characters = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
        SecureRandom random = new SecureRandom();
        StringBuilder generated = new StringBuilder();
        for (int index = 0; index < 16; index++)
        {
            generated.append(characters.charAt(random.nextInt(characters.length())));
        }
        return generated.toString();
    }
}
