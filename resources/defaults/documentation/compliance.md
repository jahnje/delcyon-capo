# Compliance

Compliance checks that machines are what they should be, by looking. It's apart from configuration: what a configuration policy says - its files, packages, services and SELinux - is checked under Configuration (Configuration > Services and the rest, or a client's Configuration tab), and doesn't show here. The [library](capo:/compliance) holds two kinds of file:

- **Tests**, under `compliance/tests`. Each holds checks: a file's contents, a package, a service, a process's user and SELinux context, SELinux's mode, a boolean or a policy module, or a read-only task's output and records (see [Tasks](page:tasks)).
- **Policies**, under `compliance/policies`. Each chooses tests and gives their parameters values. A policy applies to the clients it names (`clients`), to clients with its `tags`, or to every client (`all="true"`).

Tests run on a schedule, or when you click **Check now**. A check only looks. How often: a policy's `every` (minutes; `0` not scheduled). Where several of a client's policies say, its own (`client-<id>`) wins, then one naming it, then a tag's, then every client's; as closely aimed, the higher `priority`. None saying: the server's `STATUS_CHECK_HOURS`. A client's **Status** tab shows its schedules and which policy set each (see [Configuration](page:configuration), *Schedules*).

## And, or, xor

Every check in a test has to pass. To say otherwise, group checks; groups nest.

- `<and>` passes when every check in it passes. Use it inside an `<or>` or `<xor>`.
- `<or>` passes when at least one check in it passes.
- `<xor>` passes when exactly one check in it passes. Two passing is a failure: two firewalls fighting over the rules, say. (OVAL's XOR means an odd number pass; for two checks it's the same.)

When none of an `<or>`'s checks pass, it fails if one of them failed, and couldn't be checked if none could be. The [firewall test](capo:/compliance/tests/firewalld-running.xml) is one:

```xml
<or>
    <service name="firewalld" enabled="true" active="true"/>
    <service name="nftables" enabled="true" active="true"/>
    <service name="iptables" enabled="true" active="true"/>
</or>
```

## Services

A `<service>` check asks systemd (`systemctl is-enabled` and `is-active`). On a machine without systemd it asks SysV init instead:

- running: the `/etc/init.d` (or `/etc/rc.d/init.d`) script's `status` exits 0;
- at boot: `chkconfig` where there is one, otherwise a start link (`S..name`) in the default runlevel's `/etc/rc<n>.d`.

What was seen then says it was started by SysV init. A SysV script on a systemd machine is answered by systemd.

## SELinux

Three checks look at SELinux. Like services, they need the client's policy to allow on-demand requests, and they only look.

