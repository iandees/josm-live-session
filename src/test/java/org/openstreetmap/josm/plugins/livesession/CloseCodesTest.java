package org.openstreetmap.josm.plugins.livesession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class CloseCodesTest {
    @Test
    void theServersCloseCodesDecideWhetherToReconnect() {
        assertEquals(LiveConnection.Status.ENDED, LiveConnection.statusForClose(4001));
        assertEquals(LiveConnection.Status.REMOVED, LiveConnection.statusForClose(4002));
        assertEquals(LiveConnection.Status.PASSCODE, LiveConnection.statusForClose(4003));
        assertEquals(LiveConnection.Status.LOCKED, LiveConnection.statusForClose(4004));
        assertEquals(LiveConnection.Status.FULL, LiveConnection.statusForClose(4005));
        assertEquals(LiveConnection.Status.TOO_FAST, LiveConnection.statusForClose(4008));
        // No hello in time, a normal close, an abnormal one: reconnect with backoff.
        assertNull(LiveConnection.statusForClose(4000));
        assertNull(LiveConnection.statusForClose(1000));
        assertNull(LiveConnection.statusForClose(1006));
    }
}
