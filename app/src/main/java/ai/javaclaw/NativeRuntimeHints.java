package ai.javaclaw;

import ai.javaclaw.onboarding.AgentOnboardingProvider;
import io.pebbletemplates.pebble.extension.core.CoreExtension;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

import java.lang.reflect.Method;
import java.util.stream.Stream;

/**
 * What the native image needs from libraries that ship no reachability metadata for it.
 */
class NativeRuntimeHints implements RuntimeHintsRegistrar {

    /** Where the records read from JSON live: JavaClaw's own and plugins', and agent-utils'. */
    private static final String[] RECORD_PACKAGES = {"ai.javaclaw", "org.springaicommunity.agent"};
    /** Where the agent's tools live: the same, and Spring AI's (tool search creates its own tool). */
    private static final String[] TOOL_PACKAGES = {"ai.javaclaw", "org.springaicommunity.agent", "org.springframework.ai"};

    private final BindingReflectionHintsRegistrar bindingHints = new BindingReflectionHintsRegistrar();

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        registerTools(hints, classLoader);
        registerRecords(hints, classLoader);
        registerTemplateValues(hints);
        // JobRunr's migration scripts, which JobRunrStorageConfiguration lists: JobRunr's own hint includes only
        // the directories one level below org/jobrunr/storage/sql. Part of that workaround
        hints.resources().registerPattern("org/jobrunr/storage/sql/*/migrations");
        hints.resources().registerPattern("org/jobrunr/storage/sql/*/migrations/*.sql");
        // Netty's macOS DNS library (see base/build.gradle): Netty creates its provider reflectively, which then loads
        // the library from the classpath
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
        // Vaadin finds its routes by scanning vaadin.allowed-packages (ai.javaclaw) at run time, through the class
        // files. In the native image that scan stops at the first class file it cannot read, so it finds no route
        // (and logs a warning for every scan); with JavaClaw's class files included it works as in the JVM
        hints.resources().registerPattern("ai/javaclaw/**/*.class");
        // Spring AI's tool search advisor reads its system prompt suffix from the classpath
        hints.resources().registerPattern("DEFAULT_SYSTEM_PROMPT_SUFFIX.md");
        // The JobRunr dashboard's scripts and styles: JobRunr's own hint includes only the files directly in
        // org/jobrunr/dashboard/frontend/build, not those in its static/ folders
        hints.resources().registerPattern("org/jobrunr/dashboard/frontend/build/**");
        // Pebble's view resolver creates its view class reflectively, through the default constructor
        hints.reflection().registerType(TypeReference.of("io.pebbletemplates.spring.servlet.PebbleView"),
                MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
        // Pebble creates the nodes of its unary operators (not, -, +) reflectively
        new CoreExtension().getUnaryOperators().forEach(operator ->
                hints.reflection().registerType(operator.getNodeClass(), MemberCategory.INVOKE_DECLARED_CONSTRUCTORS));
        // flexmark's BitFieldSet reads the constants of these enums reflectively (the web fetch tool's Markdown)
        hints.reflection().registerType(TypeReference.of("com.vladsch.flexmark.util.sequence.LineAppendable$Options"));
        hints.reflection().registerType(TypeReference.of("com.vladsch.flexmark.util.sequence.LineInfo$Flags"));
    }

    /**
     * Spring AI registers the {@code @Tool} methods of beans only, and the agent creates most of its tools itself.
     * A tool call needs the methods, and the types of their arguments and results to bind them as JSON.
     */
    private void registerTools(RuntimeHints hints, ClassLoader classLoader) {
        ClassPathScanningCandidateComponentProvider scanner = anyClassScanner();
        scanner.addIncludeFilter((reader, factory) -> reader.getAnnotationMetadata().hasAnnotatedMethods(Tool.class.getName()));
        Stream.of(TOOL_PACKAGES)
                .flatMap(toolPackage -> scanner.findCandidateComponents(toolPackage).stream())
                .map(BeanDefinition::getBeanClassName)
                .map(className -> ClassUtils.resolveClassName(className, classLoader))
                .forEach(toolClass -> registerTool(hints, toolClass));
    }

    /**
     * JSON is read into records that are no argument of a {@code @Tool} method: in agent-utils the input of its
     * subagent tool (a function tool) and the answers its tools get from the model or the web (the web fetch tool's
     * domain check), in JavaClaw the answers of the services its channels talk to. Registering every record of both
     * covers them without naming them, so a rename cannot leave one out.
     */
    private void registerRecords(RuntimeHints hints, ClassLoader classLoader) {
        ClassPathScanningCandidateComponentProvider scanner = anyClassScanner();
        scanner.addIncludeFilter((reader, factory) -> Record.class.getName().equals(reader.getClassMetadata().getSuperClassName()));
        Stream.of(RECORD_PACKAGES)
                .flatMap(recordPackage -> scanner.findCandidateComponents(recordPackage).stream())
                .map(BeanDefinition::getBeanClassName)
                .map(className -> ClassUtils.resolveClassName(className, classLoader))
                .forEach(record -> bindingHints.registerReflectionHints(hints.reflection(), record));
    }

    /**
     * The Pebble templates read the values they show through getters and accessors, reflectively. Apart from maps,
     * those values are the providers on the onboarding pages and records, which {@link #registerRecords} covers.
     */
    private void registerTemplateValues(RuntimeHints hints) {
        ClassPathScanningCandidateComponentProvider scanner = anyClassScanner();
        scanner.addIncludeFilter(new AssignableTypeFilter(AgentOnboardingProvider.class));
        scanner.findCandidateComponents("ai.javaclaw").stream()
                .map(BeanDefinition::getBeanClassName)
                .forEach(className -> hints.reflection().registerType(TypeReference.of(className), MemberCategory.INVOKE_PUBLIC_METHODS));
    }

    private static ClassPathScanningCandidateComponentProvider anyClassScanner() {
        return new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition beanDefinition) {
                return true;
            }
        };
    }

    private void registerTool(RuntimeHints hints, Class<?> toolClass) {
        hints.reflection().registerType(toolClass, MemberCategory.INVOKE_DECLARED_METHODS, MemberCategory.INVOKE_PUBLIC_METHODS);
        for (Method method : ReflectionUtils.getDeclaredMethods(toolClass)) {
            if (method.isAnnotationPresent(Tool.class)) {
                bindingHints.registerReflectionHints(hints.reflection(), method.getGenericParameterTypes());
                bindingHints.registerReflectionHints(hints.reflection(), method.getGenericReturnType());
            }
        }
    }
}
