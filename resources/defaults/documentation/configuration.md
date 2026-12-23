# Configuration files

Capo keeps configuration files on the server and puts them on clients. A file is managed one of two ways:

- **Imported** (a client's **Files** tab, **Import**): kept for that one client, under `clients/<client>/resources/<its path>`, and managed there alone. Importing it again keeps a new version.
- **In the library** (**Add to library…**): a library file and a **copy rule** that says where it goes and who gets it: every client, the clients with a tag, or named clients. `@@NAME@@` placeholders in it are filled in for each client from the values in `configuration.xml`.

On the **Files** tab, the **Managed** column shows which files in a directory are already managed: **imported**, or **rule** *name* (*who it's for*); click it to open the kept copy. To take several at once, tick them (the header box ticks every file listed) and use **Import checked**, or **Add checked to library** - each gets a library name from its path, one already in the library isn't replaced, and **and make copy rules** adds a rule for each, for this client, a tag or every client, with the owner, group and mode the file has now. When it's done, the line above the list says how many were taken, and the Managed column shows each one - or why it wasn't. The list scrolls in its own box; **Up** goes to the directory above, and a file you open has **Back to** *its directory* at the top (the browser's back button does the same).

Where several put a file at one path on a client, the one aimed most closely at it wins: the client's own imported copy, then a rule naming the client, then one for a tag it has, then one for every client. A client's **Configuration** tab lists what it gets; **Open the imported copy** / **Open the library file** go to it in the tree, where it can be edited.

## In place or not

**Check** reads each file from the client and compares it with the server's copy: its content, and the owner, group and mode the rule gives (for an imported file, the ones it had when it was imported). When one isn't in place, Capo tells which side changed it since it last was, from the SHA-256 of what was last in place there (kept in `clients/<client>/configuration-sync.xml`: written by each push, each import, and each check that finds it in place):

- **changed on the server**: a new library version, value or rule, or an edit to the imported copy;
- **changed on the client**: someone changed (or removed) it there;
- **changed on both sides**;
- **no telling**: it has never been pushed or seen in place.

## Update modes

Each rule, and each imported file, has an update mode. Without one of its own it gets the configuration's default (set on the configuration node's page, or `update` on `configuration.xml`'s root), which is **Manual** unless changed.

| Mode | In `configuration.xml` | What's done |
|---|---|---|
| Manual | `manual` | Its status is shown; it's pushed by hand. |
| Keep client changes | `keep-client-changes` | The server's changes are pushed as they're made. A file changed on the client (or on both sides, or with no telling) is left as it is and flagged, for someone to push it, take the client's copy, or hold it. |
| Server always wins | `server-wins` | Pushed whenever it isn't in place, whichever side changed it. |

Auto-update looks at a client's files whose mode isn't manual: at its regular status check, about ten seconds after anything under `configuration` (a library file, a rule, a value, a mode, a hold) or the client's imported copies changes, and when a client that wasn't connected comes back. What it writes is recorded like any push (and logged as `Auto-update`), and approved in the client's integrity baseline.

## Holds: local overrides

**Hold** a file on one client (its row on the Configuration tab) to have auto-update leave it alone there, whatever its mode: a temporary local change stays put. A hold can have a note and a last day; after that day it's over and the mode applies again. Holds are kept in `configuration.xml` (`<hold client="..." path="..." until="2027-01-05" note="..."/>`). A held file counts neither for nor against the client's compliance; its status shows how many are held.

## Imported files

On an imported file's row:

- **Push** writes the kept copy back to the client;
- **Take the client's copy** imports it again, as the kept copy's new version;
- **Add to library…** makes it a library file with a copy rule, for a tag or every client (this client's own copy still wins here until you stop managing it);
- **Stop managing** forgets the kept copy (and its versions), its settings and any hold. The file on the client stays as it is.

Importing needs **Servers > Configuration > Copy rules** on the client; pushing and holding need **Push files**.

## The API

- `GET /api/clients/<client>/configuration`: each managed file, its state, which side changed it, its mode and any hold.
- `POST /api/clients/<client>/configuration/import` (`path`): imports a file, managed for that client from then on.
- `POST /api/clients/<client>/configuration/push` (`path`): pushes the file managed at that path.
- `POST /api/clients/<client>/configuration/hold` (`path`, `until`, `note`; `hold=false` lifts it).
