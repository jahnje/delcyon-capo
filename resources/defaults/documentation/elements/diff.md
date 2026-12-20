Diffs a base resource against a modified one - binary, text or XML. The output defaults to XML (as a child of the diff element), or can go to a file usable by standard patch programs.

- `base` (required) - URI of the base.
- `mod` (required) - URI of the modified one.
- `dst` - where to put the diff; a child of the element by default.
- `side` - which side to output: `BOTH` (default), `BASE`, `MOD`.
- `tokenlist` - `NEWLINE` (default), `WORD`, `CUSTOM` (with a `tokenList` child).
