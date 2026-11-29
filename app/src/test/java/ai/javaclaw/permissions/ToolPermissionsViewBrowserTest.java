package ai.javaclaw.permissions;

import ai.javaclaw.ApprovingAgents;
import ai.javaclaw.agent.ToolGrants;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.impl.driver.Driver;
import com.microsoft.playwright.options.WaitForSelectorState;
import com.vaadin.flow.spring.SpringBootAutoConfiguration;
import com.vaadin.flow.spring.VaadinScopesConfig;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Vaadin tool permissions page at {@code /ui/settings/tool-permissions}, in headless Chromium,
 * on Vaadin's own servlet and an in-memory grants store: what it lists, the confirmation before a
 * Revoke, and the empty state.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = ToolPermissionsViewBrowserTest.TestConfig.class,
        properties = {"vaadin.url-mapping=/ui/*", "vaadin.allowed-packages=ai.javaclaw.permissions.ui"})
class ToolPermissionsViewBrowserTest {

    static final String EMPTY = "No tool permissions yet. Choose \"Always allow\" or \"Always deny\" when the chat asks about a tool.";

    static Playwright playwright;
    static Browser browser;

    @LocalServerPort
    int port;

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
    void openBrowser() {
        grants.active().forEach(grant -> grants.revoke(grant.id()));
        page = browser.newPage(new Browser.NewPageOptions().setLocale("en-US"));
        page.onPageError(error -> System.out.println("[browser] page error: " + error));
        page.route(url -> !url.startsWith("http://localhost:" + port + "/"), Route::abort);
    }

    @AfterEach
    void closeBrowser() {
        page.close();
    }

    @Test
    void listsTheActiveGrants() {
        ToolGrants.Grant old = grants.grant("Edit", ToolGrants.Effect.ALLOW);
        grants.revoke(old.id());
        grants.grant("WebFetch", ToolGrants.Effect.ALLOW);
        ToolGrants.Grant write = grants.grant("Write", ToolGrants.Effect.DENY);
        grants.used(write.id());
        grants.used(write.id());

        open();

        assertThat(rows()).containsExactly(
                List.of("WebFetch", "Always allow", "Never", "0"),
                List.of("Write", "Always deny", "used", "2"));
        assertThat(page.locator("#tool-grants-empty").isVisible()).isFalse();
    }

    @Test
    void revokeAsksForConfirmationAndThenRemovesTheRow() {
        grants.grant("WebFetch", ToolGrants.Effect.ALLOW);
        grants.grant("Write", ToolGrants.Effect.DENY);
        open();

        revoke("WebFetch");
        // The dialog's host has no size of its own; its overlay shows the content
        Locator dialog = page.locator("vaadin-confirm-dialog[opened]");
        dialog.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED));
        page.locator("vaadin-confirm-dialog[opened] vaadin-button[slot='cancel-button']").waitFor();
        assertThat(page.locator("vaadin-confirm-dialog[opened] h3[slot='header']").textContent()).isEqualTo("Revoke this permission?");
        page.locator("vaadin-confirm-dialog[opened] vaadin-button[slot='cancel-button']").click();
        // Closing removes the dialog; until then Vaadin keeps the rest of the page inert
        page.waitForFunction("() => !document.querySelector('vaadin-confirm-dialog')", null,
                new Page.WaitForFunctionOptions().setTimeout(5000));
        assertThat(grants.active()).extracting(ToolGrants.Grant::tool).containsExactly("WebFetch", "Write");

        revoke("WebFetch");
        page.locator("vaadin-confirm-dialog[opened] vaadin-button[slot='confirm-button']").click();
        page.waitForFunction("() => document.getElementById('tool-grants').size === 1");

        assertThat(rows()).extracting(List::getFirst).containsExactly("Write");
        assertThat(grants.active()).extracting(ToolGrants.Grant::tool).containsExactly("Write");
    }

    @Test
    void showsTheEmptyStateWhenThereAreNoGrants() {
        open();

        page.locator("#tool-grants-empty").waitFor();
        assertThat(page.locator("#tool-grants-empty").textContent()).isEqualTo(EMPTY);
        assertThat(page.locator("#tool-grants").isVisible()).isFalse();
    }

    @Test
    void revokingTheLastGrantShowsTheEmptyState() {
        grants.grant("WebFetch", ToolGrants.Effect.ALLOW);
        open();

        revoke("WebFetch");
        page.locator("vaadin-confirm-dialog[opened] vaadin-button[slot='confirm-button']").click();

        page.locator("#tool-grants-empty").waitFor();
        assertThat(grants.active()).isEmpty();
    }

    private void open() {
        page.navigate("http://localhost:" + port + "/ui/settings/tool-permissions");
        page.locator("h1:text('Tool permissions')").waitFor();
    }

    /**
     * The grid's rows as their visible cells: tool, permission, last used, times used. "Last used"
     * reads {@code Never} or {@code used}, as its time depends on the clock. The grid keeps a pool
     * of row elements and hides the ones it does not need, so only shown rows count.
     */
    @SuppressWarnings("unchecked")
    private List<List<String>> rows() {
        if (!page.locator("#tool-grants").isVisible()) {
            return List.of();
        }
        page.waitForFunction("() => document.getElementById('tool-grants').querySelector('vaadin-button.revoke-grant')");
        return (List<List<String>>) page.evaluate(SHOWN_ROWS + """
                .map(cells => cells.map(cell => cell.textContent.trim()))
                .map(texts => [texts[0], texts[1], texts[3] === 'Never' ? 'Never' : 'used', texts[4]])""");
    }

    /** Clicks the Revoke button of the shown row of the tool. */
    private void revoke(String tool) {
        rows();
        page.evaluate("tool => " + SHOWN_ROWS + """
                .find(cells => cells[0].textContent.trim() === tool)[5].querySelector('vaadin-button').click()""", tool);
    }

    /** The cell contents of each row the grid shows, in order, as a script expression. */
    private static final String SHOWN_ROWS = """
            [...document.getElementById('tool-grants').shadowRoot.querySelectorAll('#items tr')]
                .filter(tr => !tr.hidden)
                .map(tr => [...tr.querySelectorAll('td slot')].map(slot => slot.assignedElements()[0]))""";

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({TomcatServletWebServerAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class, SpringBootAutoConfiguration.class, VaadinScopesConfig.class})
    // Vaadin looks for routes in the auto-configuration packages
    @AutoConfigurationPackage(basePackages = "ai.javaclaw.permissions.ui")
    static class TestConfig {

        @Bean
        ToolGrants toolGrants() {
            return ApprovingAgents.grants();
        }
    }
}
