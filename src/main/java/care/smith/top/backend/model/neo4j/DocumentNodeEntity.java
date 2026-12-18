package care.smith.top.backend.model.neo4j;

import care.smith.top.model.Document;
import care.smith.top.model.DocumentReference;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.neo4j.core.schema.*;

@Node("Document")
public class DocumentNodeEntity {

  @Id private final String referenceId;

  @Property("docId")
  private final String documentId;

  @Property("dataSourceId")
  private final String dataSourceId;

  @Property("index")
  private final String index;

  @Property("name")
  private final String documentName;

  @Relationship(type = "HAS_PHRASE", direction = Relationship.Direction.OUTGOING)
  private Set<HasPhraseRelationship> phraseRelationships;

  // Persistence must not invent provenance for legacy nodes.
  @PersistenceCreator
  public DocumentNodeEntity(
      String referenceId,
      String documentId,
      String dataSourceId,
      String index,
      String documentName,
      Set<HasPhraseRelationship> phraseRelationships) {
    this.referenceId = referenceId;
    this.documentId = documentId;
    this.dataSourceId = dataSourceId;
    this.index = index;
    this.documentName = documentName;
    this.phraseRelationships = phraseRelationships == null ? new HashSet<>() : phraseRelationships;
  }

  public DocumentNodeEntity(
      care.smith.top.top_document_query.adapter.DocumentReference reference, String documentName) {
    this(
        identity(reference),
        reference.documentId(),
        reference.dataSourceId(),
        reference.index(),
        documentName,
        new HashSet<>());
  }

  /** Lengths are Java UTF-16 code units; delimiters inside components are never ambiguous. */
  public static String identity(
      care.smith.top.top_document_query.adapter.DocumentReference reference) {
    Objects.requireNonNull(reference, "Server reference required");
    return component(reference.dataSourceId())
        + component(reference.index())
        + component(reference.documentId());
  }

  private static String component(String value) {
    if (value == null || value.isBlank())
      throw new IllegalArgumentException("Incomplete reference");
    return value.length() + ":" + value;
  }

  public care.smith.top.top_document_query.adapter.DocumentReference reference() {
    return new care.smith.top.top_document_query.adapter.DocumentReference(
        dataSourceId, index, documentId);
  }

  public String documentId() {
    return documentId;
  }

  public String documentName() {
    return documentName;
  }

  public Set<PhraseNodeEntity> documentPhrases() {
    return phraseRelationships.stream()
        .map(HasPhraseRelationship::getPhrase)
        .collect(Collectors.toSet());
  }

  public DocumentNodeEntity addPhrase(PhraseNodeEntity phraseNode) {
    this.phraseRelationships.add(new HasPhraseRelationship(phraseNode));
    return this;
  }

  public DocumentNodeEntity addPhrase(PhraseNodeEntity phraseNode, Integer begin, Integer end) {
    if (begin != null && end != null) {
      this.phraseRelationships.add(new HasPhraseRelationship(phraseNode, begin, end));
    } else {
      this.phraseRelationships.add(new HasPhraseRelationship(phraseNode));
    }
    return this;
  }

  public DocumentNodeEntity addPhrase(PhraseNodeEntity phraseNode, Integer[] offset) {
    if (offset == null || offset.length <= 1) {
      this.phraseRelationships.add(new HasPhraseRelationship(phraseNode));
    } else {
      this.phraseRelationships.add(
          new HasPhraseRelationship(phraseNode, Arrays.stream(offset).toList()));
    }
    return this;
  }

  public DocumentNodeEntity addPhrases(PhraseNodeEntity phraseNode, List<Integer[]> offsets) {
    if (offsets == null) {
      this.phraseRelationships.add(new HasPhraseRelationship(phraseNode));
    } else {
      List<List<Integer>> merged = new java.util.ArrayList<>();
      HasPhraseRelationship existing =
          phraseRelationships.stream()
              .filter(r ->
                  r.getPhrase() == phraseNode
                      || (phraseNode.id != null && Objects.equals(r.getPhrase().id, phraseNode.id)))
              .findFirst()
              .orElse(null);
      if (existing != null && existing.getOffsets() != null) {
        OffsetEntity.fromJsonString(existing.getOffsets())
            .getOffsets()
            .forEach(o -> merged.add(List.of(o.getBegin(), o.getEnd())));
      }
      offsets.stream().map(Arrays::asList).filter(o -> !merged.contains(o)).forEach(merged::add);
      if (existing != null) {
        // Retain SDN's relationship id: replacing it can create a second stored relationship
        // when the same document is also reachable through the loaded graph.
        existing.updateOffsets(merged);
      } else {
        this.phraseRelationships.add(new HasPhraseRelationship(phraseNode, merged));
      }
    }
    return this;
  }

  public DocumentNodeEntity removePhrase(PhraseNodeEntity phraseNode) {
    this.phraseRelationships.stream()
        .filter(r -> r.getPhrase().equals(phraseNode))
        .findFirst()
        .ifPresent(r -> this.phraseRelationships.remove(r));
    return this;
  }

  public Document toApiModel() {
    Document document = new Document().id(documentId).name(documentName);
    if (dataSourceId != null && index != null && documentId != null) {
      document.reference(
          new DocumentReference().dataSourceId(dataSourceId).index(index).documentId(documentId));
    }
    return document;
  }
}
