package care.smith.top.backend.util;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Neo4jContainer;
import org.testcontainers.containers.PostgreSQLContainer;

final class SharedTestcontainers {
  private static final ExecutorService STARTER =
      Executors.newFixedThreadPool(
          3,
          runnable -> {
            Thread thread = new Thread(runnable, "testcontainers-starter");
            thread.setDaemon(true);
            return thread;
          });

  private static final CompletableFuture<PostgreSQLContainer<?>> POSTGRES =
      CompletableFuture.supplyAsync(PostgreSqlTestcontainersInitializer::startPostgres, STARTER);
  private static final CompletableFuture<Neo4jContainer<?>> NEO4J =
      CompletableFuture.supplyAsync(Neo4jTestcontainersInitializer::startNeo4j, STARTER);
  private static final CompletableFuture<GenericContainer<?>> ELASTICSEARCH =
      CompletableFuture.supplyAsync(
          ElasticsearchTestcontainers::startElasticsearch, STARTER);

  private SharedTestcontainers() {}

  static PostgreSQLContainer<?> postgres() {
    return await(POSTGRES);
  }

  static Neo4jContainer<?> neo4j() {
    return await(NEO4J);
  }

  static GenericContainer<?> elasticsearch() {
    return await(ELASTICSEARCH);
  }

  private static <T> T await(CompletableFuture<T> future) {
    try {
      return future.join();
    } catch (CompletionException e) {
      if (e.getCause() instanceof RuntimeException runtimeException) {
        throw runtimeException;
      }
      throw e;
    }
  }
}
