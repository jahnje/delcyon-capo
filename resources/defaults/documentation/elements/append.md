Moves a node: the node at `srcRef` becomes the last child of the node at `destRef` (both XPaths in the script being run).

```
<server:append srcRef="${transform}/link[1]" destRef="//server:group[@name = 'report']"/>
```
