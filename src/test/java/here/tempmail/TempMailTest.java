package here.tempmail;

import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.*;
import org.junit.jupiter.api.*;
import java.io.*;
import java.net.*;
import java.net.http.HttpTimeoutException;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class TempMailTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicInteger calls = new AtomicInteger();
    private JsonNode fixtures;
    private HttpServer server;
    private String base;
    private TempMail client;
    private volatile HttpHandler handler;

    @BeforeEach void start() throws Exception {
        fixtures = json.readTree(Files.readAllBytes(Path.of("fixtures.json")));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                if (!"Bearer synthetic".equals(exchange.getRequestHeaders().getFirst("Authorization")))
                    exchange.sendResponseHeaders(401, -1);
                else handler.handle(exchange);
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        client = new TempMail("synthetic", Duration.ofSeconds(5), base);
    }

    @AfterEach void stop() { server.stop(0); }

    private void reply(HttpExchange x, int status, String type, String body) throws IOException {
        x.getResponseHeaders().set("Content-Type", type);
        byte[] bytes = body.getBytes(UTF_8);
        x.sendResponseHeaders(status, status == 204 ? -1 : bytes.length);
        if (status != 204) x.getResponseBody().write(bytes);
    }

    private void fixture(String name, String query) {
        JsonNode f = fixtures.required(name);
        handler = x -> {
            if (!x.getRequestMethod().equals(f.get("method").asText()) ||
                !x.getRequestURI().toString().equals(f.get("path").asText() + query) ||
                (f.has("body") && (!"application/json".equals(x.getRequestHeaders().getFirst("Content-Type"))
                    || !f.get("body").equals(json.readTree(x.getRequestBody()))))) {
                x.sendResponseHeaders(400, -1);
                return;
            }
            var response = f.get("response");
            reply(x, f.get("status").asInt(), f.path("type").asText(),
                response.isTextual() ? response.textValue() : response.toString());
        };
    }

    @Test void contract() throws Exception {
        fixture("usage", "");
        assertEquals(199, client.usage().remaining());
        fixture("domains", "");
        assertEquals("example.org", client.domains().domains().get(0));
        fixture("createInbox", "");
        assertEquals("12", client.createInbox().inbox().id());
        fixture("getInbox", "");
        assertEquals("qa@example.org", client.getInbox("12").inbox().address());
        fixture("listInboxes", "");
        assertNull(client.listInboxes(null).next());
        fixture("listMessages", "");
        assertTrue(client.listMessages("12", null).items().get(0).hasAttachments());
        fixture("getMessage", "");
        var message = client.getMessage("12", "34");
        assertEquals("sample.txt", message.attachments().get(0).filename());
        assertFalse(message.toString().contains("Test"));
        fixture("downloadRaw", "");
        assertArrayEquals(fixtures.at("/downloadRaw/response").asText().getBytes(UTF_8),
            client.downloadRaw("12", "34"));
        fixture("downloadAttachment", "");
        assertArrayEquals("Test".getBytes(UTF_8), client.downloadAttachment("12", "34", 0));
        fixture("deleteMessage", "");
        client.deleteMessage("12", "34");
        fixture("deleteInbox", "");
        client.deleteInbox("12");
        assertEquals(fixtures.size(), calls.get());
    }

    @Test void pagination() throws Exception {
        var first = fixtures.at("/listMessages/response").deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) first).put("next", "18446744073709551615");
        handler = x -> reply(x, 200, "application/json", first.toString());
        String next = client.listMessages("12", null).next();
        fixture("listMessages", "?before=18446744073709551615");
        assertNull(client.listMessages("12", next).next());
        fixture("listInboxes", "?before=12");
        assertNull(client.listInboxes("12").next());
    }

    @Test void boundedPoll() throws Exception {
        fixture("listMessages", "");
        assertEquals("34", client.waitForMessage("12", "9").id());
        assertThrows(HttpTimeoutException.class, () -> client.waitForMessage("12", "34",
            Duration.ofMillis(1), Duration.ofSeconds(4), 2));
        assertEquals(3, calls.get());
    }

    @Test void rateLimitStopsPolling() {
        handler = x -> {
            x.getResponseHeaders().set("Retry-After", "12");
            x.getResponseHeaders().set("X-Request-ID", fixtures.at("/usage/response/requestId").asText());
            reply(x, 429, "application/json", "{\"error\":\"rate_limited\",\"message\":\"secret\"}");
        };
        ApiException e = assertThrows(ApiException.class, () -> client.waitForMessage("12", null));
        assertEquals("rate_limited", e.code());
        assertEquals(429, e.status());
        assertEquals(Duration.ofSeconds(12), e.retryAfter());
        assertNotNull(e.requestId());
        assertFalse(e.toString().contains("secret"));
        assertEquals(1, calls.get());
    }

    @Test void noRedirectOrReplay() {
        handler = x -> {
            x.getResponseHeaders().set("Location", base + "/other");
            reply(x, 307, "application/json", "{\"error\":\"secret\"}");
        };
        assertEquals("http_error", assertThrows(ApiException.class, client::createInbox).code());
        assertEquals(1, calls.get());
    }

    @Test void malformed() {
        handler = x -> reply(x, 200, "application/json", "{\"secret\":true}");
        IOException e = assertThrows(IOException.class, client::usage);
        assertNull(e.getCause());
        assertFalse(e.toString().contains("secret"));
        assertThrows(IOException.class, () -> client.downloadRaw("12", "34"));
        assertThrows(IllegalArgumentException.class, () -> client.listMessages("../", null));
        assertThrows(IllegalArgumentException.class, () -> client.listInboxes("18446744073709551616"));
        assertEquals(2, calls.get());
    }

    @Test void timeoutAndInterrupt() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        handler = x -> {
            x.getResponseHeaders().set("Content-Type", "message/rfc822");
            x.sendResponseHeaders(200, 20);
            started.countDown();
            try { release.await(6, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        };
        var task = new FutureTask<>(() -> client.downloadRaw("12", "34"));
        var thread = new Thread(task);
        try {
            thread.start();
            assertTrue(started.await(3, TimeUnit.SECONDS));
            thread.interrupt();
            assertInstanceOf(InterruptedException.class,
                assertThrows(ExecutionException.class, () -> task.get(2, TimeUnit.SECONDS)).getCause());
        } finally {
            release.countDown();
        }
        handler = x -> {
            x.getResponseHeaders().set("Content-Type", "message/rfc822");
            x.sendResponseHeaders(200, 20);
            try { Thread.sleep(1000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        };
        var quick = new TempMail("synthetic", Duration.ofMillis(300), base);
        assertThrows(HttpTimeoutException.class, () -> quick.downloadRaw("12", "34"));
        assertEquals(2, calls.get());
    }
}
