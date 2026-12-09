package care.smith.top.backend.util;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import care.smith.top.backend.TopBackendApplication;
import care.smith.top.backend.model.neo4j.DocumentNodeEntity;
import care.smith.top.backend.repository.neo4j.ConceptClusterNodeRepository;
import care.smith.top.backend.repository.neo4j.DocumentNodeRepository;
import care.smith.top.backend.repository.neo4j.PhraseDocumentRelationRepository;
import care.smith.top.backend.repository.neo4j.PhraseNodeRepository;
import care.smith.top.backend.service.nlp.DocumentQueryService;
import care.smith.top.backend.service.nlp.DocumentService;
import care.smith.top.backend.service.nlp.PhraseService;
import care.smith.top.model.ConceptCluster;
import care.smith.top.model.Document;
import care.smith.top.model.Phrase;
import care.smith.top.top_document_query.adapter.DocumentReference;
import care.smith.top.top_document_query.adapter.TextAdapter;
import care.smith.top.top_document_query.adapter.config.Connection;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.*;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.TestSocketUtils;

@ExtendWith(Neo4jTestcontainersInitializer.class)
@ContextConfiguration(
    classes = TopBackendApplication.class,
    initializers = Neo4jTestcontainersInitializer.class)
public abstract class AbstractNLPTest extends AbstractJpaTest {
  private static final String exampleDatasource = "exampledatasource";
  protected static Set<Document> documents1 =
      Set.of(
          new Document()
              .id("d1")
              .reference(apiReference("d1"))
              .name("Document 1")
              .text("Document 1")
              .highlightedText("<div ref='documentText'>Document 1</div>"));
  protected static Set<Document> documents2 =
      Set.of(
          new Document()
              .id("d2")
              .reference(apiReference("d2"))
              .name("Document 2")
              .text("Document 2")
              .highlightedText("<div ref='documentText'>Document 2</div>"));
  public static Set<Document> documents1_2 =
      Set.of(documents1.iterator().next(), documents2.iterator().next());
  protected static List<ConceptCluster> concepts1 =
      List.of(new ConceptCluster().id("c1").labels(List.of("phrase", "here", "another")));
  protected static List<ConceptCluster> concepts2 =
      List.of(new ConceptCluster().id("c2").labels(List.of("something", "good")));
  public static List<ConceptCluster> concepts1_2 = List.of(concepts1.get(0), concepts2.get(0));
  protected static List<Phrase> phrases1 =
      List.of(new Phrase().id("p1").text("one phrase here").exemplar(true));
  protected static List<Phrase> phrases2 =
      List.of(new Phrase().id("p2").text("another phrase there").exemplar(false));
  public static List<Phrase> phrases1_2 = List.of(phrases1.get(0), phrases2.get(0));
  protected static HttpServer conceptGraphsApiService;
  protected static int cgApi = TestSocketUtils.findAvailableTcpPort();
  @Autowired protected ConceptClusterNodeRepository conceptClusterNodeRepository;
  @Autowired protected PhraseNodeRepository phraseRepository;
  @Autowired protected DocumentNodeRepository documentNodeRepository;
  @Autowired protected PhraseDocumentRelationRepository relationRepository;
  @Autowired protected PhraseService phraseService;
  @Autowired private Neo4jClient neo4jClient;

  /**
   * Remove only nodes owned by a graph-writing test's fresh UUID prefix, including partial imports.
   */
  protected void removeGraphFixture(String prefix) {
    if (prefix == null) return;
    neo4jClient
        .query(
            "MATCH (n) WHERE (n:Document AND n.dataSourceId STARTS WITH $prefix) "
                + "OR (n:Phrase AND n.phraseId STARTS WITH $prefix) "
                + "OR (n:Concept AND n.conceptId STARTS WITH $prefix) DETACH DELETE n")
        .bind(prefix + "-")
        .to("prefix")
        .run();
  }

  @DynamicPropertySource
  static void dbProperties(DynamicPropertyRegistry registry) {
    registry.add(
        "top.documents.concept-graphs-api.uri",
        () -> "http://localhost:" + conceptGraphsApiService.getAddress().getPort());
  }

  @BeforeAll
  static void setup() throws IOException {
    conceptGraphsApiService = HttpServer.create(new InetSocketAddress(cgApi), 0);
    conceptGraphsApiService.createContext(
        "/processes", new ResourceHttpHandler("/concept_graphs_api_fixtures/get_processes.json"));
    conceptGraphsApiService.createContext(
        "/graph/statistics",
        new ResourceHttpHandler("/concept_graphs_api_fixtures/get_statistics.json"));
    conceptGraphsApiService.createContext(
        "/graph/0", new ResourceHttpHandler("/concept_graphs_api_fixtures/get_concept_graph.json"));

    /*
     * Add "/" endpoint with empty response to address isAccessible check of
     * care.smith.top.top_document_query.concept_graphs_api.ConceptPipelineManager.
     */
    conceptGraphsApiService.createContext(
        "/",
        exchange -> {
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });

    conceptGraphsApiService.start();
  }

  @AfterAll
  static void cleanup() {
    if (conceptGraphsApiService != null) conceptGraphsApiService.stop(0);
  }

  private static care.smith.top.model.DocumentReference apiReference(String id) {
    return new care.smith.top.model.DocumentReference()
        .dataSourceId(exampleDatasource)
        .index("index")
        .documentId(id);
  }

