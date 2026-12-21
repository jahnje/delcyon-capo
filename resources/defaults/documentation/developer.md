# Developer Documentation

- Source: `java/com/delcyon/capo` - `server/` (the services behind the pages: releases, on-demand requests, status), `integrity/`, `configuration/`, `conformance/` (compliance), `resources/` (packages), `client/` (the client side: policy, checks, facts), `controller/elements/` (the XML elements), `webapp/` (the JWt pages).
- A new element: a class in `controller/elements` with `@ControlElementProvider(name="...")`, an `Attributes` enum and its namespaces. It appears in the [XML Element Reference](page:elements) by itself; add `elements/<name>.md` to `resources/defaults/documentation` to describe it.
- A new on-demand request: a client side element (like `client:check`) answered by the client, an `OnDemandElement` method that sends it, and a permission in the client policy.
- Each kind of file with an XSD (`resources/defaults/.../*.xsd`) gets the schema editor; `ui:` hints in `xsd:appinfo` lay it out.
- Build: stop the server, `ant dist`, start it again. Tests: JUnit under `tests/`.
