package org.openstreetmap.josm.plugins.livesession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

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
    void refusesOtherAddresses() {
        assertFalse(SessionLink.parse("https://www.openstreetmap.org/").isPresent());
        assertFalse(SessionLink.parse("https://live.mapki.com/s/short").isPresent());
        assertFalse(SessionLink.parse("ftp://live.mapki.com/s/abcdef0123456789").isPresent());
        assertFalse(SessionLink.parse("https://live.mapki.com/s/abcdef0123456789/extra").isPresent());
        assertFalse(SessionLink.parse(null).isPresent());
    }
}
