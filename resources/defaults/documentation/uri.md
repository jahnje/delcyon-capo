# URI

A URI in Capo refers to any kind of resource Capo supports. Capo pays close attention to the scheme: it picks the [resource type](page:resource-types) that reads and writes it. A URI looks like a URL:

`[scheme:][//authority][path][?query][#fragment]`

An authority, when there is one, is `[user-info@]host[:port]`. Schemes can be stacked: `remote:file:/etc/hosts` is `/etc/hosts` on the client the request is from.
