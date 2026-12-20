Writes a file the server sends (base64, with its SHA-256) - only where the client's policy allows (`allowWrite`).

- The old copy is kept under `<capo dir>/backups/<time>/<path>`; the new one goes in by an atomic rename.
- `owner`, `group` and `mode` (octal) are set when given (owner and group only as root); otherwise an existing file's are kept.
- It answers with the file as it now is, as a scan describes it, and where the backup went.

```
<client:write path="/etc/motd" sha256="..." owner="root" group="root" mode="0644"><content>base64</content></client:write>
```

Configuration pushes and integrity's "push to client" use it.
