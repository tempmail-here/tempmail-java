import here.tempmail.ApiException;
import here.tempmail.TempMail;

public class Usage {
    public static void main(String[] args) throws Exception {
        var client = new TempMail(System.getenv("TEMPMAIL_KEY"));
        try {
            System.out.println(client.usage().remaining());
        } catch (ApiException e) {
            System.err.printf("HTTP %d %s request %s%n", e.status(), e.code(), e.requestId());
            System.exit(1);
        }
    }
}
