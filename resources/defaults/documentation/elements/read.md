Reads a file on the client and answers with its content (base64). The client checks its policy first: a never-read file, a missing one, a directory, or one bigger than `maximumBytes` is refused without being read.

```
<client:read path="/etc/hostname" maximumBytes="1048576"/>
```

Part of a file of any size - a log, say - at most `maximumBytes`: `tail` (its last bytes, from a line's start), or `offset` and `length`. The answer says `mode="part"`, `size`, `offset` and `truncated`.

```
<client:read path="/var/log/graylog-server/server.log" maximumBytes="65536" tail="65536"/>
```

A search: `pattern` (a regular expression; `ignoreCase`), `context` lines and `maxMatches`, in the file - or, for a directory, in its files matching `files` (a glob), newest first, `.gz` ones read through. The answer is the matching lines as `grep -n -C` gives them (`name:line:` a match, `name-line-` context, `--` between runs), at most `maximumBytes`, with `mode="search"`, `matches`, `searched`, `truncated`, and `skipped` (files its policy never reads, or couldn't). Each file is checked against the client's policy, as a whole read is.

```
<client:read path="/var/log/graylog-server" files="server.log*" pattern="leader" context="2" maxMatches="500" maximumBytes="1048576"/>
```

A client on an older release reads whole files only; the server says to update it.

The files written in a time window: `changedFrom` and `changedTo` (ms) on a directory - the files under it, `depth` levels down (default 4, at most 10), written then or since - last written at `changedFrom` or later, and not made after `changedTo` where the file system says when it was made - newest first, at most `maxMatches`: a line each with when (the client's zone), size and path (`mode="changed"`). Files its policy never reads are left out (`skipped`).

```
<client:read path="/var/log" changedFrom="1798543200000" changedTo="1798545000000" depth="4" maxMatches="200" maximumBytes="1048576"/>
```
