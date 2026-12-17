# TempMail.here for Java

Receive mail in applications you control using the [TempMail.here v1 API](https://tempmail.here/docs/). The synchronous client uses Java 17+, the JDK HTTP client and Jackson.

[TempMail.here](https://tempmail.here/) · [Developer Center](https://tempmail.here/docs/)

## Install from source

From this checkout, run `mvn clean install` with Maven 3.9+ and JDK 17+. This installs the SDK into your local Maven repository. Add the following dependency to your application's pom.xml.

```xml
<dependency>
  <groupId>here.tempmail</groupId>
  <artifactId>tempmail-java</artifactId>
  <version>0.1.0</version>
</dependency>
```

## Check your allowance

With Premium, create a read-only key under [API keys](https://tempmail.here/account/api-keys/). Supply TEMPMAIL_KEY through your server's secret manager. Creating inboxes and deleting resources require read/write access.

```java
import here.tempmail.TempMail;

class Example {
    public static void main(String[] args) throws Exception {
        var client = new TempMail(System.getenv("TEMPMAIL_KEY"));
        System.out.println(client.usage().remaining());
    }
}
```

Compile the [example](examples/src/main/java/Usage.java) with `mvn -f examples/pom.xml compile`. Running its main method makes one live usage request.

## Read messages

Keep IDs as decimal strings. Start with a null cursor and stop when next() returns null. Each page contains up to 25 items.

```java
String before = null;
do {
    var page = client.listMessages(inboxId, before);
    System.out.println(page.items().size());
    before = page.next();
} while (before != null);
```

Use `domains()` to discover available suffixes. Call `createInbox()` for a random address or `createInbox(username, domain)` to request custom values. Read the ID with `.inbox().id()`. Use `listInboxes(before)` for pagination and `getInbox(inboxId)` to check expiry.

```java
var summary = client.waitForMessage(inboxId, highestSeenId);
var message = client.getMessage(inboxId, summary.id());
byte[] eml = client.downloadRaw(inboxId, summary.id());
if (!message.attachments().isEmpty()) {
    byte[] data = client.downloadAttachment(inboxId, summary.id(), message.attachments().get(0).id());
}
```

Pass null for highestSeenId to accept existing messages. Polling scans the newest page for a higher numeric ID. Bursts can push older messages beyond that page. The first check is immediate, with up to six attempts ten seconds apart within one minute. Override these limits with `waitForMessage(inboxId, highestSeenId, interval, total, attempts)` using java.time.Duration for both durations.

Downloads buffer the complete response in memory. Treat all content and filenames as untrusted. Attachment indexes start at zero. A message can have null sender, subject, raw size or text. Use `deleteMessage(inboxId, messageId)` to remove a message. Calling `deleteInbox(inboxId)` ends access to the inbox and its mail.

## Limits and errors

Keys share ten requests per UTC minute. Usage only consumes a minute slot. Each other successful request consumes one monthly call, including empty polls and individual downloads. Monthly and annual Premium plans include 200 and 300 calls per UTC month respectively. An account cap can lower the limit.

Catch `here.tempmail.ApiException` before IOException. Inspect status() and code(). Check credentials on 401, subscription and scope on 403, and inbox expiry on 404. Stop on 429 and respect retryAfter() when present. Check usage and reset time on quota_exhausted. Share requestId() with support when available. Never log credentials, headers, mail or complete responses.

Each request has a ten-second timeout, configurable with `new TempMail(key, duration)`. Request and polling deadlines raise java.net.http.HttpTimeoutException. Interrupt the calling thread to cancel a transfer or poll and handle InterruptedException. Other transport or decoding failures raise IOException. The SDK adds no retries and stops polling on the first failure. Verify the outcome before repeating a write after a lost response.

## Development

Run `mvn clean install` and `mvn -f examples/pom.xml compile`. Tests use synthetic fixtures and a loopback HTTP server. CI checks Java 17 and 21 and compares the fixture snapshot with the [contract](https://github.com/tempmail-here/tempmail-api) weekly.

[Contributing](https://github.com/tempmail-here/.github/blob/main/CONTRIBUTING.md) · [Release checklist](https://github.com/tempmail-here/tempmail-api/blob/main/MAINTENANCE.md) · [MIT License](LICENSE)

For private support email support@tempmail.here.
