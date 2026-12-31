package com.delcyon.capo.security;

/**
 * What a role lets its users do: the leaves of the permission tree (see PermissionTree), each by its path. A role grants
 * paths; a branch granted (servers/packages) is everything under it, including what's added later. Under servers/ they
 * apply only on the role's servers; the rest aren't about a server. Tasks are leaves too, made from the library:
 * servers/tasks/read-only/aide-check. The admin role is everything, everywhere.
 */
public enum Permission
{
    VIEW("servers/view", "View", "See the server: Status, Files, Integrity, Compliance, Packages, task runs", "see %s"),
    INTEGRITY_APPROVE("servers/integrity/approve", "Approve and unapprove", "Approve and unapprove its integrity changes, and what's ignored on it", "approve integrity changes on %s"),
    INTEGRITY_TRACK("servers/integrity/track", "Track and baseline", "Start and stop tracking it, baseline directories and tasks", "track or baseline %s"),
    PACKAGES_CHANGE("servers/packages/change", "Install, remove and update", "Change its packages, and answer their questions (keys to trust)", "change packages on %s"),
    PACKAGES_REBOOT("servers/packages/reboot", "Reboot", "Reboot it", "reboot %s"),
    SERVICES_CONTROL("servers/services/control", "Start, stop and restart", "Start, stop, restart and reload its services, and enable or disable them as its configuration policies say", "start, stop or restart services on %s"),
    SELINUX_CHANGE("servers/selinux/change", "Change SELinux", "Set whether it's enforcing (now and at boot), its booleans, install, remove, enable or disable its policy modules, and put a program's label right (restorecon)", "change SELinux on %s"),
    CONFIGURATION_RULES("servers/configuration/rules", "Copy rules", "Make and change the copy rules that apply to it", "change copy rules for %s"),
    CONFIGURATION_PUSH("servers/configuration/push", "Push files", "Write files to it (pushes, putting a file back), and its managed files", "write files to %s"),
    COMPLIANCE_ASSIGN("servers/compliance/assign", "Assign policies and tests", "Give it compliance policies and tests, and take them away", "assign compliance policies and tests to %s"),
    COMPLIANCE_IGNORE("servers/compliance/ignore", "Ignore tests", "Ignore tests on it", "ignore compliance tests on %s"),
    CLIENT_POLICY("servers/capo-client/policy", "Its policy", "Edit and send the capo client's policy.xml", "change the capo client's policy on %s"),
    CLIENT_RELEASE("servers/capo-client/release", "Release, update and restart", "Pin its release, update it now, restart the capo client", "update or restart the capo client on %s"),
    LIBRARY_TASKS("library/tasks", "Tasks", "Make and change tasks and their records", "change the library's tasks"),
    LIBRARY_CONFIGURATION("library/configuration", "Configuration", "Library files: save, take in from a server", "change the library's configuration files"),
    LIBRARY_COMPLIANCE("library/compliance", "Compliance", "Compliance tests and policies", "change compliance tests and policies"),
    LIBRARY_INTEGRITY("library/integrity", "Integrity policies", "Integrity policies, and which is the default", "change integrity policies"),
    LIBRARY_PUBLIC("library/public", "Public files", "The files anyone can download at /public (packages, the install script)", "change the public files"),
    LIBRARY_DOCUMENTATION("library/documentation", "Documentation", "The documentation pages", "change the documentation"),
    VAULT("library/vault", "Vault", "Set and replace vault entries - GRUB passwords, SSH keys, secrets - that nobody can read back", "change the vault"),
    TICKETS_VIEW("tickets/view", "View", "See tickets and search them", "see tickets"),
    TICKETS_CHANGE("tickets/change", "Open and change", "Open tickets, comment on them, change their state, what they're about and who has them", "open or change tickets"),
    RELEASES_PUBLISH("releases/publish", "Publish", "Publish this server's build as a release", "publish releases"),
    RELEASES_ASSIGN("releases/assign", "Default and tag releases", "Which release is the default, and releases by tag", "choose the default and tag releases");

    /** the branch every task's leaf is under, by its kind: servers/tasks/read-only, servers/tasks/functional */
    public static final String TASKS = "servers/tasks";

    private final String path;
    private final String label;
    private final String description;
    private final String doing;

    Permission(String path, String label, String description, String doing)
    {
        this.path = path;
        this.label = label;
        this.description = description;
        this.doing = doing;
    }

    /** what's refused, for "pat isn't allowed to ...": the server's name in place of %s */
    public String getDoing(String server)
    {
        return doing.replace("%s", server == null ? "it" : server);
    }

    /** where it is in the permission tree: servers/packages/reboot */
    public String getPath()
    {
        return path;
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
        return path.startsWith("servers/");
    }
}
