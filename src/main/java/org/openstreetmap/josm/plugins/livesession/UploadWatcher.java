package org.openstreetmap.josm.plugins.livesession;

import org.openstreetmap.josm.actions.UploadAction;
import org.openstreetmap.josm.actions.upload.UploadHook;
import org.openstreetmap.josm.data.APIDataSet;
import org.openstreetmap.josm.data.osm.Changeset;
import org.openstreetmap.josm.data.osm.ChangesetCache;
import org.openstreetmap.josm.data.osm.ChangesetCacheEvent;
import org.openstreetmap.josm.data.osm.ChangesetCacheListener;

/**
 * Notices that this mapper uploaded: JOSM tells hooks when an upload starts (with how many objects),
 * and the changeset cache when the changeset is made. The upload is finished once the shared set of
 * unuploaded edits has shrunk, which {@link #finished} is asked about after each diff.
 */
final class UploadWatcher implements UploadHook, ChangesetCacheListener {
    /** An upload started this long ago and never finished (cancelled, failed) is forgotten. */
    static final long EXPIRES_MS = 30 * 60 * 1000;

    /** What to announce to the session. */
    static final class Announcement {
        final long changeset;
        final int count;

        Announcement(long changeset, int count) {
            this.changeset = changeset;
            this.count = count;
        }
    }

    private volatile int pendingCount = -1;
    private volatile long pendingSince;
    private volatile long changesetId;

    void register() {
        UploadAction.registerUploadHook(this);
        ChangesetCache.getInstance().addChangesetCacheListener(this);
    }

    void unregister() {
        UploadAction.unregisterUploadHook(this);
        ChangesetCache.getInstance().removeChangesetCacheListener(this);
    }

    @Override
    public boolean checkUpload(APIDataSet apiDataSet) {
        started(apiDataSet.getSize(), System.currentTimeMillis());
        return true;
    }

    @Override
    public void changesetCacheUpdated(ChangesetCacheEvent event) {
        for (Changeset cs : event.getAddedChangesets()) {
            changesetSeen(cs.getId());
        }
        for (Changeset cs : event.getUpdatedChangesets()) {
            changesetSeen(cs.getId());
        }
    }

    void started(int objects, long now) {
        pendingCount = objects;
        pendingSince = now;
        changesetId = 0;
    }

    void changesetSeen(long id) {
        if (pendingCount >= 0 && id > 0) {
            changesetId = Math.max(changesetId, id);
        }
    }

    /**
     * Whether an upload has just finished: one was started, and the shared edits went from {@code before}
     * to {@code after} features, fewer. Returns what to announce, or {@code null}. A finished upload with
     * no changeset to name is dropped, because the server needs the number.
     */
    Announcement finished(int before, int after, long now) {
        int count = pendingCount;
        if (count < 0) {
            return null;
        }
        if (now - pendingSince > EXPIRES_MS) {
            pendingCount = -1;
            return null;
        }
        if (after >= before) {
            return null;
        }
        long id = changesetId;
        pendingCount = -1;
        return id > 0 && count > 0 ? new Announcement(id, count) : null;
    }
}
