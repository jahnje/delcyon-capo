Lists a path on the client: one entry for a file, or one per child for a directory, each with its type, size, last-modified time and whether the client will let the server read it. No content is read, so it's cheap even for big directories; a never-read file is listed as refused.

```
<client:list path="/etc" name="etc"/>
```

The Files tab's directory listings are made with it.
