package vibe.liteming.dynamicstage.client.observer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pure {@code java.base} loopback-only authenticated HTTP JSON server for AI Stage Observer.
 *
 * <p>Strictly OFF by default; binds only to {@code 127.0.0.1}, verifies a per-launch random
 * Bearer token in constant time, caps request body at 64 KiB, writes/cleans up
 * {@code dynamicstage/observer.json}, and serializes mutating requests through a single lock.</p>
 */
public final class StageObserverServer {

    public static final int PROTOCOL_VERSION = 1;
    public static final int DEFAULT_PORT = 25322;
    public static final int MAX_BODY_BYTES = 64 * 1024;
    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int SOCKET_TIMEOUT_MS = 20_000;
    private static final Logger LOGGER = LoggerFactory.getLogger(StageObserverServer.class);
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Gson PRETTY = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    public record HttpResponse(int status, JsonObject body) {
        public static HttpResponse ok(JsonObject body) {
            return new HttpResponse(200, body);
        }

        public static HttpResponse error(int status, String code, String message) {
            JsonObject obj = new JsonObject();
            obj.addProperty("ok", false);
            obj.addProperty("error", code);
            obj.addProperty("message", message == null ? "" : message);
            return new HttpResponse(status, obj);
        }
    }

    @FunctionalInterface
    public interface Handler {
        HttpResponse handle(String method, String path, Map<String, String> query, JsonObject body) throws Exception;
    }

    private final Handler handler;
    @Nullable private final Path discoveryFile;
    private final String token;
    private final Object mutationLock = new Object();
    private volatile ServerSocket serverSocket;
    private volatile boolean running;
    private ExecutorService workers;
    private Thread acceptThread;

    public StageObserverServer(Handler handler, @Nullable Path discoveryFile, @Nullable String explicitToken) {
        this.handler = handler;
        this.discoveryFile = discoveryFile;
        this.token = (explicitToken != null && !explicitToken.isBlank()) ? explicitToken.trim() : generateToken();
    }

    public synchronized int start(int port) throws IOException {
        if (running) {
            return serverSocket != null ? serverSocket.getLocalPort() : port;
        }
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
        this.serverSocket = socket;
        this.running = true;
        this.workers = Executors.newFixedThreadPool(2, task -> {
            Thread t = new Thread(task, "DynamicStage-Observer-Worker");
            t.setDaemon(true);
            return t;
        });
        int boundPort = socket.getLocalPort();
        writeDiscoveryFile(boundPort);
        this.acceptThread = new Thread(this::acceptLoop, "DynamicStage-Observer-Accept");
        this.acceptThread.setDaemon(true);
        this.acceptThread.start();
        LOGGER.info("Dynamic Stage Observer listening on http://127.0.0.1:{}", boundPort);
        return boundPort;
    }

    public synchronized void stop() {
        running = false;
        ServerSocket socket = serverSocket;
        serverSocket = null;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
        if (workers != null) {
            workers.shutdownNow();
            workers = null;
        }
        deleteDiscoveryFile();
    }

    public boolean isRunning() {
        return running && serverSocket != null && !serverSocket.isClosed();
    }

    public int port() {
        ServerSocket s = serverSocket;
        return s == null ? -1 : s.getLocalPort();
    }

    public String token() {
        return token;
    }

    @Nullable
    public Path discoveryFile() {
        return discoveryFile;
    }

    private void acceptLoop() {
        while (running) {
            ServerSocket socket = serverSocket;
            if (socket == null || socket.isClosed()) {
                break;
            }
            try {
                Socket client = socket.accept();
                ExecutorService pool = workers;
                if (pool != null && !pool.isShutdown()) {
                    pool.execute(() -> handleConnection(client));
                } else {
                    client.close();
                }
            } catch (IOException e) {
                if (running) {
                    LOGGER.warn("Observer accept error: {}", e.getMessage());
                }
            }
        }
    }

    private void handleConnection(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(SOCKET_TIMEOUT_MS);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();

            String requestLine = readLineBounded(in, 4096);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendResponse(out, HttpResponse.error(400, "bad_request", "Malformed HTTP request line"));
                return;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String rawTarget = parts[1];
            String path = rawTarget;
            Map<String, String> query = new LinkedHashMap<>();
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                path = rawTarget.substring(0, qIdx);
                parseQuery(rawTarget.substring(qIdx + 1), query);
            }

            Map<String, String> headers = new LinkedHashMap<>();
            int headerBytes = 0;
            while (true) {
                String line = readLineBounded(in, 4096);
                if (line == null || line.isEmpty()) {
                    break;
                }
                headerBytes += line.length();
                if (headerBytes > MAX_HEADER_BYTES) {
                    sendResponse(out, HttpResponse.error(431, "headers_too_large", "HTTP headers exceed limit"));
                    return;
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String val = line.substring(colon + 1).trim();
                    headers.put(name, val);
                }
            }

