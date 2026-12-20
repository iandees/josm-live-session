package org.openstreetmap.josm.plugins.livesession;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.swing.JOptionPane;
import javax.swing.Timer;

import jakarta.json.Json;
import jakarta.json.JsonObject;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.UserIdentityManager;
import org.openstreetmap.josm.data.Version;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.data.osm.event.DatasetEventManager;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.MainLayerManager;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.gui.datatransfer.ClipboardUtils;
import org.openstreetmap.josm.tools.Logging;

/**
 * The session this JOSM is in, if any: joining, leaving, publishing this mapper's pointer, view,
 * selection and unuploaded edits, and keeping {@link LiveState} up to date. Used on the event
 * dispatch thread only.
 */
public final class LiveSession implements LiveConnection.Handler {
    /** Preference: the server new sessions are started on. */
    public static final String PREF_SERVER = "live-session.server";
    /** Preference: the display name. */
    public static final String PREF_NAME = "live-session.name";
    static final String DEFAULT_SERVER = "https://live.mapki.com";

    /** Hears about the session starting, changing and ending. */
    public interface Listener {
        void sessionChanged(LiveSession session, LiveState.Change change);
    }

    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static LiveSession current;
    private static String pluginVersion = "dev";

    /** Chat: a burst of this many messages, then one every {@link #CHAT_REFILL_MS}. */
    private static final int CHAT_BURST = 5;
    private static final long CHAT_REFILL_MS = 2000;
    /** How long to wait for the new host to show up before leaving anyway. */
    private static final int HANDOVER_TIMEOUT_MS = 3000;

    /** The session's link. It carries the passcode when there is one, so never show or log it whole. */
    public volatile SessionLink link;
    /** Set when this JOSM started the session; lets it end the session for everyone. */
    public final String hostToken;
    public final LiveState state = new LiveState();
    private final String key = randomKey();
    private final UploadWatcher uploads = new UploadWatcher();
    private final LiveConnection connection;
    private LiveConnection.Status status = LiveConnection.Status.CONNECTING;
    private LiveLayer layer;

    private final Timer tick;
    private int ticks;
    private boolean editsDirty = true;
    private Map<String, JsonObject> published = new LinkedHashMap<>();
    private String lastView = "";
    private String lastSelection = "";
    private LatLon pointer;
    private boolean pointerDirty;
    private long lastCursorSent;
    private String following;
    /** Edit frames waiting to go out, a few a second, so the server's rate limit is never hit. */
    private final java.util.ArrayDeque<String> outbox = new java.util.ArrayDeque<>();
    private double chatTokens = CHAT_BURST;
    private long chatRefilled = System.currentTimeMillis();
    private boolean askingPasscode;
    private int nextDrawing = 1;
    private boolean fitted;
    /** The peer we asked to take over, while we wait to see them become a host. */
    private String handoverTo;

    private MapView attachedTo;
    private final MouseAdapter mouse = new MouseAdapter() {
        @Override
        public void mouseMoved(MouseEvent e) {
            pointerMoved(e);
        }

        @Override
        public void mouseDragged(MouseEvent e) {
            pointerMoved(e);
        }

        @Override
        public void mouseExited(MouseEvent e) {
            pointer = null;
            pointerDirty = true;
        }
    };
    private final DataSetListenerAdapter dataListener = new DataSetListenerAdapter(e -> editsDirty = true);
    private final MainLayerManager.ActiveLayerChangeListener activeLayerListener = e -> editsDirty = true;

    private LiveSession(SessionLink link, String hostToken) {
        this.link = link;
        this.hostToken = hostToken;
        this.connection = new LiveConnection(URI.create(link.wsUrl()), this::hello, this);
        this.tick = new Timer(100, e -> tick());
    }

    // ---- starting, joining, leaving ----

    /** The current session, or {@code null}. */
    public static LiveSession current() {
        return current;
    }

    public static void addListener(Listener l) {
        LISTENERS.add(l);
    }

