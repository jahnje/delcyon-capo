# Packages

A client's **Packages** tab lists what's installed, read with the machine's own package manager (rpm or dpkg). Each list read is kept, so you can compare machines. A client's **Compare** tab compares three things; pick one at the top: **Files and directories**, **Packages with another client's**, or **Files with its packages**.

**Files and directories** lists what differs between two sides, how each differs from the right side's (**Differs**: content, perms, type or link - hover for the detail), and the Files tab's columns for the source (left) machine - Managed (imported, or a copy rule), Package, Configuration, Integrity and Compliance, saying not managed, no changes or no tests rather than nothing. It fits the width - a cell too long for its column ends in ... (hover for all of it), and beside an open path's panel the list keeps just the path and how it differs; long lines in the panel wrap. Click a path for its panel (a spinning icon says it's being read): **Properties** (owner, group, mode, size, hash...) and **Content** (the diff) in tabs, opening on the one that differs - then the source (left) machine's file against what it's kept to, a tab each, marked ✓ or ≠: **Configuration** (the library's file, filled in for it, or its imported copy), **Package** (its package's own copy), **Integrity** (its baseline - what Baseline or approving would replace) and **Compliance** (the tests that look at it); each shows the diff, or the file when there's nothing to diff it against or they're the same. They're read when first opened (Read again reads again); and Import, Baseline and Push for either side; Push can run a task there **then** (newaliases after /etc/aliases - see Configuration). Its buttons: maximize (the panel gets the width and height, the list hidden) and close. **Compare with...** on the Files tab fills in that client and path, and the client last compared with on the right - Compare runs it.

## Moving what's set up on one machine to another

To build a new machine and move an old one's services onto it - not upgrade it - compare the two with **Files and directories**: the old one on the left, the new one on the right, both **now**, and the directories where its setup lives, comma separated (`/etc, /opt, /usr/local, /srv, /var/www, /home, /root, /var/spool/cron`). Then **Check the left's files against its packages**:

