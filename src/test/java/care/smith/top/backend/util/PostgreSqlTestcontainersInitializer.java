package care.smith.top.backend.util;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;

public class PostgreSqlTestcontainersInitializer
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {
  private static final PostgreSQLContainer<?> POSTGRES =
      new PostgreSQLContainer<>("postgres:15-alpine");

  private static synchronized PostgreSQLContainer<?> postgres() {
    if (!POSTGRES.isRunning()) {
      POSTGRES.start();
    }
    return POSTGRES;
  }

  @Override
  public void initialize(ConfigurableApplicationContext applicationContext) {
    PostgreSQLContainer<?> postgres = postgres();

    TestPropertyValues.of(
            "spring.datasource.url=" + postgres.getJdbcUrl(),
            "spring.datasource.username=" + postgres.getUsername(),
            "spring.datasource.password=" + postgres.getPassword())
        .applyTo(applicationContext.getEnvironment());
  }
}
