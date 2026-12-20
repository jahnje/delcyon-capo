Runs a command on the side its namespace says (`<client:command/>` or `<server:command/>`), in its own shell (`/bin/sh -c`, `cmd.exe /c`).

- `name` - a unique name for it.
- `exec` (required) - the command.
- `timeout` - milliseconds; 0 (default) never times out.

Its exit code becomes the `@exitCode` attribute, and its output `<stdout>` and `<stderr>` children.

On a client, commands run only where the client's policy allows them (`<commands enabled="true"/>` in its `config/policy.xml`).
