An `if` / `else if`: inside a [choose](element:choose), or on its own.

- `test` (required) - an XPath that gives a boolean.

```
<server:when test=".[matches('${release}','centos')]">
    <server:call ref="group('linux_control_centos')"/>
</server:when>
```
