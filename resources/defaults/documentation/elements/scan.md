An integrity scan on the client, driven by the server: it describes every file the integrity policy covers (type, owner, mode, size, hashes, SELinux context...). Read-only; the client's never-read list still applies. It runs in the background on the client, so no request waits on it:

- `action="start"` (with the `<policy>` as a child) - starts it;
- `action="status"` - running, done, failed or cancelled, with entries, path and time so far;
- `action="fetch" offset="..." length="..."` - a piece of the finished scan (base64);
- `action="keep"` - the server has it; the client keeps only that one;
- `action="cancel"` - stops it.

The Integrity pages start, follow and fetch scans; daily scans run the same way.
