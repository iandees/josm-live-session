package org.openstreetmap.josm.plugins.livesession;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A live session link, {@code https://live.mapki.com/s/<id>}, with the passcode in its fragment when the
 * session is private ({@code #p=<passcode>}): the server it is on, the session id and the passcode.
 * {@link #toString} and {@link #viewUrl} never include the passcode, so they are safe to show and log.
 */
public final class SessionLink {
    private static final Pattern LINK = Pattern
            .compile("(https?://[^/?#\\s]+)/s/([0-9A-Za-z]{8,64})/?(?:\\?[^#\\s]*)?(?:#(\\S*))?");

    /** Server base address, without a trailing slash. */
    public final String server;
    /** Session id. */
    public final String id;
    /** The passcode from the link, or {@code null} for a link without one. */
    public final String passcode;

    private SessionLink(String server, String id, String passcode) {
        this.server = server;
        this.id = id;
        this.passcode = passcode == null || passcode.isEmpty() ? null : passcode;
    }

    /** Parses a session link; whitespace around it is ignored. */
    public static Optional<SessionLink> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        Matcher m = LINK.matcher(unescapeIfNeeded(text.trim()));
        if (!m.matches()) {
            return Optional.empty();
        }
        return Optional.of(new SessionLink(m.group(1), m.group(2), passcodeIn(m.group(3))));
    }

    /**
     * A link in a Remote Control request can't carry a {@code #fragment} (HTTP clients never send one), so
     * the page percent-encodes it: either the whole link, or just the {@code #}.
     */
    private static String unescapeIfNeeded(String text) {
        if (!text.contains("://") && text.contains("%3A")) {
            try {
                return URLDecoder.decode(text, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return text;
            }
        }
        if (text.contains("%23") && !text.contains("#")) {
            return text.replaceFirst("%23", "#");
        }
        return text;
    }

    /** The {@code p} value of a fragment like {@code host=…&p=…}. The host token is deliberately not read. */
    private static String passcodeIn(String fragment) {
        if (fragment == null) {
            return null;
        }
        for (String part : fragment.split("&")) {
            if (part.startsWith("p=")) {
                try {
                    return URLDecoder.decode(part.substring(2), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    return part.substring(2);
                }
            }
        }
        return null;
    }

    /** The same session with another passcode ({@code null} for none). */
    public SessionLink withPasscode(String newPasscode) {
        return new SessionLink(server, id, newPasscode);
    }

    /** The viewer link without the passcode: for showing and logging. */
    public String viewUrl() {
        return server + "/s/" + id;
    }

    /** The link to give people: the viewer link plus the passcode, when there is one. */
    public String shareUrl() {
        return passcode == null ? viewUrl()
                : viewUrl() + "#p=" + URLEncoder.encode(passcode, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** The WebSocket address of the session. */
    public String wsUrl() {
        String ws = server.startsWith("https://") ? "wss://" + server.substring(8) : "ws://" + server.substring(7);
        return ws + "/api/sessions/" + id + "/ws";
    }

    /** Where a photo's image is, or its 240 px thumbnail. */
    public String photoUrl(String photoId, boolean thumb) {
        return server + "/api/sessions/" + id + "/photos/" + photoId + (thumb ? "?thumb" : "");
    }

    @Override
    public String toString() {
        return viewUrl();
    }
}
