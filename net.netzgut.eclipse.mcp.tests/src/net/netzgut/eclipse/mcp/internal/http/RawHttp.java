package net.netzgut.eclipse.mcp.internal.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// A minimal HTTP/1.1 client on a plain socket, for tests that must send headers the JDK client refuses, such as a
/// forged `Host`, or must drop the connection in the middle of a response.
@NullMarked
final class RawHttp {

    /// A parsed response. Header names are lower case. A chunked body is decoded.
    record Response(int status, Map<String, String> headers, String body) {

        @Nullable
        String header(String name) {
            return this.headers.get(name.toLowerCase(Locale.ROOT));
        }
    }

    private final String              method;
    private final Map<String, String> headers = new LinkedHashMap<>();
    private String                    body    = "";
    private boolean                   chunked;

    private RawHttp(String method) {
        this.method = method;
    }

    static RawHttp request(String method) {
        return new RawHttp(method);
    }

    /// Sets a header; a null value removes it.
    RawHttp header(String name, @Nullable String value) {
        if (value == null) {
            this.headers.remove(name);
        }
        else {
            this.headers.put(name, value);
        }

        return this;
    }

    RawHttp body(String body) {
        this.body = body;
        return this;
    }

    /// Sends the body with `Transfer-Encoding: chunked`, in two chunks, instead of a `Content-Length`.
    RawHttp chunked() {
        this.chunked = true;
        return this;
    }

    /// Sends the request with `Connection: close` and reads the whole response.
    Response send(int port) throws IOException {
        try (Socket socket = open(port)) {
            InputStream in = socket.getInputStream();
            int status = readStatus(in);
            Map<String, String> responseHeaders = readHeaders(in);
            byte[] rawBody = in.readAllBytes();
            String text = decodeBody(rawBody, responseHeaders);
            return new Response(status, responseHeaders, text);
        }
    }

    /// Sends the request, reads the status line and headers, then closes the connection without reading on.
    int sendAndDisconnect(int port) throws IOException {
        try (Socket socket = open(port)) {
            InputStream in = socket.getInputStream();
            int status = readStatus(in);
            readHeaders(in);
            return status;
        }
    }

    private Socket open(int port) throws IOException {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
        socket.setSoTimeout(10_000);

        byte[] bodyBytes = this.body.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder();
        head.append(this.method).append(" /mcp HTTP/1.1\r\n");

        for (var entry : this.headers.entrySet()) {
            head.append(entry.getKey()).append(": ").append(entry.getValue()).append("\r\n");
        }

        if (this.chunked) {
            head.append("Transfer-Encoding: chunked\r\n");
        }
        else {
            head.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
        }
        head.append("Connection: close\r\n\r\n");

        OutputStream out = socket.getOutputStream();
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        if (this.chunked) {
            int half = bodyBytes.length / 2;
            writeChunk(out, bodyBytes, 0, half);
            writeChunk(out, bodyBytes, half, bodyBytes.length - half);
            out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        }
        else {
            out.write(bodyBytes);
        }
        out.flush();

        return socket;
    }

    private static void writeChunk(OutputStream out, byte[] bytes, int offset, int length) throws IOException {
        if (length == 0) {
            return;
        }

        out.write((Integer.toHexString(length) + "\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(bytes, offset, length);
        out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
    }

    private static int readStatus(InputStream in) throws IOException {
        String statusLine = readLine(in);
        return Integer.parseInt(statusLine.split(" ")[1]);
    }

    private static Map<String, String> readHeaders(InputStream in) throws IOException {
        Map<String, String> result = new LinkedHashMap<>();

        String line = readLine(in);
        while (line.isEmpty() == false) {
            int colon = line.indexOf(':');
            result.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
            line = readLine(in);
        }

        return result;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b = in.read();
        while (b != -1 && b != '\n') {
            if (b != '\r') {
                line.write(b);
            }

            b = in.read();
        }

        return line.toString(StandardCharsets.UTF_8);
    }

    private static String decodeBody(byte[] raw, Map<String, String> headers) {
        if ("chunked".equalsIgnoreCase(headers.get("transfer-encoding")) == false) {
            return new String(raw, StandardCharsets.UTF_8);
        }

        ByteArrayOutputStream decoded = new ByteArrayOutputStream();
        int position = 0;
        while (position < raw.length) {
            int lineEnd = indexOfCrLf(raw, position);
            String sizeText = new String(raw, position, lineEnd - position, StandardCharsets.US_ASCII);
            int size = Integer.parseInt(sizeText.split(";")[0].trim(), 16);
            if (size == 0) {
                break;
            }

            int dataStart = lineEnd + 2;
            decoded.write(raw, dataStart, size);
            position = dataStart + size + 2;
        }

        return decoded.toString(StandardCharsets.UTF_8);
    }

    private static int indexOfCrLf(byte[] raw, int from) {
        for (int i = from; i < raw.length - 1; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n') {
                return i;
            }
        }

        return raw.length;
    }
}
