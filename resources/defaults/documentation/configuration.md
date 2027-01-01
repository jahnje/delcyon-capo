# Configuration

Capo keeps configuration on the server and puts it on clients: files, the packages they should (or shouldn't) have, and whether each service is enabled, gathered in **configuration policies**.

## Policies

A policy holds files (copy rules), packages and services for the clients it applies to: every client, the clients with its tags, or the clients it names. A client gets everything from every policy it's in - they add up. Where two say different things about one path, one package or one service, the one aimed more closely at the client wins:

1. the client's **own policy**, `client-<id>`: what's for it alone, with the files imported from it (an imported file beats everything);
2. a policy naming the client;
3. a policy for a tag it has;
4. a policy for every client.

Between two as closely aimed - two of its tags, say - the policy with the higher **priority** wins. At the same priority they **conflict**: saving says so, the client's Configuration tab marks it, and auto-update leaves that path or package alone until one is changed.

A policy can also say how often its clients' configuration is checked (**Check every**, minutes) and an **update mode** for its files and packages that don't set their own.

The **Configuration** tab (on the configuration node, every client; on a client, that client) has four views:

- **Files**: each managed file, its policy, whether it's in place (below);
- **Packages**: each package a client's policies mention, what it should be (installed, at a version or any, or absent) and what its last package list says it is. Tick those that aren't so and **Install / remove checked** - one package change per client, its output on the Packages tab;
- **Services**: each service a client's policies mention, whether it should be enabled, and what its last list of services (its Services tab) says - those not so by default (**Show: Everything** for all). Tick those that aren't so and **Apply checked**; **Import services** takes in how each client's services are now (below);
- **SELinux**: what each client's policies say about its SELinux - its mode, booleans and modules - beside how it was last read (its SELinux tab, or its configuration check; **Read now** reads it again), those not so by default. Tick those that aren't so and **Apply checked**; **Import SELinux** takes in how a client's SELinux is now (below);
- **Policies**, on the configuration node: the policy editor - every policy; click one to change whom it's for, its priority, schedule, update mode and description, and to add or take out packages. **New policy** makes one for nobody yet.
- **Policies**, on a client: every shared policy and whether it applies there (names it, by a tag it has, every client, or no). **Assign…** names the client in one and **Take it off…** stops naming it; each first shows what it would change there - files and packages it adds, takes over, stops managing, or fights over (a conflict) - and does it only when you confirm. A shared policy's name (↗) opens it in the policy editor; Back returns. Below is its **effective policy**: when it's checked, its own schedule and update mode (in its own policy, `client-<id>`), and each file and package it gets with the policy it comes from and what that beat. Packages added there go in its own policy.

Configuration from before policies - copy rules each with their own clients - is moved into policies the first time it's read: one for every client (`every-client`), one per tag (`tag-<tag>`), one per client (`client-<id>`), as the rules were.

## Files

A file is managed one of two ways:

- **Imported** (a client's **Files** tab, **Import**): kept for that one client, under `clients/<client>/resources/<its path>`, and managed there alone. Importing it again keeps a new version.
- **In the library** (**Add to library…**): a library file and a **copy rule** that says where it goes and who gets it: every client, the clients with a tag, or named clients. `@@NAME@@` placeholders in it are filled in for each client from the values in `configuration.xml`.

On the **Files** tab, a file of any size can be looked into, read-only: **Tail** its last KB (then **Earlier** for the stretch before), or **Search it for** a regular expression, with ± lines of context (as `grep -n -C`). A directory has **Search its files** *glob* (e.g. `server.log*`) **for** ..., newest first, `.gz` read through. A file too big to show whole (over 1 MB) says so and offers both. **+ What happened around a time…** at the top takes a time and ± minutes: the whole journal's warnings and worse then, and the files under a directory (`/var/log`) written then or since (a log still being written counts), newest first - each opens in the browser, to tail or search. Kernel files (under `/proc` and `/sys`) list their size as – : it isn't known until they're read. The client's policy decides what can be read, as for a whole file.

On the **Files** tab, the **Managed** column shows which files in a directory are already managed: **imported**, or **rule** *name* (*who it's for*); click it to open the kept copy. To take several at once, tick them (the header box ticks every file listed) and use **Import checked**, or **Add checked to library** - each gets a library name from its path, one already in the library isn't replaced, and **and make copy rules** adds a rule for each, for this client, a tag or every client, with the owner, group and mode the file has now. When it's done, the line above the list says how many were taken, and the Managed column shows each one - or why it wasn't. The list scrolls in its own box; **Up** goes to the directory above, and a file you open has **Back to** *its directory* at the top. Each directory listed and file opened is a step in the browser's history: back from /etc/cron.d lists /etc again, and forward goes on.

Four more columns say how each file stands, as last checked (nothing is asked of the client for them; hover for detail):

- **Package**: from the last **Compare > Files with its packages**: *as installed*, *changed from* its package (*config*: its package expects it to be edited), *from no package* (made here), or *can't tell*. Blank where that didn't look; the line above the list says when it looked and under what, and **Compare** *this directory* **with its packages now** looks here too (only reading its last integrity scan and its packages).
- **Configuration**: a managed file's state at its last check: *in place*, how it differs and which side changed it, or *held here*.
- **Integrity**: changes since its integrity baseline waiting to be approved.
- **Compliance**: whether the policy tests that look at the file pass, fail or couldn't be checked.

Where several put a file at one path on a client, the one aimed most closely at it wins: the client's own imported copy, then a rule naming the client, then one for a tag it has, then one for every client. A client's **Configuration** tab lists what it gets; **Open the imported copy** / **Open the library file** go to it in the tree, where it can be edited. When a file overrides or ties with another rule for its path - a client's imported copy over the tag's library file, say - its details say so, and **Compare with** shows the two side by side, each filled in as that client would get it.

## Settings: values and networks

`@@NAME@@` in a library file (or a task's step) is filled in from the client's values. They come from four places, and a later one wins:

1. the machine itself: `CLIENT`, `HOSTNAME`, `SHORT_HOSTNAME` and `MAC`, as it says at check-in;
2. everyone's values;
3. its tags' values, in its tag order;
4. its own values: its **Settings**.

A client's **Settings** tab lists them all, each with where it comes from. A value a later one replaces is crossed out. Its own values (an address, a hostname, an interface) are edited there, **Add** adds one, and **Save** saves them; an emptied one is taken out. A `HOSTNAME` set there is the name it should have, and `SHORT_HOSTNAME` follows it. Nothing on the machine changes until a file that uses them is pushed.

**Import from the machine** runs the read-only task `network-facts`, which reads its hostname, the interface its default route uses, that interface's address and prefix, the gateway, the name servers and search domains. It shows each beside its setting, with the ones that differ ticked; **Take the ticked ones** makes them its own. If exactly one tag has the gateway it uses as its `GATEWAY`, it offers that tag too.

**Networks are tags.** A network's tag (`gal-net`, `admin-net`, `dmz-net`...) holds what's the same for every machine on it: `GATEWAY`, `PREFIX`, `DNS` and `LOG_TARGET`. Everyone's `LOG_TARGET` is monitor.admin, and gal-net's is graylog.admin, the same Graylog on its gal address. A new machine gets its network tag and its own `IPADDRESS`, `INTERFACE` and `HOSTNAME`; the library's files do the rest:

- `/etc/NetworkManager/system-connections/primary.nmconnection` (EL10, root's, 600) is its primary connection, made from `INTERFACE`, `IPADDRESS`, `PREFIX`, `GATEWAY`, `DNS` and `SEARCH`. After it's written, `network-apply` brings it up. If it doesn't come up, or the gateway doesn't answer, `network-apply` goes back to the connection the interface had, so a wrong setting doesn't cut the machine off.
- `rsyslog.conf` forwards to `@@LOG_TARGET@@`, and `nftables.conf` lets syslog out to it.

The compliance policy `networks` (for the network tags) checks with `network-matches` that the machine's network is what its settings say.

## In place or not

**Check** reads each file from the client and compares it with the server's copy: its content, and the owner, group and mode the rule gives (for an imported file, the ones it had when it was imported). When one isn't in place, Capo tells which side changed it since it last was, from the SHA-256 of what was last in place there (kept in `clients/<client>/configuration-sync.xml`: written by each push, each import, and each check that finds it in place):

- **changed on the server**: a new library version, value or rule, or an edit to the imported copy;
- **changed on the client**: someone changed (or removed) it there;
- **changed on both sides**;
- **no telling**: it has never been pushed or seen in place.

### When one isn't in place: push, take, edit or import

A file's panel shows its difference: the client's copy beside the library's, filled in for it. What to do about it:

- **Push to** *client* writes the library's version there.
- **Take** *client*'s **copy into the library** makes the client's file the library's new version, for every client the rule applies to - only when the library file has no `@@NAME@@` placeholders (a filled-in copy can't be turned back into one with them).
- **show placeholders** shows the library file as it's kept, each `@@NAME@@` marked, instead of filled in. It's still compared filled in, so a placeholder whose value matches isn't a difference.
- **Edit the library file** opens it beside the client's copy. Each block of lines where they differ has **→ use** *client*'s, which puts the client's lines in a working copy of the library file - its placeholders stay, everywhere but in a block that covers one: that button says which it replaces (*replaces @@LOG_TARGET@@*). **Edit as text** edits the working copy by hand (to put a placeholder back, say); **Start over** goes back to the library's copy; **Save to the library** keeps it as the file's new version (its old versions are kept), and **Cancel** drops it. It says which rules use the file: nothing goes to any client until it's pushed. A value that fills a placeholder with more than one line can't be taken block by block - edit it as text.
- **Import** *client*'s **copy (this client only)** keeps the client's file as its own imported copy (below): it wins over the rule on that client alone, and every other client the rule applies to still gets the library file - for a file unique to one machine, like a complex `nftables.conf`.

## Left behind: cleaning up

Taking a copy rule out of a policy, changing its path, or no longer having a policy apply to a client leaves the file capo put there. capo remembers how it first had each file - **made** it (nothing was there), **replaced** a file (the client kept the old copy in capo's `backups`), **found** it already so, or **imported** it - and the Files view lists what no policy manages any more under **Left behind**, with what cleaning it up does:

- one capo made is removed;
- one capo wrote over has the copy from before put back (**Put back**);
- one that was there anyway is kept, and no longer tracked (**Keep**);
- one from before capo kept this (an older push) waits for you to say: **Remove** or **Keep**.

**Clean up** does what each ticked one says; **Put back**, **Remove** and **Keep** do that to all the ticked ones. Removing moves the file into the client's backups - nothing is deleted - and taking it out of the integrity baseline; putting back keeps capo's copy in the backups too. A file changed on the client since capo wrote it is left alone. Then the old rules' after tasks run again, each once for those cleaned up together (one `systemd-reload` for two units). Put back and Remove ask twice. In a mode other than Manual (the old rule's policy's, else the default) the configuration check cleans up on its own, except those waiting for you. The API: `GET /api/clients/<id>/configuration/left-behind`, `POST /api/clients/<id>/configuration/clean-up` with `path` and `action`. It needs client release 0.1.18.49 or later.

## Update modes

Each rule, and each imported file, has an update mode. Without one of its own it gets the configuration's default (set on the configuration node's page, or `update` on `configuration.xml`'s root), which is **Manual** unless changed.

| Mode | In `configuration.xml` | What's done |
|---|---|---|
| Manual | `manual` | Its status is shown; it's pushed by hand. |
| Keep client changes | `keep-client-changes` | The server's changes are pushed as they're made. A file changed on the client (or on both sides, or with no telling) is left as it is and flagged, for someone to push it, take the client's copy, or hold it. |
| Server always wins | `server-wins` | Pushed whenever it isn't in place, whichever side changed it. |

Auto-update looks at a client's files whose mode isn't manual: at its regular status check, about ten seconds after anything under `configuration` (a library file, a rule, a value, a mode, a hold) or the client's imported copies changes, and when a client that wasn't connected comes back. What it writes is recorded like any push (and logged as `Auto-update`), and approved in the client's integrity baseline.

## A task after it's written

A file sometimes does nothing until something's run: /etc/aliases needs `newaliases`, pg_hba.conf a reload. Each rule, and each imported file, can name a task from the task library to run on the client after the file's written there - **After it's written, run** in the file's details on the Configuration tab, or `after` on the rule (or on `<imported>`). It runs after every push of the file: by hand, from Compare, or by auto-update. The push's message says it started (the run is on the client's Run tab) or why it didn't.

A task with parameters takes its values after its name, `NAME=value` separated by spaces: `after="reload-service SERVICE=sshd"`. A rule's values are set through the API or `configuration.xml`, and the Configuration tab shows them.

A file whose folder isn't on the client yet (an authselect profile, a new `.d` folder) gets its folders made. Each is 0755, with its parent's owner and group, and labelled as SELinux says. The push says which folders it made. This needs the client release that has it.

The task runs as whoever pushed - the server, for auto-update - and the client's task policy has to allow it. Only someone who may run the task on the rule's clients can set it; on a rule for tags or every client, only an admin, since the server runs it there by itself. The shipped `newaliases`, `reload-postgresql`, `reload-postfix` and `systemd-reload` (systemctl daemon-reload, after a unit file) are for this.

Compare's **Push** offers the same: **then** a task, the one the receiving client's rule for the file names (else the sending side's), or nothing.

## Holds: local overrides

**Hold** a file on one client (its row on the Configuration tab) to have auto-update leave it alone there, whatever its mode: a temporary local change stays put. A hold can have a note and a last day; after that day it's over and the mode applies again. Holds are kept in `configuration.xml` (`<hold client="..." path="..." until="2027-01-05" note="..."/>`). A held file counts neither for nor against the client's compliance; its status shows how many are held.

## Imported files

On an imported file's row:

- **Push** writes the kept copy back to the client;
- **Take the client's copy** imports it again, as the kept copy's new version;
- **Add to library…** makes it a library file with a copy rule, for a tag or every client (this client's own copy still wins here until you stop managing it);
- **Stop managing** forgets the kept copy (and its versions), its settings and any hold. The file on the client stays as it is.

Importing needs **Servers > Configuration > Copy rules** on the client; pushing and holding need **Push files**.

## Schedules

Three kinds of check run on each connected client on their own schedules, each set in minutes by the policies that apply to it (`0`: not scheduled; **Check now** still works):

- **Configuration** (files and packages, written where their mode says): a configuration policy's **Check every**; none saying, the server's `STATUS_CHECK_HOURS`.
- **Policy tests** ([Compliance](page:compliance)): a compliance policy's `every` (and `priority`); none saying, the server's `STATUS_CHECK_HOURS`.
- **Integrity scan** (tracked clients): `every` on its base integrity policy, a tag's modification (with `priority`) or its own modification; none saying, its tracking's interval, a day.

The same rule picks one: the client's own (its `client-<id>` policy, or its own integrity modification) beats a policy naming it, which beats a tag's, which beats every client's (or the base integrity policy); as closely aimed, the higher priority; still tied, the more often. A client's **Status** tab shows each schedule and where it came from (also `GET /api/clients/<client>/schedules`). Updates waiting are still checked every `STATUS_CHECK_HOURS`.

## Packages

A package in a policy is wanted **installed** (at a version - `0.14` or `0.14-7.el6` - or any) or **absent**. It's compared with the client's last package list (its Packages tab; read again after every package change). With the **Manual** mode it's shown, and installed or removed by hand; with either other mode it's installed or removed at the client's next configuration check. (A package can't tell which side changed it, so both automatic modes put it as the policy says.)

## Services

Services work as files do. A configuration policy says what a service should be: **enabled** (started at boot) or disabled, and, where it says, **running** or stopped - `<service name="sshd" enabled="true" running="true"/>` in a policy, after its packages (`running` left out: not said). Timers go by their whole name: `<service name="aidecheck.timer" enabled="true"/>`. A policy for a tag and a client's own add up as for files: `tag-el6` can say every el6 client has ntpd enabled and running, and `client-<id>` that this one has postfix too; where both say something about one service, the client's own wins (then the higher priority; the same priority saying different things is a conflict, applied nowhere).

**Put in a policy** (a service's, or the ticked ones') puts it in every client's policy, or else in each tag's own policy (`tag-el9`, `tag-el10`) and each client's own - two tags are two policies, not one made for both. A client's own policy beats a tag's or every client's, so it lists the clients whose own policy says otherwise (a new client's services are imported into its own), with **Take it out of theirs**, so the one it's put in applies there. A failed service counts as down on Status only when it's meant to run: not one that's disabled or masked, and not one whose unit file is gone - systemd remembers a unit that failed before it was removed (not-found, failed) until it's reset; **Stop** clears it. A service's status (click its name) has **Java**: its Java processes, read-only - their heap and GC flags (`-Xmx`...), memory now and at its peak, threads, and `jcmd GC.heap_info`, `jstat -gcutil` and every thread's stack (`jcmd Thread.print`, as jstack) where a JDK has them (run as the process's user when root can't attach). It also has **Journal**: its journal, read-only (`journalctl -u`; systemd only) - since and until (`3 hours ago`, `2026-12-29 05:00`), the last so many lines, and only those matching a regular expression.

A client's **Services** tab changes the machine only. **Start**, **Stop**, **Restart**, **Reload**, **Enable** and **Disable** act on the ticked ones (Stop, Restart and Disable are pressed twice) and leave every policy as it is. One left not as its policy says - disabled for now, say - is **held** (⏸): auto-update leaves it alone, and Status says how many are held, as a reminder. **Apply policy** puts the ticked ones as their policies say (enabling or disabling, starting or stopping) and lifts their holds; changing one back by hand lifts its hold too. Each row's **Policy says** shows what its policies say and whether it's so (✓, ≠, or ⏸ held). Click a service's name for its status, with **Refresh**, **Start**, **Stop**, **Restart**, **Enable** or **Disable** and **Put in a policy…** for that one, what its policy says with **Take out of** *policy*, and its hold - **Lift the hold**, or **Hold on** *client* until a day with a note, as a file's. Otherwise the update mode decides: **Manual** shows it, either other mode puts it as its policy says at the client's next configuration check - except one that's held.

What a policy says is set only on purpose:

- **Put in a policy…** (the ticked ones, or one from its status): for this client (its own policy), the clients tagged (any of) the ones checked, or every client - as **Add to library** does for a file - saying enabled or disabled and running, stopped or not said; each "as it is now" at first, so it takes in the current state. Before saving it says, for this client, what each would beat, lose to or conflict with. Nothing on the machine changes.
- **Take out of** *policy* stops that policy saying anything about it.
- **Import services** (its Services tab, or the Configuration > Services view for one client or every client) takes all of them in, as they are, into the client's own policy - as **Import** does for a file: each that's enabled or disabled (not static, masked or a template), unless a policy already says the same, or a shared policy says otherwise (that one's left to win, and shows it isn't so). A new client's services aren't imported on their own: its policies say what they say until it's done.

A service a policy wants enabled (or running) that isn't there says it's not installed (install its package); one wanted disabled that isn't there is so.

Without systemd (SysV init, EL6), a service is its init script: listed with chkconfig, started, stopped, restarted and reloaded through `service` (the script run with a clean environment), enabled and disabled with chkconfig; the shipped tasks restart-service, reload-postgresql and enabled-services do the same there. A disabled service that's failed - stopped without cleaning up, an init script saying dead while its pid or lock file is left - isn't counted as down on Status; Stop clears it.

The client lists its services with `systemctl` (systemd), or from its init scripts with `chkconfig` and each script's `status` (SysV, such as EL6). Changing one needs its `services` switch (`config/policy.xml`, on when left out); listing them and a status are always allowed.

## SELinux

A policy can say a client's SELinux mode, booleans and modules, after its services:

```xml
<selinux mode="enforcing"/>
<boolean name="httpd_can_network_connect" value="on"/>
<module name="wazuh_control" installed="true"/>
```

- **mode** is `enforcing`, `permissive` or `disabled`: at boot (`SELINUX=` in /etc/selinux/config) and now, where it can be. Turning SELinux on or off takes a reboot, so a mode that's so at boot but not yet now says so, and isn't applied.
- **boolean** is `on` or `off` (on when left out), now and at boot (`setsebool -P`).
- **module** is installed (`installed="true"`, the default) or removed. An installed one comes from the SELinux library (a client's SELinux tab > Library): it's so when it's installed and enabled and, where capo installed it, the library's version is the one installed; one installed some other way is taken as so. A module the library doesn't have can't be applied, and says so.

As with services, where two policies say different things about one setting, the one aimed more closely at the client wins, then the higher priority; the same priority is a conflict, shown and not applied. A client's **SELinux** tab shows **Policy says** beside its mode, each boolean and each module, and **Apply policy** puts the ticked ones (the mode, on Status) as their policies say. What it changes there for good is said in its own policy too, so its policy keeps up: **Set at boot** says its mode, turning a boolean on or off with -P says that boolean, **Install** says that module is installed, and removing a module a policy wants installed says it's removed. Changes until boot (Set now, a boolean without -P) aren't said. Otherwise the update mode decides: **Manual** shows it, and either other mode applies it at the client's next configuration check, which reads its SELinux first.

**Import SELinux** (a client's SELinux tab, or the Configuration > SELinux view) takes in how it is now, into its own policy: its mode at boot, the booleans set locally (`semanage boolean -l -C`), and the modules added on it that are in the library (those that aren't are named, to import their source). One a policy already says, or a shared one says otherwise, is left as it is.

## The API

- `GET /api/clients/<client>/files` (`path`): a path on it, live - its details, and each entry of a directory. `GET /api/clients/<client>/files/read` (`path`; `tail`, or `offset` and `length`): a file whole (up to 1 MB), or part of one of any size. `GET /api/clients/<client>/files/search` (`path`, `pattern`, `files`, `context`, `ignoreCase`, `max`): the lines matching, as on the Files tab. `GET /api/clients/<client>/services/<service>/journal` (`since`, `until`, `lines`, `grep`): its journal. Wherever a call takes `<client>`, its hostname (`graylog.admin`) does too, when exactly one client you can see has it.
- `POST /api/clients/<client>/files/usage` (`path`, default /): sizes it and everything under it on its filesystem in the background (the `disk-usage` task; one at a time per client). `GET /api/clients/<client>/files/usage` (`path`): its subdirectories with what each holds, largest first, from the newest sizing of it or a directory above it, its filesystem's size, used and free, and the deleted files still held open there; `running` while one is under way.
- `GET /api/clients/<client>/services/<service>/jvm`: its Java processes, as **Java** shows them. `GET /api/clients/<client>/around` (`time` yyyy-mm-dd hh:mm, `minutes`, `directory`, `priority`, `grep`): what happened around a time, as on the Files tab. `GET /api/clients/<client>/configuration/file` (`path`): the kept copy of an imported file; `POST` it (`path`, and `content`, or `old` and `new` - old there exactly once) saves a new version, which a push then puts on the client. `GET /api/clients/<client>/configuration/compare` (`path`, `with` a rule's name) gives the file managed there beside another rule for that path it overrides or ties with, both filled in: `text`, `withText`, `same`. `GET` / `POST /api/configuration/library/file` (`name`, then `content` or `old` and `new`) does the same for a library file. `GET /api/clients` and `/api/clients/<client>` say each client's `release` (as of its last check-in), `releaseTarget` and `releaseReason`.
- `GET /api/clients/<client>/configuration`: each managed file, its state, which side changed it, its mode and any hold.
- `POST /api/clients/<client>/configuration/import` (`path`): imports a file, managed for that client from then on.
- `POST /api/clients/<client>/configuration/push` (`path`): pushes the file managed at that path. A pushed file is written beside the old one and renamed over it, so nothing reads half of it; a file that's a mount point (bind-chroot mounts /etc/named.conf into named's chroot) can't be renamed over, so it's written into in place, and the mount's source changes with it (client release 0.1.18.70 on).
- `GET /api/selinux/library`: the SELinux library's modules. `GET /api/clients/<client>/selinux/modules` (`local=true` for those added on the machine): its installed modules. `POST /api/clients/<client>/selinux/library/import` (`path`, a .te or a directory of them): reads module source on it into the library.
- `POST /api/selinux/library/<module>` (`te`, `if`, `fc`): saves a module in the SELinux library from its text, new or as a new version - nothing is installed. Saving, deleting and saying which services a library module is for need the library's Configuration permission.
- `POST /api/clients/<client>/configuration/hold` (`path`, `until`, `note`; `hold=false` lifts it).
- `GET /api/configuration/policies` and `GET /api/configuration/policies/<policy>`: the policies, their clients, priority, schedule (`every`), mode, files and packages.
- `POST /api/configuration/policies/<policy>` (`all`, `tags`, `clients`, `priority`, `every`, `update`, `description`; what isn't given is kept): makes or changes a policy. `POST .../<policy>/delete` deletes one.
- `POST /api/configuration/library/file/delete` (`name`): deletes a library file and its versions. It's refused while a copy rule uses the file.
- `POST /api/configuration/policies/<policy>/rules/<rule>` (`file` - a library file already saved -, `path`, `owner`, `group`, `mode`, `update`, `after`; `remove=true`): a copy rule in the policy, for its clients; nothing is pushed.
- `POST /api/configuration/policies/<policy>/packages/<package>` (`state` installed or absent, `version`, `update`; `remove=true` takes it out). A client's own policy, `client-<id>`, is made when it's first given something.
- `POST /api/configuration/policies/<policy>/selinux` (`kind` selinux, boolean or module, `name`, `value` - enforcing/permissive/disabled, on/off, installed/removed -, `update`; `remove=true` takes it out): what SELinux should be. `GET /api/clients/<client>/configuration/selinux` (`live=true` reads it now): each setting its policies give it, beside how it is.
- `POST /api/clients/<client>/tags` (`tags` to replace the ones given it, or `add` / `remove`): its tags, an admin's change; its OS tags and pinned release stay.
- `GET /api/clients/<client>/settings`: every value it gets, in the order they apply, with `from` (the machine, everyone, tag *name*, the client) and `overridden`. `POST` it (`values`, an object of name: value; an empty value takes one out) sets its own, with **Copy rules** on it.
- `GET /api/configuration/values` (`scope` all, the default, or tag with `name`) and `POST` it (`scope`, `name`, `values`): everyone's or a tag's values, with **Library > Configuration**.
- `POST /api/configuration/policies/<policy>/services/<service>` (`enabled` true or false, `update`; `remove=true` takes it out).
- `GET /api/clients/<client>/configuration/services`: its services' policies, each so or not. `POST /api/clients/<client>/configuration/services/apply` (`services`, or all): enables or disables those that aren't so. `POST /api/clients/<client>/configuration/services/import`: Import services.
- `POST /api/clients/<client>/configuration/services/put`: Put in a policy - `services` (a,b), `for` (client, the default, or every) or `tags` (el6,el9), `enabled` and `running` (true, false or now - the default; running also unsaid); `preview=true` only says what it would mean on that client. `POST /api/clients/<client>/services/<service>/<action>` (start, stop, restart, reload, enable, disable) changes the machine only, and says what it did to the service's hold (`held`). `POST /api/clients/<client>/configuration/hold` with `path=service:<name>` holds a service, as a file (`hold=false` lifts it).
- `GET /api/clients/<client>/services` and `.../services/<service>` (its status); `POST /api/clients/<client>/services/<service>/start` (or `stop`, `restart`, `reload`).
- `GET /api/clients/<client>/configuration/policies`: the policies it's in. `GET /api/clients/<client>/configuration/packages`: its packages, each in place or not. `POST /api/clients/<client>/configuration/packages/apply` (`packages`, or all): installs or removes those that aren't so.

Changing a policy needs **Copy rules** on each client it applies to (before and after the change); one for nobody yet, **Library > Configuration**.
