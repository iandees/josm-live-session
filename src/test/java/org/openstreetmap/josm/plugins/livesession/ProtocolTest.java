package org.openstreetmap.josm.plugins.livesession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonObject;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;

class ProtocolTest {
    @Test
    void helloCarriesTheIdentity() {
        JsonObject h = Protocol.parse(Protocol.hello("ian", "josm/19678", "k".repeat(32), "tok", 42, "iandees"));
        assertEquals("hello", h.getString("t"));
        assertTrue(h.getBoolean("editor"));
        assertEquals("tok", h.getString("hostToken"));
        assertEquals(42, h.getJsonObject("osmUser").getInt("id"));

        JsonObject anon = Protocol.parse(Protocol.hello("ian", "josm/19678", "k".repeat(32), null, 0, null));
        assertFalse(anon.containsKey("hostToken"));
        assertFalse(anon.containsKey("osmUser"));
    }

    @Test
    void positionsAreLonLat() {
        JsonObject c = Protocol.parse(Protocol.cursor(new LatLon(45.5, -93.25)));
        assertEquals(-93.25, c.getJsonArray("at").getJsonNumber(0).doubleValue());
        assertTrue(Protocol.parse(Protocol.cursor(null)).isNull("at"));

        JsonObject v = Protocol.parse(Protocol.view(new Bounds(44, -94, 45, -93), 15.123));
        assertEquals("[-94.0,44.0,-93.0,45.0]", v.getJsonObject("view").getJsonArray("bbox").toString());
        assertEquals(15.12, v.getJsonObject("view").getJsonNumber("zoom").doubleValue());

        JsonObject chat = Protocol.parse(Protocol.chat("hi", null));
        assertTrue(chat.isNull("at"));
    }

    @Test
    void bigSetsAreSplitIntoFrames() {
        List<JsonObject> features = new ArrayList<>();
        for (int i = 0; i < Protocol.FEATURES_PER_FRAME * 2 + 5; i++) {
            features.add(Json.createObjectBuilder().add("k", "n" + i).add("s", "modified").build());
        }
        List<String> frames = Protocol.editsReset(features);
        assertEquals(3, frames.size());
        assertEquals("edits.reset", Protocol.parse(frames.get(0)).getString("t"));
        assertEquals("edits.patch", Protocol.parse(frames.get(1)).getString("t"));
        int total = frames.stream().mapToInt(f -> {
            JsonObject o = Protocol.parse(f);
            return o.containsKey("features") ? o.getJsonArray("features").size() : o.getJsonArray("put").size();
        }).sum();
        assertEquals(features.size(), total);

        assertEquals(1, Protocol.editsReset(List.of()).size());
    }

    @Test
    void parseRefusesNonObjects() {
        assertNull(Protocol.parse("pong"));
        assertNull(Protocol.parse("[1,2]"));
    }
}
