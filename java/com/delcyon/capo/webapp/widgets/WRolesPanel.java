package com.delcyon.capo.webapp.widgets;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.security.Permission;
import com.delcyon.capo.security.SecurityService;
import com.delcyon.capo.security.SecurityService.Role;
import com.delcyon.capo.security.SecurityService.User;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.ReleaseService;
import com.delcyon.capo.tasks.TaskService;
import com.delcyon.capo.webapp.servlets.CapoWebApplication;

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
 * Admin > Roles: what each role lets its users do, and where. A role has permissions, tasks its users may run even
 * without the permission to run tasks of that kind, and the servers it applies to: all of them, servers with one of its
 * tags, or servers by name. A role with none of those does nothing on any server. The admin role is everything,
 * everywhere.
 */
public class WRolesPanel extends WContainerWidget
{
    private final WText message = new WText("", TextFormat.Plain);
    private final WTable table = new WTable();
    private final WContainerWidget editor = new WContainerWidget();
    /** the role being edited, by its name when it was opened (null: a new one) */
    private String editing;
    private boolean editorOpen;
    private boolean reallyRemove;

    public WRolesPanel()
    {
        setMargin(14);
        //a page of its own under the menu: it scrolls, rather than running off the bottom
        setOverflow(eu.webtoolkit.jwt.Overflow.Auto);
        WText heading = new WText("Roles", TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; font-size: 120%; margin-bottom: 4px;");
        addWidget(heading);
        WText about = new WText("A user may do what any of their roles lets them, on the servers that role names. Each role but admin needs its permissions (or tasks) and its servers: all of them, a tag, or servers by name.", TextFormat.Plain);
        about.setInline(false);
        about.setAttributeValue("style", "color: #666; margin-bottom: 8px; max-width: 1100px;");
        addWidget(about);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-bottom: 8px;");
        addWidget(message);
        table.addStyleClass("table table-condensed table-striped");
        table.setHeaderCount(1);
        table.setAttributeValue("style", "max-width: 1100px;");
        addWidget(table);
        WPushButton add = new WPushButton("New role");
        add.clicked().addListener(this, () -> open(null));
        addWidget(add);
        editor.setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 10px 14px; margin: 10px 0; max-width: 1100px;");
        addWidget(editor);
        redraw();
    }

    private SecurityService security() throws Exception
    {
        return ((CapoServer) CapoApplication.getApplication()).getSecurityService();
    }

    private void redraw()
    {
        try
        {
            SecurityService security = security();
            table.clear();
            String[] titles = { "Role", "What it's for", "Permissions", "Servers", "Users" };
            for (int column = 0; column < titles.length; column++)
            {
                table.getElementAt(0, column).addWidget(new WText(titles[column], TextFormat.Plain));
            }
            int row = 1;
            for (Role role : security.listRoles())
            {
                WText name = new WText(role.name, TextFormat.Plain);
                name.setAttributeValue("style", "cursor: pointer; color: #337ab7; text-decoration: underline;" + (editorOpen && role.name.equals(editing) ? " font-weight: bold;" : ""));
                name.clicked().addListener(this, () -> open(role.name));
                table.getElementAt(row, 0).addWidget(name);
                table.getElementAt(row, 1).addWidget(new WText(role.description, TextFormat.Plain));
                List<String> what = new java.util.ArrayList<String>();
                role.permissions.forEach(permission -> what.add(permission.getLabel().toLowerCase()));
                role.tasks.forEach(task -> what.add("task " + task));
                table.getElementAt(row, 2).addWidget(new WText(role.isAdmin() ? "everything" : String.join(", ", what), TextFormat.Plain));
                table.getElementAt(row, 3).addWidget(new WText(servers(role), TextFormat.UnsafeXHTML));
                long users = security.listUsers().stream().filter(user -> user.roles.contains(role.name)).count();
                table.getElementAt(row, 4).addWidget(new WText(users + "", TextFormat.Plain));
                if (editorOpen && role.name.equals(editing))
                {
                    table.getRowAt(row).setStyleClass("info");
                }
                row++;
            }
            showEditor();
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load the roles", exception);
            message.setText("Couldn't load the roles: " + exception.getMessage());
        }
    }

    /** where a role applies, for the table: warned when it applies nowhere and has something to apply */
    private String servers(Role role)
    {
        if (role.isAdmin() || role.allServers)
        {
            return "all";
        }
        List<String> where = new java.util.ArrayList<String>();
        role.tags.forEach(tag -> where.add("tag " + escape(tag)));
        role.clients.forEach(client -> where.add(escape(hostname(client))));
        if (where.isEmpty())
        {
            boolean needsServers = role.tasks.isEmpty() == false || role.permissions.stream().anyMatch(Permission::isServerScoped);
            return needsServers ? "<span style='color: #a94442;'>none yet - it does nothing on any server</span>" : "";
        }
        return String.join(", ", where);
    }

    private String hostname(String clientID)
    {
        String hostname = releases().getHostname(clientID);
        return hostname == null || hostname.isEmpty() ? clientID : hostname + " (" + clientID + ")";
    }

    private ReleaseService releases()
    {
        return ((CapoServer) CapoApplication.getApplication()).getReleaseService();
    }

    private void open(String name)
    {
        editing = name;
        editorOpen = true;
        reallyRemove = false;
        message.setText("");
        redraw();
    }

    private void showEditor() throws Exception
    {
        editor.clear();
        editor.setHidden(editorOpen == false);
        if (editorOpen == false)
        {
            return;
        }
        Role role = editing == null ? new Role() : security().getRole(editing);
        if (role == null)
        {
            editorOpen = false;
            editor.setHidden(true);
            return;
        }
        if (role.isAdmin())
        {
            WText admin = new WText("<b>admin</b>: everything, on every server, and users and roles. There's nothing to add to it or take from it; give a user it under Admin > Users.", TextFormat.UnsafeXHTML);
            editor.addWidget(admin);
            return;
        }
        WContainerWidget nameRow = new WContainerWidget();
        nameRow.setAttributeValue("style", "display: flex; gap: 8px; align-items: center;");
        WLineEdit name = new WLineEdit(role.name);
        name.setPlaceholderText("role name");
        name.setWidth(new WLength(220));
        WLineEdit description = new WLineEdit(role.description);
        description.setPlaceholderText("what it's for");
        description.setWidth(new WLength(520));
        nameRow.addWidget(name);
        nameRow.addWidget(description);
        editor.addWidget(nameRow);

        Map<Permission, WCheckBox> permissionBoxes = new LinkedHashMap<Permission, WCheckBox>();
        editor.addWidget(section("On its servers"));
        for (Permission permission : Permission.values())
        {
            if (permission.isServerScoped())
            {
                permissionBoxes.put(permission, permissionBox(permission, role));
            }
        }
        editor.addWidget(section("Not about a server"));
        for (Permission permission : Permission.values())
        {
            if (permission.isServerScoped() == false)
            {
                permissionBoxes.put(permission, permissionBox(permission, role));
            }
        }

        editor.addWidget(section("Tasks it may run on its servers (even without the permission to run tasks of that kind)"));
        Map<String, WCheckBox> taskBoxes = new LinkedHashMap<String, WCheckBox>();
        WContainerWidget tasks = flow();
        TaskService taskService = ((CapoServer) CapoApplication.getApplication()).getTaskService();
        java.util.Set<String> taskNames = new TreeSet<String>(taskService.listTasks());
        taskNames.addAll(role.tasks);
        for (String taskName : taskNames)
        {
            TaskService.Task task = null;
            try
            {
                task = taskService.getTask(taskName);
            }
            catch (Exception gone)
            {
                //named by the role, and not there any more: still shown, so it can be taken off
            }
            WCheckBox box = new WCheckBox(taskName + (task == null ? " (not there)" : task.isReadOnly() ? " (read-only)" : ""));
            box.setChecked(role.tasks.contains(taskName));
            box.setMargin(14, Side.Right);
            tasks.addWidget(box);
            taskBoxes.put(taskName, box);
        }
        editor.addWidget(tasks);

        editor.addWidget(section("Its servers"));
        WCheckBox all = new WCheckBox("All servers");
        all.setChecked(role.allServers);
        all.setInline(false);
        editor.addWidget(all);
        Map<String, WCheckBox> tagBoxes = new LinkedHashMap<String, WCheckBox>();
        Map<String, WCheckBox> clientBoxes = new LinkedHashMap<String, WCheckBox>();
        java.util.Set<String> tags = new TreeSet<String>(role.tags);
        List<String> clients = releases().listClients();
        for (String clientID : clients)
        {
            tags.addAll(releases().getTags(clientID));
        }
        WContainerWidget tagRow = flow();
        tagRow.addWidget(new WText("Servers tagged ", TextFormat.Plain));
        for (String tag : tags)
        {
            WCheckBox box = new WCheckBox(tag);
            box.setChecked(role.tags.contains(tag));
            box.setMargin(14, Side.Right);
            tagRow.addWidget(box);
            tagBoxes.put(tag, box);
        }
        editor.addWidget(tagRow);
        java.util.Set<String> clientIDs = new java.util.LinkedHashSet<String>(clients);
        clientIDs.addAll(role.clients);
        WContainerWidget clientRow = flow();
        clientRow.addWidget(new WText("These servers ", TextFormat.Plain));
        for (String clientID : clientIDs)
        {
            WCheckBox box = new WCheckBox(hostname(clientID));
            box.setChecked(role.clients.contains(clientID));
            box.setMargin(14, Side.Right);
            clientRow.addWidget(box);
            clientBoxes.put(clientID, box);
        }
        editor.addWidget(clientRow);

        WContainerWidget buttons = flow();
        buttons.setMargin(10, Side.Top);
        WPushButton save = new WPushButton(editing == null ? "Add the role" : "Save");
        save.addStyleClass("btn-primary");
        save.clicked().addListener(this, () -> {
            Role saved = new Role();
            saved.name = name.getText();
            saved.description = description.getText().trim();
            permissionBoxes.forEach((permission, box) -> {
                if (box.isChecked())
                {
                    saved.permissions.add(permission);
                }
            });
            taskBoxes.forEach((task, box) -> {
                if (box.isChecked())
                {
                    saved.tasks.add(task);
                }
            });
            saved.allServers = all.isChecked();
            tagBoxes.forEach((tag, box) -> {
                if (box.isChecked())
                {
                    saved.tags.add(tag);
                }
            });
            clientBoxes.forEach((clientID, box) -> {
                if (box.isChecked())
                {
                    saved.clients.add(clientID);
                }
            });
            try
            {
                security().saveRole(editing, saved);
                CapoApplication.logger.log(Level.INFO, actor() + ": saved the role " + saved.name);
                message.setText("Saved " + saved.name + (saved.hasServers() == false && (saved.tasks.isEmpty() == false || saved.permissions.stream().anyMatch(Permission::isServerScoped)) ? " - it names no servers yet, so it does nothing on any server" : ""));
                editing = saved.name;
            }
            catch (Exception exception)
            {
                message.setText("Couldn't save it: " + exception.getMessage());
            }
            redraw();
        });
        buttons.addWidget(save);
        if (editing != null)
        {
            long users = security().listUsers().stream().filter((User user) -> user.roles.contains(editing)).count();
            WPushButton remove = new WPushButton(reallyRemove ? "Really remove " + editing + (users == 0 ? "" : ", from its " + users + (users == 1 ? " user" : " users")) + "?" : "Remove");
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
                try
                {
                    security().removeRole(editing);
                    CapoApplication.logger.log(Level.INFO, actor() + ": removed the role " + editing);
                    message.setText("Removed " + editing);
                    editing = null;
                    editorOpen = false;
                }
                catch (Exception exception)
                {
                    message.setText("Couldn't remove it: " + exception.getMessage());
                }
                reallyRemove = false;
                redraw();
            });
            buttons.addWidget(remove);
        }
        WPushButton close = new WPushButton("Close");
        close.clicked().addListener(this, () -> {
            editorOpen = false;
            redraw();
        });
        buttons.addWidget(close);
        editor.addWidget(buttons);
    }

    private WCheckBox permissionBox(Permission permission, Role role)
    {
        WContainerWidget row = new WContainerWidget();
        WCheckBox box = new WCheckBox(permission.getLabel());
        box.setChecked(role.permissions.contains(permission));
        row.addWidget(box);
        WText description = new WText(" - " + permission.getDescription(), TextFormat.Plain);
        description.setAttributeValue("style", "color: #777; font-size: 12px;");
        row.addWidget(description);
        editor.addWidget(row);
        return box;
    }

    private WText section(String title)
    {
        WText section = new WText(title, TextFormat.Plain);
        section.setInline(false);
        section.setAttributeValue("style", "font-weight: bold; margin: 10px 0 4px 0;");
        return section;
    }

    private WContainerWidget flow()
    {
        WContainerWidget flow = new WContainerWidget();
        flow.setAttributeValue("style", "display: flex; flex-wrap: wrap; align-items: center; gap: 4px;");
        return flow;
    }

    private String actor()
    {
        return ((CapoWebApplication) WApplication.getInstance()).actor("web");
    }

    private String escape(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
