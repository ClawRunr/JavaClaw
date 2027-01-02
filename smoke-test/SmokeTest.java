import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.CookieManager;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Smoke test of a built JavaClaw: the native executable or the jar.
 *
 * <pre>
 * java smoke-test/SmokeTest.java app/build/native/nativeCompile/javaclaw
 * java smoke-test/SmokeTest.java app/build/libs/app-1.0.0-SNAPSHOT.jar
 * java smoke-test/SmokeTest.java --playwright app/build/native/nativeCompile/javaclaw
 * </pre>
 *
 * Run it from the repository root with Java 25. It starts JavaClaw under the launcher (javaclaw.sh, or
 * javaclaw.cmd on Windows) in a fresh temporary directory, with a fresh JAVACLAW_HOME that holds only the settings,
 * and with a fake OpenAI-compatible model server instead of a real provider, so it needs no API key. Every check
 * prints PASS or FAIL; any failure ends with exit code 1, the log of JavaClaw and the directory it ran in.
 * <p>
 * {@code --playwright} also checks browser automation. It needs Chromium installed for Playwright, and for the
 * native executable the Playwright driver in {@code PLAYWRIGHT_DRIVER_DIR} (see the README).
 * <p>
 * The fake model calls the tool {@code name} when a message is {@code tool:<name> <json arguments>}, answers a
 * tool result with "Tool result: ...", a task's status question with "completed", and anything else with
 * "Echo: " and the message.
 */
public class SmokeTest {

    static final boolean WINDOWS = System.getProperty("os.name").toLowerCase().contains("win");
    static final Duration STARTUP = Duration.ofSeconds(180);
    static final String PAGE_MARKER = "smoke-page-" + UUID.randomUUID();
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    static int port;
    static Path dir;
    static Path home;
    static Path log;
    static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        boolean playwright = args.length == 2 && args[0].equals("--playwright");
        if (args.length != (playwright ? 2 : 1)) {
            System.err.println("Usage: java smoke-test/SmokeTest.java [--playwright] <javaclaw executable or app jar>");
            System.exit(64);
        }
        Path target = Path.of(args[args.length - 1]).toAbsolutePath();
        boolean jar = target.toString().endsWith(".jar");
        Path launcher = Path.of(WINDOWS ? "javaclaw.cmd" : "javaclaw.sh").toAbsolutePath();
        if (!Files.exists(target) || !Files.exists(launcher)) {
            System.err.println("Not found: " + (Files.exists(target) ? launcher : target) + " (run from the repository root)");
            System.exit(64);
        }

        HttpServer model = serve(SmokeTest::fakeModel);
        HttpServer page = serve(exchange -> respond(exchange, 200, "text/html",
                "<html><head><title>Smoke page</title></head><body><h1>Smoke page</h1><p>" + PAGE_MARKER + "</p></body></html>"));
        String pageUrl = "http://127.0.0.1:" + page.getAddress().getPort() + "/";
        port = freePort();
        dir = Files.createTempDirectory("javaclaw-smoke-");
        home = dir.resolve("the home"); // with a space, as home directories can have
        log = dir.resolve("javaclaw.log");
        prepare(model.getAddress().getPort(), playwright);

