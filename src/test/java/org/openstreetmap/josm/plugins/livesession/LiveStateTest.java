package org.openstreetmap.josm.plugins.livesession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import jakarta.json.JsonObject;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;

class LiveStateTest {
    private static JsonObject msg(String json) {
        JsonObject o = Protocol.parse(json.replace('\'', '"'));
        assertNotNull(o, json);
        return o;
    }

    private static final String WELCOME = "{'t':'welcome','self':'p2',"
            + "'session':{'id':'abc','title':'Mapathon','createdAt':1},"
            + "'peers':[{'id':'p1','name':'ian','color':'#e6194b','client':'osm-gpui/0.23.0','editor':true,"
            + "'host':true,'online':true,'osmUser':null},"
            + "{'id':'p2','name':'me','color':'#3cb44b','client':'josm/19678','editor':true,'host':false,"
            + "'online':true,'osmUser':null}],"
            + "'edits':{'p1':[{'k':'w-3','s':'created','tags':{'building':'yes'},"
            + "'g':{'type':'LineString','coordinates':[[-93,45],[-93,45.001],[-93.001,45.001],[-93,45]]}}]},"
            + "'drawings':[{'id':'d-p1-1','from':'p1','kind':'arrow','coords':[[-93,45],[-93.1,45.1]],"
            + "'color':'#e6194b','width':3,'label':null}],"
            + "'chat':[{'id':'m1','from':'p1','ts':5,'text':'hi','at':[-93,45],'kind':'chat'}],"
            + "'cursors':{'p1':[-93.26,44.98]},"
            + "'views':{'p1':{'bbox':[-93.3,44.9,-93.2,45.0],'zoom':15}},"
            + "'selections':{'p1':['w12']}}";

    @Test
    void welcomeIsTheWholeState() {
        LiveState st = new LiveState();
        assertEquals(LiveState.Change.ALL, st.apply(msg(WELCOME)));
        assertEquals("p2", st.self);
        assertEquals("Mapathon", st.title);
        assertEquals(2, st.peers.size());
        assertTrue(st.peers.get("p1").host);
        LiveState.Feature f = st.edits.get("p1").get("w-3");
        assertEquals("created", f.status);
        assertEquals(4, f.coords.size());
        assertTrue(f.isClosed());
        assertEquals(new LatLon(45, -93), f.coords.get(0));
        assertEquals("arrow", st.drawings.get("d-p1-1").kind);
        assertEquals("hi", st.chat.get(0).text);
        assertEquals(new LatLon(44.98, -93.26), st.cursors.get("p1").at);
        assertEquals(44.9, st.views.get("p1").getMinLat(), 1e-9);
        assertEquals(List.of("w12"), st.selections.get("p1"));
    }

    @Test
    void patchesAndResetsChangeOnePeersEdits() {
        LiveState st = new LiveState();
        st.apply(msg(WELCOME));
        st.apply(msg("{'t':'edits.patch','from':'p1','put':[{'k':'n5','s':'modified','tags':{},"
                + "'g':{'type':'Point','coordinates':[-93,45]}}],'del':['w-3']}"));
        assertEquals(List.of("n5"), new ArrayList<>(st.edits.get("p1").keySet()));
        assertTrue(st.edits.get("p1").get("n5").isPoint());
        st.apply(msg("{'t':'edits.reset','from':'p1','features':[]}"));
        assertTrue(st.edits.get("p1").isEmpty());
    }

    @Test
    void presenceChatAndDrawings() {
        LiveState st = new LiveState();
        st.apply(msg(WELCOME));
        st.apply(msg("{'t':'cursor','from':'p1','at':null}"));
        assertFalse(st.cursors.containsKey("p1"));
        st.apply(msg("{'t':'peer','peer':{'id':'p1','name':'ian','color':'#e6194b','client':'x','editor':true,"
                + "'host':true,'online':false}}"));
        assertFalse(st.peers.get("p1").online);
        assertEquals(LiveState.Change.CHAT, st.apply(msg("{'t':'chat','msg':{'id':'m2','from':'p2','ts':6,"
                + "'text':'hello','at':null,'kind':'chat'}}")));
        assertEquals(2, st.chat.size());
        st.apply(msg("{'t':'draw.clear','from':'p1','mine':true}"));
        assertTrue(st.drawings.isEmpty());
        assertEquals(LiveState.Change.ENDED, st.apply(msg("{'t':'session.end'}")));
        assertEquals(LiveState.Change.NOTHING, st.apply(msg("{'t':'something.new'}")));
    }

    @Test
    void badCoordinatesAreDropped() {
        LiveState st = new LiveState();
        st.apply(msg(WELCOME));
        st.apply(msg("{'t':'cursor','from':'p1','at':[500,45]}"));
        assertFalse(st.cursors.containsKey("p1"));
        st.apply(msg("{'t':'view','from':'p1','view':{'bbox':[1,2],'zoom':3}}"));
        assertEquals(44.9, st.views.get("p1").getMinLat(), 1e-9);
    }

