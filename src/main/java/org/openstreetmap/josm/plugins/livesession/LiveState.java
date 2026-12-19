package org.openstreetmap.josm.plugins.livesession;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.json.JsonArray;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;

/**
 * What is known about a session: the people in it and what they share. Changed only on the
 * event dispatch thread, by {@link #apply}.
 */
public final class LiveState {
    /** Most chat messages kept. */
    static final int CHAT_LIMIT = 200;

    /** A person in the session. */
    public static final class Peer {
        public final String id;
        public final String name;
        public final Color color;
        public final String client;
        public final boolean editor;
        public final boolean host;
        public final boolean online;

        Peer(JsonObject o) {
            id = o.getString("id", "?");
            name = o.getString("name", "?");
            color = parseColor(o.getString("color", "#888888"));
            client = o.getString("client", "");
            editor = o.getBoolean("editor", false);
            host = o.getBoolean("host", false);
            online = o.getBoolean("online", true);
        }
    }

    /** Someone else's unuploaded change, drawn on the map. */
    public static final class Feature {
        public final String key;
        public final String status;
        public final Map<String, String> tags;
        /** One point for a node, the way's points for a way, none for a relation. */
        public final List<LatLon> coords;

        Feature(JsonObject o) {
            key = o.getString("k", "");
            status = o.getString("s", "modified");
            Map<String, String> t = new LinkedHashMap<>();
            JsonObject tagObj = objectOrNull(o, "tags");
            if (tagObj != null) {
                tagObj.forEach((k, v) -> {
                    if (v instanceof JsonString) {
                        t.put(k, ((JsonString) v).getString());
                    }
                });
            }
            tags = t;
            JsonObject g = objectOrNull(o, "g");
            List<LatLon> c = new ArrayList<>();
            if (g != null) {
                JsonValue coordinates = g.get("coordinates");
                if ("Point".equals(g.getString("type", "")) && coordinates instanceof JsonArray) {
                    LatLon ll = position((JsonArray) coordinates);
                    if (ll != null) {
                        c.add(ll);
                    }
                } else if (coordinates instanceof JsonArray) {
                    c.addAll(positions((JsonArray) coordinates));
                }
            }
            coords = c;
        }

        public boolean isPoint() {
            return key.startsWith("n");
        }

        public boolean isClosed() {
            return coords.size() > 3 && coords.get(0).equals(coords.get(coords.size() - 1));
        }
    }

    /** A sketch on the map. */
    public static final class Drawing {
        public final String id;
        public final String from;
        public final String kind;
        public final List<LatLon> coords;
        public final Color color;
        public final float width;
        public final String label;

        Drawing(JsonObject o) {
            id = o.getString("id", "");
            from = o.getString("from", "");
            kind = o.getString("kind", "stroke");
            JsonValue c = o.get("coords");
            coords = c instanceof JsonArray ? positions((JsonArray) c) : Collections.emptyList();
            color = parseColor(o.getString("color", "#e6194b"));
            JsonValue w = o.get("width");
            width = w instanceof JsonNumber ? (float) ((JsonNumber) w).doubleValue() : 3f;
            JsonValue l = o.get("label");
            label = l instanceof JsonString ? ((JsonString) l).getString() : null;
        }
    }

    /** A chat line. */
    public static final class ChatMessage {
        public final String id;
        public final String from;
        public final long ts;
        public final String text;
        /** Where it is pinned, or {@code null}. */
        public final LatLon at;
        /** {@code chat} or {@code uploaded}. */
        public final String kind;

        ChatMessage(JsonObject o) {
            id = o.getString("id", "");
            from = o.getString("from", "");
            JsonValue t = o.get("ts");
            ts = t instanceof JsonNumber ? ((JsonNumber) t).longValue() : System.currentTimeMillis();
            text = o.getString("text", "");
            JsonValue a = o.get("at");
            at = a instanceof JsonArray ? position((JsonArray) a) : null;
            kind = o.getString("kind", "chat");
        }
    }

    /** A pointer and when it last moved. */
    public static final class Cursor {
        public final LatLon at;
        public final long seen;

        Cursor(LatLon at, long seen) {
            this.at = at;
            this.seen = seen;
        }
    }

    /** What a message changed, so the UI can redraw only what it must. */
    public enum Change {
        NOTHING, MAP, PEOPLE, CHAT, ALL, ENDED
    }

