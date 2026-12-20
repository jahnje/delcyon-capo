The entry point for anything other than the default script: tasks are scheduled scripts.

- `name` - must be unique.
- `executionInterval` - milliseconds; 0 runs it once (a good way to run a one time command).
- `lifeSpan` - milliseconds; a short one runs a command once.
- `orphanAction` - `DELETE` removes the task when it outlives its life span; anything else is ignored.
- Kept by the client: `lastExecutionTime`, and `lastAccessTime` (when it was last checked with the server - past `lifeSpan` it's an orphan).
- Child `taskData` - kept, and ignored when comparing for changes.
