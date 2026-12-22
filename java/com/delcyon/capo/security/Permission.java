package com.delcyon.capo.security;

/**
 * What a role lets its users do. A server permission applies only on the servers the role names (all of them, its
 * tags, or the servers themselves); a system permission isn't about a server. The admin role has every one, everywhere.
 */
public enum Permission
{
    VIEW("view", "View", "See the server: Status, Files, Integrity, Compliance, Packages, task runs", true),
    RUN_READ_ONLY_TASKS("run-read-only-tasks", "Run read-only tasks", "Run any task marked read-only (and the Workbench), such as aide-check", true),
    RUN_FUNCTIONAL_TASKS("run-functional-tasks", "Run functional tasks", "Run any task that changes things (restarts, aide-init, aide-update...); a role can name single tasks instead", true),
    APPROVE_INTEGRITY("approve-integrity", "Approve integrity changes", "Approve and unapprove changes, take files into the library, put them back", true),
    MANAGE_PACKAGES("manage-packages", "Manage packages", "Install, remove and update packages, and reboot", true),
    MANAGE_CONFIGURATION("manage-configuration", "Manage configuration", "Copy rules and pushing configuration files to the server", true),
    MANAGE_CLIENT_POLICY("manage-client-policy", "Manage the client's policy", "Edit and send the capo client's policy.xml", true),
    MANAGE_COMPLIANCE("manage-compliance", "Manage compliance", "Assign compliance policies and tests, ignore and remove tests", true),
    MANAGE_CLIENT_RELEASE("manage-client-release", "Manage the capo client", "Pin a release, update now, restart the capo client", true),
    EDIT_LIBRARY("edit-library", "Edit the library", "Library files, tasks, tests, compliance and integrity policies (not about a server)", false),
    MANAGE_RELEASES("manage-releases", "Manage releases", "Publish releases, set the default release, releases by tag (not about a server)", false);

    private final String key;
    private final String label;
    private final String description;
    private final boolean serverScoped;

    Permission(String key, String label, String description, boolean serverScoped)
    {
        this.key = key;
        this.label = label;
        this.description = description;
        this.serverScoped = serverScoped;
    }

    public String getKey()
    {
        return key;
    }

    public String getLabel()
    {
        return label;
    }

    public String getDescription()
    {
        return description;
    }

    /** whether it applies on particular servers (the role's), rather than to the whole system */
    public boolean isServerScoped()
    {
        return serverScoped;
    }
}
