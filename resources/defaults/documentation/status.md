# Current Status / Todo List

Open issues: [GitHub](http://github.com/jahnje/delcyon-capo/issues).

The original site said Capo was Alpha, being proven with partners. It is now in use managing real servers, worked on under FB24955.

## Done

- Client install with a one time password, from a single command (see [Installation](page:installation)).
- Releases: publish the server's build, a default release, releases by tag and per client pins, updates now or at check-in, crash recovery.
- On-demand requests to a connected client (files, scans, packages, reboots), picked up again after a server restart.
- Integrity: policies (Tripwire 2008 style - criteria sets, rules, stop points, secrets), baselines, daily scans, approving changes, comparing clients.
- Configuration: a library of files with `@@NAME@@` values, applied to every client, tags or clients, pushed and checked.
- Packages: read, compare, update, remove, match another client; reboot when needed.
- Status: a page for every client, a tag's clients or one client - updates, changes, configuration, policy tests, address, uptime, load, memory, disks.
- Conformance: tests and policies (XCCDF/OVAL style, plus commands' results and processes' SELinux contexts).

## Next

- Commands allowed by policy: by default everything, or only listed commands (exact or regular expression); a "this was refused - add it to the policy" page; `capo-client policy update` (or curl) on a locked down machine to take a new policy.
- Process baselines: integrity for running processes picked by a regular expression against `ps`.
- Actions: named things a server may be asked to do (restart the web application, deploy then restart).
- Importing the SCAP Security Guide into the test library.
