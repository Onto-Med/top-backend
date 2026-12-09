package care.smith.top.backend.nlp.service;

import static org.junit.jupiter.api.Assertions.*;

import care.smith.top.backend.model.neo4j.DocumentNodeEntity;
import care.smith.top.backend.model.neo4j.OffsetEntity;
import care.smith.top.backend.service.nlp.DocumentService;
import care.smith.top.backend.util.AbstractNLPTest;
import care.smith.top.model.Document;
import care.smith.top.model.DocumentGatheringMode;
import care.smith.top.top_document_query.adapter.DocumentReference;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.springframework.beans.factory.annotation.Autowired;

/** Real repository joins; all writes are scoped by a fresh UUID and cleaned up after each test. */
class ExactDocumentJoinContainerTest extends AbstractNLPTest {
  @Autowired private Driver driver;
  private String fixturePrefix;

  @AfterEach
  void removeFixture() {
    removeGraphFixture(fixturePrefix);
  }

  // These tests need no JPA fixtures and must not invoke the inherited JPA data reset.
  @Override
  public void resetState() {}

  private record Fixture(
      String prefix, String corpus, String otherCorpus, List<DocumentReference> references) {
    String concept(int i) {
      return prefix + "-concept-" + i;
    }

    String phrase(int i) {
      return prefix + "-phrase-" + i;
    }

    String shared() {
      return prefix + "-shared";
    }
  }

  private Fixture fixture() {
    String prefix = "join-" + UUID.randomUUID();
    fixturePrefix = prefix;
    String source = prefix + "-source";
    String index = prefix + "-index";
    String id = prefix + "-id";
    var f =
        new Fixture(
            prefix,
            prefix + "-pipeline",
            prefix + "-other-pipeline",
            List.of(
                new DocumentReference(source, index, id),
                new DocumentReference(source, index + "-other", id),
                new DocumentReference(source + "-other", index, id),
                new DocumentReference(source, index, id + "-other")));
    try (var session = driver.session()) {
      for (int i = 0; i < f.references().size(); i++) {
        var ref = f.references().get(i);
        session
            .run(
                "CREATE (:Document {referenceId: $key, docId: $id, dataSourceId: $source, "
                    + "index: $index, name: $name})",
                Map.of(
                    "key",
                    DocumentNodeEntity.identity(ref),
                    "id",
                    ref.documentId(),
                    "source",
                    ref.dataSourceId(),
                    "index",
                    ref.index(),
                    "name",
                    prefix))
            .consume();
        link(f, ref, f.corpus(), f.concept(i), f.phrase(i), i * 10, i % 2 == 0);
      }
      // Same document, concept ID and phrase ID in an unrelated corpus, distinct offsets/text.
      link(f, f.references().getFirst(), f.otherCorpus(), f.concept(0), f.phrase(0), 90, true);
      session
          .run(
              "CREATE (c:Concept {conceptId: $concept, corpusId: $corpus, labels: [$label]}) "
                  + "CREATE (p:Phrase {phraseId: $concept, phrase: $label, exemplar: true, attributes: []}) "
                  + "CREATE (p)-[:IN_CONCEPT]->(c)",
              Map.of("concept", f.shared(), "corpus", f.corpus(), "label", f.shared()))
          .consume();
      for (int i = 0; i < f.references().size(); i++) {
        session
            .run(
                "MATCH (d:Document {referenceId: $key}), (p:Phrase {phraseId: $phrase}) "
                    + "CREATE (d)-[:HAS_PHRASE {offsets: $offsets}]->(p)",
                Map.of(
                    "key",
                    DocumentNodeEntity.identity(f.references().get(i)),
                    "phrase",
                    f.shared(),
                    "offsets",
                    new OffsetEntity().addOffset(100 + i * 10, 103 + i * 10).toJsonString()))
            .consume();
      }
    }
    return f;
  }

