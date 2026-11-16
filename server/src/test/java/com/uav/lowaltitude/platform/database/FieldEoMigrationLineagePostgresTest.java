package com.uav.lowaltitude.platform.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named="POSTGRES_TEST_URL", matches="jdbc:postgresql://[^/]+/stage456_verify_[a-z0-9_]+")
class FieldEoMigrationLineagePostgresTest {
    private String schema;
    private DriverManagerDataSource source;
    private JdbcTemplate root, jdbc;

    @BeforeEach void setup() {
        String url = System.getenv("POSTGRES_TEST_URL");
        var base = new DriverManagerDataSource(url, System.getenv("POSTGRES_TEST_USER"), System.getenv("POSTGRES_TEST_PASSWORD"));
        root = new JdbcTemplate(base);
        assertThat(root.queryForObject("SELECT current_database()", String.class)).matches("stage456_verify_[a-z0-9_]+");
        schema = "field_eo_" + UUID.randomUUID().toString().replace("-", "");
        root.execute("CREATE SCHEMA " + schema);
        source = new DriverManagerDataSource(url + "?currentSchema=" + schema + ",public", base.getUsername(), base.getPassword());
        jdbc = new JdbcTemplate(source);
    }

    @AfterEach void cleanup() {
        if (schema != null && schema.matches("field_eo_[a-f0-9]{32}")) root.execute("DROP SCHEMA " + schema + " CASCADE");
    }

    private FluentConfiguration configuration() {
        return Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).createSchemas(false).cleanDisabled(true)
                .locations("classpath:db/migration", "classpath:db/postgresql");
    }

    private void appliedFieldBaseline() {
        var before = configuration();
        MigrationLineage.configure(before);
        var locations = new ArrayList<>(Arrays.stream(before.getLocations()).map(location -> location.getDescriptor()).toList());
        locations.add("classpath:field-eo-original");
        before.locations(locations.toArray(String[]::new)).target("202610279001").load().migrate();
        assertThat(jdbc.queryForObject("SELECT checksum FROM flyway_schema_history WHERE version='202610190001'", Integer.class)).isEqualTo(-507294127);
    }

    private List<Map<String,Object>> history() {
        return jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");
    }

    @Test void appliedFieldHistorySurvivesUpgradeAndRepeatedValidation() {
        appliedFieldBaseline();
        var original = history();
        var upgrade = configuration();
        MigrationLineage.configure(upgrade);
        upgrade.load().migrate();
        assertThat(history().subList(0,original.size())).containsExactlyElementsOf(original);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema=? AND table_name='eo_tracking_task' AND column_name='retired_unconfirmed_at'", Integer.class, schema)).isEqualTo(1);
        var again = configuration();
        MigrationLineage.configure(again);
        again.load().validate();
        assertThat(again.load().migrate().migrationsExecuted).isZero();
    }

    @Test void unrelatedHistoryDoesNotAcquireTheFieldMigration() {
        var initial = configuration();
        MigrationLineage.configure(initial);
        initial.load().migrate();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE version='202610190001'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema=? AND table_name='eo_tracking_task' AND column_name='retired_unconfirmed_at'", Integer.class, schema)).isZero();
    }

    @ParameterizedTest @ValueSource(strings={"checksum", "script", "failed"})
    void unknownOrFailedFieldHistoryIsRejectedWithoutWrites(String change) {
        appliedFieldBaseline();
        String assignment = switch (change) {
            case "checksum" -> "checksum=checksum+1";
            case "script" -> "script='V202610190001__different_history.sql'";
            default -> "success=false";
        };
        jdbc.update("UPDATE flyway_schema_history SET " + assignment + " WHERE version='202610190001'");
        var before = history();
        assertThatThrownBy(() -> MigrationLineage.configure(configuration()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Unrecognized 20261019 migration history");
        assertThat(history()).containsExactlyElementsOf(before);
    }
}
