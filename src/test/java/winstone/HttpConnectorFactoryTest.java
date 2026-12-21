package winstone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static winstone.Launcher.WINSTONE_PORT_FILE_NAME_PROPERTY;

import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.server.LowResourceMonitor;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.unixdomain.server.UnixDomainServerConnector;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.Issue;

/**
 * @author Kohsuke Kawaguchi
 */
class HttpConnectorFactoryTest extends AbstractWinstoneTest {

    @Test
    void testListenUnixDomainPath() throws Exception {
        Map<String, String> args = new HashMap<>();
        args.put("warfile", "target/test-classes/test.war");
        args.put("prefix", "/");
        args.put("httpUnixDomainPath", "target/jetty.socket");

        try {
            winstone = new Launcher(args);
        } catch (IOException ioe) {
            if (ioe.getCause() instanceof UnsupportedOperationException) {
                /* skip JDKs less than 16 */
                return;
            }
            throw ioe;
        }

        String path = ((UnixDomainServerConnector) winstone.server.getConnectors()[0])
                .getUnixDomainPath()
                .toString();

        assertEquals(
                "<html><body>This servlet has been accessed via GET 1001 times</body></html>\r\n",
                makeRequest(path, "http://127.0.0.1:80/CountRequestsServlet", Protocol.HTTP_1));

        LowResourceMonitor lowResourceMonitor = winstone.server.getBean(LowResourceMonitor.class);
        assertNotNull(lowResourceMonitor);
        assertFalse(lowResourceMonitor.isLowOnResources());
        assertTrue(lowResourceMonitor.isAcceptingInLowResources());
    }

    @Test
    void testListenAddress() throws Exception {
        Map<String, String> args = new HashMap<>();
        args.put("warfile", "target/test-classes/test.war");
        args.put("prefix", "/");
        args.put("httpPort", "0");
        // see README development section for getting this to work on macOS
        args.put("httpListenAddress", "127.0.0.2");
        winstone = new Launcher(args);
        int port = ((ServerConnector) winstone.server.getConnectors()[0]).getLocalPort();
        assertConnectionRefused("127.0.0.1", port);

        assertEquals(
                "<html><body>This servlet has been accessed via GET 1001 times</body></html>\r\n",
                makeRequest("http://127.0.0.2:" + port + "/CountRequestsServlet", Protocol.HTTP_1));

        LowResourceMonitor lowResourceMonitor = winstone.server.getBean(LowResourceMonitor.class);
        assertNotNull(lowResourceMonitor);
        assertFalse(lowResourceMonitor.isLowOnResources());
        assertTrue(lowResourceMonitor.isAcceptingInLowResources());
    }

    @Test
    void writePortInFile(@TempDir Path tmp) throws Exception {
        Path portFile = tmp.resolve("subdir/jenkins.port");
        Future<Integer> futurePort = Executors.newSingleThreadExecutor().submit(() -> {
            Map<String, String> args = new HashMap<>();
            args.put("warfile", "target/test-classes/test.war");
            args.put("prefix", "/");
            args.put("httpPort", "0");
            System.setProperty(WINSTONE_PORT_FILE_NAME_PROPERTY, portFile.toString());
            try {
                winstone = new Launcher(args);
                return ((ServerConnector) winstone.server.getConnectors()[0]).getLocalPort();
            } finally {
                System.clearProperty(WINSTONE_PORT_FILE_NAME_PROPERTY);
            }
        });

        Awaitility.await()
                .pollInterval(1, TimeUnit.MICROSECONDS)
                .atMost(5, TimeUnit.SECONDS)
                .until(() -> Files.exists(portFile));
        String portFileString = Files.readString(portFile, StandardCharsets.UTF_8);
        assertFalse(portFileString.isEmpty(), "Port value should not be empty at any time");
        assertEquals(Integer.toString(futurePort.get()), portFileString);
        assertNotEquals(8080, futurePort.get().longValue());
    }

    @Test
    void serverHeader() throws Exception {
        assertEquals("Jenkins Rocks!", serverHeaderFor(null));
        assertEquals("Foo", serverHeaderFor("Foo"));
        assertNull(serverHeaderFor(""));
    }

    private String serverHeaderFor(String serverHeader) throws Exception {
        Map<String, String> args = new HashMap<>();
        args.put("warfile", "target/test-classes/test.war");
        args.put("prefix", "/");
        args.put("httpPort", "0");
        if (serverHeader != null) {
            args.put("serverHeader", serverHeader);
        }
        winstone = new Launcher(args);
        int port = ((ServerConnector) winstone.server.getConnectors()[0]).getLocalPort();
        HttpClient client = getHttpClient();
        try {
            return client.GET("http://127.0.0.1:" + port + "/CountRequestsServlet")
                    .getHeaders()
                    .get(HttpHeader.SERVER);
        } finally {
            client.stop();
            winstone.shutdown();
        }
    }

    @Test
    void helloSuspiciousPathCharacters() throws Exception {
        Map<String, String> args = new HashMap<>();
        args.put("warfile", "target/test-classes/test.war");
        args.put("prefix", "/");
        args.put("httpPort", "0");
        winstone = new Launcher(args);
        int port = ((ServerConnector) winstone.server.getConnectors()[0]).getLocalPort();

        assertEquals(
                "<html><body>Hello winstone </body></html>\r\n",
                makeRequest("http://127.0.0.1:" + port + "/hello/winstone", Protocol.HTTP_1));

        // %5C == \
        assertEquals(
                "<html><body>Hello win\\stone </body></html>\r\n",
                makeRequest(
                        "http://127.0.0.1:" + port + "/hello/"
                                + URLEncoder.encode("win\\stone", StandardCharsets.UTF_8),
                        Protocol.HTTP_1));
    }