    public static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    static void setPluginVersion(String version) {
        pluginVersion = version;
    }

    /** Starts a new session on the configured server, then joins it and copies its link. */
    public static void startNew() {
        String server = Config.getPref().get(PREF_SERVER, DEFAULT_SERVER).replaceAll("/+$", "");
        new Notification(tr("Starting a live session…")).setDuration(Notification.TIME_SHORT).show();
        MainApplication.worker.submit(() -> {
            try {
                HttpResponse<String> res = http().send(HttpRequest.newBuilder(URI.create(server + "/api/sessions"))
                        .timeout(Duration.ofSeconds(20))
                        .header("Content-Type", "application/json")
                        .header("User-Agent", userAgent())
                        .POST(HttpRequest.BodyPublishers.ofString(Json.createObjectBuilder()
                                .add("title", tr("{0}''s JOSM session", displayName())).build().toString()))
                        .build(), HttpResponse.BodyHandlers.ofString());
                JsonObject body = Protocol.parse(res.body());
                if (res.statusCode() != 201 || body == null) {
                    throw new IOException("HTTP " + res.statusCode());
                }
                SessionLink link = SessionLink.parse(body.getString("viewUrl", ""))
                        .orElseThrow(() -> new IOException("unexpected viewUrl"));
                String hostToken = body.getString("hostToken", null);
                GuiHelper.runInEDT(() -> {
                    open(link, hostToken);
                    // The link carries the passcode, so whoever gets it can join.
                    ClipboardUtils.copyString(link.shareUrl());
                    new Notification(tr("Live session started. The link is copied: share it so others can watch "
                            + "and join. It includes the session''s passcode, so only share it with people you "
                            + "want in.")).setIcon(JOptionPane.INFORMATION_MESSAGE).show();
                });
            } catch (IOException | RuntimeException e) {
                Logging.warn(e);
                GuiHelper.runInEDT(() -> new Notification(tr("Could not start a live session: {0}", e.getMessage()))
                        .setIcon(JOptionPane.ERROR_MESSAGE).show());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /** Joins the session at {@code link}, leaving any other first. */
    public static void join(SessionLink link) {
        if (current != null) {
            if (current.link.viewUrl().equals(link.viewUrl())) {
                return;
            }
            leave(false);
        }
        open(link, null);
    }

    /** Leaves the session; the host ends it for everyone when {@code end} is set. */
    public static void leave(boolean end) {
        LiveSession s = current;
        if (s == null) {
            return;
        }
        current = null;
        s.shutdown();
        if (end && s.hostToken != null) {
            MainApplication.worker.submit(() -> {
                try {
                    http().send(HttpRequest.newBuilder(URI.create(s.link.server + "/api/sessions/" + s.link.id))
                            .timeout(Duration.ofSeconds(20))
                            .header("Authorization", "Bearer " + s.hostToken)
                            .header("User-Agent", userAgent())
                            .DELETE().build(), HttpResponse.BodyHandlers.discarding());
                } catch (IOException e) {
                    Logging.warn(e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        fire(s, LiveState.Change.ENDED);
    }

    private static void open(SessionLink link, String hostToken) {
        LiveSession s = new LiveSession(link, hostToken);
        current = s;
        s.layer = new LiveLayer(s);
        MainApplication.getLayerManager().addLayer(s.layer, false);
        DatasetEventManager.getInstance().addDatasetListener(s.dataListener,
                DatasetEventManager.FireMode.IN_EDT_CONSOLIDATED);
        MainApplication.getLayerManager().addActiveLayerChangeListener(s.activeLayerListener);
        s.attachMap();
        s.uploads.register();
        s.tick.start();
        s.connection.start();
        fire(s, LiveState.Change.ALL);
    }

    private void shutdown() {
        tick.stop();
        uploads.unregister();
        connection.close();
        DatasetEventManager.getInstance().removeDatasetListener(dataListener);
        MainApplication.getLayerManager().removeActiveLayerChangeListener(activeLayerListener);
        if (attachedTo != null) {
            attachedTo.removeMouseMotionListener(mouse);
            attachedTo.removeMouseListener(mouse);
            attachedTo = null;
        }
        if (layer != null && MainApplication.getLayerManager().containsLayer(layer)) {
            MainApplication.getLayerManager().removeLayer(layer);
        }
    }

    /** Listens to the map view's pointer, once there is a map. */
    void attachMap() {
        MapView mv = MainApplication.getMap() == null ? null : MainApplication.getMap().mapView;
        if (mv == null || mv == attachedTo) {
            return;
        }
        if (attachedTo != null) {
            attachedTo.removeMouseMotionListener(mouse);
            attachedTo.removeMouseListener(mouse);
        }
        attachedTo = mv;
        mv.addMouseMotionListener(mouse);
        mv.addMouseListener(mouse);
    }

    /** Puts the session layer back if it was deleted. */
    void showLayer() {
        if (!MainApplication.getLayerManager().containsLayer(layer)) {
            layer = new LiveLayer(this);
            MainApplication.getLayerManager().addLayer(layer, false);
            attachMap();
        }
    }

    // ---- connection ----

    private String hello() {
        UserIdentityManager im = UserIdentityManager.getInstance();
        return Protocol.hello(displayName(), clientName(), key, hostToken, link.passcode,
                im.isFullyIdentified() ? im.getUserId() : 0, im.isFullyIdentified() ? im.getUserName() : null);
    }

    @Override
    public void onStatus(LiveConnection.Status s) {
        GuiHelper.runInEDT(() -> {
            if (current != this) {
                return;
            }
            status = s;
            switch (s) {
                case ENDED:
                    new Notification(tr("The live session has ended.")).show();
                    leave(false);
                    return;
                case NOT_FOUND:
                    refused(tr("That live session does not exist or has ended."));
                    return;
                case REMOVED:
                    refused(tr("The host removed you from the live session."));
                    return;
                case LOCKED:
                    refused(tr("That live session is locked: the host is not letting new people in."));
                    return;
                case FULL:
                    refused(tr("That live session is full."));
                    return;
                case TOO_FAST:
                    refused(tr("The live session server cut the connection because too much was being sent."));
                    return;
                case PASSCODE:
                    askForPasscode();
                    return;
                default:
                    fire(this, LiveState.Change.PEOPLE);
            }
        });
    }

    /** Tells the user why the session is over and leaves it. */
    private void refused(String why) {
        new Notification(why).setIcon(JOptionPane.WARNING_MESSAGE).show();
        leave(false);
    }

    /** Asks for the passcode and tries again, or gives up if the user doesn't have one. */
    private void askForPasscode() {
        if (askingPasscode) {
            return;
        }
        askingPasscode = true;
        try {
            boolean wrong = link.passcode != null;
            javax.swing.JPasswordField field = new javax.swing.JPasswordField(16);
            int answer = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(), new Object[] {
                wrong ? tr("That passcode didn''t work. Try again:")
                        : tr("This live session is private. Enter its passcode:"), field},
                    tr("Live Session Passcode"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
            String entered = new String(field.getPassword()).strip();
            if (current != this) {
                return;
            }
            if (answer == JOptionPane.OK_OPTION && !entered.isEmpty()) {
                link = link.withPasscode(entered);
                connection.reconnect();
            } else {
                leave(false);
            }
        } finally {
            askingPasscode = false;
        }
    }

    @Override
    public void onMessage(String text) {
        JsonObject m = Protocol.parse(text);
        if (m == null) {
            return;
        }
        GuiHelper.runInEDT(() -> {
            if (current != this) {
                return;
            }
            LiveState.Change change = state.apply(m);
            String type = m.getString("t", "");
            if ("welcome".equals(type)) {
                // The server keeps what was published before a reconnect, but this replaces it
                // with the truth.
                published = EditFeatures.collect(editDataSet());
                outbox.clear();
                outbox.addAll(Protocol.editsReset(new ArrayList<>(published.values())));
                if (!fitted && hostToken == null) {
                    // Someone joining sees what the session is looking at, once.
                    fitted = true;
                    fitToSession();
                }
                editsDirty = false;
                lastView = "";
                lastSelection = "";
                pointerDirty = pointer != null;
            } else if ("view".equals(type) && following != null && following.equals(m.getString("from", null))) {
                Bounds b = state.views.get(following);
                if (b != null && MainApplication.getMap() != null) {
                    MainApplication.getMap().mapView.zoomTo(b);
                }
            }
            if (handoverTo != null) {
                LiveState.Peer successor = state.peers.get(handoverTo);
                if (successor != null && successor.host) {
                    // They are a host now: the session carries on without us.
                    leave(false);
                    return;
                }
            }
            if (change == LiveState.Change.ENDED) {
                new Notification(tr("The host ended the live session.")).show();
                leave(false);
                return;
            }
            if (change != LiveState.Change.NOTHING) {
                fire(this, change);
            }
        });
    }

    // ---- publishing ----

    private void pointerMoved(MouseEvent e) {
        MapView mv = attachedTo;
        if (mv == null) {
            return;
        }
        pointer = mv.getLatLon(e.getX(), e.getY());
        pointerDirty = true;
        if (System.currentTimeMillis() - lastCursorSent >= 66) {
            sendPointer();
        }
    }

    private void sendPointer() {
        if (!pointerDirty || state.self == null) {
            return;
        }
        LatLon p = pointer;
        connection.send(Protocol.cursor(p != null && p.isValid() ? p : null));
        pointerDirty = false;
        lastCursorSent = System.currentTimeMillis();
    }

    private void tick() {
        ticks++;
        if (state.self == null || !connection.isConnected()) {
            return;
        }
        sendPointer();
        // One edit frame per tick: 10 a second, under the server's limit for everything but cursors and chat.
        String frame = outbox.poll();
        if (frame != null) {
            connection.send(frame);
        }
        if (ticks % 3 == 0) {
            sendView();
            sendSelection();
        }
        // Edits when they change, and every 2 s in case an event was missed (an upload, say).
        if ((editsDirty && ticks % 3 == 0) || ticks % 20 == 0) {
            sendEdits();
        }
        if (ticks % 20 == 0 && layer != null) {
            // Pointers fade out.
            layer.invalidate();
        }
    }

    private void sendView() {
        MapView mv = attachedTo;
        if (mv == null || mv.getWidth() == 0) {
            return;
        }
        Bounds b = mv.getRealBounds();
        Bounds clamped = new Bounds(Math.max(-85, b.getMinLat()), Math.max(-180, b.getMinLon()),
                Math.min(85, b.getMaxLat()), Math.min(180, b.getMaxLon()));
        double metersPerPixel = mv.getDist100Pixel() / 100;
        double lat = clamped.getCenter().lat();
        double zoom = metersPerPixel > 0
                ? Math.log(156_543.03392 * Math.cos(Math.toRadians(lat)) / metersPerPixel) / Math.log(2) : 0;
        zoom = Math.max(0, Math.min(24, zoom));
        String frame = Protocol.view(clamped, zoom);
        if (!frame.equals(lastView)) {
            lastView = frame;
            connection.send(frame);
        }
    }

    private void sendSelection() {
        DataSet ds = editDataSet();
        List<String> ids = new ArrayList<>();
        if (ds != null) {
            for (OsmPrimitive p : ds.getAllSelected()) {
                ids.add(EditFeatures.key(p));
                if (ids.size() >= 500) {
                    break;
                }
            }
        }
        String frame = Protocol.select(ids);
        if (!frame.equals(lastSelection)) {
            lastSelection = frame;
            connection.send(frame);
        }
    }

    private void sendEdits() {
        editsDirty = false;
        Map<String, JsonObject> now = EditFeatures.collect(editDataSet());
        EditFeatures.Patch patch = EditFeatures.diff(published, now);
        if (patch.isEmpty()) {
            return;
        }
        // An upload shows up as the set of unuploaded edits shrinking: announce it, then send the new set.
        UploadWatcher.Announcement uploaded = uploads.finished(published.size(), now.size(),
                System.currentTimeMillis());
        if (patch.put.size() + patch.del.size() > now.size()) {
            // A whole new set supersedes whatever was still waiting.
            outbox.clear();
            if (uploaded != null) {
                outbox.add(Protocol.uploaded(uploaded.changeset, uploaded.count));
            }
            outbox.addAll(Protocol.editsReset(new ArrayList<>(now.values())));
        } else {
            if (uploaded != null) {
                outbox.add(Protocol.uploaded(uploaded.changeset, uploaded.count));
            }
            outbox.addAll(Protocol.editsPatch(patch));
        }
        published = now;
    }

    private static DataSet editDataSet() {
        return MainApplication.getLayerManager().getEditDataSet();
    }

    // ---- chat and following ----

    /**
     * Sends a chat message. The server allows a burst of five, then one every two seconds, and drops
     * the rest, so this keeps the same count and returns {@code false} (sending nothing) when it is
     * too soon.
     */
    public boolean sendChat(String text) {
        String t = text.strip();
        if (t.isEmpty()) {
            return false;
        }
        long now = System.currentTimeMillis();
        chatTokens = Math.min(CHAT_BURST, chatTokens + (now - chatRefilled) / (double) CHAT_REFILL_MS);
        chatRefilled = now;
        if (chatTokens < 1) {
            return false;
        }
        chatTokens -= 1;
        if (t.length() > 1000) {
            t = t.substring(0, 1000);
        }
        connection.send(Protocol.chat(t));
        return true;
    }

    // ---- sketches and photos ----

    /** Draws a stroke, arrow or pin (with a label) for everyone, in this person's colour. */
    public void sketch(String kind, List<LatLon> coords, String label) {
        if (state.self == null || coords.isEmpty()) {
            return;
        }
        // Ids are d-<own peer id>-<number>; carry on after the highest one the server already has.
        String prefix = "d-" + state.self + "-";
        int highest = 0;
        for (String id : state.drawings.keySet()) {
            if (id.startsWith(prefix)) {
                try {
                    highest = Math.max(highest, Integer.parseInt(id.substring(prefix.length())));
                } catch (NumberFormatException e) {
                    // Not ours to number.
                }
            }
        }
        nextDrawing = Math.max(nextDrawing, highest + 1);
        java.awt.Color c = state.colorOf(state.self);
        String hex = String.format("#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
        connection.send(Protocol.drawAdd(prefix + nextDrawing++, kind, coords, hex, 3, label));
    }

    /** Removes the last sketch this person drew. */
    public boolean undoSketch() {
        String last = null;
        for (LiveState.Drawing d : state.drawings.values()) {
            if (state.self != null && state.self.equals(d.from)) {
                last = d.id;
            }
        }
        if (last == null) {
            return false;
        }
        connection.send(Protocol.drawRemove(last));
        return true;
    }

    /** Removes one sketch (your own, or any if you are a host). */
    public void removeDrawing(String id) {
        connection.send(Protocol.drawRemove(id));
    }

    /** Clears this person's sketches, or (a host only) everyone's. */
    public void clearSketches(boolean mine) {
        connection.send(Protocol.drawClear(mine));
    }

    /** Removes a photo (your own, or any if you are a host). */
    public void removePhoto(String id) {
        connection.send(Protocol.photoRemove(id));
    }

    /** Whether this person may remove something someone else made: only a host. */
    public boolean mayRemove(String ownerPeerId) {
        return state.selfIsHost() || (state.self != null && state.self.equals(ownerPeerId));
    }

    // ---- host controls ----

    /** Disconnects someone; they may come back. */
    public void kick(String peerId) {
        connection.send(Protocol.hostAction("kick", peerId));
    }

    /** Removes someone for good, with everything they shared. */
    public void ban(String peerId) {
        connection.send(Protocol.hostAction("ban", peerId));
    }

    /** Makes someone else a host, so the session can carry on without us. */
    public void promote(String peerId) {
        connection.send(Protocol.hostAction("promote", peerId));
    }

    /** Takes a host's controls away (only the owner may). */
    public void demote(String peerId) {
        connection.send(Protocol.hostAction("demote", peerId));
    }

    /** Locks the session to newcomers, or unlocks it. */
    public void setLocked(boolean locked) {
        connection.send(Protocol.lock(locked));
    }

    /**
     * Makes {@code peerId} a host and then leaves, so the session carries on without us. Leaves once
     * they show up as a host, or after a few seconds if they don't.
     */
    public void handOverTo(String peerId) {
        LiveState.Peer p = state.peers.get(peerId);
        if (p != null && p.host) {
            leave(false);
            return;
        }
        handoverTo = peerId;
        promote(peerId);
        Timer fallback = new Timer(HANDOVER_TIMEOUT_MS, e -> {
            if (current == this && peerId.equals(handoverTo)) {
                leave(false);
            }
        });
        fallback.setRepeats(false);
        fallback.start();
    }

    /** Ends the session for everyone: the host's say-so over the socket, or the token over HTTP. */
    public void endForEveryone() {
        if (hostToken != null) {
            leave(true);
        } else {
            // The server answers with session.end, which leaves.
            connection.send(Protocol.end());
            Timer fallback = new Timer(HANDOVER_TIMEOUT_MS, e -> {
                if (current == this) {
                    leave(false);
                }
            });
            fallback.setRepeats(false);
            fallback.start();
        }
    }

    /** Shows a photo in a window, or in the browser if Java can't decode it. */
    public void showPhoto(LiveState.Photo photo) {
        String url = link.photoUrl(photo.id, false);
        String who = state.nameOf(photo.from);
        MainApplication.worker.submit(() -> {
            java.awt.image.BufferedImage image = null;
            try {
                java.net.http.HttpResponse<byte[]> r = http().send(
                        java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                                .timeout(Duration.ofSeconds(30)).build(),
                        java.net.http.HttpResponse.BodyHandlers.ofByteArray());
                if (r.statusCode() == 200) {
                    image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(r.body()));
                }
            } catch (java.io.IOException | RuntimeException e) {
                Logging.warn(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            java.awt.image.BufferedImage shown = image;
            javax.swing.SwingUtilities.invokeLater(() -> {
                if (shown == null) {
                    // WebP, or a failed download: let the browser have a go.
                    org.openstreetmap.josm.tools.OpenBrowser.displayUrl(url);
                    return;
                }
                java.awt.Dimension screen = java.awt.Toolkit.getDefaultToolkit().getScreenSize();
                double scale = Math.min(1.0, Math.min(screen.width * 0.7 / shown.getWidth(),
                        screen.height * 0.7 / shown.getHeight()));
                java.awt.Image scaled = scale < 1.0
                        ? shown.getScaledInstance((int) (shown.getWidth() * scale), (int) (shown.getHeight() * scale),
                                java.awt.Image.SCALE_SMOOTH)
                        : shown;
                String caption = photo.caption == null || photo.caption.isBlank() ? "" : photo.caption;
                String title = who + " · " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,
                        java.text.DateFormat.SHORT).format(new java.util.Date(photo.ts));
                javax.swing.JLabel label = new javax.swing.JLabel(new javax.swing.ImageIcon(scaled));
                // A caption is someone else's text: a label that never reads it as markup.
                javax.swing.JLabel captionLabel = new javax.swing.JLabel(caption);
                captionLabel.putClientProperty("html.disable", Boolean.TRUE);
                javax.swing.JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                        caption.isEmpty() ? label : new Object[] {label, captionLabel}, title,
                        javax.swing.JOptionPane.PLAIN_MESSAGE);
            });
        });
    }

    /**
     * Zooms to what the others are looking at: their views, else their edits, else their pointers.
     * Does nothing if there is nothing to look at.
     */
    void fitToSession() {
        if (MainApplication.getMap() == null) {
            return;
        }
        Bounds fit = null;
        for (Map.Entry<String, Bounds> e : state.views.entrySet()) {
            LiveState.Peer p = state.peers.get(e.getKey());
            if (!e.getKey().equals(state.self) && (p == null || p.online)) {
                fit = union(fit, e.getValue());
            }
        }
        if (fit == null) {
            for (Map.Entry<String, Map<String, LiveState.Feature>> e : state.edits.entrySet()) {
                if (e.getKey().equals(state.self)) {
                    continue;
                }
                for (LiveState.Feature f : e.getValue().values()) {
                    for (LatLon ll : f.coords) {
                        fit = union(fit, new Bounds(ll));
                    }
                }
            }
        }
        if (fit == null) {
            for (Map.Entry<String, LiveState.Cursor> e : state.cursors.entrySet()) {
                if (!e.getKey().equals(state.self)) {
                    fit = union(fit, new Bounds(e.getValue().at));
                }
            }
        }
        if (fit != null) {
            // A single point would zoom in as far as possible: always show a few hundred metres.
            double pad = 0.0015;
            fit.extend(new LatLon(Math.max(-90, fit.getMinLat() - pad), Math.max(-180, fit.getMinLon() - pad)));
            fit.extend(new LatLon(Math.min(90, fit.getMaxLat() + pad), Math.min(180, fit.getMaxLon() + pad)));
            MainApplication.getMap().mapView.zoomTo(fit);
        }
    }

    private static Bounds union(Bounds a, Bounds b) {
        if (a == null) {
            return new Bounds(b);
        }
        a.extend(b.getMin());
        a.extend(b.getMax());
        return a;
    }

    /** Centres the map on a peer's shared location; false if they have none. */
    public boolean locate(String peerId) {
        LiveState.Location loc = state.locations.get(peerId);
        if (loc == null || MainApplication.getMap() == null) {
            return false;
        }
        MainApplication.getMap().mapView.zoomTo(loc.at);
        return true;
    }

    /** Follows a peer's view (or stops, given {@code null} or the peer already followed). */
    public void follow(String peerId) {
        following = peerId == null || peerId.equals(following) || peerId.equals(state.self) ? null : peerId;
        if (following != null) {
            Bounds b = state.views.get(following);
            if (b != null && MainApplication.getMap() != null) {
                MainApplication.getMap().mapView.zoomTo(b);
            }
        }
        fire(this, LiveState.Change.PEOPLE);
    }

    public String following() {
        return following;
    }

    public LiveConnection.Status status() {
        return status;
    }

    public boolean isHost() {
        return hostToken != null;
    }

    // ---- helpers ----

    private static void fire(LiveSession s, LiveState.Change change) {
        if (change != LiveState.Change.PEOPLE && change != LiveState.Change.CHAT && s.layer != null) {
            s.layer.invalidate();
        }
        for (Listener l : LISTENERS) {
            l.sessionChanged(s, change);
        }
    }

    /** The name others see. */
    static String displayName() {
        String name = Config.getPref().get(PREF_NAME, "").strip();
        if (name.isEmpty()) {
            UserIdentityManager im = UserIdentityManager.getInstance();
            name = im.getUserName() != null && !im.getUserName().isBlank() ? im.getUserName()
                    : System.getProperty("user.name", "JOSM mapper");
        }
        return name.length() > 40 ? name.substring(0, 40) : name;
    }

    static String clientName() {
        return "josm/" + Version.getInstance().getVersion() + " live-session/" + pluginVersion;
    }

    static String userAgent() {
        return Version.getInstance().getAgentString() + " live-session/" + pluginVersion;
    }

    private static HttpClient http() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    private static String randomKey() {
        SecureRandom r = new SecureRandom();
        String alphabet = "0123456789abcdefghijklmnopqrstuvwxyz";
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < 32; i++) {
            sb.append(alphabet.charAt(r.nextInt(alphabet.length())));
        }
        return sb.toString();
    }
}
