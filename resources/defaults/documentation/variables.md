# Variable references

## In scripts

- `${var name}` refers to a variable in scope.
- `<server:var name="..."/>` sets a variable - see [var](element:var).
- `$<group name>:<var name>` sets a variable in a parent scope.
- A request brings the client's own variables: `client.hostname`, `client.MAC`, `client.release`, `client.os.id`, `client.os.versionID` and its Java system properties.

## In configuration files and conformance tests

- `@@NAME@@` (capitals, digits and `_`) is filled in for each client when a file is pushed or a test is run.
- Values come from `configuration/configuration.xml`'s `<values>`: everyone's, then each of the client's tags', then the client's own - the most specific wins. A few are always there: `CLIENT` (its id), `HOSTNAME`, `SHORT_HOSTNAME` and `MAC`.
- A conformance policy can set a test's values itself, which win over configuration.xml's; a test's parameter default is used last.
