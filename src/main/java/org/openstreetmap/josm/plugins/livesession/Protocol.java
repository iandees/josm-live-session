package org.openstreetmap.josm.plugins.livesession;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;

/** The frames this client sends. */
public final class Protocol {
    /** Features per {@code edits.*} frame, well under the server's 512 KiB frame limit. */
    static final int FEATURES_PER_FRAME = 400;
    /** The server keeps at most this many features per peer. */
    static final int MAX_FEATURES = 20_000;

    private Protocol() {
    }

    public static String hello(String name, String client, String key, String hostToken, String passcode,
            int osmUserId, String osmUserName) {
        JsonObjectBuilder b = Json.createObjectBuilder()
                .add("t", "hello")
                .add("name", name)
                .add("client", client)
                .add("key", key)
                .add("editor", true);
        if (hostToken != null) {
            b.add("hostToken", hostToken);
        }
        if (passcode != null) {
            b.add("passcode", passcode);
        }
        if (osmUserId > 0 && osmUserName != null) {
            b.add("osmUser", Json.createObjectBuilder().add("id", osmUserId).add("name", osmUserName));
        }
        return b.build().toString();
    }

    public static String cursor(LatLon at) {
        return Json.createObjectBuilder()
                .add("t", "cursor")
                .add("at", at == null ? JsonValue.NULL : position(at).build())
                .build().toString();
    }

    public static String view(Bounds b, double zoom) {
        return Json.createObjectBuilder()
                .add("t", "view")
                .add("view", Json.createObjectBuilder()
                        .add("bbox", Json.createArrayBuilder()
                                .add(round(b.getMinLon())).add(round(b.getMinLat()))
                                .add(round(b.getMaxLon())).add(round(b.getMaxLat())))
                        .add("zoom", Math.round(zoom * 100) / 100.0))
                .build().toString();
    }

    public static String select(Collection<String> ids) {
        JsonArrayBuilder a = Json.createArrayBuilder();
        ids.forEach(a::add);
        return Json.createObjectBuilder().add("t", "select").add("ids", a).build().toString();
    }

    /** A host-only message that names one peer: {@code kick}, {@code ban}, {@code promote} or {@code demote}. */
    public static String hostAction(String type, String peerId) {
        return Json.createObjectBuilder().add("t", type).add("peer", peerId).build().toString();
    }

    /**
     * A sketch for everyone to see. {@code id} must be {@code d-<own peer id>-<number>}; a stroke has 2 to
     * 2000 points, an arrow 2, a pin 1 (with an optional label).
     */
    public static String drawAdd(String id, String kind, List<LatLon> coords, String colorHex, int width,
            String label) {
        JsonArrayBuilder points = Json.createArrayBuilder();
        coords.forEach(ll -> points.add(position(ll)));
        JsonObjectBuilder d = Json.createObjectBuilder()
                .add("id", id)
                .add("kind", kind)
                .add("coords", points)
                .add("color", colorHex)
                .add("width", width);
        if (label != null && !label.isBlank()) {
            d.add("label", label.length() > 200 ? label.substring(0, 200) : label);
        } else {
            d.add("label", JsonValue.NULL);
        }
        return Json.createObjectBuilder().add("t", "draw.add").add("drawing", d).build().toString();
    }

    /** Removes one sketch: your own, or any if you are a host. */
    public static String drawRemove(String id) {
        return Json.createObjectBuilder().add("t", "draw.remove").add("id", id).build().toString();
    }

    /** Clears your own sketches, or (host only) everyone's. */
    public static String drawClear(boolean mine) {
        return Json.createObjectBuilder().add("t", "draw.clear").add("mine", mine).build().toString();
    }

    /** Removes a photo: your own, or any if you are a host. */
    public static String photoRemove(String id) {
        return Json.createObjectBuilder().add("t", "photo.remove").add("id", id).build().toString();
    }

    /** Announces an upload to the session; follow it with the new set of edits. */
    public static String uploaded(long changeset, int count) {
        return Json.createObjectBuilder().add("t", "uploaded").add("changeset", changeset).add("count", count)
                .build().toString();
    }

    /** Ends the session for everyone (host only). */
    public static String end() {
        return Json.createObjectBuilder().add("t", "end").build().toString();
    }

    /** Locks or unlocks the session to newcomers (host only). */
    public static String lock(boolean locked) {
        return Json.createObjectBuilder().add("t", "session.set").add("locked", locked).build().toString();
    }

    public static String chat(String text) {
        return Json.createObjectBuilder()
                .add("t", "chat")
                .add("text", text)
                .build().toString();
    }

    /**
     * Frames that replace the published set with {@code features}: an {@code edits.reset} with the
     * first part, then patches with the rest.
     */
    public static List<String> editsReset(List<JsonObject> features) {
        List<String> frames = new ArrayList<>();
        List<JsonObject> all = features.size() > MAX_FEATURES ? features.subList(0, MAX_FEATURES) : features;
        int first = Math.min(all.size(), FEATURES_PER_FRAME);
        frames.add(Json.createObjectBuilder()
                .add("t", "edits.reset")
                .add("features", array(all.subList(0, first)))
                .build().toString());
        for (int i = first; i < all.size(); i += FEATURES_PER_FRAME) {
            frames.add(patch(all.subList(i, Math.min(all.size(), i + FEATURES_PER_FRAME)), List.of()));
        }
        return frames;
    }

    /** {@code edits.patch} frames for a change, split to fit the frame limit. */
    public static List<String> editsPatch(EditFeatures.Patch p) {
        List<String> frames = new ArrayList<>();
        for (int i = 0; i < p.del.size(); i += FEATURES_PER_FRAME * 10) {
            frames.add(patch(List.of(), p.del.subList(i, Math.min(p.del.size(), i + FEATURES_PER_FRAME * 10))));
        }
        for (int i = 0; i < p.put.size(); i += FEATURES_PER_FRAME) {
            frames.add(patch(p.put.subList(i, Math.min(p.put.size(), i + FEATURES_PER_FRAME)), List.of()));
        }
        return frames;
    }

    private static String patch(List<JsonObject> put, List<String> del) {
        JsonArrayBuilder d = Json.createArrayBuilder();
        del.forEach(d::add);
        return Json.createObjectBuilder()
                .add("t", "edits.patch")
                .add("put", array(put))
                .add("del", d)
                .build().toString();
    }

    private static JsonArrayBuilder array(List<JsonObject> items) {
        JsonArrayBuilder a = Json.createArrayBuilder();
        items.forEach(a::add);
        return a;
    }

    private static JsonArrayBuilder position(LatLon ll) {
        return Json.createArrayBuilder().add(round(ll.lon())).add(round(ll.lat()));
    }

    private static double round(double v) {
        return Math.round(v * 1e7) / 1e7;
    }

    /** Parses a frame; {@code null} if it is not a JSON object. */
    public static JsonObject parse(String text) {
        try (JsonReader r = Json.createReader(new StringReader(text))) {
            JsonValue v = r.readValue();
            return v instanceof JsonObject ? (JsonObject) v : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
