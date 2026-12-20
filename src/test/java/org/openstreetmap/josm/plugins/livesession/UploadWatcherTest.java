package org.openstreetmap.josm.plugins.livesession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class UploadWatcherTest {
    @Test
    void noUploadMeansNoAnnouncement() {
        UploadWatcher w = new UploadWatcher();
        assertNull(w.finished(5, 0, 1000));
    }

    @Test
    void anUploadIsAnnouncedOnceTheEditsShrink() {
        UploadWatcher w = new UploadWatcher();
        w.started(5, 1000);
        w.changesetSeen(123);
        // Still the same set of edits: the upload hasn't gone through yet.
        assertNull(w.finished(5, 5, 2000));
        UploadWatcher.Announcement a = w.finished(5, 0, 3000);
        assertNotNull(a);
        assertEquals(123, a.changeset);
        assertEquals(5, a.count);
        // Announced once.
        assertNull(w.finished(0, 0, 4000));
    }

    @Test
    void aChangesetSeenBeforeTheUploadStartedDoesNotCount() {
        UploadWatcher w = new UploadWatcher();
        w.changesetSeen(99);
        w.started(2, 1000);
        assertNull(w.finished(2, 0, 2000));
    }

    @Test
    void aForgottenUploadIsDropped() {
        UploadWatcher w = new UploadWatcher();
        w.started(2, 1000);
        w.changesetSeen(7);
        assertNull(w.finished(2, 0, 1000 + UploadWatcher.EXPIRES_MS + 1));
        assertNull(w.finished(2, 0, 1000 + UploadWatcher.EXPIRES_MS + 2));
    }
}
