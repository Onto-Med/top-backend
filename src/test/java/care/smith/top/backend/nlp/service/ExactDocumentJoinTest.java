package care.smith.top.backend.nlp.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import care.smith.top.backend.model.neo4j.*;
import care.smith.top.backend.repository.neo4j.*;
import care.smith.top.backend.service.nlp.*;
import care.smith.top.model.DocumentGatheringMode;
import care.smith.top.top_document_query.adapter.DocumentReference;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.data.neo4j.repository.query.Query;
import org.springframework.test.util.ReflectionTestUtils;

class ExactDocumentJoinTest {
  @Test
  void phraseClusterAndOffsetServicesPassAllReferenceComponentsAndSeparateCorpus() {
    var phraseRepository = mock(PhraseNodeRepository.class);
    var relations = mock(PhraseDocumentRelationRepository.class);
    var conceptRepository = mock(ConceptClusterNodeRepository.class);
    var phrases = new PhraseService(phraseRepository, relations);
    var clusters = mock(ConceptClusterService.class, CALLS_REAL_METHODS);
    ReflectionTestUtils.setField(clusters, "conceptNodeRepository", conceptRepository);
    ReflectionTestUtils.setField(clusters, "pageSize", 10);
    for (DocumentReference reference :
        List.of(
            new DocumentReference("source-a", "index-a", "same-id"),
            new DocumentReference("source-a", "index-b", "same-id"),
            new DocumentReference("source-b", "index-a", "same-id"))) {
      var phrase =
          new PhraseNodeEntity(List.of(), false, reference.index(), reference.dataSourceId());
      when(phraseRepository.getPhrasesForDocument(
              "same-id", reference.dataSourceId(), reference.index(), "pipeline", false))
          .thenReturn(List.of(phrase));
      when(relations.getPhraseRelationshipsByDocumentAndConcept(
              "same-id", reference.dataSourceId(), reference.index(), "pipeline", "concept"))
          .thenReturn(List.of(new HasPhraseRelationship(phrase, 3, 5)));
      when(conceptRepository.getConceptNodesByDocumentIdAndCorpusId(
              "same-id", reference.dataSourceId(), reference.index(), "pipeline"))
          .thenReturn(List.of(new ConceptNodeEntity("concept", "pipeline", List.of(), Set.of())));
      assertEquals(
          reference.index(),
          phrases.getPhrasesForDocument(reference, "pipeline", false).getFirst().getText());
      assertEquals(
          3,
          phrases
              .getAllOffsetsForConceptInDocument(reference, "pipeline", "concept")
              .getFirst()
              .getBegin());
      assertEquals(
          "concept",
          clusters.conceptsByDocumentId(reference, "pipeline", 1).getContent().getFirst().getId());
      verify(phraseRepository)
          .getPhrasesForDocument(
              "same-id", reference.dataSourceId(), reference.index(), "pipeline", false);
      verify(relations)
          .getPhraseRelationshipsByDocumentAndConcept(
              "same-id", reference.dataSourceId(), reference.index(), "pipeline", "concept");
      verify(conceptRepository)
          .getConceptNodesByDocumentIdAndCorpusId(
              "same-id", reference.dataSourceId(), reference.index(), "pipeline");
    }
  }

  @Test
  void intersectionUsesReferencesNotBareIds() {
    var repository = mock(DocumentNodeRepository.class);
    var service = new DocumentService(repository, null);
    var first =
        new DocumentNodeEntity(new DocumentReference("source", "first", "same-id"), "first");
    var second =
        new DocumentNodeEntity(new DocumentReference("source", "second", "same-id"), "second");
    var otherSource =
        new DocumentNodeEntity(new DocumentReference("other", "first", "same-id"), "other");
    when(repository.getDocumentsForConceptIds(Set.of("a"), "unrelated-corpus", false))
        .thenReturn(List.of(first));
    when(repository.getDocumentsForConceptIds(Set.of("b"), "unrelated-corpus", false))
        .thenReturn(List.of(second, otherSource));
    assertTrue(
        service
            .getDocumentsForConceptIds(
                Set.of("a", "b"), "unrelated-corpus", false, DocumentGatheringMode.INTERSECTION)
            .isEmpty());
    when(repository.getDocumentsForConceptIds(Set.of("b"), "unrelated-corpus", false))
        .thenReturn(List.of(first, second, otherSource));
    var result =
        service.getDocumentsForConceptIds(
            Set.of("a", "b"), "unrelated-corpus", false, DocumentGatheringMode.INTERSECTION);
    assertEquals(1, result.size());
    assertEquals("source", result.getFirst().getReference().getDataSourceId());
    assertEquals("first", result.getFirst().getReference().getIndex());
    assertEquals("same-id", result.getFirst().getReference().getDocumentId());
  }

  @Test
  void documentQueriesContainEveryIdentityPredicateAndGraphQueriesContainCorpus() throws Exception {
    for (Class<?> repository :
        List.of(
            DocumentNodeRepository.class,
            PhraseNodeRepository.class,
            ConceptClusterNodeRepository.class,
            PhraseDocumentRelationRepository.class)) {
      for (var method : repository.getDeclaredMethods()) {
        var annotation = method.getAnnotation(Query.class);
        if (annotation == null || !annotation.value().contains("$documentId")) continue;
        String query = annotation.value();
        assertTrue(query.contains("$dataSourceId"), method.toString());
        assertTrue(query.contains("$index"), method.toString());
        if (repository != DocumentNodeRepository.class) {
          assertTrue(query.contains("$corpusId"), method.toString());
        }
      }
    }
  }
}
