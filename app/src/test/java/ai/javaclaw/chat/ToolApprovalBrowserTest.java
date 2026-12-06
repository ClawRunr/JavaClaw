package ai.javaclaw.chat;

import ai.javaclaw.ApprovingAgents;
import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.ConversationKey;
import ai.javaclaw.agent.DefaultAgent;
import ai.javaclaw.agent.SessionChannel;
import ai.javaclaw.agent.SessionKind;
import ai.javaclaw.agent.ToolApprovals;
import ai.javaclaw.agent.ToolGrants;
import ai.javaclaw.agent.ToolThenAnswerModel;
import ai.javaclaw.channels.ChannelRegistry;
import ai.javaclaw.chat.ws.ChatWebSocketHandler;
import ai.javaclaw.chat.ws.WebSocketConfig;
import ai.javaclaw.tools.ToolApprovalSettings;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.impl.driver.Driver;
import io.pebbletemplates.boot.autoconfigure.PebbleAutoConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Tool approval in the web chat page, in headless Chromium, against the real chat WebSocket handler
 * and the real agent with its turn advisors ({@link ApprovingAgents}) on an in-memory session store.
 * Only the model is faked: it asks for the weather tool on new text, then answers with what the tool
 * said.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = ToolApprovalBrowserTest.TestConfig.class,
        properties = "pebble.suffix=.html.peb")
class ToolApprovalBrowserTest {

    static final String ARGUMENTS = "{\"city\":\"Paris\",\"units\":\"metric\"}";

    static Playwright playwright;
    static Browser browser;

    @LocalServerPort
    int port;

    @Autowired
    WeatherTools tools;

    @Autowired
    InMemorySessionRepository sessionRepository;

    @Autowired
    ChatSessions chatSessions;

    @Autowired
    TurnService turns;

    @Autowired
    ToolGrants grants;

    Page page;

