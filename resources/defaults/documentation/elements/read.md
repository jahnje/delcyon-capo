Reads a file on the client and answers with its content (base64). The client checks its policy first: a never-read file, a missing one, a directory, or one bigger than `maximumBytes` is refused without being read.

```
<client:read path="/etc/hostname" maximumBytes="1048576"/>
```
