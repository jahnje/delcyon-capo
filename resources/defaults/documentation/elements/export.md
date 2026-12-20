Persists any value in the processing tree.

- `ref` - export an element and all its content, by XPath.
- `eval` - export only the text of an XPath expression.
- `dest` (required) - where, relative to the EXPORTS directory.
- `nodeset` - an XPath that can give several elements, kept under `name`.
- `name` - defaults to `export`.
- `trim` (true|false) - remove leading and trailing space; a good idea for text, as transforms leave a lot of space around.
- `output` - comma separated `name:value` pairs as in [xsl:output](http://www.w3.org/TR/xslt#output), e.g. `method:text,indent:no`.

```
<server:export dest="${hostname}.xml" ref="${osx_ifconfig}"/>
<server:export dest="${hostname}.txt" ref="${osx_ifconfig}" trim="true" output="method:text"/>
<server:export dest="${hostname}_links.xml" nodeset="${osx_ifconfig_transform}/link" name="links"/>
```
