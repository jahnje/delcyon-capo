A conformance test's checks, run on the client: each child is a check - `file`, `package`, `service`, `process` or `task` - with its values already filled in by the server, and comes back with `result` (pass, fail or error), `observed` and `message`.

- `file` - `path`; `exists`, `type`, `owner`, `group`, `mode`; `contains` / `lacks` (regular expressions, by line).
- `package` - `name`; `installed`, `vendor`, `version` (regular expressions).
- `service` - `name`; `enabled`, `active`.
- `process` - `match` (a regular expression against `ps`); `running`, `user`, `context` (SELinux).
- `task` - `name`, a task from the server's [task library](page:tasks), sent with its steps filled in; `output` and `lacks` (regular expressions against what the steps wrote) and `timeout` (seconds a step may take, 30 by default). A step that doesn't end as it should fails the check. (A bare `command` check is refused: commands run only as tasks.) A task check whose test has `<record>` rules comes with `records="true"` (the rules stay on the server): the client sends back each step's output, base64 and comma separated, in `outputs`, and the server makes the records and checks the rules - see [Tasks](page:tasks).

Each kind is allowed or not by the client's policy (a task check needs the client's policy to allow that task by name), so one the policy doesn't allow comes back as an error, not a refusal of all of them. Sent by the Conformance pages' Check now.
