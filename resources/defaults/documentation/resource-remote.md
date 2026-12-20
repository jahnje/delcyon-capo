# remote:

A resource on the client the request is from: `remote:file:/etc/ssh/sshd_config`. Reading it asks the client, which applies its policy (never-read paths are refused); writing it asks the client too, and only goes where its policy's `allowWrite` lets it.
