The entry point for anything other than the default script: these tasks are scheduled scripts, kept per client under `clients:<id>/tasks`. (The server's [task library](page:tasks) - named steps run on a client from its Tasks tab - is the newer kind; both are allowed or denied by name in the client's policy.)

- `name` - must be unique.
- `executionInterval` - milliseconds; 0 runs it once (a good way to run a one time command).
- `lifeSpan` - milliseconds; a short one runs a command once.
- `orphanAction` - `DELETE` removes the task when it outlives its life span; anything else is ignored.
- Kept by the client: `lastExecutionTime`, and `lastAccessTime` (when it was last checked with the server - past `lifeSpan` it's an orphan).
- Child `taskData` - kept, and ignored when comparing for changes.
