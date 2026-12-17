package here.tempmail;

import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Function;

/** Reusable, blocking v1 client. Interrupt the calling thread to cancel an operation. */
public final class TempMail {
    public record Usage(UUID requestId, long included, Long cap, long limit, long used,
                        long remaining, Instant resetAt, long perMinute) {}
    public record Domains(UUID requestId, List<String> domains) {}
    public record Page<T>(UUID requestId, List<T> items, String next) {}
    public record InboxResponse(UUID requestId, Inbox inbox) {}
    public record Inbox(String id, String address, Instant expiresAt, boolean shortLived) {
        @Override public String toString() { return "Inbox[redacted]"; }
    }
    public record Summary(String id, String sender, String subject, Instant receivedAt,
                          Long rawSize, Boolean hasAttachments) {
        @Override public String toString() { return "Summary[redacted]"; }
    }
    public record Attachment(int id, String filename) {
        @Override public String toString() { return "Attachment[redacted]"; }
    }
    public record Message(UUID requestId, String id, String sender, String subject,
                          Instant receivedAt, Long rawSize, String text, List<Attachment> attachments) {
        @Override public String toString() { return "Message[redacted]"; }
    }

    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String JSON_TYPE = "application/json";
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private final String base;
    private final String key;
    private final long timeout;

    public TempMail(String key) {
        this(key, Duration.ofSeconds(10));
    }

    public TempMail(String key, Duration timeout) {
        this(key, timeout, "https://tempmail.here/api/v1");
    }

    TempMail(String key, Duration timeout, String base) {
        if (key == null || !key.matches("[A-Za-z0-9_-]+")) throw new IllegalArgumentException("Invalid key");
        this.key = key;
        this.timeout = nanos(timeout);
        this.base = base;
    }

    private static long nanos(Duration d) {
        if (d == null || d.isNegative() || d.isZero()) throw new IllegalArgumentException("Invalid duration");
        return d.toNanos();
    }

    static String id(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,19}") ||
            (value.length() == 20 && value.compareTo("18446744073709551615") > 0))
            throw new IllegalArgumentException("Invalid ID");
        return value;
    }

    private static String cursor(String before) {
        return before == null ? "" : "?before=" + id(before);
    }

    private static String box(String inbox) { return "/inboxes/" + id(inbox); }
    private static String messages(String inbox) { return box(inbox) + "/messages"; }
    private static String mail(String inbox, String message) { return messages(inbox) + "/" + id(message); }

    private byte[] request(String method, String path, byte[] body, String type, long budget)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        var builder = HttpRequest.newBuilder(URI.create(base + path))
            .header("Authorization", "Bearer " + key);
        if (body != null) builder.header("Content-Type", JSON_TYPE);
        var request = builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofByteArray(body)).build();
        // Bound the entire transfer including a stalled body after successful headers.
        var pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        HttpResponse<byte[]> response;
        try {
            response = pending.get(Math.min(timeout, budget), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            throw new HttpTimeoutException("Request timed out");
        } catch (ExecutionException | CancellationException e) {
            throw new IOException("Transport failure");
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
        int status = response.statusCode();
        if (status < 200 || status >= 300) throw ApiException.from(response, JSON);
        int expected = switch (method) {
            case "POST" -> 201;
            case "DELETE" -> 204;
            default -> 200;
        };
        String actual = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].trim();
        if (status != expected || (type != null && !type.equalsIgnoreCase(actual)))
            throw new IOException("Unexpected response");
        return response.body();
    }

    private <T> T read(String path, byte[] body, long budget, Function<JsonNode,T> decoder)
            throws IOException, InterruptedException {
        byte[] data = request(body == null ? "GET" : "POST", path, body, JSON_TYPE, budget);
        try {
            return decoder.apply(JSON.readTree(data));
        } catch (IOException | RuntimeException e) {
            throw new IOException("Invalid JSON response");
        }
    }

    public Usage usage() throws IOException, InterruptedException {
        return read("/usage", null, timeout, Decoder::usage);
    }

    public Domains domains() throws IOException, InterruptedException {
        return read("/domains", null, timeout, Decoder::domains);
    }

    public Page<Inbox> listInboxes(String before) throws IOException, InterruptedException {
        return read("/inboxes" + cursor(before), null, timeout, n -> Decoder.page(n, Decoder::inbox));
    }

    public InboxResponse createInbox() throws IOException, InterruptedException {
        return createInbox(null, null);
    }

    public InboxResponse createInbox(String username, String domain) throws IOException, InterruptedException {
        var options = JSON.createObjectNode();
        if (username != null) options.put("username", username);
        if (domain != null) options.put("domain", domain);
        return read("/inboxes", JSON.writeValueAsBytes(options), timeout, Decoder::inboxResponse);
    }

    public InboxResponse getInbox(String inbox) throws IOException, InterruptedException {
        return read(box(inbox), null, timeout, Decoder::inboxResponse);
    }

    public void deleteInbox(String inbox) throws IOException, InterruptedException {
        request("DELETE", box(inbox), null, null, timeout);
    }

    public Page<Summary> listMessages(String inbox, String before) throws IOException, InterruptedException {
        return listMessages(inbox, before, timeout);
    }

    private Page<Summary> listMessages(String inbox, String before, long budget)
            throws IOException, InterruptedException {
        return read(messages(inbox) + cursor(before), null, budget, n -> Decoder.page(n, Decoder::summary));
    }

    public Message getMessage(String inbox, String message) throws IOException, InterruptedException {
        return read(mail(inbox, message), null, timeout, Decoder::message);
    }

    public void deleteMessage(String inbox, String message) throws IOException, InterruptedException {
        request("DELETE", mail(inbox, message), null, null, timeout);
    }

    public byte[] downloadRaw(String inbox, String message) throws IOException, InterruptedException {
        return request("GET", mail(inbox, message) + "/raw", null, "message/rfc822", timeout);
    }

    public byte[] downloadAttachment(String inbox, String message, int index)
            throws IOException, InterruptedException {
        if (index < 0 || index > 9999999) throw new IllegalArgumentException("Invalid attachment index");
        return request("GET", mail(inbox, message) + "/attachments/" + index,
            null, "application/octet-stream", timeout);
    }

    public Summary waitForMessage(String inbox, String afterId) throws IOException, InterruptedException {
        return waitForMessage(inbox, afterId, Duration.ofSeconds(10), Duration.ofMinutes(1), 6);
    }

    public Summary waitForMessage(String inbox, String afterId, Duration interval, Duration total, int attempts)
            throws IOException, InterruptedException {
        if (attempts < 1) throw new IllegalArgumentException("Invalid attempt count");
        long threshold = afterId == null ? 0 : Long.parseUnsignedLong(id(afterId));
        long pause = nanos(interval);
        long deadline = System.nanoTime() + nanos(total);
        for (int i = 0; i < attempts; i++) {
            if (i > 0) TimeUnit.NANOSECONDS.sleep(Math.min(pause, deadline - System.nanoTime()));
            long left = deadline - System.nanoTime();
            if (left <= 0) break;
            var page = listMessages(inbox, null, left);
            if (deadline - System.nanoTime() <= 0) break;
            for (Summary item : page.items()) {
                if (Long.compareUnsigned(Long.parseUnsignedLong(item.id()), threshold) > 0) return item;
            }
        }
        throw new HttpTimeoutException("Polling budget exhausted");
    }
}