  protected static DocumentService mockedDocumentService()
      throws IOException, InstantiationException {
    PageImpl<Document> page1 = new PageImpl<>(List.copyOf(documents1));
    PageImpl<Document> page2 = new PageImpl<>(List.copyOf(documents2));
    PageImpl<Document> page1_2 =
        new PageImpl<>(
            List.of(
                documents1.stream().findFirst().orElseGet(Document::new),
                documents2.stream().findFirst().orElseGet(Document::new)));
    DocumentReference reference1 = new DocumentReference(exampleDatasource, "index", "d1");
    DocumentReference reference2 = new DocumentReference(exampleDatasource, "index", "d2");
    DocumentNodeEntity d1 = new DocumentNodeEntity(reference1, "Document 1");
    DocumentNodeEntity d2 = new DocumentNodeEntity(reference2, "Document 2");

    TextAdapter adapter = mock(TextAdapter.class);
    when(adapter.forIndex(anyString())).thenReturn(adapter);
    when(adapter.getDocumentById(eq("d1"), anyBoolean()))
        .thenReturn(Optional.of(documents1.stream().findFirst().orElseGet(Document::new)));
    when(adapter.getDocumentById(eq("d2"), anyBoolean()))
        .thenReturn(Optional.of(documents2.stream().findFirst().orElseGet(Document::new)));
    when(adapter.getDocument(any(), anyBoolean()))
        .thenAnswer(invocation -> {
          care.smith.top.top_document_query.adapter.DocumentReference reference =
              invocation.getArgument(0);
          return adapter.getDocumentById(reference.documentId(), invocation.getArgument(1));
        });
    when(adapter.getDocumentsByIdsPaged(eq(Set.of("d1", "d2")), anyInt(), anyBoolean()))
        .thenReturn(page1_2);
    when(adapter.getDocumentsByIdsPaged(eq(Set.of("d1")), anyInt(), anyBoolean()))
        .thenReturn(page1);
    when(adapter.getDocumentsByIdsPaged(eq(Set.of("d2")), anyInt(), anyBoolean()))
        .thenReturn(page2);
    when(adapter.getAllDocumentsPaged(anyInt(), anyBoolean())).thenReturn(page1_2);
    when(adapter.getDocumentsByNamePaged(eq("Document 1"), anyInt(), anyBoolean()))
        .thenReturn(page1);
    when(adapter.getDocumentsByNamePaged(eq("Document 2"), anyInt(), anyBoolean()))
        .thenReturn(page2);
    when(adapter.getDocumentsByNamePaged(eq("Document"), anyInt(), anyBoolean()))
        .thenReturn(page1_2);

    DocumentNodeRepository documentNodeRepository = mock(DocumentNodeRepository.class);
    when(documentNodeRepository.getDocumentsForPhraseIds(
            Set.of("p1", "p2"), exampleDatasource, false))
        .thenReturn(List.of(d1, d2));
    when(documentNodeRepository.getDocumentsForPhraseIds(
            Set.of("p1", "p2"), exampleDatasource, true))
        .thenReturn(List.of(d2));
    when(documentNodeRepository.getDocumentsForConceptIds(
            Set.of("c1", "c2"), exampleDatasource, false))
        .thenReturn(List.of(d1, d2));
    when(documentNodeRepository.getDocumentsForConceptIds(Set.of("c1"), exampleDatasource, false))
        .thenReturn(List.of(d2));
    when(documentNodeRepository.getDocumentsForConceptIds(Set.of("c2"), exampleDatasource, false))
        .thenReturn(List.of(d1, d2));

    DocumentQueryService documentQueryService = mock(DocumentQueryService.class);
    TextAdapterConfig tac = new TextAdapterConfig();
    tac.setId(exampleDatasource);
    when(adapter.getConfig()).thenReturn(tac);
    Connection conn = new Connection();
    conn.setUrl("http://localhost");
    conn.setPort(String.valueOf(cgApi));
    tac.setConnection(conn);
    tac.setConnection(new Connection());
    when(documentQueryService.getTextAdapterConfigs()).thenReturn(List.of(tac));

    DocumentService documentService = mock(DocumentService.class);
    when(documentService.getDocumentNodeRepository()).thenReturn(documentNodeRepository);
    when(documentService.getAdapterFromQuery(anyString(), anyString(), any())).thenReturn(adapter);
    when(documentService.getAdapterForDataSource(anyString())).thenReturn(adapter);
    when(documentService.getDocumentIdsForQuery(anyString(), anyString(), any()))
        .thenReturn(List.of("d1", "d2"));
    when(documentService.textAdaptersDocumentCount()).thenReturn(page1_2.getTotalElements());
    when(documentService.getDocumentQueryService()).thenReturn(documentQueryService);

    // Hydrate only the complete reference sets requested by graph-filtered listings.
    when(documentService.getDocumentsForReferences(
            eq(adapter), eq(Set.of(reference1, reference2)), anyInt()))
        .thenReturn(page1_2);
    when(documentService.getDocumentsForReferences(eq(adapter), eq(Set.of(reference1)), anyInt()))
        .thenReturn(page1);
    when(documentService.getDocumentsForReferences(eq(adapter), eq(Set.of(reference2)), anyInt()))
        .thenReturn(page2);

    // CallRealMethod
    when(documentService.count()).thenCallRealMethod();
    when(documentService.getDocumentsForConceptIds(anySet(), anyString(), anyBoolean()))
        .thenCallRealMethod();
    when(documentService.getDocumentsForConceptIds(anySet(), anyString(), anyBoolean(), any()))
        .thenCallRealMethod();
    when(documentService.getDocumentsForPhraseIds(anySet(), anyString(), anyBoolean()))
        .thenCallRealMethod();
    when(documentService.getDocumentsForPhraseTexts(anySet(), anyString(), anyBoolean()))
        .thenCallRealMethod();

    return documentService;
  }
}
