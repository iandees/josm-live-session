# josm-live-session

A JOSM plugin for **live sessions**: other people watch you map in real time (your pointer, your view and your unsaved edits) and chat with you. They can watch in a web browser or join from JOSM or [osm-gpui](https://github.com/iandees/osm-gpui) and be seen the same way. It's meant for mapathons, teaching and pairing.

Everything shared is **visual only**. Other people's edits are drawn on a separate *Live session* layer and never enter your data layer, and the session never uploads anything.

It uses the same server and protocol as osm-gpui's live sessions: the server is `workers/live` in the osm-gpui repo (running at `https://live.mapki.com`), and the protocol is specified in [`docs/live-sessions.md`](https://github.com/iandees/osm-gpui/blob/main/docs/live-sessions.md).

## Using it

- **Tools › Live Session › Start Live Session** starts a session and copies its link. Share the link.
- **Tools › Live Session › Join Live Session…**: paste a link. A link already on the clipboard is filled in.
- **Join in my editor** on a session's web page joins through Remote Control (`join_live_session`, below). JOSM asks before joining.
- The **Live Session** panel shows who is here (double-click someone to follow their view), the chat (the pin button pins your next message to the map at your pointer), and Start/Join/Copy link/Leave buttons.
- The **Live session** layer shows the others' unsaved edits in their colour (created: solid, modified: dashed, deleted: red dashed), their pointers with names, sketches and pinned messages.
- When the person who started the session leaves, it ends for everyone.

What others see of you: your name (your OSM user name if you are signed in, or the `live-session.name` preference), your pointer, your view, your selection, and the objects in the active data layer that you have changed and not uploaded.

### Remote Control

```
GET http://127.0.0.1:8111/join_live_session?url=<session link>
```

`url` must come last, as with `import`. The command has its own permission under *Preferences › Remote Control*. Because any web page can send it, JOSM always asks before joining, even when the permission is on.

### Preferences

| Key | Default | |
|---|---|---|
| `live-session.server` | `https://live.mapki.com` | Where new sessions are started. Joining uses the server in the link. |
| `live-session.name` | your OSM user name | The name others see. |

## Building

```
./gradlew build      # build/dist/live-session.jar
./gradlew test
./gradlew runJosm    # a JOSM with the plugin, in a throwaway home directory
```

To run against a local server, start it in osm-gpui's `workers/live` with `npm run dev`, then set `live-session.server` to `http://127.0.0.1:8787`.

The WebSocket client is Java's own `java.net.http`, and JSON goes through the `jakarta.json` that JOSM bundles, so the plugin needs no libraries of its own.

## Not done yet

- Drawing: other people's sketches are shown, but there is no tool for drawing your own yet.
- Announcing uploads (`uploaded`) and clearing the shared edits straight after one. For now the edits clear within a couple of seconds, when JOSM marks them uploaded.
- Only the active data layer is shared.
- Translations, and a lower `plugin.main.version` (check with `./gradlew minJosmVersionClasses`).
