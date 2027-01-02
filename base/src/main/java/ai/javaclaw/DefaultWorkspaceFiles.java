package ai.javaclaw;

import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Creates the workspace on the first start, with the default files ({@code AGENT.md}, {@code INFO.md} and the
 * skills). A workspace that exists is left alone, so a file the user deletes does not come back. The build packages
 * the files from the repository's {@code workspace/}.
 */
@Component
@ImportRuntimeHints(DefaultWorkspaceFiles.Hints.class)
class DefaultWorkspaceFiles {

    DefaultWorkspaceFiles(@Value("${agent.workspace}") Resource workspace) throws IOException {
        Path directory = workspace.getFilePath();
        if (Files.exists(directory)) {
            return;
        }
        PathMatchingResourcePatternResolver resources = new PathMatchingResourcePatternResolver();
        String root = resources.getResource("classpath:workspace/").getURL().toString();
        for (Resource source : resources.getResources("classpath:workspace/**")) {
            if (!source.isReadable()) {
                continue; // a directory
            }
            String name = StringUtils.uriDecode(source.getURL().toString().substring(root.length()), StandardCharsets.UTF_8);
            Path target = directory.resolve(name);
            Files.createDirectories(target.getParent());
            try (InputStream content = source.getInputStream()) {
                Files.copy(content, target);
            }
        }
    }

    static class Hints implements RuntimeHintsRegistrar {

        @Override
        public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
            hints.resources().registerPattern("workspace/**");
        }
    }
}
