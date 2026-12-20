Runs its children once for each node an XPath gives, as a group: `nodeset` is the XPath; each time round, the variable `indexVar` (`index` by default) is the count from 0 and `context` is the node's XPath.

```
<server:repeat nodeset="${osx_ifconfig_transform}/link" indexVar="i">
    <server:log message="link ${i}: ${context}"/>
</server:repeat>
```