- It looks up which package each path only on the left, or different, is from, in the copy of the left machine's package database the server keeps (see *The package database the server keeps*, below), and checks each against what its package installed - by sha256, or by md5 for EL6's packages, from the listing's own digests. Only paths that can't be told that way - a listing from a client before release 0.1.18.74, which takes no md5 - are asked of its package manager (`rpm -V`, `dpkg --verify`: the read-only `package-verify` task, which its policy has to allow), and only their packages. Nothing changes on either machine.
- What's just as its package installed it is left out - a stock file differs between an EL6 and an EL10 machine only because their packages do. That goes for what's only on the right too, checked against the right's own packages: the new machine's EL10 files aren't listed one by one. **just as its package installed them** brings them back.
- What's left is what was made or edited on the left: **Package** says *no package*, or *≠ its package* with the package manager's flags (S size, M mode, 5 contents, U owner, G group, L link; *config* for a config file). Machine-specific files - ssh host keys, network settings, hostname, fstab - stay in: they're part of what has to be looked at.
- What a tool makes from other files - alternatives' links, SELinux's compiled policy store - is left out too: **made by a tool** brings it back. SELinux's `.local` files are people's changes, and stay.
- **For** groups them by what they're for: *service x* when one of the left's services is named in the path (/etc/init.d/gal-web, its run levels' S99gal-web, /opt/gal-web/..., smb.conf), else *package x*, else *no package:* where it is. Click one to see only those.
- Above them: the left's enabled or running services the right hasn't got or doesn't enable, and the packages whose files the left changed that the right hasn't installed (by name - an EL6 and an EL10 machine's versions never match).

A service can live outside the directories compared - an application server under /var, say. When the left's init script or unit for a service is a link to somewhere that wasn't compared, the check says where (*gal-web: /var/jetty-6.1.15*): add it to the paths and compare again.

A network filesystem mounted on either machine (NFS, CIFS...) isn't walked into unless the path compared is inside it - see the Integrity tab's **Filesystems**.

Click a path for its panel, as always, to see both sides and the diff. `POST /api/compare` (`left`, `right`, `paths`, `origins=true`, `installed=false`, `generated=false`, `onlyRight=false`) gives the same list.

### Rolling up, and deciding as you go: compare policies

A directory only on one side is one row - *only left - 6,540 under it*, what's under it by where it came from in its tip - unless **roll up a directory only on one side** is unticked. **open** lists what's under it (its own directories rolled up in turn); **roll up** puts it back.

Going through the list, each row's **Decision** column marks it - and everything under it:

- **leave out**: not part of the move (junk, the machine's own). It's taken off the list; **left out by the policy** shows them again, struck through.
- **import**: to be taken into capo's library and managed from there.
- **copy**: to be copied across as it is.

**×** takes a decision back. A row marked by a decision above it says which (*copy (/var/jetty-6.1.15)*), and can be marked differently itself: the path's own decision beats its directory's, and the closest directory beats one further up; a glob comes after them.

The decisions are kept in a **compare policy**, with what's compared (both machines, the paths, where they're read from) and whether directories roll up - pick it in **Policy** to compare again without deciding again. **Save as a policy** names one; the first decision without one makes one for the two machines (*web.gal to a10web*). Picking a policy fills in its sides; Compare compares them, and keeps what's chosen in it.

**+ Decisions** lists them - all, or just one mark: the import and copy lists are what has to come across in the end - with how many of this comparison's paths each marks, **take back**, and a way to add one by path or glob: `/mnt/web/**/._*` and `**/.DS_Store` (Mac leftovers), `/var/cache`. A leave-out can be limited to what differs in just some things - **only** `mode owner group` under /mnt/web leaves out the files whose owners differ because the new machine's users do, and still shows those whose content differs.

A directory left out whole, with nothing under it marked import or copy, isn't walked the next time - the client's told it as a stop point.

Only a list: nothing on either machine changes. Policies are kept in the repository (`compare/policies`), seen and changed by anyone who can see both machines. The API: `GET /api/compare/policies`, `GET`/`POST /api/compare/policies/<name>` (`left`, `right`, `paths`, `source`, `rollUp`), `POST /api/compare/policies/<name>/decide` (`mark`: leaveOut, import, copy or none; `path`; `only`; `note`), `POST /api/compare/policies/<name>/rollUp` (`path`, `rollUp`: true, false, default), `POST /api/compare/policies/<name>/delete`; `POST /api/compare` with `policy` compares with it - each path's `mark` and `decidedBy`, rolled-up rows' `under`, and each decision with how many it `marked`.

## One machine's packages beside another's

On the Compare tab, choose **Packages with another client's**, pick the other client and click **Compare packages**. It uses each one's last list read (tick **read both lists now** to read them first). It lists the packages only one of them has, and those at different versions; tick or untick each kind, and filter by name.

To make them match, tick the packages to change (the box in the header ticks every one shown), then **Make *other* match *this***, or **Make *this* match *other***. It plans what the machine that changes needs: installs at the other's exact version, upgrades or downgrades to it, and removals of what the other hasn't got. **Preview** asks its package manager what it would do, changing nothing; **Apply** (pressed twice) does it, as root, with its output as it runs, any question the package manager asks put to you, and **Save output**. When it's done, both lists are compared again.

The Packages tab is for one machine on its own, in one table: each package with the version installed and, when there's one, the version it updates to. Above it, how many are installed and how many have updates, as last checked - by **Check for updates** here, its Status tab, or **Check them all now**, and after every change to its packages (wherever it's made: here, Group updates, a configuration policy or the API), which also says whether it needs a reboot now - and when. **Show** narrows it to those with updates, those up to date, or those found to install; the filter box narrows it by name, version, vendor or summary. **Find to install** searches its repositories for the same words (by name, or by a file or capability provided): what's found and not installed joins the table, first. The packages the capo server makes available itself - the rpms in its public files' `packages/` (Library > Public files; the BellSoft Java new clients install is there) - are always offered, as **capo server** in the Vendor / repository column, for a machine of their architecture that hasn't them; a policy's package editor lists them too, under the name box. Installing one - here, by Apply or auto-update of a policy saying it, or by the API - runs the shipped `install-server-package` task first: the client fetches the file from the server's /public over https (the address it reaches the server at, from its config/config.xml), checks its SHA-256, and installs it with dnf (yum on EL6/7), its dependencies from its own repositories. The task has to be allowed by the client's policy. A server package wins over a repository's of the same name. Tick rows, then **Update checked**, **Remove checked** or **Install checked** - each says how many ticked rows it applies to - or **Update all**.

## The package database the server keeps

Which package a file is from, and how that package installed it, is looked up in a copy of the client's package database the server keeps: every file of every installed package, with its digest, mode, owner, group, link target and what `rpm -V` checks of it (`%verify`, `%ghost`). The client sends it once - a minute or so on an old machine, a few MB - and again only when what's installed has changed: the server asks for a fingerprint of what's installed (each package and when it was installed) at most every ten minutes. So Compare's origins, **Files with its packages** and Integrity's **Look up packages** don't run rpm on the machine for every batch of files, and a second look at 97,000 files is lookups on the server.

- EL6's packages give md5 digests, so on a machine whose packages do, scans and Compare's listings take an md5 alongside the sha256, in the same read of each file.
- Compare's listings remember what they found (on the client, `snapshots/hashes.zip`): a file that's the same size, times and inode as last time keeps its digests rather than being read again, as integrity scans already did.
- `GET /api/clients/<client>/packages/files` shows the copy (fingerprint, packages, files, when fetched and checked); `path` looks paths up in it. It's for rpm machines, from client release 0.1.18.74; others are asked path by path as before.

## Files vs packages

On the Compare tab, **Files with its packages** finds the files that people made or edited on a machine, so you can take them into the [configuration library](capo:/configuration).

It doesn't walk the disk again. It takes the client's last [integrity](capo:/integrity) scan, which has every watched file's sha256, mode and owner. Then it asks the client's package database which package each file is from, and what that package installed it as. Nothing on the machine changes.

1. **Under** says where to look: directories, each with everything under it, or globs, comma separated. The default is `/etc, /opt, /usr/local, /srv, /root, /home, /var/spool/cron, /var/www`. Only what the integrity policy scans is there, so a path it never reads (such as `~/.ssh`) won't show up.
2. Click **Compare its files with its packages**. It runs in the background. A few thousand files take seconds: they're looked up in the package database the server keeps (a client before 0.1.18.74, or with dpkg, is asked 2,000 files at a time).
3. Each file comes out as one of these:
   - **From no package**: no installed package has it, so it was made on the machine (by a person, a script or a program).
   - **Changed from its package**: its contents, mode or owner aren't what its package installed. **config** marks the files its package calls config files, which are meant to be edited.
   - **Can't be told**: its package doesn't give a digest capo can check (dpkg's packages), or the scan didn't hash it - an EL6 machine's scans take an md5 from client release 0.1.18.74 on, so its files can be told after its next scan.
   - Files just as their package installed them are only counted.

The last result is kept, and shown again next time.

### Narrowing the list

- Tick **From no package**, **Changed from its package** and **Can't be told** in any combination. Each shows how many there are.
- **config files only** keeps the files their package calls config files.
- **symlinks** lists links too, such as services enabled and alternatives chosen. They're left out at first, because the library only takes files.
- **path** takes globs: `*` within one name, `**` across directories, `?` one character. A glob that doesn't start with `/` matches the end of a path (`*.conf`), and plain text with no wildcards matches anywhere in the path. Separate several with commas. One starting with `!` leaves its paths out. The default leaves out capo itself, `/etc/alternatives`, caches, `*.pyc`, the CA bundle, SELinux's compiled policy and other generated files. Clear it to see everything.

### Looking at a file

Click a path to see it beside the list: what it is, which package it's from, what differs, and its owner, group and mode. **Compare with** picks what it's diffed against:

- **its package's copy (signed)**, where a changed file starts. The server fetches the package from its repository, checks its signature against the keys trusted under Integrity, takes the file out and checks it against the signed digest, so that side is the distribution's file, not what the client says. It's kept, so the next look is quick. A package can't be checked if its key isn't trusted, or its repository no longer has that version. RSA and DSA keys work - DSA for older distributions such as Scientific Linux 6 - and a client with an old rpm (RHEL 6's 4.8) or without yum-utils is asked in ways it understands.
- **the library's** copies of the path (its copy rule's first, then each tag's variant).
- **another client's, now**: the same path read from that client.
- **nothing - just show it**: the file as it is now. A file from no package starts here, unless the library has it.

The diff shows only the changed lines, three either side; **side by side, whole files** and **the file as it is now** are below it. **Read again** reads both sides again.

### Into the library

Tick files, then click **Add the ticked to the library**. Each file is read from the client as it is now and kept under the usual name: `/etc/myapp.conf` becomes `etc/myapp.conf`, and `etc/myapp.conf@el10` when it's for a tag. A library file that already exists is never replaced; the file is listed as not added, with why.

Tick **and keep each on** to also make a copy rule for each file, for this client, the clients with a tag, or every client. The rule keeps the owner, group and mode the file has now, and the client's **Configuration** tab then shows it and can push it.