    @Test
    void photosComeFromWelcomeAndUpdates() {
        LiveState st = new LiveState();
        st.apply(msg("{'t':'welcome','self':'p2','photos':[{'id':'ph1','from':'p1','ts':5,'at':[-93,45],"
                + "'caption':'door','w':10,'h':20},{'id':'bad','from':'p1','ts':5,'at':[999,0]}]}"));
        assertEquals(1, st.photos.size());
        assertEquals("door", st.photos.get("ph1").caption);
        assertEquals(new LatLon(45, -93), st.photos.get("ph1").at);
        assertEquals(LiveState.Change.MAP, st.apply(msg(
                "{'t':'photo.add','photo':{'id':'ph2','from':null,'ts':6,'at':[1,2],'caption':null,'w':1,'h':1}}")));
        assertNull(st.photos.get("ph2").from);
        assertNull(st.photos.get("ph2").caption);
        st.apply(msg("{'t':'photo.remove','id':'ph1','from':'p1'}"));
        assertFalse(st.photos.containsKey("ph1"));
        assertEquals("https://x.test/api/sessions/abcdefgh/photos/ph2?thumb",
                SessionLink.parse("https://x.test/s/abcdefgh").get().photoUrl("ph2", true));
    }

    @Test
    void sessionSettingsAndOwners() {
        LiveState st = new LiveState();
        st.apply(msg("{'t':'welcome','self':'p1','session':{'id':'x','title':'t','locked':true,'passcode':true},"
                + "'peers':[{'id':'p1','name':'a','color':'#e6194b','host':true,'owner':true,'online':true},"
                + "{'id':'p2','name':'b','color':'#3cb44b','host':false,'online':true},"
                + "{'id':'p3','name':'c','color':'#4363d8','host':false,'online':false}]}"));
        assertTrue(st.locked);
        assertTrue(st.passcodeRequired);
        assertTrue(st.selfIsHost());
        assertTrue(st.peers.get("p1").owner);
        assertFalse(st.peers.get("p2").owner);
        assertEquals(1, st.othersOnline().size());
        assertEquals("p2", st.othersOnline().get(0).id);
        assertEquals(LiveState.Change.PEOPLE,
                st.apply(msg("{'t':'session.settings','locked':false,'passcode':false}")));
        assertFalse(st.locked);
        assertFalse(st.passcodeRequired);
        st.apply(msg("{'t':'peer','peer':{'id':'p2','name':'b','color':'#3cb44b','host':true,'online':true}}"));
        assertTrue(st.peers.get("p2").host);
    }

    @Test
    void aBannedPeerAndEverythingOfTheirsIsDropped() {
        LiveState st = new LiveState();
        st.apply(msg(WELCOME));
        st.apply(msg("{'t':'photo.add','photo':{'id':'ph1','from':'p1','ts':1,'at':[1,2]}}"));
        st.apply(msg("{'t':'cursor','from':'p1','at':[1,2]}"));
        st.apply(msg("{'t':'location','from':'p1','loc':{'at':[1,2],'acc':null}}"));
        assertEquals(LiveState.Change.ALL, st.apply(msg("{'t':'peer.banned','peer':'p1','from':'p2'}")));
        assertFalse(st.peers.containsKey("p1"));
        assertFalse(st.edits.containsKey("p1"));
        assertFalse(st.cursors.containsKey("p1"));
        assertFalse(st.locations.containsKey("p1"));
        assertFalse(st.views.containsKey("p1"));
        assertFalse(st.selections.containsKey("p1"));
        assertTrue(st.drawings.isEmpty());
        assertTrue(st.photos.isEmpty());
        assertTrue(st.chat.isEmpty());
        assertTrue(st.peers.containsKey("p2"));
    }

    @Test
    void aPasscodeErrorIsNotShownAsAnError() {
        LiveState st = new LiveState();
        assertEquals(LiveState.Change.NOTHING,
                st.apply(msg("{'t':'error','code':'passcode','message':'needs a passcode'}")));
        assertNull(st.lastError);
        assertEquals(LiveState.Change.PEOPLE, st.apply(msg("{'t':'error','code':'rate_limited','message':'slow'}")));
        assertEquals("slow", st.lastError);
    }

    @Test
    void aPeersColourCanChange() {
        LiveState st = new LiveState();
        st.apply(msg(WELCOME));
        String same = "{'t':'peer','peer':{'id':'p1','name':'ian','color':'#e6194b','online':true}}";
        assertEquals(LiveState.Change.PEOPLE, st.apply(msg(same)));
        String changed = "{'t':'peer','peer':{'id':'p1','name':'ian','color':'#469990','online':true}}";
        assertEquals(LiveState.Change.ALL, st.apply(msg(changed)));
        assertEquals(java.awt.Color.decode("#469990"), st.colorOf("p1"));
    }

    @Test
    void locationsComeAndGo() {
        LiveState st = new LiveState();
        st.apply(msg(WELCOME.replace("'selections'", "'locations':{'p1':{'at':[-93.1,45.1],'acc':12.5}},'selections'")));
        assertEquals(new LatLon(45.1, -93.1), st.locations.get("p1").at);
        assertEquals(12.5, st.locations.get("p1").acc, 1e-9);
        st.apply(msg("{'t':'location','from':'p1','loc':{'at':[-93.2,45.2],'acc':null}}"));
        assertEquals(new LatLon(45.2, -93.2), st.locations.get("p1").at);
        assertTrue(Double.isNaN(st.locations.get("p1").acc));
        st.apply(msg("{'t':'location','from':'p1','loc':null}"));
        assertFalse(st.locations.containsKey("p1"));
        st.apply(msg("{'t':'location','from':'p1','loc':{'at':[1,2],'acc':1}}"));
        st.apply(msg("{'t':'peer','peer':{'id':'p1','name':'ian','color':'#e6194b','online':false}}"));
        assertFalse(st.locations.containsKey("p1"));
    }
}
