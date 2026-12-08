package care.smith.top.backend.nlp.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import care.smith.top.backend.api.nlp.ConceptClusterApiDelegateImpl;
import care.smith.top.backend.api.nlp.DocumentApiDelegateImpl;
import care.smith.top.backend.model.neo4j.DocumentNodeEntity;
import care.smith.top.backend.service.nlp.*;
import care.smith.top.backend.util.AbstractNLPTest;
import care.smith.top.backend.util.NeverPullPolicy;
import care.smith.top.model.*;
import care.smith.top.top_document_query.adapter.DocumentReference;
import care.smith.top.top_document_query.adapter.config.Connection;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import care.smith.top.top_document_query.adapter.elasticsearch.ElasticsearchAdapter;
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * Combined Java path only: fixture HTTP, real installed client, isolated ES and Neo4j, direct
 * delegates.
 */
class CombinedGraphPathAcceptanceTest extends AbstractNLPTest {
  private static GenericContainer<?> es;
  private static RestClientTransport transport;
  private static ElasticsearchClient client;
  private static final Map<String, Object> responses = new ConcurrentHashMap<>();
  private static final String prefix = "batch2-" + UUID.randomUUID();
  private static final String source = prefix + "-source";
  private static final String alias = prefix + "-selected";
  private static final String original = prefix + "-original";
  private static final String replacement = prefix + "-replacement";
  private static final String text = "\uFEFF😀\r\nabcdef\nΩ end";
  @Autowired private PhraseService realPhrases;

  @AfterEach
  void removeFixture() {
    removeGraphFixture(prefix);
  }

  // Do not invoke inherited destructive JPA resets. All new data is additive and UUID-scoped.
  @Override
  public void resetState() {}

  @BeforeAll
  static void startElasticsearchAndFixtureRoutes() {
    es =
        new GenericContainer<>("docker.elastic.co/elasticsearch/elasticsearch:8.19.23")
            .withEnv("discovery.type", "single-node")
            .withEnv("xpack.security.enabled", "false")
            .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
            .withExposedPorts(9200)
            .withCreateContainerCmdModifier(
                cmd -> cmd.getHostConfig().withMemory(1536L * 1024 * 1024))
            .waitingFor(Wait.forHttp("/").forStatusCode(200))
            .withStartupTimeout(Duration.ofSeconds(90));
    if (NeverPullPolicy.class.getName().equals(System.getenv("TESTCONTAINERS_PULL_POLICY"))) {
      es.withImagePullPolicy(new NeverPullPolicy());
    }
    es.start();
    transport =
        new RestClientTransport(
            RestClient.builder(new HttpHost(es.getHost(), es.getMappedPort(9200))).build(),
            new JacksonJsonpMapper());
    client = new ElasticsearchClient(transport);
    // Match on a segment boundary: graph ids are suffixed "<prefix>-graph", so a
    // "/graph/<prefix>" context would fall through to the base class catch-all.
    conceptGraphsApiService.createContext(
        "/graph/", CombinedGraphPathAcceptanceTest::reply);
    conceptGraphsApiService.createContext(
        "/pipeline/configuration", CombinedGraphPathAcceptanceTest::reply);
  }

  private static void reply(HttpExchange exchange) throws IOException {
    Object response = responses.get(exchange.getRequestURI().getPath());
    if (response == null) {
      exchange.sendResponseHeaders(404, -1);
    } else {
      byte[] json = new ObjectMapper().writeValueAsBytes(response);
      exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
      exchange.sendResponseHeaders(200, json.length);
      exchange.getResponseBody().write(json);
    }
    exchange.close();
  }

  @AfterAll
  static void stopElasticsearch() throws IOException {
    try {
      if (transport != null) transport.close();
    } finally {
      if (es != null) es.stop();
    }
  }

