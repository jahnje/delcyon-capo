# Tasks

A task is a named list of commands in the server's [task library](capo:/tasks) (`tasks/<name>.xml`, under Tasks in the tree). Tasks are the only way the server runs commands on a client: a bare `client:command`, or a `shell:` resource read from a client, is refused.

```xml
<task name="restart-service" title="Restart a service">
    <description>Restarts a systemd service and checks it came back.</description>
    <parameter name="SERVICE" description="the systemd unit"/>
    <step title="restart" exec="systemctl restart @@SERVICE@@"/>
    <step title="check" exec="sleep 2; systemctl is-active @@SERVICE@@"/>
</task>
```

- `kind` - `read-only` (it only looks) or `functional` (it changes things). A task that doesn't say is taken as functional. Compliance tests only run read-only tasks, and a client's policy can allow or deny each kind.
- `parameter` - a `@@NAME@@` used in the steps, with an optional `default`. A value comes from what's given when it's run, else the client's or its tags' value in `configuration.xml`, else the default. A `pattern` (a regular expression) is what the whole value has to match, or the task doesn't run: give one to a value that goes into a command, a path say (`/[A-Za-z0-9._/-]*`), so nothing given can add a command of its own - a read-only task can be run by anyone who may View the client.
- `step` - `exec` runs with `/bin/sh -c` on the client, in order. `exit` is the exit code it should end with (0 by default), and `timeout` is in seconds (600 by default). A step that ends any other way stops the task, and the task fails.
- `restore` - optional, before the steps: `<restore path="..." if-different="restore"/>`. The client's copy of the file is compared (sha256) with the one stored on the server for that client. If they differ, or the client's is gone, `if-different` says what happens: `restore` (the default) puts the stored copy back and goes on; `stop` doesn't run the task, and says why; `client` goes on with the client's copy. If nothing is stored yet, the task doesn't run (except with `client`). Either way, the run says what it found.
- `store` - optional, after the steps: `<store path="..."/>`. When every step ended as it should, the file is read from the client and kept on the server, as a new version, under `clients/<id>/stored/<path>` (up to 128 MB). The run says what was stored, with its size and digest.
- `schedule` - optional. `every` is a time like `30m`, `12h` or `1d` (at least a minute), for `all="true"`, `tags` or `clients` (comma separated). The server runs it on those clients by itself.

The schema (`tasks.xsd`) is attached when a task is edited.

## Running one

On a client's **Run** tab:

1. Pick a task. Its values are filled in for that client, and any of them can be changed.
2. Check the commands as they'll run, then click **Run**.
3. While it runs, what it writes shows as it comes. **Cancel** stops it, and **Save output** downloads it.

Each run is kept under `clients/<id>/task-runs`, and the latest show under Recent runs. A run the server was following when it restarted is picked up again.

## A client's policy

A client's `config/policy.xml` says which tasks may run there, by name:

```xml
<tasks default="allow">
    <deny name="deploy-webapp"/>
    <deny match="pg-.*"/>
</tasks>
```

- Every task is allowed unless the policy says otherwise.
- `default="deny"` runs only the tasks an `<allow name=""/>` or `<allow match=""/>` names.
- `match` is a regular expression the whole name has to match.
- `readOnly="deny"` or `functional="deny"` refuses that kind of task, for example `<tasks functional="deny">` for a machine the server may only look at. Both kinds are allowed by default, and an `<allow>` naming a task still lets it run.
- A deny always wins.
- The client reads the file again as soon as it changes, so no restart is needed. A policy from before tasks with `<tasks enabled="false"/>` denies them all.

A task the policy refuses says so on the client's Run tab, with **Allow it on this client**. That takes the task's deny out, or adds an allow, and keeps the new policy under `clients/<id>/policy.xml`. It is also written to the client where the server may write its policy. Where it may not (a locked down machine), run this on the machine as root:

```sh
/var/capo/client/bin/capo-client.sh policy update
```

On a client installed before that command was added, use:

```sh
curl -sk https://<server>/install/capo-client-policy.sh | sh -s -- update --dir /var/capo/client
```

