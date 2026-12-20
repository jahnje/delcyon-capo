A conformance test's checks, run on the client: each child is a check - `file`, `package`, `service`, `process` or `command` - with its values already filled in by the server, and comes back with `result` (pass, fail or error), `observed` and `message`.

- `file` - `path`; `exists`, `type`, `owner`, `group`, `mode`; `contains` / `lacks` (regular expressions, by line).
- `package` - `name`; `installed`, `vendor`, `version` (regular expressions).
- `service` - `name`; `enabled`, `active`.
- `process` - `match` (a regular expression against `ps`); `running`, `user`, `context` (SELinux).
- `command` - `exec`; `exit` (0 by default), `output`, `lacks`, `timeout`.

Each kind is allowed or not by the client's policy (commands need `commands`), so one the policy doesn't allow comes back as an error, not a refusal of all of them. Sent by the Conformance pages' Check now.
