Sets attribute `name` on the element at `destRef`: to `value` (with `${variables}` filled in), or else to the text of the XPath `srcRef`.

```
<server:setAttribute destRef="../client:command[@name = 'uname']" name="checked" value="${now}"/>
```
