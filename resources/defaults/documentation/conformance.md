# Conformance

Conformance checks that machines are what they should be, by looking. The [library](capo:/conformance) holds two kinds of file:

- **Tests**, under `conformance/tests`. Each holds checks: a file's contents, a package, a service, a process's user and SELinux context, or a read-only task's output and records (see [Tasks](page:tasks)).
- **Policies**, under `conformance/policies`. Each chooses tests and gives their parameters values. A policy applies to the clients it names (`clients`), to clients with its `tags`, or to every client (`all="true"`).

Tests run with each client's daily status check, or when you click **Check now**. A check only looks.

## A client's Conformance tab

- **How conformant it is.** The share of its tests that passed, overall and for each policy. A test that couldn't be checked counts against it.
- **Policies and tests for it.**
  - Each policy shows whether it applies here, and how: named, by a tag, or every client.
  - **Assign** names the client in the policy, and **Take it off** removes that name. A policy that also applies by a tag or to every client still applies.
  - **Tests for it alone** are library tests checked on this client only, beside its policies' tests. They're kept in a policy of its own, `client-<id>`. Use **Add the test** and **Remove**.
- **Its tests, one by one.** Each test shows whether it passed, what was seen, and each of its checks.

Changes apply at the next check. Click **Check now** to see them straight away.

## Tests that use tasks

A test's `<task name="..."/>` check runs a task from the library. Only read-only tasks (`kind="read-only"`) run for a test. The client's policy has to allow the task, and can refuse all read-only tasks with `<tasks readOnly="deny">`.
