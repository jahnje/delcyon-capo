# Directory Layout

The original layout kept the server's scripts and data in directories. Capo now keeps them in its repository (a JCR repository, `repo:`), which is what the tree on the left shows; the directories below are what's on disk.

## Server: the repository (`repo:/`)

- `controller/` - the server's scripts: `default.xml`, `identity.xml`, `update.xml` and the others a client request runs (see [Examples](page:examples)).
- `tasks/` - task scripts clients run on a schedule.
- `clients/<client id>/` - each client:
  - `identity.xml` - what it's known by (hostname, MAC);
  - `status.xml` - when it last connected;
  - `health/` - `updates.xml`, `configuration.xml`, `conformance.xml` (its compliance), `system.xml` (its facts);
  - `packages/` - its package lists;
  - `resources/` - copies of its files kept here;
  - `tasks/` - its own tasks.
- `clients/by-tag/<tag>/` - the clients each tag has.
- `releases/` - published client releases.
- `integrity/` - `policies/`, `modifications/` (tags' and clients'), and per client baselines and scans.
- `configuration/` - `configuration.xml` (the rules and values) and `library/` (the files).
- `compliance/` - `tests/` and `policies/`.
- `documentation/` - these pages.
- `modules/`, `resources/`, `public/`.

## Server: on disk (`CAPO_DIR`)

- `config/` - `config.xml`, `keystore`.
- `repository/`, `workspaces/`, `version/` - the repository's storage.
- `packages/` - package caches.

## Client: on disk (`CAPO_DIR`, normally `/var/capo/client`)

Clients installed before were in `/opt/capo/client`. The shipped task `move-capo-client` moves one, leaving a link at `/opt/capo/client`. So does running the install script again as root without `--dir`: the client keeps its id and needs no one-time password.

Its Java preferences are the user's: root's, in `/root/.java/.userPrefs`, as gal-reflector and judici-court keep theirs. They hold `CAPO_DIR` and any option defaults set there. They were system preferences, which end up in the JDK's own directory when `/etc/.java` can't be made, and a JDK update loses them. Any set there before are copied into the user's on the first start.

- `bin/` - `capo-client.sh` (run as a service), `capo-client-launcher.sh`.
- `config/` - `config.xml`, `startup.xml`, `keystore`, `policy.xml` (what the server may do here), `repository.xml`.
- `releases/` - the releases it has (the server sends new ones).
- `tasks/` - tasks, synced from the server; `task-status.xml`.
- `integrity/`, `snapshots/` - its scans and the copies taken before a file is written.
