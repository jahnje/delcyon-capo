Imports documents into the processing tree as it runs: each one's root element is added as a child, with a `name` attribute of its relative path.

- `src` (required) - can be a regular expression wildcard.
- `name` - defaults to the file's name.
- `recurse` (true|false, default false).
- `type` - `xml` (default) or `text`.
- `replace` (true|false, default false) - treat each imported root as a Capo element and process it in the import's scope; this makes Capo very modular.

`import('name')` returns the import element with that name.
