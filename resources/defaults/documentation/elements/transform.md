Applies an XSLT stylesheet. The result's root element is added as a child of the transform element, after all its children are processed.

- `name`.
- `ref` - XPath to the element to transform; or `src` - a URI to transform.
- `stylesheet` - a URI; or a complete `xsl:stylesheet` as a child.
- `type` - `XML` (default) or `TEXT` (the result as `<text>`).

Parameters to the stylesheet were `<param name="..." ref="..."/>` children on the original site (put variables in single quotes: `ref=" '${varname}' "`).