    /** This client's peer id, once welcomed. */
    public String self;
    public String title = "";
    public final Map<String, Peer> peers = new LinkedHashMap<>();
    public final Map<String, Map<String, Feature>> edits = new LinkedHashMap<>();
    public final Map<String, Cursor> cursors = new LinkedHashMap<>();
    public final Map<String, Bounds> views = new LinkedHashMap<>();
    public final Map<String, List<String>> selections = new LinkedHashMap<>();
    public final Map<String, Drawing> drawings = new LinkedHashMap<>();
    public final List<ChatMessage> chat = new ArrayList<>();
    /** The last {@code error} the server sent. */
    public String lastError;

    /** Applies one server message. */
    public Change apply(JsonObject m) {
        String type = m.getString("t", "");
        String from = m.getString("from", null);
        switch (type) {
            case "welcome":
                welcome(m);
                return Change.ALL;
            case "peer": {
                JsonObject p = objectOrNull(m, "peer");
                if (p != null) {
                    Peer peer = new Peer(p);
                    peers.put(peer.id, peer);
                    if (!peer.online) {
                        cursors.remove(peer.id);
                    }
                }
                return Change.PEOPLE;
            }
            case "cursor": {
                if (from == null) {
                    return Change.NOTHING;
                }
                JsonValue at = m.get("at");
                LatLon ll = at instanceof JsonArray ? position((JsonArray) at) : null;
                if (ll == null) {
                    cursors.remove(from);
                } else {
                    cursors.put(from, new Cursor(ll, System.currentTimeMillis()));
                }
                return Change.MAP;
            }
            case "view": {
                Bounds b = bounds(objectOrNull(m, "view"));
                if (from != null && b != null) {
                    views.put(from, b);
                }
                return Change.PEOPLE;
            }
            case "select": {
                JsonValue ids = m.get("ids");
                if (from != null && ids instanceof JsonArray) {
                    selections.put(from, strings((JsonArray) ids));
                }
                return Change.MAP;
            }
            case "edits.reset": {
                if (from == null) {
                    return Change.NOTHING;
                }
                Map<String, Feature> set = new LinkedHashMap<>();
                JsonValue fs = m.get("features");
                if (fs instanceof JsonArray) {
                    for (JsonValue v : (JsonArray) fs) {
                        if (v instanceof JsonObject) {
                            Feature f = new Feature((JsonObject) v);
                            set.put(f.key, f);
                        }
                    }
                }
                edits.put(from, set);
                return Change.ALL;
            }
            case "edits.patch": {
                if (from == null) {
                    return Change.NOTHING;
                }
                Map<String, Feature> set = edits.computeIfAbsent(from, k -> new LinkedHashMap<>());
                JsonValue del = m.get("del");
                if (del instanceof JsonArray) {
                    strings((JsonArray) del).forEach(set::remove);
                }
                JsonValue put = m.get("put");
                if (put instanceof JsonArray) {
                    for (JsonValue v : (JsonArray) put) {
                        if (v instanceof JsonObject) {
                            Feature f = new Feature((JsonObject) v);
                            set.put(f.key, f);
                        }
                    }
                }
                return Change.ALL;
            }
            case "chat": {
                JsonObject msg = objectOrNull(m, "msg");
                if (msg != null) {
                    addChat(new ChatMessage(msg));
                }
                return Change.CHAT;
            }
            case "draw.add": {
                JsonObject d = objectOrNull(m, "drawing");
                if (d != null) {
                    Drawing drawing = new Drawing(d);
                    drawings.put(drawing.id, drawing);
                }
                return Change.MAP;
            }
            case "draw.remove":
                drawings.remove(m.getString("id", ""));
                return Change.MAP;
            case "draw.clear":
                if (m.getBoolean("mine", true)) {
                    drawings.values().removeIf(d -> d.from.equals(from));
                } else {
                    drawings.clear();
                }
                return Change.MAP;
            case "error":
                lastError = m.getString("message", m.getString("code", "error"));
                return Change.PEOPLE;
            case "session.end":
                return Change.ENDED;
            default:
                // "uploaded" is also announced as a chat message; anything newer is ignored.
                return Change.NOTHING;
        }
    }

