package ai.javaclaw.channels.whatsapp;

import ai.javaclaw.utils.NamedThreadFactory;
import jakarta.annotation.PreDestroy;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.ExecutorService;

import static java.util.concurrent.Executors.newSingleThreadExecutor;

/** Receives the messages that {@code wacli sync} posts to us and hands them to {@link WhatsApp}. */
@RestController
public class WhatsAppWebhookController {

    static final String PATH = "/api/whatsapp/webhook";

    private final WhatsApp whatsApp;
    private final WhatsAppChannel channel;
    private final ExecutorService worker;

    public WhatsAppWebhookController(WhatsApp whatsApp, WhatsAppChannel channel) {
        this.whatsApp = whatsApp;
        this.channel = channel;
        this.worker = newSingleThreadExecutor(new NamedThreadFactory("javaclaw-whatsapp", true));
    }

    @PreDestroy
    public void shutdown() {
        worker.shutdown();
    }

    /**
     * Answers wacli straight away and handles the message in the background, as a reply takes seconds.
     * Not found while the channel is idle, as when the controller did not exist without the setting.
     */
    @PostMapping(PATH)
    public ResponseEntity<Void> webhook(@RequestBody(required = false) WacliWebhookPayload payload) {
        if (!channel.isConfigured()) {
            return ResponseEntity.notFound().build();
        }
        worker.execute(() -> whatsApp.onIncomingMessage(payload));
        return ResponseEntity.ok().build();
    }
}
