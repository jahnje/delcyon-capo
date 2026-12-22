# Users and roles

Everyone logs in to use the web page. The install pages (`/install/...`) stay open, because a new client fetches them before it has an identity.

## Users

A user logs in with a name and a password. Passwords are at least 10 characters. The server keeps a PBKDF2 hash of each, never the password itself.

- **Keep me logged in** (on the login page) keeps that browser logged in, through server restarts, until you log out. The browser holds a random token in a cookie, and the server keeps only a hash of it.
- **Log out** and **Change my password** are under your name, at the top right. Changing a password logs every other browser kept logged in as you out.
- After five wrong passwords in a row, a name can't log in for five minutes.

Admins manage users under **Admin > Users**: add them, give them roles, set their password, log them out of the browsers they're kept logged in on, disable them, or remove them. The last admin can't be removed or disabled, and can't lose the admin role.

## The admin user

The first time the server starts, it makes the user **admin**, with the admin role. Its password is:

- the one given with `--ADMIN_PASSWORD <password>`, which is used once and never written to the configuration; or
- a random one, written to `admin-password.txt` in the server's config directory, readable only by the server's user. Log in with it, then change it; the file is deleted when you do. Admin > Users reminds you while it's there.

## Roles

Roles grant permissions. A user may do what any of their roles lets them do (roles add up), on the servers each role names:

- **All servers**;
- **servers tagged** one of the role's tags (the tags under Releases, such as `el9` or `postgresql`); or
- **these servers**, by name.

A role can also name **tasks** its users may run on its servers without the permission to run tasks of that kind. For example, a role with only the task `restart-httpd` and the tag `web` lets its users restart httpd on the web servers, and nothing else.

Every role except admin needs both: permissions or tasks, and servers. A role with no servers does nothing on any server; Admin > Roles says so in red. The **admin** role is everything, on every server, plus users and roles. Only admins see the Admin menu.

| Permission | What it lets you do |
|---|---|
| View | See the server: Status, Files, Integrity, Compliance, Packages, task runs |
| Run read-only tasks | Run any task marked read-only (and the Workbench), such as aide-check |
| Run functional tasks | Run any task that changes things (restarts, aide-init, aide-update...) |
| Approve integrity changes | Approve and unapprove changes, take files into the library, put them back |
| Manage packages | Install, remove and update packages, and reboot |
| Manage configuration | Copy rules, and pushing configuration files to the server |
| Manage the client's policy | Edit and send the capo client's policy.xml |
| Manage compliance | Assign compliance policies and tests, ignore and remove tests |
| Manage the capo client | Pin a release, update now, restart the capo client |
| Edit the library | Library files, tasks, tests, compliance and integrity policies (not about a server) |
| Manage releases | Publish releases, set the default release, releases by tag (not about a server) |

Capo ships these roles, each with no servers; give each its servers under Admin > Roles:

- **viewer**: View.
- **operator**: View, run read-only and functional tasks, manage packages, manage the capo client.
- **configuration manager**: View, manage configuration, edit the library.
- **security officer**: View, run read-only tasks, approve integrity changes, manage compliance, manage the client's policy.

A shipped role you remove stays removed.

## What's checked

The server checks every action, not just the page's buttons:

- **Seeing a server.** The tree, the status pages, Releases, the compare and copy pickers, and search show only the servers you may view. The tree also hides the repository's insides (controller, modules, jcr:system...) from anyone but an admin. A server's address you may not view doesn't open.
- **Anything sent to a server**, by what it does:
  - reading (files, scans, compliance checks, facts, package lists, updates available) needs View;
  - writing a file needs Manage configuration; writing the capo client's own `config/policy.xml` needs Manage the client's policy;
  - installing, removing or updating packages, answering their questions, and rebooting need Manage packages;
  - restarting the capo client needs Manage the capo client;
  - starting or stopping a task needs that task's right (its kind's run permission, or the task named in a role).
- **On the server:**
  - approving or unapproving integrity changes and starting or stopping tracking need Approve integrity changes there; a tag's integrity changes need it on every server with the tag;
  - a copy rule needs Manage configuration on every server it applies to;
  - assigning compliance policies and tests and ignoring them need Manage compliance;
  - library files, tasks, tests and policies need Edit the library; so does saving anything under the library's folders in the tree; a server's managed files (`clients/<id>/resources`) need Manage configuration there; anything else in the tree is for admins;
  - publishing releases and the default and tag releases need Manage releases; pinning a server's release needs Manage the capo client there.
- **Tags are admin-only.** Changing a server's tags is for admins, because tags decide which roles reach a server.
- **Background work is checked too.** Work that carries on after you start it (a package change, a scan, a compare) acts as you. The server's own schedule (the daily status check, picking up work after a restart) acts as the server.

What you can't do is shown, not hidden, where it helps: a task you may not run says "(not allowed)" on its Run button, and a refusal says what you'd need, for example "pat isn't allowed to manage packages on build.gal (capo.client.3)". The one-time password for new clients is for admins only, under Documentation > Installing a client too.

Users and roles are kept in `security.xml` in the server's config directory, readable only by the server's user, and not in the repository. What someone does from the web page is logged with their name, for example `jeremiah (web 10.10.8.74)` on a task run.