    @BeforeAll
    static void startBrowser() throws Exception {
        Driver driver = Driver.ensureDriverInstalled(Map.of(), false);
        ProcessBuilder install = driver.createProcessBuilder();
        install.command().addAll(List.of("install", "chromium"));
        assertThat(install.inheritIO().start().waitFor()).as("playwright install chromium").isZero();
        playwright = Playwright.create(new Playwright.CreateOptions()
                .setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
        browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
    }

    @AfterAll
    static void stopBrowser() {
        if (browser != null) browser.close();
        if (playwright != null) playwright.close();
    }

    @BeforeEach
    void openPage() {
        sessionRepository.findByMetadata(SessionAttributes.AGENT_NAME, "javaclaw").stream()
                .map(Session::id)
                .forEach(sessionRepository::delete);
        tools.runs.set(0);
        grants.active().forEach(grant -> grants.revoke(grant.tool()));
        page = newPage();
    }

    @AfterEach
    void closePage() {
        page.close();
    }

    @Test
    void allowRunsTheToolAndTheAnswerGoesOnInTheSameMessage() {
        open(page);
        ask(page, "Weather in Paris?");

        assertThat(page.textContent(".ar-tool--awaiting .ar-tool__name")).isEqualTo("weather");
        // The full arguments, open, with the question and the two buttons
        assertThat(page.locator(".ar-tool--awaiting .ar-tool__detail").isVisible()).isTrue();
        assertThat(page.textContent(".ar-tool--awaiting .ar-tool__input")).isEqualTo("{\n  \"city\": \"Paris\",\n  \"units\": \"metric\"\n}");
        assertThat(page.locator(".ar-tool__approval button").allTextContents())
                .containsExactly("Allow once", "Always allow", "Deny", "Always deny");
        assertThat(tools.runs).hasValue(0);

        page.click(".ar-tool__decide--allow");
        waitForAnswer(page);

        assertThat(tools.runs).hasValue(1);
        assertThat(page.locator(".ar-tool__approval").count()).isZero();
        assertThat(page.textContent(".ar-tool__decision")).isEqualTo("Allowed");
        assertThat(page.locator(".ar-tool").getAttribute("class")).contains("ar-tool--done");
        assertThat(page.textContent(".ar-tool__output")).isEqualTo("sunny");
        // The answer goes on in the message that holds the call
        assertThat(page.locator("#chat-messages .ar-msg--agent:has(.ar-tools)").count()).isEqualTo(1);
        assertThat(page.textContent("#chat-messages .ar-msg--agent:has(.ar-tools)")).contains("Tool said: \"sunny\"");
    }

    @Test
    void denyDoesNotRunTheToolAndTheModelIsToldSo() {
        open(page);
        ask(page, "Weather in Paris?");

        page.click(".ar-tool__decide--deny");
        waitForAnswer(page);

        assertThat(tools.runs).hasValue(0);
        assertThat(page.textContent(".ar-tool__decision")).isEqualTo("Denied: not run");
        assertThat(page.locator(".ar-tool").getAttribute("class")).contains("ar-tool--denied");
        assertThat(lastAgentText(page)).contains(ToolApprovals.DENY_MESSAGE);
    }

    @Test
    void aReloadShowsTheWaitingCallAgainAndItCanStillBeAllowed() {
        open(page);
        ask(page, "Weather in Paris?");

        page.reload();
        page.waitForSelector(".ar-tool--awaiting .ar-tool__decide--allow");

        assertThat(page.textContent(".ar-tool--awaiting .ar-tool__time")).isEqualTo("waiting for you");
        assertThat(page.textContent(".ar-tool--awaiting .ar-tool__input")).contains("\"units\": \"metric\"");
        page.click(".ar-tool__decide--allow");
        waitForAnswer(page);
        assertThat(tools.runs).hasValue(1);
        assertThat(page.locator("#chat-messages .ar-msg--agent").count()).isEqualTo(1);
        assertThat(page.textContent("#chat-messages .ar-msg--agent")).contains("Tool said: \"sunny\"");
    }

    @Test
    void aSecondTabOnTheSameSessionSeesTheOutcomeAndOneOnAnotherSessionSeesNothing() {
        chatSessions.create(ConversationKey.web(), SessionKind.CHAT, SessionChannel.WEB, "Other");
        chatSessions.create(ConversationKey.web(), SessionKind.CHAT, SessionChannel.WEB, "Main");
        Page sameSession = newPage();
        Page otherSession = newPage();
        try {
            open(page);
            open(sameSession);
            open(otherSession);
            otherSession.click("#chat-list button:has(.ar-side__title:text-is('Other'))");
            otherSession.waitForFunction("() => document.getElementById('chat-title').textContent === 'Other'");

            ask(page, "Weather in Paris?");
            sameSession.waitForSelector(".ar-tool--awaiting .ar-tool__decide--allow");

            page.click(".ar-tool__decide--allow");
            waitForAnswer(page);
            waitForAnswer(sameSession);

            assertThat(sameSession.textContent(".ar-tool__decision")).isEqualTo("Allowed");
            assertThat(sameSession.locator(".ar-tool__approval").count()).isZero();
            assertThat(tools.runs).hasValue(1);
            await("no stray frame").pollInSameThread()
                    .during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> {
                        assertThat(otherSession.locator(".ar-tool").count()).isZero();
                        assertThat(otherSession.textContent("#chat-messages")).doesNotContain("Tool said");
                    });
        } finally {
            sameSession.close();
            otherSession.close();
        }
    }

    @Test
    void aNewMessageWhileWaitingMarksTheCallAsNotRun() {
        open(page);
        ask(page, "Weather in Paris?");

        page.fill("#message-input", "Never mind");
        page.click("#send-btn");
        page.waitForFunction("() => [...document.querySelectorAll('.ar-tool__decision')]"
                + ".some(note => note.textContent === 'Not run: you sent a new message')");

        assertThat(tools.runs).hasValue(0);
        assertThat(page.textContent(".ar-tool__time")).isEqualTo("not run");
        // The new message asked for the tool again: that call waits, in a message of its own
        page.waitForSelector(".ar-tool--awaiting .ar-tool__decide--allow");
        assertThat(page.locator("#chat-messages .ar-msg--agent:has(.ar-tools)").count()).isEqualTo(2);
    }

    @Test
    void alwaysAllowRunsThisCallAndTheNextOneWithoutAsking() {
        open(page);
        ask(page, "Weather in Paris?");

        page.click(".ar-tool__decide--allow-always");
        waitForAnswer(page);

        assertThat(page.textContent(".ar-tool__decision")).isEqualTo("Allowed. weather will always run without asking.");
        assertThat(tools.runs).hasValue(1);

        say(page, "And again?");
        assertThat(tools.runs).hasValue(2);
        assertThat(page.locator(".ar-tool__approval").count()).isZero();
        assertThat(page.locator(".ar-tool").last().getAttribute("class")).contains("ar-tool--done");
    }

