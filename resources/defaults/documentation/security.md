# Users, roles and the API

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

A role grants parts of the **permission tree**, on its servers. A user may do what any of their roles lets them do (roles add up).

Tick a branch for all of it: **Packages** is installing, removing, updating and rebooting. A branch also covers whatever is added under it later, so **Functional tasks** includes a task made tomorrow. Tick leaves for just those: only **Reboot**, or only the task `restart-service`. A branch with some of it ticked shows part ticked. Ticking each leaf one by one isn't the branch, so it doesn't pick up what's added later.

```
Servers                         on the role's servers
  View                          see it: Status, Files, Integrity, Compliance, Packages, Services, task runs
  Tasks
    Read-only tasks             each read-only task (and the Workbench): aide-check, processes...
    Functional tasks            each task that changes things: aide-init, restart-service...
  Integrity
    Approve and unapprove       its integrity changes, and what's ignored on it
    Track and baseline          start and stop tracking, baseline directories and tasks
  Packages
    Install, remove and update  and answer their questions (keys to trust)
    Reboot
  Services
    Start, stop and restart     start, stop, restart and reload its services, and enable or disable them as its policies say
  SELinux
    Change SELinux              enforcing now and at boot, its booleans, and install, remove, enable or disable its modules
  Configuration
    Copy rules                  the copy rules that apply to it
    Push files                  write files to it, and its managed files
  Compliance
    Assign policies and tests
    Ignore tests
  Capo client
    Its policy                  edit and send the capo client's policy.xml
    Release, update and restart pin its release, update it now, restart the capo client
Library                         not about a server
  Tasks / Configuration / Compliance / Integrity policies / Public files / Documentation
Releases                        not about a server
  Publish / Default and tag releases
```

A role's **servers** are a tree too: **All servers**, then each tag with its servers, then the servers with no tag. Ticking a tag is every server with it, including those tagged later; ticking servers is just those. The tags are the ones under Releases, such as `el9` or `postgresql`.

Every role except admin needs both: something from the permission tree, and servers. A role with no servers does nothing on any server; Admin > Roles says so in red. The **admin** role is everything, on every server, plus users and roles. Only admins see the Admin menu.

Capo ships these roles, each with no servers; give each its servers under Admin > Roles:

- **viewer**: View.
- **operator**: View, Tasks, Packages, Capo client > Release, update and restart.
- **configuration manager**: View, Configuration, Library > Configuration.
- **security officer**: View, Read-only tasks, Integrity, Compliance, Capo client > Its policy.

Roles saved before the tree read the same as they did: Edit the library is all of Library, Manage packages is all of Packages, and a task named in a role is that task's leaf.

A shipped role you remove stays removed.

## What's checked

The server checks every action, not just the page's buttons:

