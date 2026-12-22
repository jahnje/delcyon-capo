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
 */
public class WUsersPanel extends WContainerWidget
{
    private final String self;
    private final WText message = new WText("", TextFormat.Plain);
    private final WText firstPassword = new WText("", TextFormat.UnsafeXHTML);
    private final WTable table = new WTable();
    private final WContainerWidget editor = new WContainerWidget();
    private final WLineEdit newName = new WLineEdit();
    private final WLineEdit newFullName = new WLineEdit();
    private final WLineEdit newPassword = new WLineEdit();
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
            String[] titles = { "User", "Name", "Roles", "Last login", "Kept logged in", "" };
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
                table.getElementAt(row, 3).addWidget(new WText(user.lastLogin == 0 ? "never" : when(user.lastLogin), TextFormat.Plain));
                table.getElementAt(row, 4).addWidget(new WText(user.remembered.isEmpty() ? "" : user.remembered.size() + (user.remembered.size() == 1 ? " browser" : " browsers"), TextFormat.Plain));
                table.getElementAt(row, 5).addWidget(new WText(user.disabled ? "disabled" : user.name.equals(self) ? "you" : "", TextFormat.Plain));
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
            box.setToolTip(role.description + (role.isAdmin() || role.hasServers() || role.permissions.stream().anyMatch(permission -> permission.isServerScoped()) == false ? "" : " - it names no servers yet, so it doesn't do anything there"));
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
        WText title = new WText(user.name + (user.disabled ? " (disabled)" : ""), TextFormat.Plain);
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

        WContainerWidget passwordRow = row();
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
            security().addUser(name, newFullName.getText(), newPassword.getText(), checked(newRoleBoxes));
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
