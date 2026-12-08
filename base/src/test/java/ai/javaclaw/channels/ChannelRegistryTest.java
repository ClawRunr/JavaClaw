package ai.javaclaw.channels;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChannelRegistryTest {

    @Test
    void removingTheDefaultChannelFallsBackToTheNextRegisteredOne() {
        ChannelRegistry registry = new ChannelRegistry();
        Channel first = new TestChannel("first");
        Channel second = new TestChannel("second");
        registry.registerChannel(first);
        registry.registerChannel(second);

        registry.unregisterChannel(first);

        assertThat(registry.getLatestChannel()).isSameAs(second);
    }

    @Test
    void removingTheOnlyChannelLeavesNoDefault() {
        ChannelRegistry registry = new ChannelRegistry();
        Channel only = new TestChannel("only");
        registry.registerChannel(only);

        registry.unregisterChannel(only);

        assertThat(registry.getLatestChannel()).isNull();
    }

    @Test
    void removingAnotherChannelKeepsTheDefault() {
        ChannelRegistry registry = new ChannelRegistry();
        Channel first = new TestChannel("first");
        Channel second = new TestChannel("second");
        registry.registerChannel(first);
        registry.registerChannel(second);

        registry.unregisterChannel(second);

        assertThat(registry.getLatestChannel()).isSameAs(first);
    }

    private record TestChannel(String name) implements Channel {

        @Override
        public String getName() {
            return name;
        }

        @Override
        public void sendMessage(String message) {
        }
    }
}