    @Issue("https://github.com/jenkinsci/winstone/issues/211")
    @Test
    void testHttpInheritChannel() throws Exception {
        Map<String, String> defaultArgs = new HashMap<>();
        defaultArgs.put("warfile", "target/test-classes/test.war");
        defaultArgs.put("prefix", "/");
        defaultArgs.put("httpPort", "0");
        winstone = new Launcher(defaultArgs);
        assertFalse(((ServerConnector) winstone.server.getConnectors()[0]).isInheritChannel());
        winstone.shutdown();

        Map<String, String> inheritArgs = new HashMap<>();
        inheritArgs.put("warfile", "target/test-classes/test.war");
        inheritArgs.put("prefix", "/");
        inheritArgs.put("httpPort", "0");
        inheritArgs.put("httpInheritChannel", "true");
        winstone = new Launcher(inheritArgs);
        ServerConnector connector = (ServerConnector) winstone.server.getConnectors()[0];
        assertTrue(connector.isInheritChannel());
        assertEquals(
                "<html><body>This servlet has been accessed via GET 1001 times</body></html>\r\n",
                makeRequest("http://127.0.0.1:" + connector.getLocalPort() + "/CountRequestsServlet", Protocol.HTTP_1));
    }

    @Issue("https://github.com/jenkinsci/winstone/issues/211")
    @Test
    void testHttpInheritChannelWithoutPort() throws Exception {
        HttpConnectorFactory factory = new HttpConnectorFactory();
        Server server = new Server();

        Map<String, String> disabledArgs = Map.of("httpPort", "-1");
        assertNull(factory.start(disabledArgs, server));

        Map<String, String> inheritOnlyArgs = Map.of("httpPort", "-1", "httpInheritChannel", "true");
        ServerConnector connector = (ServerConnector) factory.start(inheritOnlyArgs, server);
        assertNotNull(connector);
        assertTrue(connector.isInheritChannel());

        Map<String, String> unixArgs = Map.of(
                "httpPort", "-1",
                "httpUnixDomainPath", "target/inherit.socket",
                "httpInheritChannel", "true");
        UnixDomainServerConnector unixConnector = (UnixDomainServerConnector) factory.start(unixArgs, server);
        assertNotNull(unixConnector);
        assertTrue(unixConnector.isInheritChannel());
    }

    @Issue("https://github.com/jenkinsci/winstone/issues/211")
    @DisabledOnOs(OS.WINDOWS)
    @Test
    void testHttpInheritChannelOnlyWithInheritedSocket(@TempDir Path tmp) throws Exception {
        Path python3 = findExecutableOnPath("python3");
        Assumptions.assumeTrue(python3 != null, "python3 is required to supply an inherited listening socket on fd 0");

        Path portFile = tmp.resolve("winstone.port");
        Path logFile = tmp.resolve("winstone.log");
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String pythonScript = """
                import os, socket, sys
                sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
                sock.bind(("127.0.0.1", 0))
                sock.listen(16)
                fd = sock.fileno()
                if fd != 0:
                    os.dup2(fd, 0)
                    sock.close()
                os.set_inheritable(0, True)
                os.execv(sys.argv[1], sys.argv[1:])
                """;

        Process process = new ProcessBuilder(
                        python3.toString(),
                        "-c",
                        pythonScript,
                        javaBin,
                        "-D" + WINSTONE_PORT_FILE_NAME_PROPERTY + "=" + portFile,
                        "-cp",
                        System.getProperty("java.class.path"),
                        Launcher.class.getName(),
                        "--warfile=target/test-classes/test.war",
                        "--prefix=/",
                        "--httpPort=-1",
                        "--httpInheritChannel=true")
                .redirectOutput(logFile.toFile())
                .redirectErrorStream(true)
                .start();
        try {
            Awaitility.await()
                    .atMost(30, TimeUnit.SECONDS)
                    .pollInterval(100, TimeUnit.MILLISECONDS)
                    .until(() -> !process.isAlive()
                            || (Files.exists(portFile)
                                    && !Files.readString(portFile, StandardCharsets.UTF_8)
                                            .isBlank()));
            assertTrue(process.isAlive(), () -> "Child Winstone exited unexpectedly:\n" + readLogSafe(logFile));
            int port = Integer.parseInt(
                    Files.readString(portFile, StandardCharsets.UTF_8).trim());
            assertTrue(port > 0, () -> "Expected positive inherited port in portFile, got: " + port);
            assertEquals(
                    "<html><body>This servlet has been accessed via GET 1001 times</body></html>\r\n",
                    makeRequest("http://127.0.0.1:" + port + "/CountRequestsServlet", Protocol.HTTP_1));
        } finally {
            process.destroy();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
            }
        }
    }

    private static Path findExecutableOnPath(String name) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) {
            return null;
        }
        for (String entry : pathEnv.split(File.pathSeparator)) {
            if (!entry.isEmpty()) {
                Path candidate = Path.of(entry, name);
                if (Files.isExecutable(candidate) && !Files.isDirectory(candidate)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static String readLogSafe(Path logFile) {
        try {
            return Files.exists(logFile) ? Files.readString(logFile, StandardCharsets.UTF_8) : "<no log output>";
        } catch (IOException e) {
            return "<failed to read log: " + e.getMessage() + ">";
        }
    }
}
