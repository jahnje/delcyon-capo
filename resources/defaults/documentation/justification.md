# Justification

## Why create another command and control tool when Cfengine and Puppet already exist?

When evaluating Cfengine and Puppet I found the learning curve quite steep, so we've tried to write something that doesn't need such an investment of time to get started. The main reason, though, was not the learning curve but the homogeneous systems they expect. Both are great if the machines you configure are the same. Capo is designed for a bunch of systems that are all slightly different, and uses templates to do it. Every Linux box will probably have an iptables file, but if they're on different clients' networks, forwarding ports to a server on each, life gets hard. Capo lets you have one iptables file with the same rules plus values that depend on which client it's copied to. Capo is also designed for servers that provide completely different services - a web server on one, NTP on another - that still use the same DNS server and have some of the same cron jobs. Capo's real purpose is to let administrators make changes across all of their systems at once when they need to, and it is built to be extended.

## Why write it in Java as opposed to Python or some other language?

Java has a huge standard library, is cross platform and available on almost every major platform. It's stable, well documented and available. Capo is about using things that have been proven to work.

## Why use XML as opposed to JSON?

- **Familiarity:** everyone hates XML equally, but everyone can read it.
- **Available functionality:** almost everything needed is in Java's standard library.
- **XSLT:** any XML and command output can be made into something parseable and reusable, so scripts can change themselves and make files for clients from what other clients reported.
- **Regular expressions:** XPath 2.0 and XSLT 2.0 support them, so just about anything can be parsed into XML with no custom code.
- **Schemas:** each kind of file (policies, configuration, tests) has an XSD, so the editor can lay it out, check it and show help as you type.

## Why use XML namespaces?

Although they add some complexity, they make it clear where an action runs: anything in the server namespace runs on the server, anything in the client namespace runs on the client.