            if (!isAuthorized(headers.get("authorization"))) {
                sendResponse(out, HttpResponse.error(401, "unauthorized", "Missing or invalid Bearer token"));
                return;
            }

            int contentLength = 0;
            String clHeader = headers.get("content-length");
            if (clHeader != null) {
                try {
                    contentLength = Integer.parseInt(clHeader);
                } catch (NumberFormatException e) {
                    sendResponse(out, HttpResponse.error(400, "invalid_content_length", "Invalid Content-Length"));
                    return;
                }
                if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                    sendResponse(out, HttpResponse.error(413, "payload_too_large",
                            "Request body exceeds " + MAX_BODY_BYTES + " bytes"));
                    return;
                }
            }

            String expect = headers.get("expect");
            if (expect != null && expect.equalsIgnoreCase("100-continue")) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }

            JsonObject body = new JsonObject();
            if (contentLength > 0) {
                byte[] bodyBytes = in.readNBytes(contentLength);
                if (bodyBytes.length < contentLength) {
                    sendResponse(out, HttpResponse.error(400, "incomplete_body", "Unexpected EOF reading body"));
                    return;
                }
                String text = new String(bodyBytes, StandardCharsets.UTF_8).trim();
                if (!text.isEmpty()) {
                    try {
                        JsonElement parsed = JsonParser.parseString(text);
                        if (!parsed.isJsonObject()) {
                            sendResponse(out, HttpResponse.error(400, "invalid_json", "Body must be a JSON object"));
                            return;
                        }
                        body = parsed.getAsJsonObject();
                    } catch (RuntimeException e) {
                        sendResponse(out, HttpResponse.error(400, "invalid_json", e.getMessage()));
                        return;
                    }
                }
            }

            HttpResponse response;
            try {
                if ("POST".equals(method)) {
                    synchronized (mutationLock) {
                        response = handler.handle(method, path, query, body);
                    }
                } else {
                    response = handler.handle(method, path, query, body);
                }
            } catch (IllegalArgumentException e) {
                response = HttpResponse.error(400, "invalid_argument", e.getMessage());
            } catch (Exception e) {
                LOGGER.warn("Observer endpoint {} {} failed: {}", method, path, e.getMessage());
                response = HttpResponse.error(500, "internal_error", e.getMessage());
            }
            sendResponse(out, response);
        } catch (IOException ignored) {
        }
    }

    private boolean isAuthorized(@Nullable String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return false;
        }
        byte[] presented = authHeader.substring("Bearer ".length()).trim().getBytes(StandardCharsets.UTF_8);
        byte[] expected = token.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(presented, expected);
    }

    private void sendResponse(OutputStream out, HttpResponse response) throws IOException {
        byte[] payload = GSON.toJson(response.body()).getBytes(StandardCharsets.UTF_8);
        String reason = switch (response.status()) {
            case 200 -> "OK";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 409 -> "Conflict";
            case 413 -> "Payload Too Large";
            case 431 -> "Request Header Fields Too Large";
            case 501 -> "Not Implemented";
            case 504 -> "Gateway Timeout";
            default -> "Internal Server Error";
        };
        String head = "HTTP/1.1 " + response.status() + " " + reason + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + payload.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(payload);
        out.flush();
    }

    @Nullable
    private static String readLineBounded(InputStream in, int maxLen) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        boolean any = false;
        while ((b = in.read()) != -1) {
            any = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                if (buf.size() >= maxLen) {
                    throw new IOException("Header line exceeds limit");
                }
                buf.write(b);
            }
        }
        return any ? buf.toString(StandardCharsets.UTF_8) : null;
    }

    private static void parseQuery(String rawQuery, Map<String, String> target) {
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            String v = eq >= 0 ? pair.substring(eq + 1) : "";
            target.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
    }

    private void writeDiscoveryFile(int boundPort) {
        if (discoveryFile == null) return;
        try {
            Files.createDirectories(discoveryFile.getParent());
            JsonObject info = new JsonObject();
            info.addProperty("protocolVersion", PROTOCOL_VERSION);
            info.addProperty("endpoint", "http://127.0.0.1:" + boundPort);
            info.addProperty("token", token);
            info.addProperty("pid", ProcessHandle.current().pid());
            Path tmp = discoveryFile.resolveSibling(discoveryFile.getFileName() + ".tmp");
            Files.writeString(tmp, PRETTY.toJson(info) + System.lineSeparator(), StandardCharsets.UTF_8);
            Files.move(tmp, discoveryFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOGGER.warn("Could not write observer discovery file {}: {}", discoveryFile, e.getMessage());
        }
    }

    private void deleteDiscoveryFile() {
        if (discoveryFile == null) return;
        try {
            Files.deleteIfExists(discoveryFile);
        } catch (IOException ignored) {
        }
    }

    private static String generateToken() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
