package ai.javaclaw.tasks;

import ai.javaclaw.tasks.JobRunrStorageConfiguration.SpringResourceDatabaseCreator;
import org.jobrunr.jobs.mappers.JobMapper;
import org.jobrunr.spring.autoconfigure.JobRunrProperties;
import org.jobrunr.storage.StorageProvider;
import org.jobrunr.storage.StorageProviderUtils.DatabaseOptions;
import org.jobrunr.storage.sql.common.DatabaseCreator;
import org.jobrunr.storage.sql.common.migrations.SqlMigration;
import org.jobrunr.storage.sql.h2.H2StorageProvider;
import org.jobrunr.utils.mapper.jackson3.Jackson3JsonMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * JavaClaw finds JobRunr's migrations with Spring's resource resolver, because JobRunr's own way fails in the
 * native image. In the JVM both work, so they must find the same scripts.
 */
class JobRunrStorageConfigurationTest {

    private final DataSource dataSource = inMemoryDatabase();

    @Test
    void findsTheSameMigrationsAsJobRunr() throws IOException {
        Map<String, String> jobRunrs = sqlByFileName(new JobRunrsOwnDatabaseCreator(dataSource).migrations());
        Map<String, String> ours = sqlByFileName(
                new SpringResourceDatabaseCreator(dataSource, null, H2StorageProvider.class).getMigrations());

        assertThat(jobRunrs).isNotEmpty();
        assertThat(ours).isEqualTo(jobRunrs);
    }

    @Test
    void createsTheTablesJobRunrChecksFor() {
        new SpringResourceDatabaseCreator(dataSource, null, H2StorageProvider.class).runMigrations();

        assertThatCode(() -> new H2StorageProvider(dataSource, DatabaseOptions.SKIP_CREATE)).doesNotThrowAnyException();
    }

    /** Flyway refuses a database that already has tables, so this only starts if JobRunr creates its own after it. */
    @Test
    void createsJobRunrsTablesAfterFlywayHasRun() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(FlywayAutoConfiguration.class))
                .withUserConfiguration(JobRunrStorageConfiguration.class)
                .withBean(DataSource.class, () -> dataSource)
                .withBean(JobMapper.class, () -> new JobMapper(new Jackson3JsonMapper()))
                .withBean(JobRunrProperties.class, JobRunrProperties::new)
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(StorageProvider.class));
    }

    private static Map<String, String> sqlByFileName(Stream<SqlMigration> migrations) throws IOException {
        Map<String, String> sqlByFileName = new TreeMap<>();
        for (SqlMigration migration : migrations.toList()) {
            sqlByFileName.put(migration.getFileName(), migration.getMigrationSql());
        }
        return sqlByFileName;
    }

    private static DataSource inMemoryDatabase() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    }

    /** Shows the migrations JobRunr finds itself. */
    private static class JobRunrsOwnDatabaseCreator extends DatabaseCreator {

        JobRunrsOwnDatabaseCreator(DataSource dataSource) {
            super(dataSource, H2StorageProvider.class);
        }

        Stream<SqlMigration> migrations() {
            return getMigrations();
        }
    }
}
