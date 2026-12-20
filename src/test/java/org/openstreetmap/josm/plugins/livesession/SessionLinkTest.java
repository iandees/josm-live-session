package org.openstreetmap.josm.plugins.livesession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class SessionLinkTest {
    @Test
    void parsesAViewerLink() {
        SessionLink l = SessionLink.parse("  https://live.mapki.com/s/abcdef0123456789\n").orElseThrow();
        assertEquals("https://live.mapki.com", l.server);
        assertEquals("abcdef0123456789", l.id);
        assertEquals("https://live.mapki.com/s/abcdef0123456789", l.viewUrl());
        assertEquals("wss://live.mapki.com/api/sessions/abcdef0123456789/ws", l.wsUrl());
    }

    @Test
    void keepsALocalServerAndPort() {
        SessionLink l = SessionLink.parse("http://127.0.0.1:8787/s/vykd7yupq5w03y3x/?x=1").orElseThrow();
        assertEquals("http://127.0.0.1:8787", l.server);
        assertEquals("ws://127.0.0.1:8787/api/sessions/vykd7yupq5w03y3x/ws", l.wsUrl());
    }

    @Test
    void readsThePasscodeFromTheFragmentAndNeverShowsIt() {
        SessionLink l = SessionLink.parse("https://live.mapki.com/s/abcdef0123456789#p=k3y%20x").orElseThrow();
        assertEquals("k3y x", l.passcode);
        assertEquals("https://live.mapki.com/s/abcdef0123456789", l.viewUrl());
        assertEquals("https://live.mapki.com/s/abcdef0123456789", l.toString());
        assertEquals("https://live.mapki.com/s/abcdef0123456789#p=k3y%20x", l.shareUrl());
        assertEquals("k3y x", SessionLink.parse(l.shareUrl()).orElseThrow().passcode);
    }

    @Test
    void linksWithoutAPasscodeAreFine() {
        SessionLink l = SessionLink.parse("https://live.mapki.com/s/abcdef0123456789").orElseThrow();
        assertNull(l.passcode);
        assertEquals(l.viewUrl(), l.shareUrl());
        assertNull(SessionLink.parse("https://live.mapki.com/s/abcdef0123456789#").orElseThrow().passcode);
        assertEquals("zz", l.withPasscode("zz").passcode);
    }

    @Test
    void remoteControlSendsTheFragmentPercentEncoded() {
        SessionLink whole = SessionLink.parse("https%3A%2F%2Flive.mapki.com%2Fs%2Fabcdef0123456789%23p%3Dk3y")
                .orElseThrow();
        assertEquals("https://live.mapki.com", whole.server);
        assertEquals("k3y", whole.passcode);
        SessionLink hash = SessionLink.parse("https://live.mapki.com/s/abcdef0123456789%23p=k3y").orElseThrow();
        assertEquals("k3y", hash.passcode);
        assertEquals("https://live.mapki.com/s/abcdef0123456789", hash.viewUrl());
    }

    @Test
    void aHostLinkGivesItsPasscodeButNotItsHostToken() {
        SessionLink l = SessionLink.parse("https://live.mapki.com/s/abcdef0123456789#host=secrettoken&p=abc12345")
                .orElseThrow();
        assertEquals("abc12345", l.passcode);
        assertFalse(l.shareUrl().contains("secrettoken"));
    }

    @Test
    void refusesOtherAddresses() {
        assertFalse(SessionLink.parse("https://www.openstreetmap.org/").isPresent());
        assertFalse(SessionLink.parse("https://live.mapki.com/s/short").isPresent());
        assertFalse(SessionLink.parse("ftp://live.mapki.com/s/abcdef0123456789").isPresent());
        assertFalse(SessionLink.parse("https://live.mapki.com/s/abcdef0123456789/extra").isPresent());
        assertFalse(SessionLink.parse(null).isPresent());
    }
}