    @Test
    void alwaysDenyRefusesThisCallAndTheNextOneWithoutAsking() {
        open(page);
        ask(page, "Weather in Paris?");

        page.click(".ar-tool__decide--deny-always");
        waitForAnswer(page);

        assertThat(page.textContent(".ar-tool__decision")).isEqualTo("Denied. weather will never run.");
        say(page, "And again?");
        assertThat(tools.runs).hasValue(0);
        assertThat(page.locator(".ar-tool__approval").count()).isZero();
        assertThat(page.locator(".ar-tool__output").last().textContent()).isEqualTo(ToolApprovals.BLOCKED_BY_POLICY_MESSAGE);
    }

    /** Sends a message whose tool call runs or is refused without asking, and waits for the answer. */
    private static void say(Page tab, String message) {
        int answers = tab.locator("#chat-messages .ar-msg--agent:has(.ar-tools)").count();
        tab.fill("#message-input", message);
        tab.click("#send-btn");
        tab.waitForFunction("n => document.querySelectorAll('#chat-messages .ar-msg--agent:has(.ar-tools)').length > n"
                + " && document.getElementById('typing-indicator').children.length === 0"
                + " && [...document.querySelectorAll('#chat-messages .ar-msg--agent .ar-md')].pop().textContent.includes('Tool said')", answers);
    }

    private Page newPage() {
        Page newPage = browser.newPage(new Browser.NewPageOptions().setLocale("en-US"));
        newPage.onPageError(error -> System.out.println("[browser] page error: " + error));
        newPage.onConsoleMessage(message -> System.out.println("[browser] " + message.type() + ": " + message.text()));
        newPage.route(url -> !url.startsWith("http://localhost:" + port + "/"), Route::abort);
        return newPage;
    }

    private void open(Page tab) {
        tab.navigate("http://localhost:" + port + "/chat");
        tab.waitForSelector("#chat-title");
        tab.waitForSelector("#message-input:not([disabled])");
    }

    /** Sends a question and waits until its tool call waits for a decision. */
    private void ask(Page tab, String message) {
        tab.fill("#message-input", message);
        tab.click("#send-btn");
        tab.waitForSelector(".ar-tool--awaiting .ar-tool__decide--allow");
        tab.waitForFunction("() => document.getElementById('typing-indicator').children.length === 0");
        String sessionId = (String) tab.evaluate("() => document.getElementById('chat-messages').getAttribute('data-session-id')");
        assertThat(turns.status(sessionId).isParked()).isTrue();
    }

    /** The answer is complete once the model's answer is rendered and the typing indicator is gone. */
    private static void waitForAnswer(Page tab) {
        tab.waitForFunction("""
                () => [...document.querySelectorAll('#chat-messages .ar-msg--agent .ar-md')]
                        .some(md => !md.hasAttribute('data-md') && md.textContent.includes('Tool said'))
                    && document.getElementById('typing-indicator').children.length === 0""");
    }

    private static String lastAgentText(Page tab) {
        return (String) tab.evaluate(
                "() => [...document.querySelectorAll('#chat-messages .ar-msg--agent .ar-md')].pop().textContent");
    }

    static class WeatherTools {
        final AtomicInteger runs = new AtomicInteger();

        @Tool(description = "Current weather for a city")
        String weather(String city, String units) {
            runs.incrementAndGet();
            return "sunny";
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({TomcatServletWebServerAutoConfiguration.class,
            DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class, PebbleAutoConfiguration.class})
    @Import({WebSocketConfig.class, ChatWebSocketHandler.class, ChatChannel.class, ChatController.class,
            InMemoryChatSessions.class})
    static class TestConfig {

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        ChannelRegistry channelRegistry() {
            return new ChannelRegistry();
        }

        @Bean
        WeatherTools weatherTools() {
            return new WeatherTools();
        }

        @Bean
        DefaultAgent agent(SessionService sessionService, ChatSessions chatSessions, ToolGrants grants, WeatherTools tools) {
            return ApprovingAgents.agent(new ToolThenAnswerModel("weather", ARGUMENTS), sessionService, chatSessions,
                    ToolApprovalSettings.askForEveryTool(), grants, tools);
        }
    }
}
