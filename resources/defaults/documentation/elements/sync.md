Copies a resource, or a tree of them, when the two differ - server to client, client to server, or anywhere a [URI](page:uri) reaches. It does what the original `copy` (server to client) and `fetch` (client to server) did.

- `name` - variable to point at this element.
- `src` (required), `dest` (required) - resources; `remote:` is the client's side.
- `onCopy` - variable set to `true` when a copy was needed, else `false`.
- `recursive` (true|false, default false), `prune` (true|false, default false).
- `syncAttributes` - false (default), true, or a comma separated list of metadata attributes to keep.
- `maxRetries` - default 5.

If something goes wrong `error="true"` is set and the message is put in an `<errorMessage>` child.

**Filters** (children; several can be used, each working on the one before's output):

- `<triggerFilter trigger="NAME" replacement="..."/>` - replaces `@@NAME@@` in the file.
- `<regexFilter regex="..." replacement="..." lineBufferCount="1"/>` - replaces what the regular expression matches. `lineBufferCount` lines are held at a time (default 1); more than 1 turns on multi-line matching, 0 holds the whole file.

```
<server:sync src="file:test.txt" dest="remote:file:test.txt.copy">
    <server:triggerFilter replacement="${clientName}" trigger="TEST2"/>
    <server:regexFilter regex="t" replacement="${os.name}"/>
</server:sync>
<server:sync src="remote:file:test.txt.copy" dest="file:test.txt.copy.dest"/>
```

For files kept on many clients, the Configuration pages do this without a script.
