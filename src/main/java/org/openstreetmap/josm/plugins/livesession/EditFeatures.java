package org.openstreetmap.josm.plugins.livesession;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonValue;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;

/**
 * Turns a data set's unuploaded changes into the protocol's edit features (see "Edits" in
 * {@code docs/live-sessions.md} of osm-gpui), and works out what changed since the last ones sent.
 */
public final class EditFeatures {
    private EditFeatures() {
    }

    /** The element key: {@code n}, {@code w} or {@code r} and the id (negative for new objects). */
    public static String key(OsmPrimitive p) {
        String prefix;
        switch (p.getType()) {
            case NODE:
                prefix = "n";
                break;
            case WAY:
                prefix = "w";
                break;
            default:
                prefix = "r";
        }
        return prefix + p.getUniqueId();
    }

    /** {@code created}, {@code modified}, {@code deleted}, or {@code null} for an unchanged object. */
    static String status(OsmPrimitive p) {
        if (p.isDeleted()) {
            // Created and deleted again: nothing to upload, nothing to show.
            return p.isNew() ? null : "deleted";
        }
        if (p.isNew()) {
            return "created";
        }
        return p.isModified() ? "modified" : null;
    }

    /** Every edit feature of {@code ds}, by key, in a stable order. */
    public static Map<String, JsonObject> collect(DataSet ds) {
        Map<String, JsonObject> out = new LinkedHashMap<>();
        if (ds == null) {
            return out;
        }
        for (Way w : ds.getWays()) {
            String s = status(w);
            if (s == null && !w.isDeleted() && w.getNodes().stream().anyMatch(n -> status(n) != null)) {
                // The way's own record is unchanged but a node of it moved: show the new shape.
                s = "modified";
            }
            if (s != null) {
                out.put(key(w), feature(w, s, wayGeometry(w)));
            }
        }
        for (Node n : ds.getNodes()) {
            String s = status(n);
            if (s == null) {
                continue;
            }
            // A plain vertex of a way that is already sent would only be drawn twice.
            if (!n.isTagged() && n.getParentWays().stream().anyMatch(w -> out.containsKey(key(w)))) {
                continue;
            }
            out.put(key(n), feature(n, s, pointGeometry(n)));
        }
        for (Relation r : ds.getRelations()) {
            String s = status(r);
            if (s != null) {
                out.put(key(r), feature(r, s, null));
            }
        }
        return out;
    }

    private static JsonObject feature(OsmPrimitive p, String status, JsonObject geometry) {
        JsonObjectBuilder tags = Json.createObjectBuilder();
        p.getKeys().forEach(tags::add);
        return Json.createObjectBuilder()
                .add("k", key(p))
                .add("s", status)
                .add("tags", tags)
                .add("g", geometry == null ? JsonValue.NULL : geometry)
                .build();
    }

    private static JsonObject pointGeometry(Node n) {
        if (!n.isLatLonKnown()) {
            return null;
        }
        return Json.createObjectBuilder()
                .add("type", "Point")
                .add("coordinates", position(n))
                .build();
    }

    private static JsonObject wayGeometry(Way w) {
        JsonArrayBuilder coords = Json.createArrayBuilder();
        int count = 0;
        for (Node n : w.getNodes()) {
            if (n.isLatLonKnown()) {
                coords.add(position(n));
                count++;
            }
        }
        if (count < 2) {
            return null;
        }
        return Json.createObjectBuilder()
                .add("type", "LineString")
                .add("coordinates", coords)
                .build();
    }

    private static JsonArrayBuilder position(Node n) {
        // About 1 cm; keeps frames small.
        return Json.createArrayBuilder()
                .add(Math.round(n.lon() * 1e7) / 1e7)
                .add(Math.round(n.lat() * 1e7) / 1e7);
    }

    /** What to send to go from {@code published} to {@code current}. */
    public static final class Patch {
        /** Added or changed features. */
        public final List<JsonObject> put = new ArrayList<>();
        /** Keys of features that are gone. */
        public final List<String> del = new ArrayList<>();

        public boolean isEmpty() {
            return put.isEmpty() && del.isEmpty();
        }
    }

    /** The difference between the features last sent and the current ones. */
    public static Patch diff(Map<String, JsonObject> published, Map<String, JsonObject> current) {
        Patch patch = new Patch();
        for (Map.Entry<String, JsonObject> e : current.entrySet()) {
            if (!Objects.equals(published.get(e.getKey()), e.getValue())) {
                patch.put.add(e.getValue());
            }
        }
        for (String k : published.keySet()) {
            if (!current.containsKey(k)) {
                patch.del.add(k);
            }
        }
        return patch;
    }
}
