package ai.javaclaw.providers.ollama;

import ai.javaclaw.llm.LlmProviderProperties.ProviderConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.decision.DecisionModel;
import org.springframework.ai.decision.DecisionResponse;
import org.springframework.ai.decision.question.YesNoQuestion;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OllamaDecisionModelFactoryTest {

    private static final String ANSWER = """
            {
              "model": "d1-omni:600m",
              "answers": {
                "urgent": {
                  "type": "noul",
                  "noul": 0.9
                }
              },
              "usage": {
                "input_tokens": 1,
                "output_tokens": 0
              }
            }
            """;

    private final OllamaDecisionModelFactory factory = new OllamaDecisionModelFactory();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath() + " "
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = ANSWER.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void supportsOnlyOllama() {
        assertThat(factory.supports("ollama")).isTrue();
        assertThat(factory.supports("openai")).isFalse();
    }

    @Test
    void asksTheConfiguredServerWithTheDefaultModel() {
        DecisionResponse response = ask(factory.create(config(url(), null)));

        assertThat(response.getYesNo("urgent").getProbability()).isEqualTo(0.9);
        assertThat(requests).singleElement().asString()
                .startsWith("POST /v1/systemone ")
                .contains("\"model\":\"d1-omni:600m\"");
    }

    @Test
    void namesTheConfiguredModel() {
        ask(factory.create(config(url(), "d1-omni:2b")));

        assertThat(requests).singleElement().asString().contains("\"model\":\"d1-omni:2b\"");
    }

    @Test
    void buildsWithoutContactingTheServer() {
        factory.create(config(url(), null));

        assertThat(requests).isEmpty();
    }

    @Test
    void doesNotRetryAFailedCall() {
        status = 500;
        DecisionModel model = factory.create(config(url(), null));

        assertThatThrownBy(() -> ask(model)).isInstanceOf(RuntimeException.class);
        assertThat(requests).hasSize(1);
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static DecisionResponse ask(DecisionModel model) {
        return model.call("The server is down.", Map.of("urgent", YesNoQuestion.of("Is this urgent?")));
    }

    private static ProviderConfig config(String baseUrl, String model) {
        return new ProviderConfig("ollama", baseUrl, null, model);
    }
}
