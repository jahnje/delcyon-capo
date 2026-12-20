Keeps a client on the release it should run: its pin, its tags' release, or the default. When that isn't what it's running, the release's jars are synced into the client's `releases/<version>/lib` and it's told to switch ([activateRelease](element:activateRelease)). What happened is kept in `clients/<id>/update.xml`.

The update script is just `<server:selfUpdate/>`. Releases are published, pinned and pushed from the Release pages.
