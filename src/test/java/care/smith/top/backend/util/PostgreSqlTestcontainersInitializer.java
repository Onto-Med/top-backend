package care.smith.top.backend.util;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;

public class PostgreSqlTestcontainersInitializer
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {
  static PostgreSQLContainer<?> startPostgres() {
    PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");
    postgres.start();
    return postgres;
  }

  @Override
  public void initialize(ConfigurableApplicationContext applicationContext) {
    PostgreSQLContainer<?> postgres = SharedTestcontainers.postgres();

    TestPropertyValues.of(
            "spring.datasource.url=" + postgres.getJdbcUrl(),
            "spring.datasource.username=" + postgres.getUsername(),
            "spring.datasource.password=" + postgres.getPassword())
        .applyTo(applicationContext.getEnvironment());
  }
}