        List<String> command = new ArrayList<>();
        if (WINDOWS) command.addAll(List.of("cmd.exe", "/c"));
        command.add(launcher.toString());
        if (jar) {
            command.addAll(List.of(ProcessHandle.current().info().command().orElse("java"), "-jar"));
        }
        command.addAll(List.of(target.toString(), "--server.port=" + port, "--jobrunr.dashboard.port=" + freePort()));
        System.out.println("Starting " + target + " in " + dir);
        ProcessBuilder builder = new ProcessBuilder(command).directory(dir.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("JAVACLAW_HOME", home.toString());
        Process javaclaw = builder.start();
        try {
            if (!check("JavaClaw starts and /chat answers 200", () -> {
                waitForChat(javaclaw);
                return "";
            })) {
                return; // the other checks need it running
            }
            check("the first start fills JAVACLAW_HOME and writes nowhere else", () -> {
                for (String file : List.of("workspace/AGENT.md", "workspace/INFO.md",
                        "workspace/skills/skill-creator/SKILL.md", "data/app.mv.db")) {
                    expect(Files.isRegularFile(home.resolve(file)), file + " is missing");
                }
                try (Stream<Path> files = Files.list(dir)) {
                    List<Path> others = files.filter(file -> !file.equals(home) && !file.equals(log)).toList();
                    expect(others.isEmpty(), "found " + others);
                }
                return "";
            });
            check("a chat message gets an answer", () -> {
                String answer = chat("hello smoke", false).text;
                expect(answer.contains("Echo: hello smoke"), "answer was: " + answer);
                return answer;
            });
            String runAt = LocalDateTime.now().plusSeconds(5).withNano(0).toString();
            check("a tool call waits for approval and runs after Allow", () -> {
                Chat chat = chat("tool:scheduleTask {\"executionTime\":\"" + runAt
                        + "\",\"name\":\"smoke-scheduled\",\"description\":\"Say hi\"}", true);
                expect(chat.askedForApproval, "no approval was asked for");
                expect(chat.toolOutput.contains("has been scheduled"), "tool output was: " + chat.toolOutput);
                return chat.toolOutput;
            });
            check("a Vaadin settings page loads", () -> {
                String view = vaadinView("settings/tool-permissions");
                expect(view.contains("Tool permissions"), "the view did not render: " + view);
                return "";
            });
            check("web fetch of a local page works", () -> {
                Chat chat = chat("tool:WebFetch {\"url\":\"" + pageUrl + "\",\"prompt\":\"Summarize the page\"}", true);
                expect(chat.toolOutput.contains(PAGE_MARKER), "tool output was: " + chat.toolOutput);
                return "";
            });
            if (playwright) {
                check("browser automation opens and reads a local page", () -> {
                    expect(jar || System.getenv("PLAYWRIGHT_DRIVER_DIR") != null,
                            "the native executable needs PLAYWRIGHT_DRIVER_DIR; see the README");
                    Chat open = chat("tool:navigateTo {\"url\":\"" + pageUrl + "\"}", true);
                    expect(open.toolOutput.contains(PAGE_MARKER), "navigateTo gave: " + open.toolOutput);
                    Chat read = chat("tool:getText {\"selector\":\"h1\"}", true);
                    expect(read.toolOutput.contains("Smoke page"), "getText gave: " + read.toolOutput);
                    chat("tool:closeBrowser {}", true);
                    return "";
                });
            }
            check("the scheduled task runs", () -> {
                long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
                while (System.nanoTime() < deadline) {
                    if (taskStatus("smoke-scheduled").equals("completed")) return "";
                    Thread.sleep(1000);
                }
                throw new AssertionError("task status is still '" + taskStatus("smoke-scheduled") + "' after 2 minutes");
            });
            check("a configuration change exits with 75 and the launcher starts JavaClaw again", () -> {
                // Tool search hides the other tools from the model, so it is only turned on for the restart
                Files.writeString(home.resolve("application.yaml"), """
                        javaclaw:
                          tools:
                            dynamic-discovery:
                              enabled: true
                        """, StandardOpenOption.APPEND);
                Path agentMd = home.resolve(Path.of("workspace", "AGENT.md"));
                Files.writeString(agentMd, "You are the smoke test's assistant.");
                HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(uri("/settings/agents"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "name=smoke-agent&provider=openai&model=fake-model&description=Smoke&content=Smoke"))
                        .build(), HttpResponse.BodyHandlers.ofString());
                expect(response.statusCode() == 200, "saving an agent answered " + response.statusCode());
                long deadline = System.nanoTime() + STARTUP.toNanos();
                while (!logText().contains("Starting JavaClaw again")) {
                    expect(javaclaw.isAlive(), "the launcher stopped with exit code " + exitValue(javaclaw));
                    expect(System.nanoTime() < deadline, "JavaClaw did not exit with 75");
                    Thread.sleep(500);
                }
                waitForChat(javaclaw);
                expect(Files.readString(agentMd).equals("You are the smoke test's assistant."), "the restart overwrote AGENT.md");
                return "";
            });
            check("tool search finds a tool", () -> {
                Chat chat = chat("tool:toolSearchTool {\"query\":\"schedule a task for later\"}", true);
                expect(chat.toolOutput.contains("scheduleTask"), "tool search gave: " + chat.toolOutput);
                return "";
            });
        } finally {
            javaclaw.descendants().forEach(ProcessHandle::destroy);
            javaclaw.destroy();
            javaclaw.waitFor(20, TimeUnit.SECONDS);
            model.stop(0);
            page.stop(0);
            finish();
        }
    }

    static void finish() {
        if (failures.isEmpty()) {
            System.out.println("All checks passed.");
            deleteQuietly(dir);
            System.exit(0);
        }
        System.out.println("\n===== JavaClaw log (" + log + ") =====\n" + logText());
        System.out.println("FAILED: " + String.join("; ", failures) + "\nJavaClaw ran in " + dir);
        System.exit(1);
    }

    // ---- checks ----

    interface Check {
        String run() throws Exception;
    }

    static boolean check(String name, Check check) {
        try {
            check.run();
            System.out.println("PASS " + name);
            return true;
        } catch (Throwable e) {
            failures.add(name);
            System.out.println("FAIL " + name + ": " + e.getMessage());
            return false;
        }
    }

    static void expect(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void prepare(int modelPort, boolean playwright) throws IOException {
        Files.createDirectories(home);
        Files.writeString(home.resolve("application.yaml"), """
                agent:
                  onboarding:
                    completed: true
                  llm:
                    providers:
                      default:
                        provider: openai
                        base-url: http://127.0.0.1:%d
                        api-key: fake-key
                        model: fake-model
                  tools:
                    playwright:
                      enabled: %b
                """.formatted(modelPort, playwright));
    }

    static void waitForChat(Process javaclaw) throws Exception {
        long deadline = System.nanoTime() + STARTUP.toNanos();
        while (System.nanoTime() < deadline) {
            expect(javaclaw.isAlive(), "the launcher stopped with exit code " + exitValue(javaclaw));
            try {
                if (get("/chat").statusCode() == 200) return;
            } catch (IOException notYet) {
                // not listening yet
            }
            Thread.sleep(500);
        }
        throw new AssertionError("/chat did not answer 200 within " + STARTUP.toSeconds() + " seconds");
    }

    static String taskStatus(String name) throws IOException {
        Path tasks = home.resolve(Path.of("workspace", "tasks"));
        if (!Files.isDirectory(tasks)) return "missing";
        try (Stream<Path> files = Files.walk(tasks)) {
            for (Path file : files.filter(f -> f.getFileName().toString().endsWith(name + ".md")).toList()) {
                for (String line : Files.readAllLines(file)) {
                    if (line.startsWith("status:")) return line.substring("status:".length()).trim();
                }
            }
        }
        return "missing";
    }

    /**
     * Opens a Vaadin route the way the browser does: Vaadin renders a view only after the client's init request and
     * its navigation event, and answers an unknown route with "Could not navigate to ...".
     */
    static String vaadinView(String route) throws Exception {
        HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        String init = browser.send(HttpRequest.newBuilder(uri("/ui/?v-r=init&location=")).build(),
                HttpResponse.BodyHandlers.ofString()).body();
        Object key = ((Map<?, ?>) ((Map<?, ?>) ((Map<?, ?>) Json.read(init)).get("appConfig")).get("uidl")).get("Vaadin-Security-Key");
        String navigate = Json.write(Map.of("csrfToken", key, "syncId", 0, "clientId", 0, "rpc", List.of(Map.of(
                "type", "event", "node", 1, "event", "ui-navigate", "data", Map.of("route", route, "query", "",
                        "appShellTitle", "", "historyState", Map.of("idx", 0), "trigger", "")))));
        return browser.send(HttpRequest.newBuilder(uri("/ui/?v-r=uidl&v-uiId=0"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(navigate)).build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }

    // ---- the web chat ----

    record Chat(String text, boolean askedForApproval, String toolOutput) {
    }

    /** Sends one message over the web chat's WebSocket and waits until the answer is done, allowing tool calls. */
    static Chat chat(String message, boolean allow) throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        WebSocket socket = HTTP.newWebSocketBuilder().header("Origin", "http://127.0.0.1:" + port)
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws/chat"), new WebSocket.Listener() {
                    final StringBuilder partial = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        partial.append(data);
                        if (last) {
                            frames.add(partial.toString());
                            partial.setLength(0);
                        }
                        webSocket.request(1);
                        return null;
                    }
                }).get(10, TimeUnit.SECONDS);
        try {
            String sessionId = null;
            while (sessionId == null) {
                String frame = next(frames);
                int start = frame.indexOf("data-session-id=\"");
                if (start >= 0) {
                    start += "data-session-id=\"".length();
                    sessionId = frame.substring(start, frame.indexOf('"', start));
                }
            }
            socket.sendText(Json.write(Map.of("type", "userMessage", "sessionId", sessionId, "message", message)), true);
            StringBuilder text = new StringBuilder();
            StringBuilder toolOutput = new StringBuilder();
            boolean askedForApproval = false;
            int decided = 0;
            while (true) {
                String frame = next(frames);
                if (!frame.startsWith("{")) continue;
                Map<?, ?> json = (Map<?, ?>) Json.read(frame);
                Object data = json.get("data");
                switch (String.valueOf(json.get("type"))) {
                    case "chunk" -> text.append(data instanceof String s ? s : "");
                    case "toolResult" -> toolOutput.append(((Map<?, ?>) data).get("output"));
                    case "approval" -> {
                        askedForApproval = true;
                        expect(allow, "approval asked for: " + frame);
                        for (Object call : (List<?>) data) {
                            Map<?, ?> waiting = (Map<?, ?>) call;
                            if (Boolean.TRUE.equals(waiting.get("awaiting"))) {
                                socket.sendText(Json.write(Map.of("type", "toolDecision", "sessionId", sessionId,
                                        "key", waiting.get("id"), "decision", "allow")), true);
                                decided++;
                            }
                        }
                    }
                    case "error" -> throw new AssertionError("error frame: " + data);
                    case "done" -> {
                        if (decided > 0) {
                            decided = 0; // the done of the turn that stopped for approval
                        } else {
                            return new Chat(text.toString(), askedForApproval, toolOutput.toString());
                        }
                    }
                    default -> {
                    }
                }
            }
        } finally {
            socket.abort();
        }
    }

    static String next(BlockingQueue<String> frames) throws InterruptedException {
        String frame = frames.poll(90, TimeUnit.SECONDS);
        if (frame == null) throw new AssertionError("no answer from the web chat within 90 seconds");
        return frame;
    }

    // ---- the fake model ----

    static void fakeModel(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestMethod().equals("POST")) {
            respond(exchange, 200, "application/json", "{\"object\":\"list\",\"data\":[{\"id\":\"fake-model\",\"object\":\"model\"}]}");
            return;
        }
        Map<?, ?> request = (Map<?, ?>) Json.read(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        List<?> messages = (List<?>) request.get("messages");
        Map<String, Object> reply = reply((Map<?, ?>) messages.getLast());
        String finish = reply.containsKey("tool_calls") ? "tool_calls" : "stop";
        Map<String, Object> usage = Map.of("prompt_tokens", 1, "completion_tokens", 1, "total_tokens", 2);
        if (Boolean.TRUE.equals(request.get("stream"))) {
            Map<String, Object> delta = new LinkedHashMap<>(reply);
            delta.put("role", "assistant");
            if (delta.get("tool_calls") instanceof List<?> calls) {
                List<Object> indexed = new ArrayList<>();
                for (int i = 0; i < calls.size(); i++) {
                    Map<String, Object> call = new LinkedHashMap<>((Map<String, Object>) calls.get(i));
                    call.put("index", i);
                    indexed.add(call);
                }
                delta.put("tool_calls", indexed);
            }
            StringBuilder body = new StringBuilder();
            for (Map<String, Object> choice : List.of(choice("delta", delta, null), choice("delta", Map.of(), finish))) {
                body.append("data: ").append(Json.write(completion("chat.completion.chunk", List.of(choice), null))).append("\n\n");
            }
            body.append("data: ").append(Json.write(completion("chat.completion.chunk", List.of(), usage))).append("\n\n");
            body.append("data: [DONE]\n\n");
            respond(exchange, 200, "text/event-stream", body.toString());
        } else {
            Map<String, Object> message = new LinkedHashMap<>(reply);
            message.put("role", "assistant");
            respond(exchange, 200, "application/json",
                    Json.write(completion("chat.completion", List.of(choice("message", message, finish)), usage)));
        }
    }

    static Map<String, Object> reply(Map<?, ?> last) {
        String text = textOf(last.get("content")).strip();
        if ("tool".equals(last.get("role"))) return Map.of("content", "Tool result: " + text);
        if (text.contains("report the new status")) {
            return Map.of("content", "{\"newStatus\": \"completed\", \"feedback\": \"Smoke task done\"}");
        }
        if (text.startsWith("tool:")) {
            String[] nameAndArguments = text.substring("tool:".length()).split(" ", 2);
            return Map.of("tool_calls", List.of(Map.of("id", "call_" + UUID.randomUUID().toString().substring(0, 12),
                    "type", "function", "function", Map.of("name", nameAndArguments[0],
                            "arguments", nameAndArguments.length > 1 ? nameAndArguments[1] : "{}"))));
        }
        return Map.of("content", "Echo: " + text);
    }

    static String textOf(Object content) {
        if (content instanceof List<?> parts) {
            StringBuilder text = new StringBuilder();
            for (Object part : parts) {
                if (part instanceof Map<?, ?> map && map.get("text") instanceof String s) text.append(s).append(' ');
            }
            return text.toString();
        }
        return content instanceof String s ? s : "";
    }

    static Map<String, Object> choice(String key, Object value, String finish) {
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put(key, value);
        choice.put("finish_reason", finish);
        return choice;
    }

    static Map<String, Object> completion(String object, List<?> choices, Map<String, Object> usage) {
        Map<String, Object> completion = new LinkedHashMap<>();
        completion.put("id", "smoke");
        completion.put("object", object);
        completion.put("created", System.currentTimeMillis() / 1000);
        completion.put("model", "fake-model");
        completion.put("choices", choices);
        if (usage != null) completion.put("usage", usage);
        return completion;
    }

    // ---- helpers ----

    interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    static HttpServer serve(Handler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                handler.handle(exchange);
            } catch (RuntimeException e) {
                respond(exchange, 500, "text/plain", String.valueOf(e));
            }
        });
        server.start();
        return server;
    }

    static void respond(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    static HttpResponse<String> get(String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(30)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    static String logText() {
        try {
            return Files.readString(log, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "(no log: " + e.getMessage() + ")";
        }
    }

    static String exitValue(Process process) {
        return process.isAlive() ? "-" : String.valueOf(process.exitValue());
    }

    static void deleteQuietly(Path path) {
        try (Stream<Path> files = Files.walk(path)) {
            files.sorted(Comparator.reverseOrder()).forEach(file -> file.toFile().delete());
        } catch (IOException ignored) {
            // a temporary directory
        }
    }

    /** Just enough JSON for the web chat's frames and the OpenAI chat completions API. */
    static final class Json {
        private final String text;
        private int at;

        private Json(String text) {
            this.text = text;
        }

        static Object read(String text) {
            Json json = new Json(text);
            Object value = json.value();
            json.space();
            if (json.at != text.length()) throw new IllegalArgumentException("Unexpected JSON at " + json.at);
            return value;
        }

        static String write(Object value) {
            StringBuilder out = new StringBuilder();
            write(value, out);
            return out.toString();
        }

        private static void write(Object value, StringBuilder out) {
            switch (value) {
                case null -> out.append("null");
                case String s -> {
                    out.append('"');
                    for (char c : s.toCharArray()) {
                        switch (c) {
                            case '"' -> out.append("\\\"");
                            case '\\' -> out.append("\\\\");
                            case '\n' -> out.append("\\n");
                            case '\r' -> out.append("\\r");
                            case '\t' -> out.append("\\t");
                            default -> {
                                if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                                else out.append(c);
                            }
                        }
                    }
                    out.append('"');
                }
                case Map<?, ?> map -> {
                    out.append('{');
                    boolean first = true;
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (!first) out.append(',');
                        first = false;
                        write(String.valueOf(entry.getKey()), out);
                        out.append(':');
                        write(entry.getValue(), out);
                    }
                    out.append('}');
                }
                case List<?> list -> {
                    out.append('[');
                    for (int i = 0; i < list.size(); i++) {
                        if (i > 0) out.append(',');
                        write(list.get(i), out);
                    }
                    out.append(']');
                }
                default -> out.append(value); // numbers and booleans
            }
        }

        private Object value() {
            space();
            char c = text.charAt(at);
            switch (c) {
                case '{' -> {
                    at++;
                    Map<String, Object> map = new LinkedHashMap<>();
                    space();
                    if (text.charAt(at) == '}') {
                        at++;
                        return map;
                    }
                    while (true) {
                        space();
                        String key = string();
                        space();
                        expectChar(':');
                        map.put(key, value());
                        space();
                        if (text.charAt(at++) == '}') return map;
                    }
                }
                case '[' -> {
                    at++;
                    List<Object> list = new ArrayList<>();
                    space();
                    if (text.charAt(at) == ']') {
                        at++;
                        return list;
                    }
                    while (true) {
                        list.add(value());
                        space();
                        if (text.charAt(at++) == ']') return list;
                    }
                }
                case '"' -> {
                    return string();
                }
                default -> {
                    int start = at;
                    while (at < text.length() && ",}] \n\r\t".indexOf(text.charAt(at)) < 0) at++;
                    String token = text.substring(start, at);
                    return switch (token) {
                        case "true" -> true;
                        case "false" -> false;
                        case "null" -> null;
                        default -> token.matches("-?\\d+") ? (Object) Long.parseLong(token) : (Object) Double.parseDouble(token);
                    };
                }
            }
        }

        private String string() {
            expectChar('"');
            StringBuilder out = new StringBuilder();
            while (true) {
                char c = text.charAt(at++);
                if (c == '"') return out.toString();
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                char escaped = text.charAt(at++);
                switch (escaped) {
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'u' -> {
                        out.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
                        at += 4;
                    }
                    default -> out.append(escaped);
                }
            }
        }

        private void expectChar(char c) {
            if (text.charAt(at++) != c) throw new IllegalArgumentException("Expected '" + c + "' at " + (at - 1));
        }

        private void space() {
            while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
        }
    }
}