  private ElasticsearchAdapter adapter() {
    var config = new TextAdapterConfig();
    config.setConfigVersion(2);
    config.setId(source);
    config.setIndex(new String[] {alias});
    config.setBatchSize(10);
    var connection = new Connection();
    connection.setEndpoints(List.of("http://" + es.getHost() + ":" + es.getMappedPort(9200)));
    config.setConnection(connection);
    return new ElasticsearchAdapter(config, client).forIndex(alias);
  }

  private void put(String index, String id, String content, boolean visible) throws IOException {
    client.index(i ->
        i.index(index)
            .id(id)
            .document(
                Map.of(
                    "id",
                    "same-display-id",
                    "name",
                    (visible ? "visible-" : "hidden-") + index,
                    "text",
                    content)));
  }

  private Map<String, Object> document(DocumentReference ref, int begin, int end) {
    return Map.of(
        "id", "same-display-id", "reference", ref, "offsets", List.of(List.of(begin, end)));
  }

  private void graph(String graph, String phrase, List<Map<String, Object>> documents) {
    responses.put(
        "/graph/" + graph,
        Map.of(
            "nodes",
            List.of(Map.of("id", phrase, "label", "unicode phrase", "documents", documents)),
            "adjacency",
            List.of()));
  }

  private void binding(String corpus) {
    responses.put(
        "/pipeline/configuration",
        Map.of(
            "name",
            corpus,
            "language",
            "en",
            "input",
            Map.of("kind", "server", "dataSourceId", source, "index", alias),
            "config",
            Map.of()));
  }

