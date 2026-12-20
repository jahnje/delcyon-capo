Declares a variable in its parent's scope, used as `${name}`. Always a string, and only usable once its declaration has been processed.

- `name` (required).
- `value`.
- `eval` - an XPath whose result becomes the value; wins over `value`.
- `scope` - `GROUP` (default) or `APPLICATION`.
- Text content wins over `eval` and `value`.

```
<server:var name="release" eval="lower-case(replace(../command[@name = 'release']/stdout,'([A-Za-z]+) .*','$1'))"/>
```
