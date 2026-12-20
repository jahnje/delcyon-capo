Writes a log message - usable almost anywhere, so good for debugging scripts.

- `output` - `STDOUT` (default), `STDERR`, or `LOG` (Java logging).
- `level` - any [java.util.logging Level](https://docs.oracle.com/en/java/javase/17/docs/api/java.logging/java/util/logging/Level.html), or a number; INFO by default.
- `ref` - output an element and its content, by XPath.
- `eval` - output only the text of an XPath expression.
- `message` - a simple message. Text content is output too.

```
<server:log output="LOG" level="WARNING" message="attribute">log content</server:log>
<client:command exec="/sbin/ifconfig"/>
<server:log output="STDERR" message="command output" ref="preceding-sibling::client:command/stdout"/>
<server:log output="STDERR" message="command exitcode" eval="preceding-sibling::client:command/@exitCode"/>
```
