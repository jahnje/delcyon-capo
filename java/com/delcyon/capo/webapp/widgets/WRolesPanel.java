package com.delcyon.capo.webapp.widgets;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.security.Permission;
import com.delcyon.capo.security.PermissionTree;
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
        WText about = new WText("A user may do what any of their roles lets them, on the servers that role names. Each role but admin needs what it lets them do, picked from the permission tree, and its servers: all of them, tags, or servers by name.", TextFormat.Plain);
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
                table.getElementAt(row, 2).addWidget(new WText(role.isAdmin() ? "everything" : grantsText(role), TextFormat.Plain));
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
            return role.grantsOnServers() ? "<span style='color: #a94442;'>none yet - it does nothing on any server</span>" : "";
        }
        return String.join(", ", where);
    }

    /** what a role grants, for the table: each by where it is in the tree (Packages > Reboot, Tasks > Functional tasks > aide-init) */
    private String grantsText(Role role)
    {
        try
        {
            PermissionTree tree = ((CapoServer) CapoApplication.getApplication()).getPermissionTree();
            List<String> what = new java.util.ArrayList<String>();
            for (String grant : grantsShown(role))
            {
                List<String> labels = new java.util.ArrayList<String>();
                String path = "";
                for (String part : grant.split("/"))
                {
                    path = path.isEmpty() ? part : path + "/" + part;
                    PermissionTree.Node node = tree.find(path);
                    labels.add(node == null ? part : node.label);
                }
                what.add(String.join(" > ", labels));
            }
            return String.join("; ", what);
        }
        catch (Exception exception)
        {
            return String.join("; ", role.grants);
        }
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

        editor.addWidget(section("What it lets its users do"));
        WText permissionsAbout = new WText("Tick a branch for all of it, what's added to it later included (a new task under Functional tasks). Under Servers, it's on the role's servers only.", TextFormat.Plain);
        permissionsAbout.setAttributeValue("style", "color: #777; font-size: 12px;");
        permissionsAbout.setInline(false);
        editor.addWidget(permissionsAbout);
        WCheckTree permissions = new WCheckTree(permissionNodes(role), grantsShown(role));
        editor.addWidget(permissions);

        editor.addWidget(section("Its servers"));
        WText serversAbout = new WText("A tag is every server with it, those tagged later too; servers ticked one by one are just those.", TextFormat.Plain);
        serversAbout.setAttributeValue("style", "color: #777; font-size: 12px;");
        serversAbout.setInline(false);
        editor.addWidget(serversAbout);
        java.util.Set<String> pickedServers = new java.util.LinkedHashSet<String>();
        if (role.allServers)
        {
            pickedServers.add("all");
        }
        role.tags.forEach(tag -> pickedServers.add("tag:" + tag));
        role.clients.forEach(clientID -> pickedServers.add("client:" + clientID));
        WCheckTree servers = new WCheckTree(serverNodes(role), pickedServers);
        editor.addWidget(servers);

        WContainerWidget buttons = flow();
        buttons.setMargin(10, Side.Top);
        WPushButton save = new WPushButton(editing == null ? "Add the role" : "Save");
        save.addStyleClass("btn-primary");
        save.clicked().addListener(this, () -> {
            Role saved = new Role();
            saved.name = name.getText();
            saved.description = description.getText().trim();
            saved.grants.addAll(permissions.getPicked());
            for (String server : servers.getPicked())
            {
                if (server.equals("all"))
                {
                    saved.allServers = true;
                }
                else if (server.startsWith("tag:"))
                {
                    saved.tags.add(server.substring(4));
                }
                else if (server.startsWith("client:"))
                {
                    saved.clients.add(server.substring(7));
                }
            }
            try
            {
                security().saveRole(editing, saved);
                CapoApplication.logger.log(Level.INFO, actor() + ": saved the role " + saved.name);
                message.setText("Saved " + saved.name + (saved.hasServers() == false && saved.grantsOnServers() ? " - it names no servers yet, so it does nothing on any server" : ""));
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

    /** the permission tree, with the library's tasks as leaves; a task the role names that isn't there any more shows, so it can be taken off */
    private List<WCheckTree.Node> permissionNodes(Role role) throws Exception
    {
        PermissionTree tree = ((CapoServer) CapoApplication.getApplication()).getPermissionTree();
        List<WCheckTree.Node> top = new java.util.ArrayList<WCheckTree.Node>();
        com.delcyon.capo.server.ApiCalls calls = new com.delcyon.capo.server.ApiCalls((CapoServer) CapoApplication.getApplication());
        for (PermissionTree.Node node : tree.getTop())
        {
            top.add(checkNode(node, 0, calls));
        }
        for (String grant : grantsShown(role))
        {
            if (tree.find(grant) == null && grant.startsWith(Permission.TASKS + "/"))
            {
                String kind = grant.substring(Permission.TASKS.length() + 1).replaceFirst("/.*", "");
                for (WCheckTree.Node node : top.get(0).all())
                {
                    if (node.id.equals(Permission.TASKS + "/" + kind))
                    {
                        node.add(new WCheckTree.Node(grant, grant.substring(grant.lastIndexOf('/') + 1) + " (not there)", "A task this role names that isn't in the library any more", true));
                    }
                }
            }
        }
        return top;
    }

    /** a node, its tooltip naming the /api calls it allows: an API user's roles mean what a person's do */
    private WCheckTree.Node checkNode(PermissionTree.Node node, int depth, com.delcyon.capo.server.ApiCalls calls)
    {
        WCheckTree.Node checkNode = new WCheckTree.Node(node.path, node.label, node.description, true);
        List<String> api = new java.util.ArrayList<String>();
        calls.callsUnder(node.path).forEach(call -> api.add(call.method + " " + call.path));
        if (api.isEmpty() == false)
        {
            checkNode.tip = node.description + "\nAPI: " + String.join(", ", api);
        }
        //open down to the kinds of things; the task lists start closed
        checkNode.open = depth < 1;
        node.children.forEach(child -> checkNode.add(checkNode(child, depth + 1, calls)));
        return checkNode;
    }

    /** the role's grants as the tree shows them: a single task under the kind it is now (it was saved before it changed kind, or from before the tree) */
    private java.util.Set<String> grantsShown(Role role) throws Exception
    {
        TaskService taskService = ((CapoServer) CapoApplication.getApplication()).getTaskService();
        java.util.Set<String> shown = new java.util.LinkedHashSet<String>();
        for (String grant : role.grants)
        {
            String[] parts = grant.split("/");
            if (grant.startsWith(Permission.TASKS + "/") && parts.length == 4)
            {
                try
                {
                    shown.add(Permission.TASKS + "/" + (taskService.getTask(parts[3]).isReadOnly() ? "read-only" : "functional") + "/" + parts[3]);
                    continue;
                }
                catch (Exception gone)
                {
                    //not in the library: shown where it was
                }
            }
            shown.add(grant);
        }
        return shown;
    }

    /** all servers, each tag with its servers, and the servers with no tag; a server the role names that's gone shows, so it can be taken off */
    private List<WCheckTree.Node> serverNodes(Role role) throws Exception
    {
        WCheckTree.Node all = new WCheckTree.Node("all", "All servers", "Every server, those added later too", true);
        all.open = true;
        java.util.Map<String, WCheckTree.Node> tags = new java.util.TreeMap<String, WCheckTree.Node>();
        role.tags.forEach(tag -> tags.put(tag, null));
        List<String> clients = releases().listClients();
        java.util.List<String> untagged = new java.util.ArrayList<String>();
        for (String clientID : clients)
        {
            List<String> clientTags = releases().getTags(clientID);
            clientTags.forEach(tag -> tags.put(tag, null));
            if (clientTags.isEmpty())
            {
                untagged.add(clientID);
            }
        }
        for (String tag : tags.keySet())
        {
            WCheckTree.Node tagNode = all.add(new WCheckTree.Node("tag:" + tag, "tag " + tag, "Every server tagged " + tag + ", those tagged later too", true));
            for (String clientID : clients)
            {
                if (releases().getTags(clientID).contains(tag))
                {
                    tagNode.add(new WCheckTree.Node("client:" + clientID, hostname(clientID), "", true));
                }
            }
        }
        java.util.List<String> gone = new java.util.ArrayList<String>(role.clients);
        gone.removeAll(clients);
        if (untagged.isEmpty() == false || gone.isEmpty() == false)
        {
            WCheckTree.Node none = all.add(new WCheckTree.Node("untagged", "no tag", "", false));
            untagged.forEach(clientID -> none.add(new WCheckTree.Node("client:" + clientID, hostname(clientID), "", true)));
            gone.forEach(clientID -> none.add(new WCheckTree.Node("client:" + clientID, clientID + " (not there)", "A server this role names that isn't registered any more", true)));
        }
        return List.of(all);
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
