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

    /** The session's link. */
    public final SessionLink link;
    /** Set when this JOSM started the session; lets it end the session for everyone. */
    public final String hostToken;
    public final LiveState state = new LiveState();
    private final String key = randomKey();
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
                    ClipboardUtils.copyString(link.viewUrl());
                    new Notification(tr("Live session started. The link is copied: share it so others can watch "
                            + "and join.")).setIcon(JOptionPane.INFORMATION_MESSAGE).show();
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
        s.tick.start();
        s.connection.start();
        fire(s, LiveState.Change.ALL);
    }

    private void shutdown() {
        tick.stop();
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
        return Protocol.hello(displayName(), clientName(), key, hostToken,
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
                    new Notification(tr("That live session does not exist or has ended."))
                            .setIcon(JOptionPane.WARNING_MESSAGE).show();
                    leave(false);
                    return;
                default:
                    fire(this, LiveState.Change.PEOPLE);
            }
        });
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
                Protocol.editsReset(new ArrayList<>(published.values())).forEach(connection::send);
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
        if (patch.put.size() + patch.del.size() > now.size()) {
            Protocol.editsReset(new ArrayList<>(now.values())).forEach(connection::send);
        } else {
            Protocol.editsPatch(patch).forEach(connection::send);
        }
        published = now;
    }

    private static DataSet editDataSet() {
        return MainApplication.getLayerManager().getEditDataSet();
    }

    // ---- chat and following ----

    /** Sends a chat message, pinned to the pointer's place when {@code pin} is set. */
    public void sendChat(String text, boolean pin) {
        String t = text.strip();
        if (t.isEmpty()) {
            return;
        }
        if (t.length() > 1000) {
            t = t.substring(0, 1000);
        }
        LatLon at = null;
        if (pin) {
            at = pointer;
            if (at == null && attachedTo != null) {
                at = attachedTo.getRealBounds().getCenter();
            }
        }
        connection.send(Protocol.chat(t, at));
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
        if (change == LiveState.Change.CHAT && s.layer != null) {
            // Pinned messages are on the map.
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
