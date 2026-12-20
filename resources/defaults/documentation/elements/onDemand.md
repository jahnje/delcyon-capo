How the server reaches a client whenever it needs to. The client's standby request runs `<server:onDemand duration="${standbyDuration}"/>`, which holds the connection open for up to `duration` milliseconds and runs whatever the server has queued for that client - lists, reads, writes, scans, package queries, conformance checks - over it. When the time's up the client makes the request again.

Everything sent this way is still checked by the client's policy (`config/policy.xml`).
