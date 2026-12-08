package care.smith.top.backend.service.nlp;

import care.smith.top.backend.model.neo4j.OffsetEntity;
import care.smith.top.backend.model.neo4j.PhraseNodeEntity;
import care.smith.top.backend.repository.neo4j.PhraseDocumentRelationRepository;
import care.smith.top.backend.repository.neo4j.PhraseNodeRepository;
import care.smith.top.backend.service.ContentService;
import care.smith.top.backend.util.nlp.DocumentOffset;
import care.smith.top.model.Phrase;
import care.smith.top.top_document_query.adapter.DocumentReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.neo4j.cypherdsl.core.Cypher;
import org.neo4j.cypherdsl.core.Node;
import org.neo4j.cypherdsl.core.Statement;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

@Service
public class PhraseService implements ContentService {
  private final PhraseNodeRepository phraseRepository;
  private final PhraseDocumentRelationRepository relationRepository;

  public PhraseService(
      PhraseNodeRepository phraseRepository, PhraseDocumentRelationRepository relationRepository) {
    this.phraseRepository = phraseRepository;
    this.relationRepository = relationRepository;
  }

  static Statement phraseInConcept(String conceptId, String corpusId) {
    Node phrase = Cypher.node("Phrase").named("phrase");
    Node concept =
        Cypher.node("Concept")
            .withProperties(
                "conceptId", Cypher.literalOf(conceptId),
                "corpusId", Cypher.literalOf(corpusId))
            .named("concept");
    return Cypher.match(phrase.relationshipTo(concept, "IN_CONCEPT"))
        .returningDistinct(phrase)
        .build();
  }

  static Statement phraseWithText(String text) {
    Node phrase = Cypher.node("Phrase").named("phrase");
    return Cypher.match(phrase)
        .where(phrase.property("phrase").matches(String.format("(?i).*%s.*", text)))
        .returningDistinct(phrase)
        .build();
  }

  static Statement phraseWithTextExactMatch(String text) {
    Node phrase =
        Cypher.node("Phrase").withProperties("phrase", Cypher.literalOf(text)).named("phrase");
    return Cypher.match(phrase).returning(phrase).build();
  }

  static Statement phraseWithExactId(String phraseId, String corpusId) {
    Node concept =
        Cypher.node("Concept")
            .withProperties("corpusId", Cypher.literalOf(corpusId))
            .named("concept");
    Node phrase =
        Cypher.node("Phrase")
            .withProperties("phraseId", Cypher.literalOf(phraseId))
            .named("phrase");
    return Cypher.match(phrase.relationshipTo(concept, "IN_CONCEPT")).returning(phrase).build();
  }

  private final Function<PhraseNodeEntity, Phrase> phraseMapper =
      phraseNodeEntity ->
          new Phrase()
              .id(phraseNodeEntity.phraseId())
              .text(phraseNodeEntity.phraseText())
              .exemplar(phraseNodeEntity.exemplar())
              .attributes(phraseNodeEntity.phraseAttributes());

  @Override
  @Cacheable("phraseCount")
  public long count() {
    return phraseRepository.count();
  }

  @Cacheable("phraseByConcept")
  public List<Phrase> getPhrasesForConcept(String conceptId, String corpusId) {
    return phraseRepository.findAll(phraseInConcept(conceptId, corpusId)).stream()
        .map(phraseMapper)
        .collect(Collectors.toList());
  }

  public List<DocumentOffset> getAllOffsetsForConceptInDocument(
      DocumentReference reference, String corpusId, String conceptId) {
    return relationRepository
        .getPhraseRelationshipsByDocumentAndConcept(
            reference.documentId(),
            reference.dataSourceId(),
            reference.index(),
            corpusId,
            conceptId)
        .stream()
        .flatMap(r -> OffsetEntity.fromJsonString(r.getOffsets()).getOffsets().stream())
        .toList();
  }

  public List<Phrase> getAllPhrases() {
    return phraseRepository.findAll().stream().map(phraseMapper).collect(Collectors.toList());
  }

  public Optional<Phrase> getPhraseById(String phraseId, String corpusId) {
    return phraseRepository.findOne(phraseWithExactId(phraseId, corpusId)).map(phraseMapper);
  }

  public List<Phrase> getPhrasesByIds(List<String> phraseIds, String corpusId) {
    return phraseRepository.getPhrasesForIds(phraseIds, corpusId).stream()
        .map(phraseMapper)
        .collect(Collectors.toList());
  }

  public List<Phrase> getPhraseByText(String text, boolean exactMatch) {
    Collection<PhraseNodeEntity> phrases = new ArrayList<>();
    if (exactMatch) {
      Optional<PhraseNodeEntity> optionalPhrase =
          phraseRepository.findOne(phraseWithTextExactMatch(text));
      optionalPhrase.ifPresent(phrases::add);
    } else {
      phrases = phraseRepository.findAll(phraseWithText(text));
    }
    return phrases.stream().map(phraseMapper).collect(Collectors.toList());
  }

  public List<Phrase> getPhraseByExactText(String text) {
    return phraseRepository.findAll(phraseWithText(text)).stream()
        .map(phraseMapper)
        .collect(Collectors.toList());
  }

  public List<Phrase> getPhrasesForDocument(
      DocumentReference reference, String corpusId, Boolean mostImportantOnly) {
    return phraseRepository
        .getPhrasesForDocument(
            reference.documentId(),
            reference.dataSourceId(),
            reference.index(),
            corpusId,
            mostImportantOnly)
        .stream()
        .map(phraseMapper)
        .collect(Collectors.toList());
  }
}
