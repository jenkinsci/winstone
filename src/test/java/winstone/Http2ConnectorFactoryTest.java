package winstone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.LowResourceMonitor;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.Issue;

class Http2ConnectorFactoryTest extends AbstractWinstoneTest {

    @Test
    void wildcard() throws Exception {
        Map<String, String> args = new HashMap<>();
        args.put("warfile", "target/test-classes/test.war");
        args.put("prefix", "/");
        args.put("httpPort", "-1");
        args.put("http2Port", "0");
        args.put("http2ListenAddress", "localhost");
        args.put("httpsKeyStore", "src/ssl/wildcard.jks");
        args.put("httpsKeyStorePassword", "changeit");
        winstone = new Launcher(args);
        int port = ((ServerConnector) winstone.server.getConnectors()[0]).getLocalPort();
        assertConnectionRefused("127.0.0.2", port);
        assertEquals(
                "<html><body>This servlet has been accessed via GET 1001 times</body></html>\r\n",
                makeRequest("https://localhost:" + port + "/CountRequestsServlet", Protocol.HTTP_2));
        LowResourceMonitor lowResourceMonitor = winstone.server.getBean(LowResourceMonitor.class);
        assertNotNull(lowResourceMonitor);
        assertFalse(lowResourceMonitor.isLowOnResources());
        assertTrue(lowResourceMonitor.isAcceptingInLowResources());
    }

    @Test
    void helloSuspiciousPathCharacters() throws Exception {
        Map<String, String> args = new HashMap<>();
        args.put("warfile", "target/test-classes/test.war");
        args.put("prefix", "/");
        args.put("httpPort", "-1");
        args.put("http2Port", "0");
        args.put("http2ListenAddress", "localhost");
        args.put("httpsKeyStore", "src/ssl/wildcard.jks");
        args.put("httpsKeyStorePassword", "changeit");
        winstone = new Launcher(args);
        int port = ((ServerConnector) winstone.server.getConnectors()[0]).getLocalPort();

        assertEquals(
                "<html><body>Hello winstone </body></html>\r\n",
                makeRequest("https://127.0.0.1:" + port + "/hello/winstone", Protocol.HTTP_2));

        assertEquals(
                "<html><body>Hello win\\stone </body></html>\r\n",
                makeRequest(
                        "https://127.0.0.1:" + port + "/hello/"
                                + URLEncoder.encode("win\\stone", StandardCharsets.UTF_8),
                        Protocol.HTTP_2)); // %5C == \
    }

    @Test
    void serverHeader() throws Exception {
        assertServerHeader(null, "Jenkins Rocks!");
        assertServerHeader("Foo", "Foo");
        assertServerHeader("", null);
    }

    private void assertServerHeader(String serverHeader, String expected) throws Exception {
        Map<String, String> args = new HashMap<>();
        args.put("warfile", "target/test-classes/test.war");
        args.put("prefix", "/");
        args.put("httpPort", "-1");
        args.put("http2Port", "0");
        args.put("http2ListenAddress", "localhost");
        args.put("httpsKeyStore", "src/ssl/wildcard.jks");
        args.put("httpsKeyStorePassword", "changeit");
        if (serverHeader != null) {
            args.put("serverHeader", serverHeader);
        }
        winstone = new Launcher(args);
        int port = ((ServerConnector) winstone.server.getConnectors()[0]).getLocalPort();
        HttpClient client = getHttpClient();
        try {
            // check both h2 and the HTTP/1.1 fallback of the same listener
            for (HttpVersion version : new HttpVersion[] {HttpVersion.HTTP_2, HttpVersion.HTTP_1_1}) {
                ContentResponse response = client.newRequest("https://localhost:" + port + "/CountRequestsServlet")
                        .version(version)
                        .send();
                assertEquals(version, response.getVersion());
                assertEquals(expected, response.getHeaders().get(HttpHeader.SERVER));
            }
        } finally {
            client.stop();
            winstone.shutdown();
        }
    }

    @Issue("https://github.com/jenkinsci/winstone/issues/211")
    @Test
    void testHttp2InheritChannel() throws Exception {
        Map<String, String> args = new HashMap<>();
        args.put("warfile", "target/test-classes/test.war");
        args.put("prefix", "/");
        args.put("httpPort", "-1");
        args.put("http2Port", "0");
        args.put("http2ListenAddress", "localhost");
        args.put("httpsKeyStore", "src/ssl/wildcard.jks");
        args.put("httpsKeyStorePassword", "changeit");
        args.put("http2InheritChannel", "true");
        winstone = new Launcher(args);
        ServerConnector connector = (ServerConnector) winstone.server.getConnectors()[0];
        assertTrue(connector.isInheritChannel());
        assertEquals(
                "<html><body>This servlet has been accessed via GET 1001 times</body></html>\r\n",
                makeRequest(
                        "https://localhost:" + connector.getLocalPort() + "/CountRequestsServlet", Protocol.HTTP_2));
    }

    @Issue("https://github.com/jenkinsci/winstone/issues/211")
    @Test
    void testHttp2InheritChannelWithoutPort() throws Exception {
        Http2ConnectorFactory factory = new Http2ConnectorFactory();
        Server server = new Server();

        assertNull(factory.start(Map.of("http2Port", "-1"), server));

        ServerConnector inheritOnly = (ServerConnector) factory.start(
                Map.of(
                        "http2Port", "-1",
                        "http2InheritChannel", "true",
                        "httpsKeyStore", "src/ssl/wildcard.jks",
                        "httpsKeyStorePassword", "changeit"),
                server);
        assertNotNull(inheritOnly);
        assertTrue(inheritOnly.isInheritChannel());
        assertEquals(-1, inheritOnly.getPort());
        assertTrue(inheritOnly
                        .getConnectionFactory(HttpConnectionFactory.class)
                        .getHttpConfiguration()
                        .getSecurePort()
                <= 0);

        ServerConnector explicitPort = (ServerConnector) factory.start(
                Map.of(
                        "http2Port", "8443",
                        "httpsKeyStore", "src/ssl/wildcard.jks",
                        "httpsKeyStorePassword", "changeit"),
                server);
        assertNotNull(explicitPort);
        assertFalse(explicitPort.isInheritChannel());
        assertEquals(
                8443,
                explicitPort
                        .getConnectionFactory(HttpConnectionFactory.class)
                        .getHttpConfiguration()
                        .getSecurePort());
    }
}