- `<selinux mode="enforcing" boot="enforcing"/>`: its mode now (`enforcing` or `permissive`, `disabled` when it's off) and at boot (`SELINUX=` in /etc/selinux/config). Say either or both.
- `<boolean name="httpd_can_network_connect" value="on" boot="on"/>`: a boolean on or off now, and at boot (what `setsebool -P` made it). At boot is read with `semanage boolean -l`, which needs policycoreutils-python-utils and capo's client running as root; it isn't asked when `boot` is left out.
- `<module name="wazuh_control" enabled="true"/>`: a policy module is installed (`installed="false"`: it mustn't be), and enabled or disabled.
- `<service name="wazuh-agent" domain="wazuh_control_t"/>`: the domain a service runs in: its main process's, or for one that forks without saying its main process the processes in its cgroup (systemd only; client release 0.1.18.52 or later). Seen as its domain (several, comma-separated, when they differ), or "not running".

The shipped `selinux-boolean-on`, `selinux-boolean-off` (parameter `BOOLEAN`) `selinux-module-installed` (parameter `MODULE`) and `selinux-service-domain` (parameters `SERVICE`, `DOMAIN`) tests use them. `selinux-enforcing` reads the files instead, so it works on any client release. To put a failure right, use the client's SELinux tab, or have a configuration policy say it (see [Configuration](page:configuration), *SELinux*): compliance looks, configuration puts it so.

## A client's Compliance tab

- **How compliant it is.** The share of its tests that passed, overall and for each policy. A test that couldn't be checked counts against it.
- **Policies and tests for it.**
  - Each policy shows whether it applies here, and how: named, by a tag, or every client.
  - **Assign** names the client in the policy, and **Take it off** removes that name. A policy that also applies by a tag or to every client still applies.
  - **Tests for it alone** are library tests checked on this client only, beside its policies' tests. They're kept in a policy of its own, `client-<id>`. Use **Add the test** and **Remove**. A test with parameters shows a field for each, beside the list when adding it and on its row after: one left blank takes configuration.xml's value for the client, else the test's default (shown greyed in the field; *needed* when there's none). **Save values** changes them for a test already there. The API takes them as `values` in the body: `POST /api/clients/<id>/compliance/tests/<test>` with `{"values": {"MODULE": "wazuh_control"}}`.
  - Its policies' tests ignored on this client are listed here too, with **Stop ignoring**.
- **Its tests, one by one.** A tree table, like the tree on the left: each policy, its tests, and each test's checks with what was seen. Click a row's box to open or close it; tests that didn't pass start open. The buttons above it filter the tree: **All**, **Passed**, **Failed**, **Couldn't be checked** or **Ignored**, each with how many. Each test has one button:
  - **Remove**, for a test added for this client alone: it's taken out of its own policy.
  - **Ignore**, for a policy's test: it isn't run on this client (`<skip name="..."/>` in `client-<id>`). The policy still runs it on its other clients.
  - **Stop ignoring**, for an ignored test: it's run here again.

Changes apply at the next check. Click **Check now** to see them straight away.

## Files stored on the server

`<stored path="..."/>` passes when the client's copy of the file is the one a task stored on the server for it (a task's `<store>`). The server checks it: it reads the client's copy and compares sha256s. It fails when they differ, when the client's is gone, or when nothing is stored yet. The shipped `aide-database-stored` test uses it for AIDE's database. The shipped `aide` policy holds it with `aide-installed`, `aide-scheduled-daily` and `aide-ran-recently`: AIDE installed, run by the machine itself once a day (a timer or cron, not both), and its last run worked - capo only looks (see AIDE in [Tasks](page:tasks)). It's applied to nobody until you choose clients or tags. Its result says when the stored copy was made. Put a failure right with `aide-check`, which puts the stored database back, or with `aide-store` if the client's is the one to keep.

## Tests that use tasks

A test's `<task name="..."/>` check runs a task from the library. Only read-only tasks (`kind="read-only"`) run for a test. The client's policy has to allow the task, and can refuse all read-only tasks with `<tasks readOnly="deny">`.

## Hardening tests

These shipped tests check a hardened server. They're generic: their parameters carry a site's choices, and a policy gives the values (`<test name="..."><value name="..." value="..."/></test>`).

- `oscap-profile-passes` (PROFILE, EXCEPTIONS): no rule of a SCAP Security Guide profile fails, except the rules EXCEPTIONS names (a regular expression). Each exception is a decision, and the policy holding it is the place to say why. It uses `oscap-eval`, which takes a few minutes.
- `audit-rules-immutable` (MIN_RULES, BACKLOG) and `audit-rules-watched`: the audit rules loaded in the kernel, not their files. They're locked (`-e 2`), there are enough of them, and each kind of event is watched, by its key.
- `kernel-cmdline-audit`: the running kernel has `audit=1` and an `audit_backlog_limit`, and nothing turns SELinux off.
- `crypto-policy` (POLICY): the system crypto policy in force.
- `nftables-running`, `nft-default-drop` (OUTPUT_POLICY) and `nft-ssh-only-from` (SOURCES, PORT): check the firewall as loaded. `nft-names-in-hosts` says every host name the rules use is in /etc/hosts. nftables loads before DNS at boot, and one name it can't resolve keeps all the rules from loading.
- `nft-port-open` (PORT, PROTOCOL, CHAIN, SOURCES): a service's own test. Put it in the service's policy with its port.
- `sshd-hardened` (PASSWORD_AUTH, TCP_FORWARDING, ALIVE_INTERVAL, ALIVE_COUNT): sshd's settings as `sshd -T` gives them, whichever file sets them. ALIVE_INTERVAL and ALIVE_COUNT of 0 ask for no keepalive (el10-cis: GAL keeps ClientAliveInterval 0).
- `accounts-no-empty-passwords`, `accounts-only-root-uid0`, `accounts-password-aging` (MAX_DAYS, MIN_DAYS, MIN_UID), `ssh-authorized-keys-private` (ROOT_KEYS): whoever the machine's users are.
- `mount-options`, `kernel-modules-blocked` (MODULES), `cron-locked-down`, `grub-config-private`: any disk layout, and whichever file blocks the module. A filesystem or file the machine hasn't got isn't asked for.
- `rsyslog-forwards`: rsyslog forwards everything to the client's `LOG_TARGET`, from its network tag. A client with no `LOG_TARGET` is an error: it has no log server.
- `network-matches`: the machine's address, prefix, gateway, name servers and hostname are what its settings say. A setting it doesn't have is an error: it hasn't been given its network yet.
- `grub-password-set`: GRUB has a password (`grub-password`, from the vault).
- `wazuh-agent-running`, `hostname-set`.

## Saving tests and policies by the API

`GET /api/compliance/tests/<test>` and `/api/compliance/policies/<policy>` give a library test's or policy's file. `POST` with `content` saves it as a new version. The root has to be a `<test>` or `<policy>` of that name and fit the schema, or nothing's saved. Changing tests needs the library's compliance permission.
