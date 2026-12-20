Groups are the logical pieces at the heart of Capo processing. There is always at least one; unless the root element says otherwise it's named `default`, and processing starts there. Children whose names aren't Capo's are ignored, and left in place.

- `name` (required).
- `entry` - look an entry up in a table and make its attributes variables in this group: `entry="//table[@name = 'clients']/entry[@key = '${MAC}']"`, or the shorter `entry="entry('linux_clients','key','MAC')"` (table, key attribute, and the request variable whose value to look for).
- `returns` - comma separated variable names to set in the parent group when this one finishes.

**Tables and entries.** A `<table name="...">` is a lookup table of `<entry>` elements, used with `entry`. A table's other attributes are defaults for every entry; an entry's attributes (including its key) become variables, overriding the table's.

```
<server:group name="windows_group" entry="entry('linux_clients','key','MAC')">
    <!-- the entry's attributes are variables here -->
</server:group>
```