    private void welcome(JsonObject m) {
        self = m.getString("self", null);
        JsonObject session = objectOrNull(m, "session");
        if (session != null) {
            title = session.getString("title", "");
        }
        peers.clear();
        JsonValue ps = m.get("peers");
        if (ps instanceof JsonArray) {
            for (JsonValue v : (JsonArray) ps) {
                if (v instanceof JsonObject) {
                    Peer p = new Peer((JsonObject) v);
                    peers.put(p.id, p);
                }
            }
        }
        edits.clear();
        JsonObject e = objectOrNull(m, "edits");
        if (e != null) {
            e.forEach((peer, list) -> {
                Map<String, Feature> set = new LinkedHashMap<>();
                if (list instanceof JsonArray) {
                    for (JsonValue v : (JsonArray) list) {
                        if (v instanceof JsonObject) {
                            Feature f = new Feature((JsonObject) v);
                            set.put(f.key, f);
                        }
                    }
                }
                edits.put(peer, set);
            });
        }
        drawings.clear();
        JsonValue ds = m.get("drawings");
        if (ds instanceof JsonArray) {
            for (JsonValue v : (JsonArray) ds) {
                if (v instanceof JsonObject) {
                    Drawing d = new Drawing((JsonObject) v);
                    drawings.put(d.id, d);
                }
            }
        }
        chat.clear();
        JsonValue cs = m.get("chat");
        if (cs instanceof JsonArray) {
            for (JsonValue v : (JsonArray) cs) {
                if (v instanceof JsonObject) {
                    addChat(new ChatMessage((JsonObject) v));
                }
            }
        }
        cursors.clear();
        JsonObject cur = objectOrNull(m, "cursors");
        if (cur != null) {
            long now = System.currentTimeMillis();
            cur.forEach((peer, v) -> {
                LatLon ll = v instanceof JsonArray ? position((JsonArray) v) : null;
                if (ll != null) {
                    cursors.put(peer, new Cursor(ll, now));
                }
            });
        }
        views.clear();
        JsonObject vs = objectOrNull(m, "views");
        if (vs != null) {
            vs.forEach((peer, v) -> {
                Bounds b = v instanceof JsonObject ? bounds((JsonObject) v) : null;
                if (b != null) {
                    views.put(peer, b);
                }
            });
        }
        selections.clear();
        JsonObject ss = objectOrNull(m, "selections");
        if (ss != null) {
            ss.forEach((peer, v) -> {
                if (v instanceof JsonArray) {
                    selections.put(peer, strings((JsonArray) v));
                }
            });
        }
    }

    private void addChat(ChatMessage msg) {
        chat.add(msg);
        if (chat.size() > CHAT_LIMIT) {
            chat.subList(0, chat.size() - CHAT_LIMIT).clear();
        }
    }

    /** The peer's name, or "someone". */
    public String nameOf(String peerId) {
        Peer p = peers.get(peerId);
        return p == null ? "someone" : p.name;
    }

    /** The peer's colour, or grey. */
    public Color colorOf(String peerId) {
        Peer p = peers.get(peerId);
        return p == null ? Color.GRAY : p.color;
    }

    static Color parseColor(String hex) {
        try {
            return Color.decode(hex);
        } catch (NumberFormatException e) {
            return Color.GRAY;
        }
    }

    static JsonObject objectOrNull(JsonObject o, String key) {
        JsonValue v = o.get(key);
        return v instanceof JsonObject ? (JsonObject) v : null;
    }

    static LatLon position(JsonArray a) {
        if (a.size() < 2 || !(a.get(0) instanceof JsonNumber) || !(a.get(1) instanceof JsonNumber)) {
            return null;
        }
        double lon = a.getJsonNumber(0).doubleValue();
        double lat = a.getJsonNumber(1).doubleValue();
        if (!Double.isFinite(lat) || !Double.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) {
            return null;
        }
        return new LatLon(lat, lon);
    }

    static List<LatLon> positions(JsonArray a) {
        List<LatLon> out = new ArrayList<>(a.size());
        for (JsonValue v : a) {
            if (v instanceof JsonArray) {
                LatLon ll = position((JsonArray) v);
                if (ll != null) {
                    out.add(ll);
                }
            }
        }
        return out;
    }

    static List<String> strings(JsonArray a) {
        List<String> out = new ArrayList<>(a.size());
        for (JsonValue v : a) {
            if (v instanceof JsonString) {
                out.add(((JsonString) v).getString());
            }
        }
        return out;
    }

    static Bounds bounds(JsonObject view) {
        if (view == null) {
            return null;
        }
        JsonValue b = view.get("bbox");
        if (!(b instanceof JsonArray) || ((JsonArray) b).size() != 4) {
            return null;
        }
        JsonArray a = (JsonArray) b;
        for (int i = 0; i < 4; i++) {
            if (!(a.get(i) instanceof JsonNumber)) {
                return null;
            }
        }
        double w = a.getJsonNumber(0).doubleValue();
        double s = a.getJsonNumber(1).doubleValue();
        double e = a.getJsonNumber(2).doubleValue();
        double n = a.getJsonNumber(3).doubleValue();
        if (s > n || Math.abs(s) > 90 || Math.abs(n) > 90 || Math.abs(w) > 180 || Math.abs(e) > 180) {
            return null;
        }
        return new Bounds(s, w, n, e);
    }
}
