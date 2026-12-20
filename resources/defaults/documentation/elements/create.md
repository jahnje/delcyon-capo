Makes a new element named `elementName` (in `elementNamespaceURI`, if given) and adds it to the element at `elementDstRef` (`.` - here - by default). The create element's other attributes are copied onto it.

```
<server:create elementName="host" elementDstRef="//hosts" name="${hostname}" mac="${MAC}"/>
```