  private void link(
      Fixture f,
      DocumentReference ref,
      String corpus,
      String concept,
      String phrase,
      int begin,
      boolean exemplar) {
    try (var session = driver.session()) {
      session
          .run(
              "MATCH (d:Document {referenceId: $key}) "
                  + "CREATE (c:Concept {conceptId: $concept, corpusId: $corpus, labels: [$label]}) "
                  + "CREATE (p:Phrase {phraseId: $phrase, phrase: $label, exemplar: $exemplar, attributes: []}) "
                  + "CREATE (d)-[:HAS_PHRASE {offsets: $offsets}]->(p)-[:IN_CONCEPT]->(c)",
              Map.of(
                  "key",
                  DocumentNodeEntity.identity(ref),
                  "concept",
                  concept,
                  "corpus",
                  corpus,
                  "phrase",
                  phrase,
                  "label",
                  corpus + "-" + phrase,
                  "exemplar",
                  exemplar,
                  "offsets",
                  new OffsetEntity().addOffset(begin, begin + 3).toJsonString()))
          .consume();
    }
  }

  @Test
  void exactPhrasesClustersAndOffsetsAreIsolatedAcrossEveryReferenceComponentAndCorpus() {
    var f = fixture();
    for (int i = 0; i < f.references().size(); i++) {
      var ref = f.references().get(i);
      assertTrue(
          documentNodeRepository.documentNodeExists(
              ref.documentId(), ref.dataSourceId(), ref.index()));
      var expectedPhrases = Set.of(f.phrase(i), f.shared());
      assertEquals(
          expectedPhrases,
          phraseRepository
              .getPhrasesForDocument(
                  ref.documentId(), ref.dataSourceId(), ref.index(), f.corpus(), false)
              .stream()
              .map(p -> p.phraseId())
              .collect(Collectors.toSet()));
      var expectedConcepts = Set.of(f.concept(i), f.shared());
      assertEquals(
          expectedConcepts,
          conceptClusterNodeRepository
              .getConceptNodesByDocumentIdAndCorpusId(
                  ref.documentId(), ref.dataSourceId(), ref.index(), f.corpus())
              .stream()
              .map(c -> c.conceptId())
              .collect(Collectors.toSet()));
      var offsets = phraseService.getAllOffsetsForConceptInDocument(ref, f.corpus(), f.concept(i));
      assertEquals(1, offsets.size());
      assertEquals(i * 10, offsets.getFirst().getBegin());
      assertEquals(i * 10 + 3, offsets.getFirst().getEnd());
      // Same concept/phrase is linked to every colliding reference: only this tuple's offset may
      // return.
      var sharedOffsets =
          phraseService.getAllOffsetsForConceptInDocument(ref, f.corpus(), f.shared());
      assertEquals(1, sharedOffsets.size());
      assertEquals(100 + i * 10, sharedOffsets.getFirst().getBegin());
      assertEquals(103 + i * 10, sharedOffsets.getFirst().getEnd());
      assertTrue(
          conceptClusterNodeRepository
              .getConceptNodesByDocumentIdAndCorpusId(
                  ref.documentId(), ref.dataSourceId(), ref.index(), f.corpus())
              .stream()
              .allMatch(c -> f.corpus().equals(c.corpusId())));
      assertTrue(
          phraseService
              .getAllOffsetsForConceptInDocument(ref, f.corpus(), f.concept((i + 1) % 4))
              .isEmpty());
    }
    var ref = f.references().getFirst();
    assertEquals(
        List.of(f.otherCorpus()),
        conceptClusterNodeRepository
            .getConceptNodesByDocumentIdAndCorpusId(
                ref.documentId(), ref.dataSourceId(), ref.index(), f.otherCorpus())
            .stream()
            .map(c -> c.corpusId())
            .toList());
    assertEquals(
        90,
        phraseService
            .getAllOffsetsForConceptInDocument(ref, f.otherCorpus(), f.concept(0))
            .getFirst()
            .getBegin());
    assertEquals(
        List.of(f.otherCorpus() + "-" + f.phrase(0)),
        phraseRepository
            .getPhrasesForDocument(
                ref.documentId(), ref.dataSourceId(), ref.index(), f.otherCorpus(), false)
            .stream()
            .map(p -> p.phraseText())
            .toList());
    assertTrue(
        phraseRepository
            .getPhrasesForDocument(
                ref.documentId(),
                ref.dataSourceId(),
                ref.index(),
                f.prefix() + "-missing-corpus",
                false)
            .isEmpty());
    assertFalse(
        documentNodeRepository.documentNodeExists(
            ref.documentId(), ref.dataSourceId(), "missing-" + f.prefix()));
    assertEquals(
        Set.of(f.shared()),
        phraseRepository
            .getPhrasesForDocument(
                f.references().get(1).documentId(),
                ref.dataSourceId(),
                f.references().get(1).index(),
                f.corpus(),
                true)
            .stream()
            .map(p -> p.phraseId())
            .collect(Collectors.toSet()));
  }

