# josm-live-session

A JOSM plugin for **live sessions**: other people watch you map in real time (your pointer, your view and your unsaved edits) and chat with you. They can watch in a web browser or join from JOSM or [osm-gpui](https://github.com/iandees/osm-gpui) and be seen the same way. It's meant for mapathons, teaching and pairing.

Everything shared is **visual only**. Other people's edits are drawn on a separate *Live session* layer and never enter your data layer, and the session never uploads anything.

It uses the same server and protocol as osm-gpui's live sessions: the server is [osm-live](https://github.com/iandees/osm-live) (running at `https://live.mapki.com`), and the protocol is specified in [`PROTOCOL.md`](https://github.com/iandees/osm-live/blob/main/PROTOCOL.md).

## Using it

- **Tools › Live Session › Start Live Session** starts a session and copies its link. Share the link. Sessions are private: the link ends in `#p=<passcode>`, so only share it with people you want in.
- **Tools › Live Session › Join Live Session…**: paste a link. A link already on the clipboard is filled in. A link without a passcode to a private session asks you for it.
- **Join in my editor** on a session's web page joins through Remote Control (`join_live_session`, below). JOSM asks before joining.
- **Tools › Live Session › Share Live Session…** shows a QR code of the link (so phones can join quickly), the link with an option to leave the passcode out of it, and the passcode, hidden until you tick Show, with copy buttons.
- The **Live Session** panel shows who is here (double-click someone to follow their view), the chat, and Start/Join/Copy link/Share/Leave buttons. Joining a session zooms to what the others are looking at.
- **Sketching**: press **Sketch** in the panel (or pick the Live sketch tool in the toolbar). Drag for a line, Shift+drag for an arrow, click for a pin with a label. Right-click a sketch to remove it (yours, or anyone's if you are a host). **Undo** removes your last sketch and **Clear** all of yours; hosts also get "Clear everyone's sketches" in the people menu.
- Photo pins show as cameras: click to open the photo, right-click to remove it (yours, or anyone's if you are a host).
- Other people's selections are outlined on the map in their colour.
- When you upload, the session is told (the chat shows who uploaded, and the changeset), and your shared edits are cleared.
- The **Live session** layer shows the others' unsaved edits in their colour (created: solid, modified: dashed, deleted: red dashed), their pointers with names, sketches and labelled pins, photo pins, and shared locations.
- A host (right-click a person in the panel) can kick, ban, make another person a host, and lock the session so newcomers are refused. Anyone who has been in before can still come back to a locked session.
- When a host leaves, JOSM asks whether to hand the session to someone else, end it for everyone, or leave it open. A session stays open for up to 24 hours after the last person leaves. Closing JOSM does not ask: it just leaves the session open.
- Chat is limited by the server to a burst of five messages, then one every two seconds.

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

To run against a local server, run `npm install` then `npm run dev` in a checkout of [osm-live](https://github.com/iandees/osm-live), then set `live-session.server` to `http://127.0.0.1:8787`.

The WebSocket client is Java's own `java.net.http`, and JSON goes through the `jakarta.json` that JOSM bundles, so the plugin needs no libraries of its own.

## Not done yet

- Only the active data layer is shared.
- Changing your name or colour after joining, clicking an edit to see its tags, and unread chat badges.
- Posting photos from JOSM (the web viewer does that).
- Translations, and a lower `plugin.main.version` (check with `./gradlew minJosmVersionClasses`).