  @Test
  void fixtureToExactHydrationPersistenceListingHighlightAndAtomicFailure() throws Exception {
    for (String index : List.of(original, replacement)) {
      client
          .indices()
          .create(c -> c.index(index).settings(s -> s.numberOfShards("1").numberOfReplicas("0")));
      client
          .indices()
          .updateAliases(u ->
              u.actions(a ->
                  a.add(v ->
                      v.index(index)
                          .alias(alias)
                          .filter(q -> q.prefix(t -> t.field("name.keyword").value("visible-"))))));
    }
    put(original, "same-id", text, true);
    put(replacement, "same-id", "replacement text", true);
    put(original, "unavailable", "filtered original", false);
    put(replacement, "unavailable", "visible replacement", true);
    client.indices().refresh(r -> r.index(original, replacement));
    var adapter = adapter();
    var a = new DocumentReference(source, original, "same-id");
    var b = new DocumentReference(source, replacement, "same-id");
    String corpus = prefix + "-corpus", graph = prefix + "-graph", phrase = prefix + "-phrase";
    binding(corpus);
    graph(graph, phrase, List.of(document(a, 1, 2), document(a, 5, 7), document(b, 0, 11)));
    var service =
        new ConceptClusterService(
            "http://localhost:" + conceptGraphsApiService.getAddress().getPort(),
            conceptClusterNodeRepository,
            phraseRepository,
            documentNodeRepository);
    // Only configuration lookup is substituted; all document hydration/listing and graph queries
    // are real.
    var configs = mock(DocumentQueryService.class);
    when(configs.getTextAdapterConfig(source)).thenReturn(Optional.of(adapter.getConfig()));
    var documents = new DocumentService(documentNodeRepository, configs);
    var clusters = new ConceptClusterApiDelegateImpl(documents, service);
    assertEquals(
        PipelineResponseStatus.RUNNING,
        clusters
            .createConceptClustersForPipelineId(
                corpus, new ConceptClusterCreationDef().graphIds(List.of(graph)))
            .getBody()
            .getStatus());
    join(service, corpus);
    assertEquals(
        PipelineResponseStatus.SUCCESSFUL,
        clusters.getConceptClusterProcess(corpus).getBody().getStatus());
    assertEquals(
        1,
        conceptClusterNodeRepository
            .findByCorpusIdAndConceptId(corpus, graph)
            .orElseThrow()
            .conceptPhrases()
            .size());
    for (var ref : List.of(a, b)) {
      var reloaded =
          documentNodeRepository.findById(DocumentNodeEntity.identity(ref)).orElseThrow();
      assertEquals(ref, reloaded.reference());
      assertEquals(
          Set.of(phrase),
          reloaded.documentPhrases().stream()
              .map(p -> p.phraseId())
              .collect(java.util.stream.Collectors.toSet()));
    }
    assertEquals(2, realPhrases.getAllOffsetsForConceptInDocument(a, corpus, graph).size());
    assertEquals(1, realPhrases.getAllOffsetsForConceptInDocument(b, corpus, graph).size());
    assertTrue(realPhrases.getAllOffsetsForConceptInDocument(a, source, graph).isEmpty());
    var references =
        documents.getDocumentsForConceptIds(Set.of(graph), corpus, false).stream()
            .map(d ->
                new DocumentReference(
                    d.getReference().getDataSourceId(), d.getReference().getIndex(), d.getId()))
            .collect(java.util.stream.Collectors.toSet());
    assertEquals(Set.of(a, b), references);
    var listing = documents.getDocumentsForReferences(adapter, references, 0);
    assertEquals(2, listing.getTotalElements());
    assertEquals(
        Set.of(original, replacement),
        listing.stream()
            .map(d -> d.getReference().getIndex())
            .collect(java.util.stream.Collectors.toSet()));
    assertTrue(listing.stream().allMatch(d -> d.getId().equals("same-id")));
    assertEquals("same-display-id", adapter.getDocument(a, false).orElseThrow().getId());
    var api = new DocumentApiDelegateImpl(documents);
    ReflectionTestUtils.setField(api, "phraseService", realPhrases);
    var result =
        api.getSingleDocumentById("same-id", source, original, corpus, List.of(graph), null, null)
            .getBody();
    assertNotNull(result);
    assertEquals("same-id", result.getId());
    assertEquals(original, result.getReference().getIndex());
    assertEquals(source, result.getReference().getDataSourceId());
    assertEquals(text, result.getText());
    assertTrue(result.getHighlightedText().contains(">😀</span>\r\na"));
    assertTrue(result.getHighlightedText().contains(">bc</span>def\nΩ end"));

    long docsBefore = documentNodeRepository.count(),
        phrasesBefore = phraseRepository.count(),
        graphsBefore = conceptClusterNodeRepository.count();
    String failed = prefix + "-failed", failedGraph = prefix + "-failed-graph";
    binding(failed);
    var unavailable = new DocumentReference(source, original, "unavailable");
    assertTrue(adapter.getDocument(unavailable, false).isEmpty());
    assertEquals(
        "visible replacement",
        adapter
            .getDocument(new DocumentReference(source, replacement, "unavailable"), false)
            .orElseThrow()
            .getText());
    // Include a valid document first: preflight must not persist it before rejecting the
    // unavailable one.
    graph(
        failedGraph,
        prefix + "-failed-phrase",
        List.of(document(a, 1, 2), document(unavailable, 0, 1)));
    clusters.createConceptClustersForPipelineId(
        failed, new ConceptClusterCreationDef().graphIds(List.of(failedGraph)));
    join(service, failed);
    var failure = clusters.getConceptClusterProcess(failed).getBody();
    assertEquals(PipelineResponseStatus.FAILED, failure.getStatus());
    assertTrue(failure.getResponse().contains("Missing or inaccessible document"));
    assertEquals(docsBefore, documentNodeRepository.count());
    assertEquals(phrasesBefore, phraseRepository.count());
    assertEquals(graphsBefore, conceptClusterNodeRepository.count());
    assertTrue(
        conceptClusterNodeRepository.findByCorpusIdAndConceptId(failed, failedGraph).isEmpty());
    assertTrue(documentNodeRepository.findById(DocumentNodeEntity.identity(unavailable)).isEmpty());
  }

  private void join(ConceptClusterService service, String corpus) throws InterruptedException {
    Thread worker = service.getConceptClusterProcess(corpus);
    assertNotNull(worker);
    worker.join(15000);
    assertFalse(worker.isAlive(), "Import must finish within 15 seconds");
  }
}
