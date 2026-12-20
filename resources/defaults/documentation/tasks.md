# Tasks

A task is a named list of commands in the server's task library (`tasks/<name>.xml`, under Tasks in the tree). Tasks are the only way the server runs commands on a client: a bare `client:command`, or a `shell:` resource read from a client, is refused.

```xml
<task name="restart-service" title="Restart a service">
    <description>Restarts a systemd service and checks it came back.</description>
    <parameter name="SERVICE" description="the systemd unit"/>
    <step title="restart" exec="systemctl restart @@SERVICE@@"/>
    <step title="check" exec="sleep 2; systemctl is-active @@SERVICE@@"/>
</task>
```

- `parameter` - a `@@NAME@@` used in the steps, with an optional `default`. A value comes from what's given when it's run, else the client's or its tags' value in `configuration.xml`, else the default.
- `step` - `exec` runs with `/bin/sh -c` on the client, in order. `exit` is the exit code it should end with (0 by default), and `timeout` is in seconds (600 by default). A step that ends any other way stops the task, and the task fails.
- `schedule` - optional. `every` is a time like `30m`, `12h` or `1d` (at least a minute), for `all="true"`, `tags` or `clients` (comma separated). The server runs it on those clients by itself.

The schema (`tasks.xsd`) is attached when a task is edited.

## Running one

On a client's **Tasks** tab:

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
- A deny always wins.
- The client reads the file again as soon as it changes, so no restart is needed. A policy from before tasks with `<tasks enabled="false"/>` denies them all.

A task the policy refuses says so on the Tasks tab, with **Allow it on this client**. That takes the task's deny out, or adds an allow, and keeps the new policy under `clients/<id>/policy.xml`. It is also written to the client where the server may write its policy. Where it may not (a locked down machine), run this on the machine as root:

```sh
/opt/capo/client/bin/capo-client.sh policy update
```

On a client installed before that command was added, use:

```sh
curl -sk https://<server>/install/capo-client-policy.sh | sh -s -- update --dir /opt/capo/client
```

It shows what changes and asks first (`-y` doesn't ask), and keeps the old policy as `policy.xml.before-update`.

## In conformance tests

A test's `<task name="..." output="..."/>` check runs a task's steps and checks what they wrote. See [check](element:check).

## Shipped tasks

`restart-service`, `webapp-probe` (an application's URL answers with an HTTP status) and `reload-postgresql`.
