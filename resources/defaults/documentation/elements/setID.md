Records something a client is known by in its `identity.xml` - `name` (for example `MAC` or `hostname`) and `value` - and files the client under `clients/by-<name>/<value>`, so it can be found by it. Used by the identity script; the client must already be registered.

```
<server:setID name="hostname" value="${client.hostname}"/>
```
