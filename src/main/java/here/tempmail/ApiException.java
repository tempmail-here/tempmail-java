package here.tempmail;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;

/** HTTP failure. Unrecognized codes and free-form server messages are never echoed. */
public final class ApiException extends IOException {
    private static final Set<String> CODES = Set.of(
        "invalid_request", "invalid_cursor", "invalid_domain", "invalid_username", "invalid_key",
        "premium_required", "insufficient_scope", "not_found", "inbox_not_found", "message_not_found",
        "attachment_not_found", "download_unavailable", "method_not_allowed", "address_unavailable",
        "mailbox_limit", "rate_limited", "quota_exhausted", "premium_custom_limit", "service_unavailable",
        "domains_unavailable", "storage_unavailable");

    private final int status;
    private final String code;
    private final UUID requestId;
    private final Duration retryAfter;

    private ApiException(int status, String code, UUID requestId, Duration retryAfter) {
        super("TempMail HTTP " + status + " " + code);
        this.status = status;
        this.code = code;
        this.requestId = requestId;
        this.retryAfter = retryAfter;
    }

    public int status() { return status; }
    public String code() { return code; }
    public UUID requestId() { return requestId; }
    public Duration retryAfter() { return retryAfter; }

    static ApiException from(HttpResponse<byte[]> response, ObjectMapper mapper) {
        String code = "http_error";
        try {
            String candidate = mapper.readTree(response.body()).path("error").asText();
            if (CODES.contains(candidate)) code = candidate;
        } catch (IOException ignored) {
            // Preserve HTTP status for non-JSON gateway errors.
        }
        var headers = response.headers();
        var id = headers.firstValue("X-Request-ID").filter(Decoder::isUuid).map(UUID::fromString);
        var delay = headers.firstValue("Retry-After").filter(s -> s.matches("[0-9]{1,10}"))
            .map(Long::parseLong).map(Duration::ofSeconds);
        return new ApiException(response.statusCode(), code, id.orElse(null), delay.orElse(null));
    }
}
