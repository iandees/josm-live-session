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
        CONNECTING, CONNECTED, RECONNECTING, ENDED, NOT_FOUND, CLOSED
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
            if (closed) {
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
        if (code == 4001) {
            finish(Status.ENDED);
        } else {
            retry();
        }
        return null;
    }

    @Override
    public void onError(WebSocket ws, Throwable error) {
        Logging.debug("live session: socket error: " + error);
        retry();
    }
}
