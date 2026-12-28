# Capo System Manager Overview

## What does Capo System Manager do?

Capo System Manager provides reusable system, network, service and command line templates to assist system administrators in the set up, maintenance and documentation of their computer networks.

## What is Capo System Manager?

Capo is a Java and XML based, template driven, extensible, system configuration program. Its purpose is to configure any UNIX, Windows or Macintosh system based on a collection of system, network and service templates located on a central server. It consists of a Java based server component, and one Java based client component per controlled system. The Capo server uses an XML based language to issue commands and copy files to and from remotely controlled systems, as well as perform other tasks and gather remote information.

## Why templates?

Capo's use of templates allows for standardization of configurations across a large collection of systems. Capo is designed on the principle that most systems are configured in the same basic fashion and are then differentiated from each other to provide a set of specific services. So most systems can be viewed as adhering to a basic system template, with specific network and service templates layered on top of that. When there are just a few systems an administrator can keep track of most of the information needed to configure and maintain them, but as the number of services grows that gets harder, even with excellent documentation.

## How does Capo make changes to my network easier?

A change to a system, network, service or command line template on the server propagates to each client using that template. Clients check in with the server at the interval you choose.

**Applying updates.** Maintaining secure systems often means the same patch on every server that needs it. With Capo the client checks in, finds what it needs, installs it and reports its success or failure. Today the Packages pages do this from the server: check each client's updates, apply them (all, or the ones ticked) to one client or a tag's, and reboot when a new kernel needs it.

**Replacing systems.** As systems age, new ones replace them but need the same services installed and configured. Capo lets the new system use the templates the old one did - and compare the two, file by file and package by package, before the old one goes.

**Different networks.** Template values (`@@NAME@@` in configuration files, `${name}` in scripts) let systems on different networks use the same system, network and service templates and still get their own network's settings.

## How does Capo help with documentation of the network?

As auditing and standardization grow, so do the number of systems and the difficulty of maintaining and documenting them. Capo's templates are centralized, self documenting descriptions of systems and services. Capo can run a command, parse its output, append it to an XML document and keep it centrally, so it is easy to document what was run, to what effect.

The point of Capo is to **capture configuration states**: when something is fixed on a machine, the fix is kept as configuration so it can be reused, applied to the next machine, and checked for.

## What Capo does now

