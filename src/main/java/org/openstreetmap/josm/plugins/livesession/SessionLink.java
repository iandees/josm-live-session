package org.openstreetmap.josm.plugins.livesession;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A live session link, {@code https://live.mapki.com/s/<id>}: the server it is on and the session id.
 */
public final class SessionLink {
    private static final Pattern LINK =
            Pattern.compile("(https?://[^/?#\\s]+)/s/([0-9A-Za-z]{8,64})/?(?:[?#]\\S*)?");

    /** Server base address, without a trailing slash. */
    public final String server;
    /** Session id. */
    public final String id;

    private SessionLink(String server, String id) {
        this.server = server;
        this.id = id;
    }

    /** Parses a session link; whitespace around it is ignored. */
    public static Optional<SessionLink> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        Matcher m = LINK.matcher(text.trim());
        if (!m.matches()) {
            return Optional.empty();
        }
        return Optional.of(new SessionLink(m.group(1), m.group(2)));
    }

    /** The viewer link, as shared. */
    public String viewUrl() {
        return server + "/s/" + id;
    }

    /** The WebSocket address of the session. */
    public String wsUrl() {
        String ws = server.startsWith("https://") ? "wss://" + server.substring(8) : "ws://" + server.substring(7);
        return ws + "/api/sessions/" + id + "/ws";
    }

    @Override
    public String toString() {
        return viewUrl();
    }
}
