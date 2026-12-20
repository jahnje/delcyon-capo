# Installation

The original plan had three kinds of installation; the command for a local client is shown at the end of this page.

## Server

- Generates the server's keys.
- Prepares its directories and repository.
- Installs as a service.

## Remote client (from the server)

- Uses a shell resource to connect to a remote machine.
- Checks for what's needed (a JVM), downloading and installing it locally if need be.
- Runs the local client install with the right arguments from the server: the server's address, a one time password, the JVM's location.

This one is still to be built: today the command below is run on the machine.

## Local client

- Generates the client's keys.
- Diffie-Hellman key exchange with the server.
- Registers its public key with the server (needs the one time password).
- Stores the client id the server gives it.
- Downloads the server's SSL key and the client configuration.
- Installs as a service and starts (or runs once from the command line).
- From then on it checks in as usual.

The install script also checks the connection to the server and says how it went, and writes a client policy that lets the server manage configuration files (writes allowed except to the never-read secrets). The one time password is under Admin > Client registration.
