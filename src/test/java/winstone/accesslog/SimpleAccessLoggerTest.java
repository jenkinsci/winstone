package winstone.accesslog;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.jupiter.api.Test;
import winstone.AbstractWinstoneTest;
import winstone.Launcher;

/**
 * @author Kohsuke Kawaguchi
 */
class SimpleAccessLoggerTest extends AbstractWinstoneTest {
    /**
     * Test the simple case of connecting, retrieving and disconnecting
     */
    @Test
    void testSimpleConnection() throws Exception {
        Path logFile = Paths.get("target/test.log");
        Files.deleteIfExists(logFile);

        // Initialise container
        Map<String, String> args = new HashMap<>();
        args.put("warfile", "target/test-classes/test.war");
        args.put("prefix", "/examples");
        args.put("httpPort", "0");
        args.put("accessLoggerClassName", SimpleAccessLogger.class.getName());
        args.put("simpleAccessLogger.file", logFile.toAbsolutePath().toString());
        args.put("simpleAccessLogger.format", "###ip### - ###user### ###uriLine### ###status###");
        winstone = new Launcher(args);
        int port = ((ServerConnector) winstone.server.getConnectors()[0]).getLocalPort();
        // make a request
        assertEquals(
                "<html><body>This servlet has been accessed via GET 1001 times</body></html>\r\n",
                makeRequest("http://localhost:" + port + "/examples/CountRequestsServlet", Protocol.HTTP_1));
        // check the log file with awaitility
        String expected = String.format("127.0.0.1 - - GET /examples/CountRequestsServlet HTTP/1.1 200%n");
        await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> assertEquals(expected, Files.readString(logFile, StandardCharsets.UTF_8)));
    }

    /**
     * The timestamp must use the Apache format with English month names whatever the default locale is.
     */
    @Test
    void testTimeIgnoresDefaultLocale() throws Exception {
        Path logFile = Paths.get("target/test-time.log");
        Files.deleteIfExists(logFile);

        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            Map<String, String> args = new HashMap<>();
            args.put("warfile", "target/test-classes/test.war");
            args.put("prefix", "/examples");
            args.put("httpPort", "0");
            args.put("accessLoggerClassName", SimpleAccessLogger.class.getName());
            args.put("simpleAccessLogger.file", logFile.toAbsolutePath().toString());
            args.put("simpleAccessLogger.format", "###time### ###status###");
            winstone = new Launcher(args);
            int port = ((ServerConnector) winstone.server.getConnectors()[0]).getLocalPort();
            makeRequest("http://localhost:" + port + "/examples/CountRequestsServlet", Protocol.HTTP_1);
        } finally {
            Locale.setDefault(previous);
        }

        Pattern expected = Pattern.compile(
                "\\[\\d{2}/(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)/\\d{4}:\\d{2}:\\d{2}:\\d{2} [+-]\\d{4}] 200");
        await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
                    assertEquals(1, lines.size());
                    assertTrue(expected.matcher(lines.get(0)).matches(), lines.get(0));
                });
    }
}
