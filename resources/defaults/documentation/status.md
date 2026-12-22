# Current Status / Todo List

Open issues: [GitHub](http://github.com/jahnje/delcyon-capo/issues).

The original site said Capo was Alpha, being proven with partners. It is now in use managing real servers, worked on under FB24955.

## Done

- Client install with a one time password, from a single command (see [Installation](page:installation)).
- Releases: publish the server's build, a default release, releases by tag and per client pins, updates now or at check-in, crash recovery.
  - The default release is at the top of the Releases page (the releases node): which it is, whether it's the newest, and which clients follow it (those with no pin and no tag release). New installs get it. Set it there, or with **make default** on a release's row.
  - **Each new release becomes the default** (on unless you untick it): publishing a release makes it the default, so new installs and unpinned clients get the newest while capo's being worked on.
- On-demand requests to a connected client (files, scans, packages, reboots), picked up again after a server restart.
- Integrity: policies (Tripwire 2008 style - criteria sets, rules, stop points, secrets), baselines, daily scans, approving changes, comparing clients.
- Configuration: a library of files with `@@NAME@@` values, applied to every client, tags or clients, pushed and checked.
- Packages: read, compare, update, remove, match another client; reboot when needed.
- Status: a page for every client, a tag's clients or one client - updates, changes, configuration, policy tests, address, uptime, load, memory, disks.
- Compliance: tests and policies (XCCDF/OVAL style, plus tasks' results and processes' SELinux contexts).
- Tasks: a library of named steps, the only way commands run on a client - run from a client's Tasks tab or on a schedule, allowed or denied by name in the client's policy (all by default; exact or regular expression); a refused task can be allowed from the page, and `capo-client.sh policy update` (or curl) takes the new policy on a locked down machine.

## Next

- Process baselines: integrity for running processes picked by a regular expression against `ps`.
- More shipped tasks (deploy a web application then restart it), and running a task on a tag's clients together.
- Importing the SCAP Security Guide into the test library.
