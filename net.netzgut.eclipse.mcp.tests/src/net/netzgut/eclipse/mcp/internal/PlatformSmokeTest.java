package net.netzgut.eclipse.mcp.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/// The two platform pieces the server is built on, checked inside the running OSGi framework.
@NullMarked
class PlatformSmokeTest {

    private static final int HTTP_OK = 200;

    @Nested
    class JdkHttpServer {

        @Test
        void shouldAnswerOnLoopbackInsideOsgi() throws IOException, InterruptedException {
            // ARRANGE
            InetSocketAddress anyFreePort = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
            HttpServer server = HttpServer.create(anyFreePort, 0);
            server.createContext("/ping", PlatformSmokeTest::answerPong);
            server.start();

            try (HttpClient client = HttpClient.newHttpClient()) {
                int port = server.getAddress().getPort();
                URI uri = URI.create("http://127.0.0.1:%d/ping".formatted(port));
                HttpRequest request = HttpRequest.newBuilder(uri).build();

                // ACT
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

                // ASSERT
                assertEquals("pong", response.body());
            }
            finally {
                server.stop(0);
            }
        }
    }

    @Nested
    class GsonBundle {

        @Test
        void shouldSerializeAMap() {
            // ACT
            String json = new Gson().toJson(Map.of("a", 1));

            // ASSERT
            assertEquals("{\"a\":1}", json);
        }
    }

    private static void answerPong(HttpExchange exchange) throws IOException {
        byte[] body = "pong".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(HTTP_OK, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
