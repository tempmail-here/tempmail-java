package here.tempmail;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.StreamSupport;
import static here.tempmail.TempMail.*;

final class Decoder {
    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Invalid field");
    }

    static boolean isUuid(String s) {
        return s.matches("(?i)[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    }

    static UUID requestId(JsonNode node) {
        String value = string(node.required("requestId"));
        require(isUuid(value));
        return UUID.fromString(value);
    }

    private static String string(JsonNode n) {
        require(n.isTextual());
        return n.textValue();
    }

    private static String nullable(JsonNode n, String key) {
        JsonNode value = n.required(key);
        return value.isNull() ? null : string(value);
    }

    private static long number(JsonNode n) {
        require(n.isIntegralNumber() && n.canConvertToLong() && n.longValue() >= 0);
        return n.longValue();
    }

    private static Long optionalNumber(JsonNode n, String key) {
        JsonNode value = n.required(key);
        return value.isNull() ? null : number(value);
    }

    private static <T> List<T> array(JsonNode n, Function<JsonNode,T> decode) {
        require(n.isArray());
        return StreamSupport.stream(n.spliterator(), false).map(decode).toList();
    }

    static Usage usage(JsonNode root) {
        JsonNode n = root.required("usage");
        return new Usage(requestId(root), number(n.required("included")), optionalNumber(n, "cap"),
            number(n.required("limit")), number(n.required("used")), number(n.required("remaining")),
            Instant.parse(string(n.required("resetAt"))), number(n.required("perMinute")));
    }

    static Domains domains(JsonNode root) {
        return new Domains(requestId(root), array(root.required("domains"), n -> {
            String domain = string(n);
            require(!domain.isBlank());
            return domain;
        }));
    }

    static Inbox inbox(JsonNode n) {
        require(n.required("short").isBoolean());
        return new Inbox(id(string(n.required("id"))), string(n.required("address")),
            Instant.parse(string(n.required("expiresAt"))), n.get("short").booleanValue());
    }

    static InboxResponse inboxResponse(JsonNode n) {
        return new InboxResponse(requestId(n), inbox(n));
    }

    static <T> Page<T> page(JsonNode n, Function<JsonNode,T> item) {
        String next = nullable(n, "next");
        require(n.required("items").size() <= 25);
        return new Page<>(requestId(n), array(n.get("items"), item), next == null ? null : id(next));
    }

    static Summary summary(JsonNode n) {
        Long flag = optionalNumber(n, "hasAttachments");
        require(flag == null || flag <= 1);
        return new Summary(id(string(n.required("id"))), nullable(n, "sender"), nullable(n, "subject"),
            Instant.parse(string(n.required("receivedAt"))), optionalNumber(n, "rawSize"),
            flag == null ? null : flag == 1);
    }

    static Message message(JsonNode n) {
        return new Message(requestId(n), id(string(n.required("id"))), nullable(n, "sender"),
            nullable(n, "subject"), Instant.parse(string(n.required("receivedAt"))),
            optionalNumber(n, "rawSize"), nullable(n, "text"), array(n.required("attachments"),
                file -> new Attachment(Math.toIntExact(number(file.required("id"))),
                    string(file.required("filename")))));
    }
}
