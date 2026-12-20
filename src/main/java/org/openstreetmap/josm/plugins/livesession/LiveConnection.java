package org.openstreetmap.josm.plugins.livesession;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.openstreetmap.josm.tools.Logging;

/**
 * The WebSocket to a session. Reconnects with backoff until closed, the session ends, or the
 * server says it does not exist. Callbacks come on a background thread.
 */
final class LiveConnection implements WebSocket.Listener {
    /** Connection states, for the UI. */
    enum Status {
        CONNECTING, CONNECTED, RECONNECTING, ENDED, NOT_FOUND, CLOSED,
        /** The passcode is missing or wrong; {@link #reconnect} once there is another to try. */
        PASSCODE,
        /** Removed by the host (4002). Never retried. */
        REMOVED,
        /** The session is locked (4004). Never retried. */
        LOCKED,
        /** The session is full (4005). Never retried. */
        FULL,
        /** We sent too fast (4008). Never retried. */
        TOO_FAST
    }

    /** What a close code means, or {@code null} when the connection should just be retried. */
    static Status statusForClose(int code) {
        switch (code) {
            case 4001:
                return Status.ENDED;
            case 4002:
                return Status.REMOVED;
            case 4003:
                return Status.PASSCODE;
            case 4004:
                return Status.LOCKED;
            case 4005:
                return Status.FULL;
            case 4008:
                return Status.TOO_FAST;
            default:
                return null;
        }
    }

    /** What the session hears from the connection. */
    interface Handler {
        void onStatus(Status status);

        void onMessage(String text);
    }

    private static final long KEEPALIVE_SECONDS = 25;
    private static final long MIN_BACKOFF_MS = 500;
    private static final long MAX_BACKOFF_MS = 15_000;

    private final URI uri;
    private final Supplier<String> hello;
    private final Handler handler;
    private final HttpClient http;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "live-session");
        t.setDaemon(true);
        return t;
    });

    private WebSocket socket;
    private CompletableFuture<?> sending = CompletableFuture.completedFuture(null);
    private final StringBuilder partial = new StringBuilder();
    private long backoff = MIN_BACKOFF_MS;
    private boolean closed;
    /** Waiting for the user (a passcode), not for the backoff. */
    private boolean paused;
    private ScheduledFuture<?> keepalive;

    LiveConnection(URI uri, Supplier<String> hello, Handler handler) {
        this.uri = uri;
        this.hello = hello;
        this.handler = handler;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    void start() {
        handler.onStatus(Status.CONNECTING);
        connect();
    }

    private void connect() {
        synchronized (this) {
            if (closed) {
                return;
            }
        }
        http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .header("User-Agent", LiveSession.userAgent())
                .buildAsync(uri, this)
                .whenComplete((ws, err) -> {
                    if (err == null) {
                        return;
                    }
                    Throwable cause = err.getCause() != null ? err.getCause() : err;
                    if (cause instanceof WebSocketHandshakeException
                            && ((WebSocketHandshakeException) cause).getResponse().statusCode() == 404) {
                        finish(Status.NOT_FOUND);
                    } else {
                        Logging.debug("live session: connect failed: " + cause);
                        retry();
                    }
                });
    }

    private void retry() {
        long wait;
        synchronized (this) {
            if (closed || paused) {
                return;
            }
            socket = null;
            wait = backoff;
            backoff = Math.min(MAX_BACKOFF_MS, backoff * 2);
            if (keepalive != null) {
                keepalive.cancel(false);
            }
        }
        handler.onStatus(Status.RECONNECTING);
        timer.schedule(this::connect, wait, TimeUnit.MILLISECONDS);
    }

    private void finish(Status status) {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            if (keepalive != null) {
                keepalive.cancel(false);
            }
        }
        handler.onStatus(status);
        timer.shutdown();
    }

    /** Sends a frame if connected; frames sent while disconnected are dropped. */
    synchronized void send(String text) {
        WebSocket ws = socket;
        if (ws == null || closed) {
            return;
        }
        // java.net.http allows one outstanding send at a time.
        sending = sending.handle((x, e) -> null).thenCompose(x -> ws.sendText(text, true));
    }

    synchronized boolean isConnected() {
        return socket != null && !closed;
    }

    /** Closes for good. */
    void close() {
        WebSocket ws;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            ws = socket;
            socket = null;
            if (keepalive != null) {
                keepalive.cancel(false);
            }
        }
        if (ws != null) {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").exceptionally(e -> null);
        }
        timer.shutdown();
        handler.onStatus(Status.CLOSED);
    }

    @Override
    public void onOpen(WebSocket ws) {
        synchronized (this) {
            if (closed) {
                ws.abort();
                return;
            }
            socket = ws;
            backoff = MIN_BACKOFF_MS;
            sending = CompletableFuture.completedFuture(null);
            partial.setLength(0);
            keepalive = timer.scheduleAtFixedRate(() -> send("ping"), KEEPALIVE_SECONDS, KEEPALIVE_SECONDS,
                    TimeUnit.SECONDS);
        }
        send(hello.get());
        handler.onStatus(Status.CONNECTED);
        ws.request(1);
    }

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        String text = null;
        synchronized (this) {
            partial.append(data);
            if (last) {
                text = partial.toString();
                partial.setLength(0);
            }
        }
        if (text != null && !"pong".equals(text)) {
            try {
                handler.onMessage(text);
            } catch (RuntimeException e) {
                Logging.warn(e);
            }
        }
        ws.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
        ws.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
        Status status = statusForClose(code);
        if (status == Status.PASSCODE) {
            pause();
            handler.onStatus(Status.PASSCODE);
        } else if (status != null) {
            finish(status);
        } else {
            retry();
        }
        return null;
    }

    /** Stops reconnecting until {@link #reconnect}, without closing for good. */
    private synchronized void pause() {
        paused = true;
        socket = null;
        if (keepalive != null) {
            keepalive.cancel(false);
        }
    }

    /** Connects again now, for instance after the user supplied a passcode. */
    void reconnect() {
        synchronized (this) {
            backoff = MIN_BACKOFF_MS;
            paused = false;
        }
        handler.onStatus(Status.CONNECTING);
        connect();
    }

    @Override
    public void onError(WebSocket ws, Throwable error) {
        Logging.debug("live session: socket error: " + error);
        retry();
    }
}
