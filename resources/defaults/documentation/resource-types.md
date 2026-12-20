# ResourceType

Everything Capo reads or writes is a resource, named by a [URI](page:uri) whose scheme says which resource type handles it.

What a resource type has to be able to do:

- Test two resources for equality, and find their differences.
- Keep descriptors for later comparison; poll resources and notice changes.
- Be read and written: streams (with a delimiter) or blocks (with a length).
- Give its state - the first, the last - and move between states.
- Hold other resources (a directory, a repository node).

The schemes in this build: `file:`, `repo:`, `remote:`, `clients:`, `http:`, `jdbc:`, `shell:`, `ref:` and `resource:`.
