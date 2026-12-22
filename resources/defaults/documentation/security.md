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

Users and roles are kept in `security.xml` in the server's config directory, readable only by the server's user, and not in the repository. What someone does from the web page is logged with their name, for example `jeremiah (web 10.10.8.74)` on a task run.
