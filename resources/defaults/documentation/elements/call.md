The equivalent of a function call: jump to any other point in the document. `group('name')` is a shortcut for a group.

- `ref` (required) - XPath to another element.

```
<server:call ref="//server:group[@name = 'linux_group']"/>
<server:call ref="group('osx_group')"/>
```

(The original `break`, to leave a call early, isn't in this build.)
