The client's packages (rpm or dpkg), by `action`:

- `list` - what's installed: name, epoch, version, release, arch, vendor, install time, summary. Read-only, always allowed.
- `updates` - the newer versions the repositories have. Read-only, always allowed.
- `available` (`term`, `by="name|provides"`) - what the repositories have by that name, or that provides a file. Read-only, always allowed.
- `change` (`id`, `preview="true|false"`, with `<install>`, `<upgrade>`, `<downgrade>` and `<remove>` children) - runs dnf/yum or apt-get in the background; a preview only asks what it would do. Needs the policy's `packages` permission.
- `status` (`id`) - running or done, the exit code, and the package manager's output so far.

The Packages pages are built on it.