- **Status** - each client's updates waiting, changes since its integrity baseline, configuration files in place, policy tests passing and services that failed (and how many are as its configuration policies say), with its address, uptime, load, memory and disks.
- **Integrity** - Tripwire/AIDE style baselines of a client's files under a policy; scans on a schedule (a day, unless a policy says); changes approved (or not) by a person; a client compared with another.
- **Configuration** - library files (with `@@NAME@@` values) pushed to every client, tags or one client, and checked for being in place.
- **Packages** - installed packages read, compared between clients, updated, removed and made to match.
- **SELinux** - a client's SELinux: whether it's enforcing now and at boot, its booleans (and which are changed from default), what it has denied - grouped, with audit2allow (the rules that would allow them, as a module's .te when named) and audit2why on ticked ones, only shown, nothing installed - and its policy modules (those added on the machine, or all). It changes them too, each pressed twice where it matters: enforcing or permissive **now** (setenforce, until the next boot) and **at boot** (`SELINUX=` in /etc/selinux/config; on from disabled asks for a relabel), the ticked booleans on or off (until boot, or with -P at boot too), and the ticked modules enabled, disabled or removed. Its **Library** sub-tab is the server's library of module sources, kept versioned in the configuration library as `selinux/<name>.te` (with `<name>.if` and `<name>.fc` for one in the reference policy's style - `policy_module(...)`, as `sepolicy generate` writes them): **Import from the machine** takes in a .te, or every .te in a directory (/root), with the .if and .fc beside it; **+ New module**, or a module's name, opens its source - **Check it builds** builds it on the machine and installs nothing (checkmodule and semodule_package for a plain .te, the devel Makefile for the reference policy's style, which needs selinux-policy-devel there), **Install** installs it there (semodule -i, then restorecon on what its .fc labels), **Save to library** keeps it (each changed file a new version; **history** shows them). Tick library modules to **Install here** or **Delete from library**; each row says whether it's installed on this machine. audit2allow with a module name opens its output in that editor. Configuration policies can say its mode, booleans and modules (Configuration > SELinux): each view shows **Policy says**, **Apply policy** puts the ticked ones so, **Import SELinux** takes in how it is now, and what's changed here for good (at boot, -P, Install) is said in its own policy too. Its **Trace** sub-tab follows a service - or a domain (each domain on Denials is a link to it) - back to where its domain comes from: systemd (init_t) runs the program the unit starts; that program's label, and the policy's rule for it (shown when sesearch, setools-console, is there), decides the domain; then each process the service runs, as a tree, and whether it kept its parent's domain; beside each its denials since boot and what looks wrong - a program labeled otherwise than the policy says (**Put the label right**: restorecon, pressed twice; the service gets its domain at its next start), unconfined (unconfined_service_t), still in init_t, a permissive domain, commands run without a domain of their own (execute_no_trans). Below: the commands each domain's denials show, a link to those denials on Denials (for audit2allow), and the module said to be for it (wazuh_control for wazuh_control_t) - installed here, in the library. Commands that ran and ended (netstat) are in the tree too. A process with denials opens (+/–) to them, one kind a row in the same tree: what it was denied (as `target:class { permissions }`; the rule that allows it in its tooltip), the path, how often, what audit2why says now (**allowed now** - a module already allows it, and it can't be ticked - no rule allows it, or a boolean that would), and what to be careful of (powerful capabilities, shadow / security files, a command run without a domain of its own). Tick the ones to allow (**tick the plain ones** ticks those no rule allows with nothing to be careful of); **label it…** on a path and **give it a domain…** on a command run without one, or **start it in a domain…** on the program the unit starts, add to the change too. The **Change a module** box shows what the module said to be for the domain (or one picked) gains - the allow rules (with their gen_require), labels as .fc lines (a new type declared as a file type), and start domains (a new one is permissive at first: a type and entry type with init_daemon_domain when systemd starts it, or domtrans_pattern from the domain that runs it) - its version bumped. **Check it builds** builds it there, **Save to library** keeps it, **Save and install here** (pressed twice) saves it, installs it (restorecon on what its .fc labels) and traces again, so what it allows shows as allowed now. A domain for a service is set by its module: a type with an entry point, and its .fc labeling the program (installing it runs restorecon). Compliance can check it: `<service name="wazuh-agent" domain="wazuh_control_t"/>`. Needs SELinux > Change SELinux, and the client's policy's `selinux` switch (on when left out).
- **Compliance** - a library of tests (files, packages, services, processes, tasks' results) chosen into policies, XCCDF/OVAL style.
- **Tasks** - a library of named steps (restart a service, reload a database) run on a client from its page or on a schedule; the only way commands run on a client, allowed or denied by name in its policy.
- **Releases** - the client software itself published, pinned per client or tag, and updated on demand.

## The page's address

The address in the browser says where you are and what you're looking at, so it can be bookmarked, reopened, or sent with a problem report: the node's path, then `tab` (the tab showing), `view` (a view inside it - Compare's "Files with its packages", Integrity's "Changes to task output", Compliance's shown results as `fail,error`, Configuration's Policies), `item` (the file, task, policy or change picked) and `with` (what it's compared with, or Details/Content). For example `/clients/capo.client.10?tab=Compare&view=Files+with+its+packages&item=/etc/sysconfig/iptables`. Opening such an address shows the same thing again.

Clients are named by hostname everywhere on the page. Their ids (capo.client.10) are shown only when asked for - User menu > Show client ids, remembered in this browser - or when two clients share a hostname, to tell them apart. The address still uses the id.

## Is Capo extensible?

Capo's extensibility exists on three levels. The simplest is a library of custom command line output parsers and templates using XSLT and regular expressions: almost any output or file can be parsed so automated decisions can be made, whether or not Capo knows it. Since Capo runs commands from the system shell, scripts already in use can be used and kept wherever the administrator chooses. Any of Capo's elements or content can be kept in separate files and included anywhere, so a system can be as modular as you like.

The second is plugins. Custom Java control elements can add functionality on the server and the client. Capo exposes its storage, transport, data model, XML parsing and control APIs to every plugin.

The third is that Capo is open source under the LGPL. A Java programmer has all of the source and can change it as they see fit. There is no vendor lock-in.

## Other concepts and features

- **Other data sources** - Capo can use any resource on a filesystem or the web, knowing which client is asking, to provide client specific configuration. For example, a VPN server with a key named for each client: one line finds and copies the right key to the client, one more restarts the VPN if needed.
- **Data aggregation** - information from clients can make configuration files for other clients: DNS entries, routing tables and so on, built from what the other clients reported.
- **Delegation** - Capo can be a client and a server at once, so one Capo server can manage another, spreading the load. This also gives redundancy and failover.
- **Failover** - clients can have a list of servers and check in with the first available. They needn't hold the same information, so one can keep a client in a degraded state until its primary server is back.
