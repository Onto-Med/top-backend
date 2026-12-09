package care.smith.top.backend.nlp.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import care.smith.top.backend.model.neo4j.DocumentNodeEntity;
import care.smith.top.backend.model.neo4j.OffsetEntity;
import care.smith.top.backend.service.nlp.ConceptClusterService;
import care.smith.top.backend.util.AbstractNLPTest;
import care.smith.top.model.ConceptCluster;
import care.smith.top.model.ConceptClusterCreationDef;
import care.smith.top.model.Document;
import care.smith.top.top_document_query.adapter.DocumentReference;
import care.smith.top.top_document_query.adapter.TextAdapter;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import care.smith.top.top_document_query.concept_graphs_api.ConceptPipelineManager;
import care.smith.top.top_document_query.concept_graphs_api.model.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.test.util.ReflectionTestUtils;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ConceptClusterServiceTest extends AbstractNLPTest {
  @Autowired protected ConceptClusterService conceptClusterService;
  @Autowired private Neo4jClient neo4jClient;
  private String fixturePrefix;

  @AfterEach
  void removeFixture() {
    removeGraphFixture(fixturePrefix);
  }

  @Test
  void count() {
    assertEquals(Long.valueOf(2), conceptClusterService.count());
  }

  @Test
  void concepts() {
    assertEquals(
        Set.copyOf(concepts1_2),
        conceptClusterService.concepts(null).stream().collect(Collectors.toSet()));
  }

  @Test
  void conceptsForPage() {
    assertEquals(
        conceptClusterService.concepts(null).stream().collect(Collectors.toSet()),
        conceptClusterService.conceptsForPage(null, null).stream().collect(Collectors.toSet()));
  }

  @Test
  void conceptById() {
    ConceptCluster response1 = conceptClusterService.conceptById("c1", null);
    assertEquals(concepts1.get(0), response1);

    ConceptCluster response2 = conceptClusterService.conceptById("c2", null);
    assertEquals(concepts2.get(0), response2);
  }

  @Test
  void conceptsByDocumentId() {
    assertEquals(
        Set.copyOf(concepts1_2),
        new HashSet<>(
            conceptClusterService
                .conceptsByDocumentId(
                    new care.smith.top.top_document_query.adapter.DocumentReference(
                        "exampledatasource", "index", "d2"),
                    "exampledatasource",
                    0)
                .getContent()));
  }

  @Test
  void conceptsByLabels() {
    assertEquals(
        Set.copyOf(concepts1),
        new HashSet<>(
            conceptClusterService.conceptsByLabels(List.of("phrase"), null, 0).getContent()));
    assertEquals(
        Set.copyOf(concepts1_2),
        new HashSet<>(
            conceptClusterService
                .conceptsByLabels(List.of("phrase", "good"), null, 0)
                .getContent()));
  }

  @Test
  void conceptsByPhraseIds() {
    assertEquals(
        Set.copyOf(concepts1),
        new HashSet<>(
            conceptClusterService.conceptsByPhraseIds(List.of("p1"), null, 0).getContent()));
    assertEquals(
        Set.copyOf(concepts1_2),
        new HashSet<>(
            conceptClusterService.conceptsByPhraseIds(List.of("p1", "p2"), null, 0).getContent()));
  }

  @Test
  void conceptsByLabelsAndPhrases() {
    assertEquals(
        Set.copyOf(concepts2),
        new HashSet<>(
            conceptClusterService
                .conceptsByLabelsAndPhrases(List.of("good"), List.of("p1", "p2"), null, 0)
                .getContent()));
  }

  @Test
  @Order(Integer.MAX_VALUE) // Existing seeded-data assertions run before this additive import.
  void createNeo4jGraph() throws Exception {
    String prefix = "step06-" + UUID.randomUUID();
    fixturePrefix = prefix;
    String source = prefix + "-source";
    String otherSource = prefix + "-other-source";
    String process = prefix + "-process";
    String otherProcess = prefix + "-other-process";
    String sameId = prefix + "-es-id";
    var a = new DocumentReference(source, "backing-a", sameId);
    var b = new DocumentReference(source, "backing-b", sameId);
    var c = new DocumentReference(otherSource, "backing-a", sameId);
    String p1 = prefix + "-p1", p2 = prefix + "-p2", p3 = prefix + "-p3";
    String p4 = prefix + "-p4", g1 = prefix + "-g1", g2 = prefix + "-g2";
    String g3 = prefix + "-g3";
    long documentsBefore = documentNodeRepository.count();
    long phrasesBefore = phraseRepository.count();
    long conceptsBefore = conceptClusterNodeRepository.count();

    // Only the upstream API/adapter are mocked: all persistence uses the container-backed SDN
    // beans.
    var manager = mock(ConceptPipelineManager.class);
    var service =
        new ConceptClusterService(
            "http://localhost:1234",
            conceptClusterNodeRepository,
            phraseRepository,
            documentNodeRepository);
    ReflectionTestUtils.setField(service, "pipelineManager", manager);
    when(manager.getStoredPipelineConfiguration(process, "en"))
        .thenReturn(
            Optional.of(
                new StoredPipelineConfiguration(
                    process, "en", new ServerInputBinding(source, "alias"), Map.of())));
    when(manager.getStoredPipelineConfiguration(otherProcess, "en"))
        .thenReturn(
            Optional.of(
                new StoredPipelineConfiguration(
                    otherProcess, "en", new ServerInputBinding(otherSource, "alias"), Map.of())));
    TextAdapter adapter = importAdapter(source, a, b);
    TextAdapter otherAdapter = importAdapter(otherSource, c);
    var first = importGraph(p1, importDocument(a, 1), importDocument(b, 10));
    var additionalPhrase = importGraph(p2, importDocument(a, 30));
    first.setNodes(new PhraseNodeObject[] {first.getNodes()[0], additionalPhrase.getNodes()[0]});
    var second = importGraph(p3, importDocument(a, 50));
    var third = importGraph(p4, importDocument(c, 70));

    importAndReload(service, manager, process, adapter, Map.of(g1, first));
    assertDocument(a, Map.of(p1, List.of(1), p2, List.of(30)));
    assertDocument(b, Map.of(p1, List.of(10)));
    importAndReload(service, manager, process, adapter, Map.of(g2, second));
    assertDocument(a, Map.of(p1, List.of(1), p2, List.of(30), p3, List.of(50)));
    // A different source requires a different stored binding and adapter, not mixed-source input.
    importAndReload(service, manager, otherProcess, otherAdapter, Map.of(g3, third));
    assertDocument(c, Map.of(p4, List.of(70)));

    // Repeat after actual detached repository reloads; merge a new offset without dropping the old
    // one.
    var extra = importDocument(a, 5);
    first.getNodes()[0].setDocuments(
        new PhraseDocumentObject[] {importDocument(a, 1), extra, importDocument(b, 10)});
    importAndReload(service, manager, process, adapter, Map.of(g1, first));
    importAndReload(service, manager, process, adapter, Map.of(g2, second));
    importAndReload(service, manager, otherProcess, otherAdapter, Map.of(g3, third));
    assertDocument(a, Map.of(p1, List.of(1, 5), p2, List.of(30), p3, List.of(50)));
    assertDocument(b, Map.of(p1, List.of(10)));
    assertDocument(c, Map.of(p4, List.of(70)));
    assertEquals(documentsBefore + 3, documentNodeRepository.count());
    assertEquals(phrasesBefore + 4, phraseRepository.count());
    assertEquals(conceptsBefore + 3, conceptClusterNodeRepository.count());
    assertEquals(
        2,
        conceptClusterNodeRepository
            .findByCorpusIdAndConceptId(process, g1)
            .orElseThrow()
            .conceptPhrases()
            .size());
    assertEquals(
        1,
        conceptClusterNodeRepository
            .findByCorpusIdAndConceptId(process, g2)
            .orElseThrow()
            .conceptPhrases()
            .size());
    assertEquals(
        1,
        conceptClusterNodeRepository
            .findByCorpusIdAndConceptId(otherProcess, g3)
            .orElseThrow()
            .conceptPhrases()
            .size());
    verify(adapter, never()).getDocumentById(anyString(), anyBoolean());
    verify(otherAdapter, never()).getDocumentById(anyString(), anyBoolean());
  }

  private TextAdapter importAdapter(String source, DocumentReference... references)
      throws Exception {
    var adapter = mock(TextAdapter.class);
    var config = mock(TextAdapterConfig.class);
    when(config.getId()).thenReturn(source);
    when(adapter.getConfig()).thenReturn(config);
    for (var reference : references) {
      when(adapter.getDocument(reference, true))
          .thenReturn(
              Optional.of(
                  new Document()
                      .id(reference.documentId())
                      .name(reference.dataSourceId() + "/" + reference.index())));
    }
    return adapter;
  }

  private PhraseDocumentObject importDocument(DocumentReference reference, int begin) {
    var document = new PhraseDocumentObject();
    document.setId("shared-display-id");
    document.setReference(reference);
    document.setOffsets(Collections.singletonList(new Integer[] {begin, begin + 2}));
    return document;
  }

  private ConceptGraphEntity importGraph(String phraseId, PhraseDocumentObject... documents) {
    var phrase = new PhraseNodeObject();
    phrase.setId(phraseId);
    phrase.setLabel(phraseId);
    phrase.setDocuments(documents);
    var graph = new ConceptGraphEntity();
    graph.setNodes(new PhraseNodeObject[] {phrase});
    graph.setAdjacency(new AdjacencyObject[0]);
    return graph;
  }

  private void importAndReload(
      ConceptClusterService service,
      ConceptPipelineManager manager,
      String process,
      TextAdapter adapter,
      Map<String, ConceptGraphEntity> graphs)
      throws Exception {
    when(manager.getConceptGraphs(eq(process), any())).thenReturn(graphs);
    var worker =
        service.createSpecificGraphsInNeo4j(
            process,
            new ConceptClusterCreationDef()
                .graphIds(new ArrayList<>(graphs.keySet()))
                .phraseExclusions(List.of()),
            adapter);
    worker.getRight().join(15000);
    assertFalse(worker.getRight().isAlive(), "Import worker must finish within 15 seconds");
    assertNull(service.getImportFailure(process));
    for (String graph : graphs.keySet()) {
      assertTrue(
          conceptClusterNodeRepository.findByCorpusIdAndConceptId(process, graph).isPresent());
    }
  }

  private void assertDocument(DocumentReference reference, Map<String, List<Integer>> expected) {
    String identity = DocumentNodeEntity.identity(reference);
    var reloaded = documentNodeRepository.findById(identity).orElseThrow();
    var api = reloaded.toApiModel();
    assertEquals(reference.documentId(), reloaded.documentId());
    assertEquals(reference.documentId(), api.getId());
    assertEquals(reference.dataSourceId(), api.getReference().getDataSourceId());
    assertEquals(reference.index(), api.getReference().getIndex());
    assertEquals(reference.documentId(), api.getReference().getDocumentId());
    assertEquals(reference.dataSourceId() + "/" + reference.index(), reloaded.documentName());
    assertEquals(
        expected.keySet(),
        reloaded.documentPhrases().stream().map(p -> p.phraseId()).collect(Collectors.toSet()));
    // Inspect the stored properties and relationship multiplicity as well as SDN mapping.
    var stored =
        neo4jClient
            .query(
                "MATCH (d:Document {referenceId: $id}) RETURN d.dataSourceId AS source, d.index AS idx, d.docId AS doc")
            .bind(identity)
            .to("id")
            .fetch()
            .one()
            .orElseThrow();
    assertEquals(reference.dataSourceId(), stored.get("source"));
    assertEquals(reference.index(), stored.get("idx"));
    assertEquals(reference.documentId(), stored.get("doc"));
    var rows =
        neo4jClient
            .query(
                "MATCH (d:Document {referenceId: $id})-[r:HAS_PHRASE]->(p:Phrase) RETURN p.phraseId AS phrase, r.offsets AS offsets")
            .bind(identity)
            .to("id")
            .fetch()
            .all();
    assertEquals(expected.size(), rows.size(), "No duplicate or lost phrase relationships");
    for (var row : rows) {
      var offsets = OffsetEntity.fromJsonString((String) row.get("offsets")).getOffsets();
      var begins = offsets.stream().map(o -> o.getBegin()).sorted().toList();
      assertEquals(expected.get(row.get("phrase")), begins);
      assertTrue(offsets.stream().allMatch(o -> o.getEnd() == o.getBegin() + 2));
    }
  }
}
