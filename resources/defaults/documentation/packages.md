# Packages

A client's **Packages** tab lists what's installed, read with the machine's own package manager (rpm or dpkg). Each list read is kept, so you can compare machines. A client's **Compare** tab compares three things; pick one at the top: **Files and directories**, **Packages with another client's**, or **Files with its packages**.

## One machine's packages beside another's

On the Compare tab, choose **Packages with another client's**, pick the other client and click **Compare packages**. It uses each one's last list read (tick **read both lists now** to read them first). It lists the packages only one of them has, and those at different versions; tick or untick each kind, and filter by name.

To make them match, use the Packages tab's **Compare with**: it plans the installs, upgrades and removals.

## Files vs packages

On the Compare tab, **Files with its packages** finds the files that people made or edited on a machine, so you can take them into the [configuration library](capo:/configuration).

It doesn't walk the disk again. It takes the client's last [integrity](capo:/integrity) scan, which has every watched file's sha256, mode and owner. Then it asks the client's package database which package each file is from, and what that package installed it as. Nothing on the machine changes.

1. **Under** says where to look: directories, each with everything under it, or globs, comma separated. The default is `/etc, /opt, /usr/local, /srv, /root, /home, /var/spool/cron, /var/www`. Only what the integrity policy scans is there, so a path it never reads (such as `~/.ssh`) won't show up.
2. Click **Compare its files with its packages**. It runs in the background. A few thousand files take seconds; the client is asked 2,000 files at a time.
3. Each file comes out as one of these:
   - **From no package**: no installed package has it, so it was made on the machine (by a person, a script or a program).
   - **Changed from its package**: its contents, mode or owner aren't what its package installed. **config** marks the files its package calls config files, which are meant to be edited.
   - **Can't be told**: its package doesn't give a sha256 for it (dpkg's packages, older rpm's md5), or the scan didn't hash it.
   - Files just as their package installed them are only counted.

The last result is kept, and shown again next time.

### Narrowing the list

- Tick **From no package**, **Changed from its package** and **Can't be told** in any combination. Each shows how many there are.
- **config files only** keeps the files their package calls config files.
- **symlinks** lists links too, such as services enabled and alternatives chosen. They're left out at first, because the library only takes files.
- **path** takes globs: `*` within one name, `**` across directories, `?` one character. A glob that doesn't start with `/` matches the end of a path (`*.conf`), and plain text with no wildcards matches anywhere in the path. Separate several with commas. One starting with `!` leaves its paths out. The default leaves out capo itself, `/etc/alternatives`, caches, `*.pyc`, the CA bundle, SELinux's compiled policy and other generated files. Clear it to see everything.

### Into the library

Tick files, then click **Add the ticked to the library**. Each file is read from the client as it is now and kept under the usual name: `/etc/myapp.conf` becomes `etc/myapp.conf`, and `etc/myapp.conf@el10` when it's for a tag. A library file that already exists is never replaced; the file is listed as not added, with why.

Tick **and keep each on** to also make a copy rule for each file, for this client, the clients with a tag, or every client. The rule keeps the owner, group and mode the file has now, and the client's **Configuration** tab then shows it and can push it.
