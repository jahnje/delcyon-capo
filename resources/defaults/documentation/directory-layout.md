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

## Client: on disk (`CAPO_DIR`, normally `/opt/capo/client`)

- `bin/` - `capo-client.sh` (run as a service), `capo-client-launcher.sh`.
- `config/` - `config.xml`, `startup.xml`, `keystore`, `policy.xml` (what the server may do here), `repository.xml`.
- `releases/` - the releases it has (the server sends new ones).
- `tasks/` - tasks, synced from the server; `task-status.xml`.
- `integrity/`, `snapshots/` - its scans and the copies taken before a file is written.
