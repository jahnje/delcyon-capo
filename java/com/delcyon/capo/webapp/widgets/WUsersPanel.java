package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.security.SecurityService;
import com.delcyon.capo.security.SecurityService.Role;
import com.delcyon.capo.security.SecurityService.User;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.webapp.servlets.CapoWebApplication;

import eu.webtoolkit.jwt.EchoMode;
import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * Admin > Users: who may log in, and their roles. Add a user; pick one to change their name, roles or password, log
 * them out of the browsers they're kept logged in on, disable or remove them. The last admin can't lose the admin role.
 * An API user (for agents and MCPs) is a user like any other - the same roles, the same checks - with tokens in place
 * of a password: it can't log in to the page, and /api is what it uses.
 */
public class WUsersPanel extends WContainerWidget implements HeadedTables
{
    private final String self;
    private final WText message = new WText("", TextFormat.Plain);
    private final WText firstPassword = new WText("", TextFormat.UnsafeXHTML);
    private final WTable table = new WTable();
    private final WContainerWidget editor = new WContainerWidget();
    private final WLineEdit newName = new WLineEdit();
    private final WLineEdit newFullName = new WLineEdit();
    private final WLineEdit newPassword = new WLineEdit();
    private final WCheckBox newApi = new WCheckBox("API user (tokens, no password)");
    /** a token just made: shown this once */
    private String madeToken;
    private String madeTokenFor;
    private final WContainerWidget newRoles = new WContainerWidget();
    private final Map<String, WCheckBox> newRoleBoxes = new LinkedHashMap<String, WCheckBox>();
    private String selected;
    private boolean reallyRemove;

    public WUsersPanel(String self)
    {
        this.self = self;
        setMargin(14);
        //a page of its own under the menu: it scrolls, rather than running off the bottom
        setOverflow(eu.webtoolkit.jwt.Overflow.Auto);
        addWidget(heading("Users"));
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-bottom: 8px;");
        addWidget(message);
        firstPassword.setInline(false);
        addWidget(firstPassword);
        table.addStyleClass("table table-condensed table-striped");
        table.setHeaderCount(1);
        table.setAttributeValue("style", "max-width: 1100px;");
        addWidget(table);
        editor.setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 10px 14px; margin: 10px 0; max-width: 1100px;");
        addWidget(editor);

        addWidget(heading("Add a user"));
        WContainerWidget add = new WContainerWidget();
        add.setAttributeValue("style", "display: flex; gap: 8px; align-items: center; flex-wrap: wrap;");
        newName.setPlaceholderText("user name");
        newFullName.setPlaceholderText("their name");
        newPassword.setPlaceholderText("password (" + SecurityService.MINIMUM_PASSWORD_LENGTH + "+ characters)");
        newPassword.setEchoMode(EchoMode.Password);
        newPassword.setAttributeValue("autocomplete", "new-password");
        for (WLineEdit field : new WLineEdit[] { newName, newFullName, newPassword })
        {
            field.setWidth(new WLength(220));
            add.addWidget(field);
        }
        newApi.setToolTip("For an agent or MCP: it uses /api with its tokens, under its roles, and can't log in to the page");
        newApi.checked().addListener(this, () -> newPassword.setHidden(true));
        newApi.unChecked().addListener(this, () -> newPassword.setHidden(false));
        add.addWidget(newApi);
        addWidget(add);
        newRoles.setMargin(6, Side.Top);
        addWidget(newRoles);
        WPushButton addButton = new WPushButton("Add the user");
        addButton.addStyleClass("btn-primary");
        addButton.setMargin(6, Side.Top);
        addButton.clicked().addListener(this, this::addUser);
        addWidget(addButton);
        redraw();
    }

