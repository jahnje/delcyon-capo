Not an element that runs, but one read when a script is loaded: `<server:include src="..."/>` is replaced by the root element of the document it names, and includes in that document are included too.

- `src` - any http(s) URL, or a path relative to the config directory.

```
<server:include src="linux_clients.xml"/>
<server:include src="https://www.example.com/example.xml"/>
```
