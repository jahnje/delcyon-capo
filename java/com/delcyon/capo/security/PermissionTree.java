package com.delcyon.capo.security;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The permission tree a role's grants are picked from: branches (servers, servers/packages, library...) and their
 * leaves - the Permissions, and a leaf for each task in the library under its kind. Granting a branch grants all of it,
 * what's added later included (a new task under servers/tasks/functional).
 */
public class PermissionTree
{
    /** a branch or a leaf */
    public static class Node
    {
        public final String path;
        public final String label;
        public final String description;
        public final List<Node> children = new ArrayList<Node>();

        Node(String path, String label, String description)
        {
            this.path = path;
            this.label = label;
            this.description = description;
        }

        /** this node and everything under it, depth first */
        public List<Node> all()
        {
            List<Node> all = new ArrayList<Node>();
            all.add(this);
            children.forEach(child -> all.addAll(child.all()));
            return all;
        }
    }

    private final Node root = new Node("", "Everything", "Only the admin role is everything");

    /** tasks: each task in the library, by name, with whether it's read-only */
    public PermissionTree(Map<String, Boolean> tasks)
    {
        Map<String, Node> branches = new LinkedHashMap<String, Node>();
        String[][] branchLabels = {
            { "servers", "Servers", "On the role's servers" },
            { "servers/tasks", "Tasks", "Running tasks" },
            { Permission.TASKS + "/read-only", "Read-only tasks", "Every read-only task (and the Workbench), those added later too" },
            { Permission.TASKS + "/functional", "Functional tasks", "Every task that changes things, those added later too" },
            { "servers/integrity", "Integrity", "Its integrity changes" },
            { "servers/packages", "Packages", "Its packages" },
            { "servers/services", "Services", "Its services" },
            { "servers/selinux", "SELinux", "Its SELinux" },
            { "servers/configuration", "Configuration", "Its configuration files" },
            { "servers/compliance", "Compliance", "Its compliance policies and tests" },
            { "servers/capo-client", "Capo client", "The capo client on it" },
            { "library", "Library", "Not about a server" },
            { "releases", "Releases", "Not about a server" },
            { "tickets", "Tickets", "Not about a server: outstanding issues, about a server, a tag or anything" },
        };
        for (String[] branch : branchLabels)
        {
            Node node = new Node(branch[0], branch[1], branch[2]);
            branches.put(branch[0], node);
            parentOf(branches, branch[0]).children.add(node);
        }
        //the leaves in place: View first among the server's, the tasks after it
        for (Permission permission : Permission.values())
        {
            Node leaf = new Node(permission.getPath(), permission.getLabel(), permission.getDescription());
            Node parent = parentOf(branches, permission.getPath());
            if (permission == Permission.VIEW)
            {
                parent.children.add(0, leaf);
            }
            else
            {
                parent.children.add(leaf);
            }
        }
        tasks.forEach((name, readOnly) -> {
            String path = Permission.TASKS + "/" + (readOnly ? "read-only" : "functional") + "/" + name;
            branches.get(Permission.TASKS + "/" + (readOnly ? "read-only" : "functional")).children.add(new Node(path, name, (readOnly ? "Read-only" : "Functional") + " task " + name));
        });
    }

    private Node parentOf(Map<String, Node> branches, String path)
    {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? root : branches.get(path.substring(0, slash));
    }

    /** the top: servers, library, releases */
    public List<Node> getTop()
    {
        return root.children;
    }

    /** every node, depth first */
    public List<Node> all()
    {
        List<Node> all = root.all();
        all.remove(0);
        return all;
    }

    /** the node at a path, or null */
    public Node find(String path)
    {
        for (Node node : all())
        {
            if (node.path.equals(path))
            {
                return node;
            }
        }
        return null;
    }
}
