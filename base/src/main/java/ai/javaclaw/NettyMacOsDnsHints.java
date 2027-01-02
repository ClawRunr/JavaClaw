package ai.javaclaw;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;

import java.util.stream.Stream;

/**
 * What the native image needs for Netty's macOS DNS library (see {@code base/build.gradle}).
 */
class NettyMacOsDnsHints implements RuntimeHintsRegistrar {

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        // Netty creates the library's provider reflectively, which then loads the library from the classpath
        hints.reflection().registerType(TypeReference.of("io.netty.resolver.dns.macos.MacOSDnsServerAddressStreamProvider"),
                MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
        hints.resources().registerPattern("META-INF/native/libnetty_resolver_dns_native_macos_*.jnilib");
        // The library's JNI_OnLoad finds these classes and binds their native methods; Netty ships no JNI metadata for
        // the first two, and the others' only applies once Netty's Unix transport is in use
        Stream.of("io.netty.resolver.dns.macos.MacOSDnsServerAddressStreamProvider",
                        "io.netty.resolver.dns.macos.DnsResolver",
                        "io.netty.channel.unix.ErrorsStaticallyReferencedJniMethods",
                        "io.netty.channel.unix.Socket",
                        "io.netty.channel.unix.DatagramSocketAddress",
                        "io.netty.channel.unix.DomainDatagramSocketAddress",
                        "io.netty.channel.ChannelException")
                .forEach(type -> hints.jni().registerType(TypeReference.of(type), MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                        MemberCategory.INVOKE_DECLARED_METHODS, MemberCategory.ACCESS_DECLARED_FIELDS));
    }
}