  @Test
  void graphListingsPreserveReferencesAndUnionIntersectionDoNotCollapseEqualIds() {
    var f = fixture();
    var service = new DocumentService(documentNodeRepository, null);
    assertEquals(
        Set.copyOf(f.references().subList(0, 2)),
        references(
            service.getDocumentsForConceptIds(
                Set.of(f.concept(0), f.concept(1)),
                f.corpus(),
                false,
                DocumentGatheringMode.UNION)));
    assertTrue(
        service
            .getDocumentsForConceptIds(
                Set.of(f.concept(0), f.concept(1)),
                f.corpus(),
                false,
                DocumentGatheringMode.INTERSECTION)
            .isEmpty());
    assertEquals(
        Set.of(f.references().getFirst()),
        references(
            service.getDocumentsForConceptIds(
                Set.of(f.concept(0), f.shared()),
                f.corpus(),
                false,
                DocumentGatheringMode.INTERSECTION)));
    assertEquals(
        Set.copyOf(f.references()),
        references(
            service.getDocumentsForConceptIds(
                Set.of(f.concept(0), f.concept(1), f.concept(2), f.concept(3)),
                f.corpus(),
                false)));
    assertEquals(
        Set.of(f.references().get(2)),
        references(service.getDocumentsForPhraseIds(Set.of(f.phrase(2)), f.corpus(), false)));
    assertEquals(
        Set.of(f.references().get(3)),
        references(
            service.getDocumentsForPhraseTexts(
                Set.of(f.corpus() + "-" + f.phrase(3)), f.corpus(), false)));
    assertEquals(
        Set.of(f.references().getFirst()),
        references(service.getDocumentsForPhraseIds(Set.of(f.phrase(0)), f.otherCorpus(), false)));
  }

  @Test
  void pureGraphQueriesRemainCorpusScopedWithoutDocumentSelection() {
    var f = fixture();
    assertTrue(conceptClusterNodeRepository.conceptNodeExists(f.corpus(), f.concept(0)));
    assertTrue(phraseRepository.phraseNodeExists(f.phrase(0), f.otherCorpus()));
    assertEquals(
        List.of(f.corpus() + "-" + f.phrase(0)),
        phraseRepository.getPhrasesForIds(List.of(f.phrase(0)), f.corpus()).stream()
            .map(p -> p.phraseText())
            .toList());
    assertEquals(
        List.of(f.otherCorpus() + "-" + f.phrase(0)),
        phraseRepository.getPhrasesForIds(List.of(f.phrase(0)), f.otherCorpus()).stream()
            .map(p -> p.phraseText())
            .toList());
    assertEquals(
        List.of(f.concept(0)),
        conceptClusterNodeRepository
            .getConceptNodesByLabelsAndCorpusId(List.of(f.corpus() + "-" + f.phrase(0)), f.corpus())
            .stream()
            .map(c -> c.conceptId())
            .toList());
    assertEquals(
        List.of(f.concept(0)),
        conceptClusterNodeRepository
            .getConceptNodesByPhrasesAndCorpusId(List.of(f.phrase(0)), f.otherCorpus())
            .stream()
            .map(c -> c.conceptId())
            .toList());
    assertTrue(
        conceptClusterNodeRepository
            .getCorpusIds()
            .containsAll(List.of(f.corpus(), f.otherCorpus())));
  }

  private Set<DocumentReference> references(List<Document> documents) {
    return documents.stream()
        .map(Document::getReference)
        .map(r -> new DocumentReference(r.getDataSourceId(), r.getIndex(), r.getDocumentId()))
        .collect(Collectors.toSet());
  }
}
