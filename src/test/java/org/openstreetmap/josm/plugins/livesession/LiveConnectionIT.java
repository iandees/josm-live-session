package org.openstreetmap.josm.plugins.livesession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import jakarta.json.Json;
import jakarta.json.JsonObject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.openstreetmap.josm.data.coor.LatLon;

/**
 * Two clients in one session on a real server. Runs only with
 * {@code LIVE_SESSION_TEST_SERVER} set, e.g. {@code http://127.0.0.1:8787} for
 * {@code npm run dev} in osm-gpui's {@code workers/live}.
 */
@EnabledIfEnvironmentVariable(named = "LIVE_SESSION_TEST_SERVER", matches = ".+")
class LiveConnectionIT {
    private static final class Client implements LiveConnection.Handler {
        final BlockingQueue<JsonObject> messages = new LinkedBlockingQueue<>();
        final BlockingQueue<LiveConnection.Status> statuses = new LinkedBlockingQueue<>();
        final LiveConnection connection;

        Client(SessionLink link, String name, String key) {
            connection = new LiveConnection(URI.create(link.wsUrl()),
                    () -> Protocol.hello(name, "josm/test", key, null, 0, null), this);
        }

        @Override
        public void onStatus(LiveConnection.Status status) {
            statuses.add(status);
        }

        @Override
        public void onMessage(String text) {
            JsonObject o = Protocol.parse(text);
            if (o != null) {
                messages.add(o);
            }
        }

        JsonObject next(String type) throws InterruptedException {
            long end = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < end) {
                JsonObject m = messages.poll(end - System.currentTimeMillis(), TimeUnit.MILLISECONDS);
                if (m != null && type.equals(m.getString("t", ""))) {
                    return m;
                }
            }
            throw new AssertionError("no " + type + " within 10 s");
        }
    }

    @Test
    void twoClientsSeeEachOther() throws Exception {
        String server = System.getenv("LIVE_SESSION_TEST_SERVER").replaceAll("/+$", "");
        HttpResponse<String> res = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(server + "/api/sessions"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"title\":\"josm plugin test\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(201, res.statusCode(), res.body());
        SessionLink link = SessionLink.parse(Protocol.parse(res.body()).getString("viewUrl")).orElseThrow();

        Client a = new Client(link, "alice", "a".repeat(32));
        Client b = new Client(link, "bob", "b".repeat(32));
        try {
            a.connection.start();
            JsonObject welcomeA = a.next("welcome");
            assertNotNull(welcomeA.getString("self"));
            b.connection.start();
            JsonObject welcomeB = b.next("welcome");
            assertEquals(2, welcomeB.getJsonArray("peers").size());

            // Edits from a reach b, and b's state shows them.
            JsonObject feature = Json.createObjectBuilder().add("k", "n-1").add("s", "created")
                    .add("tags", Json.createObjectBuilder().add("amenity", "cafe"))
                    .add("g", Json.createObjectBuilder().add("type", "Point")
                            .add("coordinates", Json.createArrayBuilder().add(-93.0).add(45.0)))
                    .build();
            Protocol.editsReset(List.of(feature)).forEach(a.connection::send);
            JsonObject reset = b.next("edits.reset");
            LiveState state = new LiveState();
            state.apply(welcomeB);
            state.apply(reset);
            assertEquals("created", state.edits.get(welcomeA.getString("self")).get("n-1").status);

            a.connection.send(Protocol.cursor(new LatLon(45, -93)));
            assertEquals(welcomeA.getString("self"), b.next("cursor").getString("from"));

            b.connection.send(Protocol.chat("hello from bob", new LatLon(45, -93)));
            JsonObject chat = a.next("chat");
            assertEquals("hello from bob", chat.getJsonObject("msg").getString("text"));

            // Keep-alive pings are answered without disturbing anything.
            a.connection.send("ping");
            assertTrue(a.connection.isConnected());
        } finally {
            a.connection.close();
            b.connection.close();
        }
    }
}
