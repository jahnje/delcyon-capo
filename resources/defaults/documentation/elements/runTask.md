Runs a task from the server's [task library](page:tasks) on a client, or asks after one. It is sent by the Tasks pages; the server fills in the task's values first.

- `action`:
  - `start` - its `step` children (`exec`, `title`, `exit`, `timeout` in seconds) run in order, in the background;
  - `status` and `cancel` - say how a run is going, or stop it;
  - `policy` - says what the client's policy allows.
- `id` - the run's id.
- `name` - the task's name: the client's policy allows or denies it by this. A refused one comes back with `denied`, saying why.

It comes back with `status` (running, done, failed, cancelled), `step`, `exit` and what the steps wrote.
