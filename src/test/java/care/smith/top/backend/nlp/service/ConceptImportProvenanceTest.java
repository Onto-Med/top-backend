package care.smith.top.backend.nlp.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import care.smith.top.backend.api.nlp.ConceptClusterApiDelegateImpl;
import care.smith.top.backend.model.neo4j.*;
import care.smith.top.backend.repository.neo4j.*;
import care.smith.top.backend.service.nlp.*;
import care.smith.top.model.*;
import care.smith.top.top_document_query.adapter.DocumentReference;
import care.smith.top.top_document_query.adapter.TextAdapter;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import care.smith.top.top_document_query.concept_graphs_api.ConceptPipelineManager;
import care.smith.top.top_document_query.concept_graphs_api.model.*;
import care.smith.top.top_document_query.concept_graphs_api.model.UploadReference;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class ConceptImportProvenanceTest {
  ConceptClusterNodeRepository concepts = mock(ConceptClusterNodeRepository.class);
  PhraseNodeRepository phrases = mock(PhraseNodeRepository.class);
  DocumentNodeRepository documents = mock(DocumentNodeRepository.class);
  ConceptPipelineManager manager = mock(ConceptPipelineManager.class);
  TextAdapter adapter = mock(TextAdapter.class);
  ConceptClusterService service;
  Map<String, DocumentNodeEntity> saved = new HashMap<>();
  Map<String, ConceptNodeEntity> savedConcepts = new HashMap<>();

  @BeforeEach
  void setup() {
    service = new ConceptClusterService("http://localhost:1234", concepts, phrases, documents);
    ReflectionTestUtils.setField(service, "pipelineManager", manager);
    when(manager.getStoredPipelineConfiguration("unrelated-process", "en"))
        .thenReturn(
            Optional.of(
                new StoredPipelineConfiguration(
                    "unrelated-process",
                    "en",
                    new ServerInputBinding("source", "selected-alias"),
                    Map.of())));
    TextAdapterConfig config = mock(TextAdapterConfig.class);
    when(config.getId()).thenReturn("source");
    when(adapter.getConfig()).thenReturn(config);
    when(documents.findById(anyString()))
        .thenAnswer(i -> Optional.ofNullable(saved.get(i.getArgument(0))));
    when(documents.save(any()))
        .thenAnswer(i -> {
          DocumentNodeEntity d = i.getArgument(0);
          var r = d.toApiModel().getReference();
          saved.put(
              DocumentNodeEntity.identity(
                  new DocumentReference(r.getDataSourceId(), r.getIndex(), r.getDocumentId())),
              d);
          return d;
        });
    when(concepts.findByCorpusIdAndConceptId(anyString(), anyString()))
        .thenAnswer(i -> Optional.ofNullable(savedConcepts.get(i.getArgument(1))));
    when(concepts.save(any()))
        .thenAnswer(i -> {
          ConceptNodeEntity c = i.getArgument(0);
          savedConcepts.put(c.conceptId(), c);
          return c;
        });
  }

  PhraseDocumentObject doc(DocumentReference reference, int offset) {
    // Deliberately setter-built: constructor validation is not enough.
    PhraseDocumentObject d = new PhraseDocumentObject();
    d.setId("same-display-id");
    d.setReference(reference);
    d.setOffsets(Collections.singletonList(new Integer[] {offset, offset + 2}));
    return d;
  }

  ConceptGraphEntity graph(String phrase, PhraseDocumentObject... docs) {
    PhraseNodeObject p = new PhraseNodeObject();
    p.setId(phrase);
    p.setLabel(phrase);
    p.setDocuments(docs);
    ConceptGraphEntity g = new ConceptGraphEntity();
    g.setNodes(new PhraseNodeObject[] {p});
    g.setAdjacency(new AdjacencyObject[0]);
    return g;
  }

  void run(Map<String, ConceptGraphEntity> graphs) throws Exception {
    when(manager.getConceptGraphs(eq("unrelated-process"), any())).thenReturn(graphs);
    var pair =
        service.createSpecificGraphsInNeo4j(
            "unrelated-process",
            new ConceptClusterCreationDef()
                .graphIds(new ArrayList<>(graphs.keySet()))
                .phraseExclusions(List.of()),
            adapter);
    service.addToClusterProcesses(pair.getLeft(), pair.getRight());
    pair.getRight().join(3000);
    assertFalse(pair.getRight().isAlive());
  }

  @Test
  void tupleIsCollisionSafeAndExposesOriginalReference() {
    var a = new DocumentReference("s:😀", "i:1", "d:雪");
    var b = new DocumentReference("s", ":😀i:1", "d:雪");
    assertNotEquals(DocumentNodeEntity.identity(a), DocumentNodeEntity.identity(b));
    assertNotEquals(
        DocumentNodeEntity.identity(a),
        DocumentNodeEntity.identity(new DocumentReference("other", "i:1", "d:雪")));
    assertEquals(DocumentNodeEntity.identity(a), DocumentNodeEntity.identity(a));
    var api = new DocumentNodeEntity(a, "name").toApiModel();
    assertEquals("d:雪", api.getId());
    assertEquals("s:😀", api.getReference().getDataSourceId());
    assertEquals("i:1", api.getReference().getIndex());
  }

  @Test
  void exactHydrationOffsetsAndRepeatedImportPreserveOtherGraphRelationships() throws Exception {
    var a = new DocumentReference("source", "backing-a", "same-id");
    var b = new DocumentReference("source", "backing-b", "same-id");
    when(adapter.getDocument(a, true))
        .thenReturn(Optional.of(new Document().id("same-id").name("A")));
    when(adapter.getDocument(b, true))
        .thenReturn(Optional.of(new Document().id("same-id").name("B")));
    var first = graph("p1", doc(a, 1), doc(b, 10));
    run(Map.of("g1", first));
    assertNull(service.getImportFailure("unrelated-process"));
    assertEquals(2, saved.size());
    assertEquals("A", saved.get(DocumentNodeEntity.identity(a)).documentName());
    @SuppressWarnings("unchecked")
    Set<HasPhraseRelationship> bRelationships =
        (Set<HasPhraseRelationship>)
            ReflectionTestUtils.getField(
                saved.get(DocumentNodeEntity.identity(b)), "phraseRelationships");
    assertEquals(
        10,
        OffsetEntity.fromJsonString(bRelationships.iterator().next().getOffsets())
            .getOffsets()
            .getFirst()
            .getBegin());
    run(Map.of("g2", graph("p2", doc(a, 20))));
    run(Map.of("g1", first));
    var d = saved.get(DocumentNodeEntity.identity(a));
    assertEquals(2, d.documentPhrases().size());
    @SuppressWarnings("unchecked")
    Set<HasPhraseRelationship> relationships =
        (Set<HasPhraseRelationship>) ReflectionTestUtils.getField(d, "phraseRelationships");
    assertEquals(2, relationships.size());
    assertTrue(relationships.stream().anyMatch(r -> r.getOffsets().contains("20")));
    assertTrue(
        relationships.stream()
            .anyMatch(r -> r.getOffsets().contains("1") && !r.getOffsets().contains("10")));
    verify(adapter, times(3)).getDocument(a, true);
    verify(adapter, times(2)).getDocument(b, true);
    verify(adapter, never()).getDocumentById(anyString(), anyBoolean());
    verify(adapter, never()).forIndex(anyString());
    assertEquals(1, savedConcepts.get("g1").conceptPhrases().size());
  }

  @Test
  void detachedPersistedPhraseReusesRelationshipAndMergesOffsets() {
    var reference = new DocumentReference("source", "index", "id");
    var document = new DocumentNodeEntity(reference, "name");
    var original = new PhraseNodeEntity(null, false, "phrase", "p");
    var reloaded = new PhraseNodeEntity(null, false, "phrase", "p");
    ReflectionTestUtils.setField(original, "id", 42L);
    ReflectionTestUtils.setField(reloaded, "id", 42L);
    document.addPhrases(original, Collections.singletonList(new Integer[] {1, 3}));
    document.addPhrases(reloaded, Arrays.asList(new Integer[] {1, 3}, new Integer[] {7, 9}));
    @SuppressWarnings("unchecked")
    Set<HasPhraseRelationship> relationships =
        (Set<HasPhraseRelationship>) ReflectionTestUtils.getField(document, "phraseRelationships");
    assertEquals(1, relationships.size());
    assertEquals(
        2,
        OffsetEntity.fromJsonString(relationships.iterator().next().getOffsets())
            .getOffsets()
            .size());
  }

  @Test
  void missingDocumentFailsAllGraphsBeforeWritesAndIsReportedFailed() throws Exception {
    var a = new DocumentReference("source", "backing", "missing");
    when(adapter.getDocument(a, true)).thenReturn(Optional.empty());
    run(Map.of("g", graph("p", doc(a, 1))));
    verifyNoInteractions(concepts, phrases, documents);
    var api = new ConceptClusterApiDelegateImpl(mock(DocumentService.class), service);
    assertEquals(
        PipelineResponseStatus.FAILED,
        api.getConceptClusterProcess("unrelated-process").getBody().getStatus());
  }

  @Test
  void missingConflictingUploadAndWrongSourceRejectBeforeWrites() throws Exception {
    PhraseDocumentObject missing = new PhraseDocumentObject();
    missing.setId("id");
    PhraseDocumentObject zip = new PhraseDocumentObject();
    zip.setUploadReference(new UploadReference("upload", "entry"));
    PhraseDocumentObject conflict = doc(new DocumentReference("source", "i", "id"), 1);
    conflict.setUploadReference(new UploadReference("upload", "entry"));
    PhraseDocumentObject wrong = doc(new DocumentReference("wrong", "i", "id"), 1);
    for (var invalid : List.of(missing, zip, conflict, wrong)) {
      run(Map.of("g", graph("p", invalid)));
      assertNotNull(service.getImportFailure("unrelated-process"));
    }
    verifyNoInteractions(concepts, phrases, documents);
    verify(adapter, never()).getDocument(any(), anyBoolean());
  }

  @Test
  void missingAndZipBindingsFailBeforeAdapterResolutionOrWrites() {
    DocumentService documentService = mock(DocumentService.class);
    var api = new ConceptClusterApiDelegateImpl(documentService, service);
    when(manager.getStoredPipelineConfiguration("unrelated-process", "en"))
        .thenReturn(Optional.empty());
    assertEquals(
        PipelineResponseStatus.FAILED,
        api.createConceptClustersForPipelineId("unrelated-process", new ConceptClusterCreationDef())
            .getBody()
            .getStatus());
    when(manager.getStoredPipelineConfiguration("unrelated-process", "en"))
        .thenReturn(
            Optional.of(
                new StoredPipelineConfiguration(
                    "unrelated-process",
                    "en",
                    new StoredZipInputBinding("zip", "upload"),
                    Map.of())));
    assertEquals(
        PipelineResponseStatus.FAILED,
        api.createConceptClustersForPipelineId("unrelated-process", new ConceptClusterCreationDef())
            .getBody()
            .getStatus());
    verifyNoInteractions(documentService, concepts, phrases, documents);
  }

  @Test
  void adapterSourceMismatchFailsBeforeHydrationOrWrites() throws Exception {
    when(adapter.getConfig().getId()).thenReturn("different-source");
    run(Map.of("g", graph("p", doc(new DocumentReference("source", "i", "id"), 1))));
    assertNotNull(service.getImportFailure("unrelated-process"));
    verify(adapter, never()).getDocument(any(), anyBoolean());
    verifyNoInteractions(concepts, phrases, documents);
  }

  @Test
  void sharedReferenceAcrossPhrasesIsHydratedOnce() throws Exception {
    var reference = new DocumentReference("source", "backing", "id");
    when(adapter.getDocument(reference, true)).thenReturn(Optional.of(new Document().id("id")));
    var graph = graph("p1", doc(reference, 1));
    var other = graph("p2", doc(reference, 7));
    graph.setNodes(new PhraseNodeObject[] {graph.getNodes()[0], other.getNodes()[0]});
    run(Map.of("g", graph));
    assertNull(service.getImportFailure("unrelated-process"));
    verify(adapter).getDocument(reference, true);
    assertEquals(2, saved.get(DocumentNodeEntity.identity(reference)).documentPhrases().size());
  }

  @Test
  void adapterSelectedFromStoredSourceNotProcessName() throws Exception {
    DocumentService documentService = mock(DocumentService.class);
    when(documentService.getAdapterForDataSource("source")).thenReturn(adapter);
    when(manager.getConceptGraphs(anyString(), any())).thenReturn(Map.of());
    var api = new ConceptClusterApiDelegateImpl(documentService, service);
    api.createConceptClustersForPipelineId(
        "unrelated-process", new ConceptClusterCreationDef().graphIds(List.of()));
    service.getConceptClusterProcess("unrelated-process").join(3000);
    verify(documentService).getAdapterForDataSource("source");
    verify(documentService, never()).getAdapterForDataSource("unrelated-process");
  }
}
