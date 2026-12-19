package org.openstreetmap.josm.plugins.livesession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import jakarta.json.JsonObject;
import jakarta.json.JsonValue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;

class EditFeaturesTest {
    @BeforeAll
    static void preferences() {
        // Nodes and ways read preferences when their classes load.
        Config.setPreferencesInstance(new MemoryPreferences());
    }

    /** A downloaded (unmodified) node. */
    private static Node node(long id, double lat, double lon) {
        Node n = new Node(id, 1);
        n.setCoor(new LatLon(lat, lon));
        n.setModified(false);
        return n;
    }

    private static DataSet downloaded() {
        DataSet ds = new DataSet();
        Node a = node(1, 45.0, -93.0);
        Node b = node(2, 45.001, -93.0);
        Node c = node(3, 45.001, -93.001);
        ds.addPrimitive(a);
        ds.addPrimitive(b);
        ds.addPrimitive(c);
        Way w = new Way(10, 1);
        w.setNodes(List.of(a, b, c));
        w.put("highway", "residential");
        w.setModified(false);
        ds.addPrimitive(w);
        return ds;
    }

    @Test
    void anUnchangedDataSetHasNoFeatures() {
        assertTrue(EditFeatures.collect(downloaded()).isEmpty());
        assertTrue(EditFeatures.collect(null).isEmpty());
    }

    @Test
    void aRetaggedWayIsModifiedWithItsShape() {
        DataSet ds = downloaded();
        Way w = (Way) ds.getPrimitiveById(10, org.openstreetmap.josm.data.osm.OsmPrimitiveType.WAY);
        w.put("surface", "asphalt");
        w.setModified(true); // as ChangePropertyCommand does
        Map<String, JsonObject> f = EditFeatures.collect(ds);
        assertEquals(List.of("w10"), List.copyOf(f.keySet()));
        JsonObject way = f.get("w10");
        assertEquals("modified", way.getString("s"));
        assertEquals("asphalt", way.getJsonObject("tags").getString("surface"));
        assertEquals("LineString", way.getJsonObject("g").getString("type"));
        assertEquals(3, way.getJsonObject("g").getJsonArray("coordinates").size());
        // [lon, lat]
        assertEquals(-93.0, way.getJsonObject("g").getJsonArray("coordinates").getJsonArray(0).getJsonNumber(0)
                .doubleValue());
    }

    @Test
    void aMovedVertexShowsAsItsWayNotTwice() {
        DataSet ds = downloaded();
        Node b = (Node) ds.getPrimitiveById(2, org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE);
        b.setCoor(new LatLon(45.002, -93.0));
        b.setModified(true);
        Map<String, JsonObject> f = EditFeatures.collect(ds);
        assertEquals(List.of("w10"), List.copyOf(f.keySet()));
        assertEquals(45.002, f.get("w10").getJsonObject("g").getJsonArray("coordinates").getJsonArray(1)
                .getJsonNumber(1).doubleValue());
    }

    @Test
    void createdTaggedNodesAndDeletedObjects() {
        DataSet ds = downloaded();
        Node poi = new Node(new LatLon(45.0005, -93.0005));
        poi.put("amenity", "cafe");
        ds.addPrimitive(poi);
        Relation r = new Relation(20, 1);
        r.setModified(false);
        ds.addPrimitive(r);
        r.setDeleted(true);
        Way w = (Way) ds.getPrimitiveById(10, org.openstreetmap.josm.data.osm.OsmPrimitiveType.WAY);
        w.setDeleted(true);
        Map<String, JsonObject> f = EditFeatures.collect(ds);
        assertEquals("deleted", f.get("w10").getString("s"));
        assertFalse(f.get("w10").isNull("g"), "a deleted way keeps the shape it had");
        String poiKey = "n" + poi.getUniqueId();
        assertTrue(poi.getUniqueId() < 0);
        assertEquals("created", f.get(poiKey).getString("s"));
        assertEquals("Point", f.get(poiKey).getJsonObject("g").getString("type"));
        assertEquals("deleted", f.get("r20").getString("s"));
        assertEquals(JsonValue.NULL, f.get("r20").get("g"));
    }

    @Test
    void createdThenDeletedIsNothing() {
        DataSet ds = downloaded();
        Node n = new Node(new LatLon(45, -93));
        n.put("amenity", "bench");
        ds.addPrimitive(n);
        n.setDeleted(true);
        assertTrue(EditFeatures.collect(ds).isEmpty());
    }

    @Test
    void diffPutsChangesAndDeletesWhatIsGone() {
        DataSet ds = downloaded();
        Way w = (Way) ds.getPrimitiveById(10, org.openstreetmap.josm.data.osm.OsmPrimitiveType.WAY);
        w.put("surface", "asphalt");
        w.setModified(true);
        Map<String, JsonObject> first = EditFeatures.collect(ds);

        assertTrue(EditFeatures.diff(first, EditFeatures.collect(ds)).isEmpty());

        w.put("surface", "gravel");
        w.setModified(true);
        Node poi = new Node(new LatLon(45.0005, -93.0005));
        poi.put("shop", "bakery");
        ds.addPrimitive(poi);
        EditFeatures.Patch p = EditFeatures.diff(first, EditFeatures.collect(ds));
        assertEquals(2, p.put.size());
        assertTrue(p.del.isEmpty());

        Map<String, JsonObject> second = EditFeatures.collect(ds);
        w.setModified(false);
        w.put("surface", "asphalt");
        w.setModified(false);
        p = EditFeatures.diff(second, EditFeatures.collect(ds));
        assertEquals(List.of("w10"), p.del);
    }
}
