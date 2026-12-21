package ai.javaclaw;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

import java.lang.reflect.Method;
import java.util.stream.Stream;

/**
 * What the native image needs from libraries that ship no reachability metadata for it.
 */
class NativeRuntimeHints implements RuntimeHintsRegistrar {

    /** Where the agent's tools live: JavaClaw's own and plugins', and agent-utils'. */
    private static final String[] TOOL_PACKAGES = {"ai.javaclaw", "org.springaicommunity.agent"};

    private final BindingReflectionHintsRegistrar bindingHints = new BindingReflectionHintsRegistrar();

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        registerTools(hints, classLoader);
        // JobRunr's migration scripts, which JobRunrStorageConfiguration lists: JobRunr's own hint includes only
        // the directories one level below org/jobrunr/storage/sql. Part of that workaround
        hints.resources().registerPattern("org/jobrunr/storage/sql/*/migrations");
        hints.resources().registerPattern("org/jobrunr/storage/sql/*/migrations/*.sql");
        // Pebble's view resolver creates its view class reflectively, through the default constructor
        hints.reflection().registerType(TypeReference.of("io.pebbletemplates.spring.servlet.PebbleView"),
                MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
        // The web fetch tool reads the answer of its domain-safety check into this record. It is no tool argument
        // or result, so the scan above cannot find it, and it is private to agent-utils, so only its name can be
        // given here: a rename in agent-utils fails this lookup when the image is built, and the native smoke
        // test calls web fetch
        bindingHints.registerReflectionHints(hints.reflection(), ClassUtils.resolveClassName(
                "org.springaicommunity.agent.tools.SmartWebFetchTool$DefaultDomainCanFetchChecker$DomainSafetyResponse",
                classLoader));
        // flexmark's BitFieldSet reads the constants of these enums reflectively (the web fetch tool's Markdown)
        hints.reflection().registerType(TypeReference.of("com.vladsch.flexmark.util.sequence.LineAppendable$Options"));
        hints.reflection().registerType(TypeReference.of("com.vladsch.flexmark.util.sequence.LineInfo$Flags"));
    }

    /**
     * Spring AI registers the {@code @Tool} methods of beans only, and the agent creates most of its tools itself.
     * A tool call needs the methods, and the types of their arguments and results to bind them as JSON.
     */
    private void registerTools(RuntimeHints hints, ClassLoader classLoader) {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition beanDefinition) {
                return true;
            }
        };
        scanner.addIncludeFilter((reader, factory) -> reader.getAnnotationMetadata().hasAnnotatedMethods(Tool.class.getName()));
        Stream.of(TOOL_PACKAGES)
                .flatMap(toolPackage -> scanner.findCandidateComponents(toolPackage).stream())
                .map(BeanDefinition::getBeanClassName)
                .map(className -> ClassUtils.resolveClassName(className, classLoader))
                .forEach(toolClass -> registerTool(hints, toolClass));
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
