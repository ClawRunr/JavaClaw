package ai.javaclaw.tasks;

import org.jobrunr.jobs.mappers.JobMapper;
import org.jobrunr.spring.autoconfigure.JobRunrProperties;
import org.jobrunr.storage.StorageProvider;
import org.jobrunr.storage.StorageProviderUtils.DatabaseOptions;
import org.jobrunr.storage.sql.SqlStorageProvider;
import org.jobrunr.storage.sql.common.DatabaseCreator;
import org.jobrunr.storage.sql.common.SqlStorageProviderFactory;
import org.jobrunr.storage.sql.common.migrations.SqlMigration;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * JobRunr's SQL storage, as its Spring Boot starter creates it, except that JobRunr's migration scripts are
 * found with Spring's resource resolver. JobRunr finds them through a file system it opens at
 * {@code resource:/resources}, a URI the GraalVM 25 native image rejects; Spring lists the same scripts in the
 * JVM and in the native image.
 * <p>
 * A workaround until JobRunr can list its migration scripts in a native image (JobRunr 8.6.1, still so in 8.8.2):
 * then remove this class and the migration hints in {@code NativeRuntimeHints}, and let JobRunr's starter create
 * the storage again.
 */
@Configuration
class JobRunrStorageConfiguration {

    @Bean(destroyMethod = "close")
    @DependsOnDatabaseInitialization
    StorageProvider storageProvider(DataSource dataSource, JobMapper jobMapper, JobRunrProperties properties) {
        String tablePrefix = properties.getDatabase().getTablePrefix();
        StorageProvider storageProvider = SqlStorageProviderFactory.using(dataSource, tablePrefix, DatabaseOptions.NO_VALIDATE);
        // What JobRunr does for DatabaseOptions.CREATE and SKIP_CREATE
        DatabaseCreator databaseCreator = new SpringResourceDatabaseCreator(dataSource, tablePrefix,
                ((SqlStorageProvider) storageProvider).getClass());
        if (properties.getDatabase().isSkipCreate()) {
            databaseCreator.validateTables();
        } else {
            databaseCreator.runMigrations();
        }
        storageProvider.setJobMapper(jobMapper);
        return storageProvider;
    }

    /** Runs JobRunr's migrations, found where JobRunr looks for them: its common ones and its database's own. */
    static class SpringResourceDatabaseCreator extends DatabaseCreator {

        private final Class<? extends SqlStorageProvider> storageProviderClass;

        SpringResourceDatabaseCreator(DataSource dataSource, String tablePrefix,
                                      Class<? extends SqlStorageProvider> storageProviderClass) {
            super(dataSource, tablePrefix, storageProviderClass);
            this.storageProviderClass = storageProviderClass;
        }

        @Override
        protected Stream<SqlMigration> getMigrations() {
            // A database's own migration replaces the common one with the same file name, as in JobRunr
            Map<String, SqlMigration> migrations = new LinkedHashMap<>();
            for (Class<?> owner : new Class<?>[]{DatabaseCreator.class, storageProviderClass}) {
                for (SqlMigration migration : migrationsNextTo(owner)) {
                    migrations.put(migration.getFileName(), migration);
                }
            }
            return migrations.values().stream();
        }

        private static SqlMigration[] migrationsNextTo(Class<?> owner) {
            String pattern = "classpath*:" + owner.getPackageName().replace('.', '/') + "/migrations/*.sql";
            try {
                return Arrays.stream(new PathMatchingResourcePatternResolver().getResources(pattern))
                        .map(ResourceSqlMigration::new)
                        .toArray(SqlMigration[]::new);
            } catch (IOException e) {
                throw new UncheckedIOException("Could not list JobRunr's migrations in " + pattern, e);
            }
        }
    }

    private record ResourceSqlMigration(Resource resource) implements SqlMigration {

        @Override
        public String getFileName() {
            return resource.getFilename();
        }

        @Override
        public String getMigrationSql() throws IOException {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        }
    }
}
