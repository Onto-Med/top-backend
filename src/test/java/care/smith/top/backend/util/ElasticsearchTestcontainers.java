package care.smith.top.backend.util;

import java.time.Duration;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

public final class ElasticsearchTestcontainers {
  private ElasticsearchTestcontainers() {}

  public static GenericContainer<?> elasticsearch() {
    return SharedTestcontainers.elasticsearch();
  }

  static GenericContainer<?> startElasticsearch() {
    GenericContainer<?> elasticsearch =
        new GenericContainer<>("docker.elastic.co/elasticsearch/elasticsearch:8.19.23")
            .withEnv("discovery.type", "single-node")
            .withEnv("xpack.security.enabled", "false")
            .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
            .withExposedPorts(9200)
            .withCreateContainerCmdModifier(
                cmd -> cmd.getHostConfig().withMemory(1536L * 1024 * 1024))
            .waitingFor(Wait.forHttp("/").forStatusCode(200))
            .withStartupTimeout(Duration.ofSeconds(90));
    elasticsearch.start();
    return elasticsearch;
  }
}