    private WText heading(String text)
    {
        WText heading = new WText(text, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; font-size: 120%; margin: 12px 0 6px 0;");
        return heading;
    }

    private SecurityService security() throws Exception
    {
        return ((CapoServer) CapoApplication.getApplication()).getSecurityService();
    }

    private String actor()
    {
        return ((CapoWebApplication) WApplication.getInstance()).actor("web");
    }

    private void redraw()
    {
        try
        {
            SecurityService security = security();
            java.io.File first = ((CapoServer) CapoApplication.getApplication()).getAdminPasswordFile();
            firstPassword.setText(first.exists() ? "<div style='color: #8a6d3b; background: #fcf8e3; border: 1px solid #faebcc; padding: 6px 10px; margin-bottom: 8px;'>The admin user's first password is still in " + escape(first.getPath()) + ": change it (it's gone from there when you do).</div>" : "");
            table.clear();
            String[] titles = { "User", "Name", "Roles", "Logs in with", "Last login", "Kept logged in", "" };
            for (int column = 0; column < titles.length; column++)
            {
                table.getElementAt(0, column).addWidget(new WText(titles[column], TextFormat.Plain));
            }
            int row = 1;
            for (User user : security.listUsers())
            {
                WText name = new WText(user.name, TextFormat.Plain);
                name.setAttributeValue("style", "cursor: pointer; color: #337ab7; text-decoration: underline;" + (user.name.equals(selected) ? " font-weight: bold;" : ""));
                name.clicked().addListener(this, () -> select(user.name));
                table.getElementAt(row, 0).addWidget(name);
                table.getElementAt(row, 1).addWidget(new WText(user.fullName, TextFormat.Plain));
                table.getElementAt(row, 2).addWidget(new WText(String.join(", ", user.roles), TextFormat.Plain));
                table.getElementAt(row, 3).addWidget(new WText(user.api ? "API token" + (user.tokens.size() == 1 ? "" : "s") + " (" + user.tokens.size() + ")" : "password", TextFormat.Plain));
                table.getElementAt(row, 4).addWidget(new WText(user.lastLogin == 0 ? "never" : when(user.lastLogin), TextFormat.Plain));
                table.getElementAt(row, 5).addWidget(new WText(user.remembered.isEmpty() ? "" : user.remembered.size() + (user.remembered.size() == 1 ? " browser" : " browsers"), TextFormat.Plain));
                table.getElementAt(row, 6).addWidget(new WText(user.disabled ? "disabled" : user.name.equals(self) ? "you" : "", TextFormat.Plain));
                if (user.name.equals(selected))
                {
                    table.getRowAt(row).setStyleClass("info");
                }
                row++;
            }
            roleBoxes(newRoles, newRoleBoxes, Set.of());
            showEditor();
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load the users", exception);
            message.setText("Couldn't load the users: " + exception.getMessage());
        }
    }

    /** a checkbox for each role, each with its description as a tooltip */
    private void roleBoxes(WContainerWidget into, Map<String, WCheckBox> boxes, Set<String> checked) throws Exception
    {
        into.clear();
        boxes.clear();
        WText label = new WText("Roles: ", TextFormat.Plain);
        into.addWidget(label);
        for (Role role : security().listRoles())
        {
            WCheckBox box = new WCheckBox(role.name);
            box.setChecked(checked.contains(role.name));
            box.setToolTip(role.description + (role.isAdmin() || role.hasServers() || role.grantsOnServers() == false ? "" : " - it names no servers yet, so it doesn't do anything there"));
            box.setMargin(12, Side.Right);
            into.addWidget(box);
            boxes.put(role.name, box);
        }
    }

    private Set<String> checked(Map<String, WCheckBox> boxes)
    {
        Set<String> names = new LinkedHashSet<String>();
        boxes.forEach((name, box) -> {
            if (box.isChecked())
            {
                names.add(name);
            }
        });
        return names;
    }

    private void select(String name)
    {
        selected = name;
        reallyRemove = false;
        redraw();
    }

    private void showEditor() throws Exception
    {
        editor.clear();
        User user = selected == null ? null : security().getUser(selected);
        editor.setHidden(user == null);
        if (user == null)
        {
            return;
        }
        WText title = new WText(user.name + (user.api ? " - API user" : "") + (user.disabled ? " (disabled)" : ""), TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-weight: bold; margin-bottom: 6px;");
        editor.addWidget(title);

        WContainerWidget nameRow = row();
        WLineEdit fullName = new WLineEdit(user.fullName);
        fullName.setWidth(new WLength(260));
        nameRow.addWidget(new WText("Name ", TextFormat.Plain));
        nameRow.addWidget(fullName);
        WPushButton saveName = new WPushButton("Save");
        saveName.clicked().addListener(this, () -> act("Saved " + user.name + "'s name", () -> security().setFullName(user.name, fullName.getText())));
        nameRow.addWidget(saveName);
        editor.addWidget(nameRow);

        WContainerWidget roles = new WContainerWidget();
        Map<String, WCheckBox> boxes = new LinkedHashMap<String, WCheckBox>();
        roleBoxes(roles, boxes, user.roles);
        WPushButton saveRoles = new WPushButton("Save roles");
        saveRoles.setMargin(6, Side.Left);
        saveRoles.clicked().addListener(this, () -> act("Saved " + user.name + "'s roles", () -> security().setRoles(user.name, checked(boxes))));
        roles.addWidget(saveRoles);
        roles.setMargin(8, Side.Top);
        editor.addWidget(roles);

        if (user.api)
        {
            showTokens(user);
        }
        WContainerWidget passwordRow = row();
        passwordRow.setHidden(user.api);
        WLineEdit password = new WLineEdit();
        password.setEchoMode(EchoMode.Password);
        password.setAttributeValue("autocomplete", "new-password");
        password.setPlaceholderText("new password (" + SecurityService.MINIMUM_PASSWORD_LENGTH + "+ characters)");
        password.setWidth(new WLength(260));
        passwordRow.addWidget(password);
        WPushButton setPassword = new WPushButton("Set the password");
        setPassword.setToolTip("Logs them out of the browsers they're kept logged in on");
        setPassword.clicked().addListener(this, () -> act("Set " + user.name + "'s password", () -> security().setPassword(user.name, password.getText(), ((CapoServer) CapoApplication.getApplication()).getAdminPasswordFile())));
        passwordRow.addWidget(setPassword);
        editor.addWidget(passwordRow);

        WContainerWidget actions = row();
        if (user.remembered.isEmpty() == false)
        {
            WPushButton forget = new WPushButton("Log out of " + user.remembered.size() + (user.remembered.size() == 1 ? " browser" : " browsers"));
            forget.setToolTip("The browsers kept logged in as " + user.name + " have to log in again (pages open now stay open until they're reloaded)");
            forget.clicked().addListener(this, () -> act("Logged " + user.name + " out of the browsers they were kept logged in on", () -> security().forgetAll(user.name)));
            actions.addWidget(forget);
        }
        WPushButton disable = new WPushButton(user.disabled ? "Enable" : "Disable");
        disable.clicked().addListener(this, () -> act((user.disabled ? "Enabled " : "Disabled ") + user.name, () -> security().setDisabled(user.name, user.disabled == false)));
        actions.addWidget(disable);
        WPushButton remove = new WPushButton(reallyRemove ? "Really remove " + user.name + "?" : "Remove");
        if (reallyRemove)
        {
            remove.addStyleClass("btn-danger");
        }
        remove.clicked().addListener(this, () -> {
            if (reallyRemove == false)
            {
                reallyRemove = true;
                redraw();
                return;
            }
            String name = user.name;
            selected = null;
            act("Removed " + name, () -> security().removeUser(name));
        });
        actions.addWidget(remove);
        editor.addWidget(actions);
    }

    /** an API user's tokens: each by its id and what it's for, when it was last used and from where; a new one is shown once */
    private void showTokens(User user)
    {
        WText heading = new WText("Tokens", TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 10px;");
        editor.addWidget(heading);
        String host = WApplication.getInstance().getEnvironment().getHostName();
        WText about = new WText("Each call it makes acts as " + escape(user.name) + ", under its roles: <code>curl -H 'Authorization: Bearer capo_...' https://" + escape(host) + "/api</code> lists what it can call.", TextFormat.UnsafeXHTML);
        about.setInline(false);
        about.setAttributeValue("style", "color: #666; font-size: 12px;");
        editor.addWidget(about);
        if (madeToken != null && user.name.equals(madeTokenFor))
        {
            WText made = new WText("<div style='background: #dff0d8; border: 1px solid #d6e9c6; padding: 8px 10px; margin: 6px 0;'>The new token - copy it now, it isn't shown again (only its hash is kept):<br><code style='user-select: all; font-size: 13px;'>" + escape(madeToken) + "</code></div>", TextFormat.UnsafeXHTML);
            made.setInline(false);
            editor.addWidget(made);
            //shown once: gone when the page is drawn again
            madeToken = null;
        }
        WTable tokens = headed();
        tokens.addStyleClass("table table-condensed");
        tokens.setAttributeValue("style", "max-width: 900px; margin: 4px 0;");
        String[] titles = { "Token", "For", "Made", "Last used", "From", "" };
        for (int column = 0; column < titles.length; column++)
        {
            tokens.getElementAt(0, column).addWidget(new WText(titles[column], TextFormat.Plain));
        }
        int row = 1;
        for (SecurityService.Token token : user.tokens)
        {
            tokens.getElementAt(row, 0).addWidget(new WText(SecurityService.TOKEN_PREFIX + token.id + "_...", TextFormat.Plain));
            tokens.getElementAt(row, 1).addWidget(new WText(token.label, TextFormat.Plain));
            tokens.getElementAt(row, 2).addWidget(new WText(when(token.created), TextFormat.Plain));
            tokens.getElementAt(row, 3).addWidget(new WText(token.lastUsed == 0 ? "never" : when(token.lastUsed), TextFormat.Plain));
            tokens.getElementAt(row, 4).addWidget(new WText(token.from, TextFormat.Plain));
            WPushButton revoke = new WPushButton("Revoke");
            revoke.setToolTip("It stops working now");
            revoke.clicked().addListener(this, () -> act("Revoked " + user.name + "'s token " + token.id, () -> security().revokeToken(user.name, token.id)));
            tokens.getElementAt(row, 5).addWidget(revoke);
            row++;
        }
        if (user.tokens.isEmpty())
        {
            tokens.getElementAt(1, 0).addWidget(new WText("none yet", TextFormat.Plain));
        }
        editor.addWidget(tokens);
        WContainerWidget newRow = row();
        WLineEdit label = new WLineEdit();
        label.setPlaceholderText("what it's for (the MCP, the machine...)");
        label.setWidth(new WLength(300));
        newRow.addWidget(label);
        WPushButton make = new WPushButton("Make a token");
        make.clicked().addListener(this, () -> act("Made a token for " + user.name, () -> {
            madeToken = security().createToken(user.name, label.getText());
            madeTokenFor = user.name;
        }));
        newRow.addWidget(make);
        editor.addWidget(newRow);
    }

    private WContainerWidget row()
    {
        WContainerWidget row = new WContainerWidget();
        row.setAttributeValue("style", "display: flex; gap: 8px; align-items: center; margin-top: 8px;");
        return row;
    }

    private interface Action
    {
        void run() throws Exception;
    }

    /** does it, says so (and logs who did it), and shows the users again */
    private void act(String done, Action action)
    {
        try
        {
            action.run();
            message.setText(done);
            CapoApplication.logger.log(Level.INFO, actor() + ": " + done);
        }
        catch (Exception exception)
        {
            message.setText(exception.getMessage());
        }
        reallyRemove = false;
        redraw();
    }

    private void addUser()
    {
        String name = newName.getText().trim();
        try
        {
            if (newApi.isChecked())
            {
                security().addApiUser(name, newFullName.getText(), checked(newRoleBoxes));
            }
            else
            {
                security().addUser(name, newFullName.getText(), newPassword.getText(), checked(newRoleBoxes));
            }
            CapoApplication.logger.log(Level.INFO, actor() + ": added the user " + name);
            message.setText("Added " + name);
            newName.setText("");
            newFullName.setText("");
            newPassword.setText("");
            selected = name;
        }
        catch (Exception exception)
        {
            message.setText("Couldn't add " + name + ": " + exception.getMessage());
        }
        redraw();
    }

    private String when(long millis)
    {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(millis));
    }

    private String escape(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
