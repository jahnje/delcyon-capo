Runs a command on the side its namespace says (`<client:command/>` or `<server:command/>`), in its own shell (`/bin/sh -c`, `cmd.exe /c`).

- `name` - a unique name for it.
- `exec` (required) - the command.
- `timeout` - milliseconds; 0 (default) never times out.

Its exit code becomes the `@exitCode` attribute, and its output `<stdout>` and `<stderr>` children.

On a client, a bare `client:command` is always refused: commands run on a client only as [tasks](page:tasks), allowed or denied by name in its policy. A `server:command` runs on the server.