- **Seeing a server.** The tree, the status pages, Releases, the compare and copy pickers, and search show only the servers you may view. The tree also hides the repository's insides (controller, modules, jcr:system...) from anyone but an admin. A server's address you may not view doesn't open.
- **Anything sent to a server**, by what it does:
  - reading (files, scans, compliance checks, facts, package lists, updates available) needs View;
  - writing a file needs Configuration > Push files; writing the capo client's own `config/policy.xml` needs Capo client > Its policy;
  - installing, removing or updating packages and answering their questions need Packages > Install, remove and update; rebooting needs Packages > Reboot;
  - starting, stopping, restarting or reloading a service, and enabling or disabling one as its configuration policies say, need Services > Start, stop and restart (listing services and a service's status need View);
  - setting SELinux enforcing or permissive (now or at boot), its booleans, installing, removing, enabling or disabling its modules, and putting a program's label right from Trace (restorecon) need SELinux > Change SELinux (reading its status, booleans, denials, modules and a trace, and audit2allow / audit2why, need View); the client's own policy has a `selinux` switch too, on when left out;
  - restarting the capo client needs Capo client > Release, update and restart;
  - starting or stopping a task needs that task: its leaf, or its kind's branch.
- **On the server:**
  - approving or unapproving integrity changes needs Integrity > Approve and unapprove there, and starting or stopping tracking needs Track and baseline; a tag's integrity changes need it on every server with the tag;
  - a copy rule needs Configuration > Copy rules on every server it applies to;
  - assigning compliance policies and tests needs Compliance > Assign policies and tests, and ignoring tests needs Ignore tests;
  - the library's tasks, configuration files, compliance tests and policies, integrity policies and documentation each need their Library leaf; so does saving anything under that folder in the tree; a server's managed files (`clients/<id>/resources`) need Configuration > Push files there; anything else in the tree is for admins;
  - publishing needs Releases > Publish, and the default and tag releases need Default and tag releases; pinning a server's release needs Capo client > Release, update and restart there.
- **Tags are admin-only.** Changing a server's tags is for admins, because tags decide which roles reach a server.
- **Background work is checked too.** Work that carries on after you start it (a package change, a scan, a compare) acts as you. The server's own schedule (the daily status check, picking up work after a restart) acts as the server.

What you can't do is shown, not hidden, where it helps: a task you may not run says "(not allowed)" on its Run button, and a refusal says what you'd need, for example "pat isn't allowed to change packages on build.gal (capo.client.3)". The one-time password for new clients is for admins only, under Documentation > Installing a client too.

Users and roles are kept in `security.xml` in the server's config directory, readable only by the server's user, and not in the repository. What someone does from the web page is logged with their name, for example `jeremiah (web 10.10.8.74)` on a task run.

## API users

Agents and MCPs use **API users**. An API user is a user like any other, with the same roles and the same checks, on the same servers. It has **tokens** instead of a password: it can't log in to the page, and only API users have tokens.

- **Admin > Users**: tick **API user** when adding the user, and give it roles.
- Pick the user, say what a token is for, and **Make a token**. The token is shown **once**; copy it then. The server keeps only its hash. Each token shows when it was last used and from where; **Revoke** stops it working at once. Disabling the user stops all its tokens.
- After ten wrong tokens from one address, that address is refused for five minutes.

## The API

`/api` does what the pages do, as JSON, over the server's HTTPS. Send a token with each call:

```
curl -H "Authorization: Bearer capo_..." https://<server>/api/clients
curl -H "Authorization: Bearer capo_..." -X POST -d '{"values": {"SERVICE": "httpd"}}' https://<server>/api/clients/capo.client.3/tasks/restart-service
```

Each call is something a page does: the same action, under the same leaf of the permission tree, on the servers the user's roles name. So a role means the same for a person and for an agent. Hovering over a leaf under Admin > Roles shows the API calls it allows. **`GET /api`** lists every call, grouped by the permission it takes, with the page that does the same thing.

- **Any user:** `GET /api/me`, `/api/tasks` (the library's tasks, their kinds and parameters), `/api/releases`, `/api/clients` (the servers you may view, with their status).
- **Servers > View:** a server's status (`GET /api/clients/<id>`, `POST .../check`), task runs (`GET .../runs`, `.../runs/<run>`), integrity (`GET .../integrity`, `POST .../integrity/scan`), compliance (`GET .../compliance`, `POST .../compliance/check`), packages (`GET .../packages`, `.../packages/updates`, `.../packages/job`), services (`GET .../services`, `.../services/<service>`), configuration (`GET .../configuration`).
- **Tasks:** `POST .../tasks/<task>` runs it, with its values in the body; `POST .../runs/<run>/cancel` stops it.
- **Integrity:** `POST .../integrity/approve` (`paths`, `directories`), `.../integrity/unapprove` (`batch`, `paths`), `.../integrity/track`, `.../integrity/untrack`. `GET .../integrity/decide` (`path`, `directory`): whether its policy watches a path, and why. `POST .../integrity/watch` (`path`, `criteria`, `tag`): Files' Watch & baseline; `.../integrity/ignore` (`path`, `tag`): a stop point; `.../integrity/secret` (`path`, `tag`): listed, never read or hashed. A stop point applies whether it comes before or after the rule it's in, in a modification.
- **Packages:** `POST .../packages/update` (`packages`, or all of them), `.../packages/change` (`install`, `remove`), `.../reboot`.
- **Services:** `POST .../services/<service>/start` (or `stop`, `restart`, `reload`), `.../configuration/services/apply` (`services`, or all of them).
- **Configuration:** `POST .../configuration/<rule>/push`.
- **Compliance:** `POST .../compliance/policies/<policy>` and `.../compliance/tests/<test>` (`assign` / `add` false takes it away), `.../compliance/tests/<test>/ignore`.
- **Capo client:** `POST .../policy/allow/<task>`, `.../update`.
- **Public files:** `GET /api/public` (`folder`) lists them, for any user; `POST /api/public` (`path`, `content` in base64) puts one in, and `POST /api/public/delete` (`path`) removes a file or a folder and all in it, with Library > Public files.
- **Library and releases:** `POST /api/tasks/<task>` (a new task), `/api/tasks/<task>/file` (a task's whole file), `/api/tasks/<task>/shipped` (back as shipped), `/api/compliance/tests/<test>` and `/api/compliance/policies/<policy>` (a compliance file), `/api/configuration/library/file/delete`, `/api/releases/<release>/publish`, `/api/releases/<release>/default`.

A refusal is HTTP 403 with what's missing, for example `{"error": "mcp isn't allowed to reboot build.gal (capo.client.3)"}`. A bad token is 401, a call that doesn't exist 404, and a wrong value 400. What an API user does is logged and recorded with its name, for example `mcp (api 10.10.8.74)` on a task run. Users and roles aren't managed through the API.

## The vault

**Admin > Vault** holds secrets that are set and never shown again, not to an admin and not through the API. The list shows only each entry's name, kind, who set it, when, and a fingerprint; the same value gives the same fingerprint. Setting an entry again replaces it, and **Take out** removes it. Setting entries takes **Library > Vault**, which an admin has.

- **grub-password**: GRUB's password, typed twice. Only GRUB's PBKDF2 hash is kept, the same form `grub2-mkpasswd-pbkdf2` makes. The `grub-password` task puts it on a machine.
- **ssh-keys**: an account's authorized_keys lines (public keys only), as the entry `ssh-<account>`. The `ssh-keys` task puts them on a machine, replacing what's there.
- **secret**: anything else a task needs.

Tasks use an entry as `@@vault:name@@`. The client gets the value in the step's environment, never in its command or output (see Tasks). The entries are AES-GCM encrypted in `vault.xml`, with the key in `vault.key`. Both are 0600 in the server's config directory, outside the repository, and a backup of the server needs both.

- `GET /api/vault`: the entries, without values.
- `POST /api/vault/<entry>` (`kind`, `value`, `account`, `description`): sets one, with Library > Vault.
- `POST /api/vault/<entry>/delete`: takes one out, with Library > Vault.

## Public files

The tree's **public** is what anyone may download at `/public/`, without logging in: the install script (`install-client.sh`), Java's package for new clients (`packages/`), and anything else you put there. Selecting it, or a folder in it, opens **Public files**, which lists each file with its link, size and SHA-256. With **Library > Public files** you can upload into it, make folders and remove things. The install script is this release's: it's put back each time the server starts.

`/public/` answers over https, and over plain http on the server's `PUBLIC_HTTP_PORT` (80 by default; 0 turns it off) for machines too old for current TLS. Plain http answers only `/public` and `/install`; anything else there is sent to https, so no page, password or token goes over it. Something fetched over plain http can be changed on the way, so check it against the SHA-256 that `/public/` lists.
