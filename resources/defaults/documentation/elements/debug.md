Helps debug scripts - and a good place for a breakpoint in the code.

These attributes can go on **any** Capo element:

- `dumpRef` - dump the elements at an XPath to STDERR.
- `dumpVars` (true|false) - dump the variable stacks in reverse search order: the scopes searched first are at the bottom, and within each group too, so you can see that REQUEST VARS take precedence over LOCAL VARS.
- `sleep` (ms) - sleep this long, after any dumps.

```
<server:group name="test.debug">
    <server:debug dumpVars="true" dumpRef=".." sleep="10000"/>
</server:group>
```