It shows what changes and asks first (`-y` doesn't ask), and keeps the old policy as `policy.xml.before-update`.

## Records: what a task's output means

A task's `<records>` make one step's output (the last, unless `step` says) into records: one for each process, port, service or line. The records can be:

- **baselined** on a client: changes since the baseline wait in its Integrity tab to be approved, the way changed files do;
- **checked** by compliance tests' rules.

```xml
<records key="user,program" compare="label" count="false" severity="6000">
    <grammar>Processes = Process+
Process = label user arg+ EOL</grammar>
    <drop where="starts-with(@arg, '[')"/>
</records>
```

The output is made into XML in one of three ways:

- **`<grammar>`**: a grammar for capo's built-in BNF parser, one rule a line. Each word of a line is a token, split on spaces and tabs.
  - A name that isn't a rule becomes an attribute holding its token. `name+` takes the rest of the line.
  - `'text'` in quotes must be there.
  - `EOL` ends a line.
  - Each rule's match is an element named for it. The grammar above makes `<Processes><Process label="..." user="..." arg="..."/>...</Processes>` from `ps -eo label=,user=,args=`.
- **`<regex>`**: a Java regular expression with named groups, tried on each line. A line it matches is a record, and each group `(?<name>...)` is a field. `skip="1"` skips a header line.
- **Neither**: each line is `<record line="..."/>`.

What else shapes the records:

- **`<transform>`** holds an XSLT 2.0 stylesheet run over that XML. Use it to add or reshape fields: the shipped `processes` task works out each process's `program`, so `python3 /usr/sbin/firewalld` is `firewalld`. Its result's root's children are the records, or what `select` picks.
- **`<drop where="..."/>`** leaves out records it's true of. It's an XPath 2.0 test on each record, for example `starts-with(@arg, '[')`.
- **`key`** is the fields that make a record the same one next time. Records with the same key are one, with a count. Left out, the key is all of a record's fields.
- **`compare`** is the fields compared against the baseline. Left out, it's all of them but the key. Leave out what changes every run, such as a pid.
- **`count="false"`** stops a change in how many records share a key from being a change.
- **`severity`** runs from 0 to 10000. 7000 and above counts as high on the Status page.
- **`every`** is how often a client baselining the task runs it again. The default is `1d`.

### The Workbench

Open a task in the [task library](capo:/tasks) and use its **Workbench** tab to build its records against real output:

1. **Some output.** Pick a client and **Run it there**, take a recent run's output, or paste some.
2. **Records.** Choose to parse by grammar, regex or lines. Set the key, compare and drops, and a stylesheet (**Start a stylesheet** gives a starting point). **Preview** shows the records as a baseline would keep them (compared fields are marked), and the XML they're made from, which is what `select`, `drop` and the rules see. **Save** puts the `<records>` into the task file and keeps the rest of the file as it is.
3. **Rules.** Try a compliance rule on the records, and copy the `<record/>` it writes into a test.
4. **Baseline.** Start baselining the task on the chosen client.

### Baselines

On a client's **Integrity** tab, **Task baselines** lists each task baselined there. **Baseline a task here** adds another; it can also be started from a task's Workbench.

The first run's records are the baseline. The task then runs again every `every` while the client is connected, or on **Run now**. A record added, gone, or different in a compared field (or in its count) is a change:

- **Approve checked** or **Approve all** takes changes into the baseline.
- **Approvals** lists what's been taken in, and **Undo** puts it back.
- **Stop** removes the baseline.

The Status page counts these changes with the files' changes to approve.

Baselines are kept under `clients/<id>/task-baselines`. The client's policy has to allow the task.

## In compliance tests

A test's `<task name="..." output="..."/>` check runs a task's steps and checks what they wrote. See [check](element:check).

Rules on a task's records go inside the check:

```xml
<task name="processes">
    <record where="@program = 'sshd'" count="1+" expect="@user = 'root' and contains(@label, ':sshd_t:')"/>
</task>
```

- **`where`** picks records. It's an XPath 2.0 test on each one, for example `matches(@arg, 'jetty')`. Left out, it picks every record.
- **`count`** is how many there should be: `1`, `0`, `1+` or `2-5`. Left out, it's `1+`. Use `0` to say none may be there.
- **`expect`** is what each picked record has to be.
- `@@NAME@@` values are filled in, as in the rest of the test.

The client sends back what the task wrote, and the server makes the records and checks them, so a client needs release 0.1.18.35 or later. A task with no `<records>` gives one record a line, `@line`. Try rules in the task's Workbench first.

The shipped tests [sshd-confined](capo:/compliance/tests/sshd-confined.xml) and `no-unconfined-services` use rules like these.

## Shipped tasks

- `restart-service`
- `webapp-probe`: an application's URL answers with an HTTP status.
- `reload-postgresql`
- `reload-postfix`: postfix check, then postfix reload - after a pushed /etc/postfix/main.cf or master.cf (systemd or SysV init).
- `newaliases`: rebuilds the mail aliases database after /etc/aliases is written. A copy rule or imported file can name a task to run after each push of it (see Configuration).
- `move-capo-client`: moves the client's directory from /opt/capo/client to /var/capo/client (FROM, TO). Detached, since the client stops: it stops capo-client, moves the directory, leaves a link at the old place, rewrites capo-client.sh, config/config.xml's CAPO_DIR and the unit or init script, labels bin/ bin_t for SELinux (systemd refuses to run var_t scripts: 203/EXEC) and starts it. If the client isn't checking in from the new place within 2 minutes, it puts everything back. The run ends before the move; the move's log is /var/tmp/capo-client-move.log.
- `disk-usage` (read-only): where a filesystem's space goes under PATH (default /): its filesystem (df), every directory under it on the same filesystem of 1 MB or more with what it holds in all (du -x), and the files deleted but still held open there. The Files tab's **Sizes** runs it.
- `file-label` (read-only): a path's SELinux label (ls -dZ, and what's directly in a directory), the one the policy says it should have (matchpathcon), and where they differ (restorecon -n -v, which changes nothing).
- `named-checkconf` (read-only): checks named.conf and loads every master zone it names (named-checkconf -z), in named's chroot when it has one - each zone's serial, or what's wrong with it.
- `reload-named`: the same check, and only if it passes rndc reload - after a pushed named.conf or zone file.
- `yum-clean`: frees yum's (or dnf's) cache under /var/cache (yum clean all, and what's left of old repositories there); nothing installed changes.
- `truncate-log`: empties a log file in place (PATH), so its space comes back at once even while a process still writes it - deleting it wouldn't until that process let go.
- `named-dynamic-zone`: copies a zone's file (ZONE) into named's dynamic/ directory, owned by named and labelled named_cache_t, so it can take dynamic updates without named_write_master_zones; the original stays, so pointing named.conf back at it undoes it.
- `graylog-alerts` (read-only): on a Graylog server, from its MongoDB - each alert (event definition) with its query, streams and notifications, each notification with whom it emails, when each alert last ran and each notification last sent, and Graylog's own warnings.
- `grow-root`: after a VM's disk was made bigger, grows / to fill it, online: rescans the disk, grows the root partition to the disk's end (growpart; it installs cloud-utils-growpart if missing), then on LVM the PV and the root LV (lvextend -r, all the VG's free space), else the filesystem (xfs_growfs / resize2fs). The partition must be the disk's last. GROW=no only shows the layout and the space not in any partition.
- `set-hostname`: sets the machine's hostname (HOSTNAME), kept across reboots - hostnamectl, or on EL6 hostname, /etc/sysconfig/network and /etc/hostname. If the name doesn't resolve afterwards it's added to /etc/hosts (127.0.1.1; the old file kept as /etc/hosts.capo-before-hostname), because Java looks it up. The client reports the new name from its next request, and capo shows it under it.
- `label-capo-client`: labels the client's bin/ bin_t (DIR, default /var/capo/client) so systemd may run capo-client.sh when SELinux enforces - a semanage fcontext rule, or chcon where semanage isn't there or fails (a full relabel undoes chcon: run it again then). For a client whose labelling during the move or install didn't take. Nothing is restarted.
- `install-server-package`: installs an rpm in the server's public files' `packages/` (FILE, its SHA256, the server's WEB_PORT): fetched over https from the server the client's config names (over its plain http port, HTTP_PORT, when https fails), checked against its SHA-256, installed with dnf or yum (again with the repositories off if that fails, for a machine that can't reach them), then removed from /var/tmp/capo-packages. Packages runs it for a package from the capo server.
- `systemd-reload`: runs systemctl daemon-reload, so systemd takes in a unit file just written (it starts, stops and restarts nothing). Set it to run after a pushed .service or .timer.
- `reload-service`: has a service read its configuration again (SERVICE): systemctl reload-or-restart, or SysV's reload. For sshd, `sshd -t` checks the configuration first, and nothing's reloaded if it's wrong. After a pushed sshd drop-in, rsyslog.conf or auditd.conf: `after="reload-service SERVICE=sshd"`.
- `reload-nftables`: `nft -c` checks the whole configuration (CONF, default /etc/sysconfig/nftables.conf), then `systemctl reload nftables` replaces the rules in one step. A mistake leaves the loaded rules as they were.
- `augenrules-load`: after a file in /etc/audit/rules.d, builds and loads the rules. Where they're locked (`-e 2`) it says they load at the next boot.
- `sysctl-load`: `sysctl --system`, after /etc/sysctl.conf or a file in /etc/sysctl.d.
- `authselect-apply`: after a file in an authselect profile, writes /etc/pam.d and nsswitch.conf from it. If PROFILE (default `custom/hardening`) is already selected it runs `authselect apply-changes`; otherwise it selects it with FEATURES and keeps a backup of what was there.
- `dconf-update`: rebuilds the dconf databases after a file in /etc/dconf/db/*.d.
- `update-crypto-policies`: applies the policy /etc/crypto-policies/config names. Services already running keep the old one until they're restarted.
- `network-apply`: after a pushed `primary.nmconnection`, brings it up on INTERFACE. If it doesn't come up, or GATEWAY doesn't answer a ping within about 30 seconds, it goes back to the interface's old connection and primary won't come up at boot. When it works, the old connection is kept but won't come up at boot.
- `grub-password`: writes /boot/grub2/user.cfg from the vault's grub-password entry ENTRY (default `grub`), so editing a boot entry or the kernel command line asks for the password. Booting doesn't.
- `ssh-keys`: writes ACCOUNT's ~/.ssh/authorized_keys from the vault entry `ssh-ACCOUNT`, exactly those keys, with the old file kept beside it.

### Vault values

A step can use a vault entry as `@@vault:name@@` (Admin > Vault). The value never goes in the command:

- the command has `$CAPO_VAULT_NAME`, and the value is in the step's environment;
- the value is blanked out of anything the step writes;
- a client release from before the vault stops the step rather than run it without the value.

Anyone who may change the library's tasks could write a task that sends a value somewhere else, so give that permission only to people who could see the secrets anyway.

These four only look, and have records ready for baselines and rules:

- `processes` (`ps`): each program and user, with its SELinux context.
- `listening-ports` (`ss`): protocol, address, port and program.
- `enabled-services` (`systemctl`): each service unit and its state.
- `kernel-modules` (`lsmod`).

These only look too, and are what the hardening tests in Compliance check:

- `oscap-eval`: OpenSCAP evaluates a SCAP Security Guide profile (PROFILE, default `cis_server_l1`; `list` lists the profiles). Each rule is a record: `rule` (its id without `xccdf_org.ssgproject.content_rule_`), `result` (pass, fail, notapplicable...) and `title`. FIX, a comma-separated list of rules, prints oscap's own remedy for them, and nothing runs. It needs openscap-scanner and scap-security-guide.
- `audit-loaded`: what auditd enforces now. `auditctl -s`'s status is records of kind `status` (`enabled 2` means locked), and each loaded rule is a record of kind `rule`.
- `nft-ruleset`: the nftables rules loaded now, a record a rule: `family`, `table`, `chain` and `rule` (addresses as numbers). A base chain's policy and hook is a record too, for example `policy drop hook input`.
- `nft-names`: each host name the nftables configuration uses, and whether /etc/hosts alone gives its address (`from` files or none). nftables loads before DNS at boot.
- `sshd-effective`: `sshd -T`, each setting as sshd puts it together from all its files and defaults.
- `network-facts`: the machine's network as it is, as NAME=value records with the names Settings uses: HOSTNAME, INTERFACE, IPADDRESS, PREFIX, GATEWAY, DNS, SEARCH and CONNECTION.
- `modules-blocked`: for each module (MODULES), what `modprobe -n` would do (`false`, `true`, `loads`, `none`), whether it's blacklisted, and whether it's loaded.
- `local-accounts`: each account's uid, shell, groups, password state (set, locked or empty, never the hash) and its ageing from /etc/shadow, with today's day number.
- `ssh-authorized-keys`: each authorized_keys file in a home: its account, owner, mode and number of keys. The keys aren't shown.
- `mounts`: `findmnt`, each mount point's type, source and options.
- `file-stat`: each path (PATHS, globs allowed): mode, owner, group, SELinux label and kind (file, directory, link, missing). Use it for directories and files no rule manages.
- `package-verify` (PACKAGES): the package manager's check of the packages' files (`rpm -V`, `dpkg --verify`): a line for each file that isn't as installed - its flags, `c` for a config file, the path. Compare's **Check the left's files against its packages** runs it. Read-only.
- `rpm-verify`: each path compared with the package it came from (`rpm -V` flags, `same`, `unowned`, `missing`). It shows which files a machine's setup changed. Some files show `same` whatever their content (`/etc/hosts`, `/etc/crypto-policies/config`, `journald.conf`), because their packages don't verify it.

### AIDE

Five tasks run AIDE and keep its database on the server, where the client can't change it:

1. `aide-install` installs AIDE with `dnf`, `yum` or `apt-get`, if it isn't installed already.
2. `aide-init` builds the database (`aide --init`), puts it in place, and stores it on the server.
3. `aide-check` puts the stored database back if the client's differs (see `IF_DIFFERENT` below), then runs `aide --check`. Each added, removed or changed path is a record (`change`, `path`, and AIDE's summary of what changed), so the Workbench, a baseline or a compliance rule can use them. AIDE finding differences isn't a failure; an error from AIDE (exit 14 and up) is.
4. `aide-update` accepts what AIDE found: it checks, writes a new database (`aide --update`), puts it in place, and stores it. Its records are what was accepted. Run `aide-check` first and look at what it found.
5. `aide-store` stores the client's database as it is now: for one built by hand, or to keep the client's.

Their values:

- `CONFIG` - `/etc/aide.conf` (`/etc/aide/aide.conf` on Debian).
- `DATABASE` and `NEW_DATABASE` - where the configuration's `database_in` and `database_out` are: `/var/lib/aide/aide.db.gz` and `/var/lib/aide/aide.db.new.gz`.
- `AIDE` - the program, `aide`.
- `IF_DIFFERENT` - `restore` (the default), `stop` or `client`. It decides what `aide-check` and `aide-update` do when the client's database isn't the one stored.

Set different values for a tag or client in `configuration.xml`. `/etc/aide.conf` itself can be kept in the library with a copy rule.

Two more only look at how the machine runs AIDE itself - from its own timer or cron, so it goes on checking without capo - and never run it:

- `aide-schedules`: each place the machine schedules AIDE, a record each - a systemd timer whose service runs `aide` (directly, or through a script such as `/var/aide-nightly-check`), or a cron entry that does (`/etc/crontab`, `/etc/cron.d`, root's crontab, `cron.hourly`/`daily`/`weekly`/`monthly`). Its fields: `kind` (timer or cron), `where`, `runs`, `when`, `often` (daily, hourly, weekly, monthly or other) and `on` (yes, or why not).
- `aide-last-run`: the machine's last run, one record - `source`, `finished`, `hours` ago, `exit` and `outcome` (no differences, differences found, error, unknown or never). With a timer it's the service's last exit (AIDE's 1 to 7 are what it found; 14 and up is AIDE failing), and the output shows what `systemctl status` keeps of the run; without one, AIDE's newest report in `/var/log/aide`, and cron's log lines for it.

Checking every day is a compliance policy's job: the shipped `aide` policy holds `aide-installed`, `aide-scheduled-daily` (exactly one schedule, daily: none and it never runs, a timer and a cron entry and it runs twice), `aide-ran-recently` (the last run in `HOURS`, 26, and it worked) and `aide-database-stored` (the client's database is the one stored on the server). Apply it to every client or to tags, with `every="1440"` to check once a day (see [Compliance](page:compliance)).

`GET /api/tasks/<task>/file` gives a library task's file, and `POST /api/tasks/<task>/file` (`content`) saves it as a new version. The file has to be a `<task>` of that name, its records have to work, and it has to load, or the old version stays. `POST /api/tasks/<task>/shipped` puts a shipped task back as this capo ships it, also as a new version. A shipped task changed in a newer capo doesn't reach an existing server on its own, because only missing ones are copied in.

A newer capo's new shipped tasks and tests are put in the library at its first start. One you delete stays deleted; `configuration/shipped.xml` lists what's been shipped.
