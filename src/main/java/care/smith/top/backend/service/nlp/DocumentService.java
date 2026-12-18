package care.smith.top.backend.service.nlp;

import care.smith.top.backend.model.neo4j.DocumentNodeEntity;
import care.smith.top.backend.repository.neo4j.DocumentNodeRepository;
import care.smith.top.backend.service.ContentService;
import care.smith.top.model.Document;
import care.smith.top.model.DocumentGatheringMode;
import care.smith.top.top_document_query.adapter.DocumentReference;
import care.smith.top.top_document_query.adapter.TextAdapter;
import care.smith.top.top_document_query.adapter.elasticsearch.ElasticsearchAdapter;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

@Service
public class DocumentService implements ContentService {
  private DocumentNodeRepository documentNodeRepository;
  private DocumentQueryService documentQueryService;

  public DocumentService(
      DocumentNodeRepository documentNodeRepository, DocumentQueryService documentQueryService) {
    this.documentNodeRepository = documentNodeRepository;
    this.documentQueryService = documentQueryService;
  }

  public void setDocumentQueryService(DocumentQueryService documentQueryService) {
    this.documentQueryService = documentQueryService;
  }

  public void setDocumentNodeRepository(DocumentNodeRepository documentNodeRepository) {
    this.documentNodeRepository = documentNodeRepository;
  }

  public DocumentNodeRepository getDocumentNodeRepository() {
    return documentNodeRepository;
  }

  public DocumentQueryService getDocumentQueryService() {
    return documentQueryService;
  }

  @Cacheable("documentCount")
  public long count() {
    return documentNodeRepository.count();
  }

  public long textAdaptersDocumentCount() {
    return getDocumentQueryService().getTextAdapterConfigs().stream()
        .map(c -> {
          try {
            TextAdapter adapter = TextAdapter.getInstance(c);
            return adapter.count();
          } catch (Exception e) {
            return 0L;
          }
        })
        .filter(Objects::nonNull)
        .mapToLong(Long::longValue)
        .reduce(Long::sum)
        .orElse(0L);
  }

  public List<Document> getDocumentsForConceptIds(
      Set<String> conceptIds, String corpusId, Boolean exemplarOnly) {
    if (conceptIds == null || conceptIds.isEmpty()) {
      return List.of();
    }
    return getDocumentNodeRepository()
        .getDocumentsForConceptIds(conceptIds, corpusId, exemplarOnly)
        .stream()
        .map(DocumentNodeEntity::toApiModel)
        .collect(Collectors.toList());
  }

  public List<Document> getDocumentsForConceptIds(
      Set<String> conceptIds,
      String corpusId,
      Boolean exemplarOnly,
      DocumentGatheringMode gatheringMode) {
    if (conceptIds == null || conceptIds.isEmpty()) {
      return List.of();
    }

    gatheringMode = (gatheringMode != null) ? gatheringMode : DocumentGatheringMode.UNION;

    if (Objects.equals(gatheringMode, DocumentGatheringMode.INTERSECTION)) {
      Map<DocumentReference, DocumentNodeEntity> hashMapDocuments = new HashMap<>();
      List<Set<DocumentReference>> listOfSets = new ArrayList<>();
      conceptIds.forEach(conceptId -> {
        List<DocumentNodeEntity> dneList =
            getDocumentNodeRepository()
                .getDocumentsForConceptIds(Set.of(conceptId), corpusId, exemplarOnly);
        listOfSets.add(
            dneList.stream().map(DocumentNodeEntity::reference).collect(Collectors.toSet()));
        dneList.forEach(dne -> hashMapDocuments.put(dne.reference(), dne));
      });
      return listOfSets.stream()
          .skip(1)
          .collect(() -> listOfSets.get(0), Set::retainAll, Set::retainAll)
          .stream()
          .map(hashMapDocuments::get)
          .map(DocumentNodeEntity::toApiModel)
          .collect(Collectors.toList());
    } else if (Objects.equals(gatheringMode, DocumentGatheringMode.EXCLUSIVE)) {
      return getDocumentNodeRepository()
          .getDocumentsForConceptIds(
              Collections.singleton(conceptIds.iterator().next()), corpusId, exemplarOnly)
          .stream()
          .map(DocumentNodeEntity::toApiModel)
          .collect(Collectors.toList());
    } else {
      return getDocumentNodeRepository()
          .getDocumentsForConceptIds(conceptIds, corpusId, exemplarOnly)
          .stream()
          .map(DocumentNodeEntity::toApiModel)
          .collect(Collectors.toList());
    }
  }

  public List<Document> getDocumentsForPhraseIds(
      Set<String> phraseIds, String corpusId, Boolean exemplarOnly) {
    if (phraseIds == null || phraseIds.isEmpty()) {
      return List.of();
    }
    return getDocumentNodeRepository()
        .getDocumentsForPhraseIds(phraseIds, corpusId, exemplarOnly)
        .stream()
        .map(DocumentNodeEntity::toApiModel)
        .collect(Collectors.toList());
  }

  public List<Document> getDocumentsForPhraseTexts(
      Set<String> phraseTexts, String corpusId, Boolean exemplarOnly) {
    if (phraseTexts == null || phraseTexts.isEmpty()) {
      return List.of();
    }
    return getDocumentNodeRepository()
        .getDocumentsForPhrasesText(phraseTexts, corpusId, exemplarOnly)
        .stream()
        .map(DocumentNodeEntity::toApiModel)
        .collect(Collectors.toList());
  }

  /**
   * Query exact tuples inside the caller's already-selected, configured adapter scope. Filtering in
   * Elasticsearch (not after paging) keeps totals and page boundaries exact.
   */
  public Page<Document> getDocumentsForReferences(
      TextAdapter adapter, Set<DocumentReference> references, int page) throws IOException {
    if (references.isEmpty()) {
      return Page.empty(PageRequest.of(page, adapter.getConfig().getBatchSize()));
    }
    if (!(adapter instanceof ElasticsearchAdapter es)) {
      throw new UnsupportedOperationException("Exact-reference listing requires Elasticsearch");
    }
    // Group IDs only within each concrete index, never across indices. This avoids one Boolean
    // clause per document while retaining exact tuple identity and the adapter's selected scope.
    var idsByIndex =
        references.stream()
            .filter(ref -> adapter.getConfig().getId().equals(ref.dataSourceId()))
            .collect(
                Collectors.groupingBy(
                    DocumentReference::index,
                    Collectors.mapping(DocumentReference::documentId, Collectors.toList())));
    var clauses =
        idsByIndex.entrySet().stream()
            .map(entry ->
                Query.of(q ->
                    q.bool(b ->
                        b.filter(f -> f.term(t -> t.field("_index").value(entry.getKey())))
                            .filter(f -> f.ids(i -> i.values(entry.getValue()))))))
            .toList();
    if (clauses.isEmpty()) {
      return Page.empty(PageRequest.of(page, adapter.getConfig().getBatchSize()));
    }
    var query = Query.of(q -> q.bool(b -> b.should(clauses).minimumShouldMatch("1")));
    return es.searchIndexedDocuments(query, page, true)
        .map(hit -> attachReference(hit.document(), hit.reference()));
  }

  public static Document attachReference(Document document, DocumentReference reference) {
    return document
        .id(reference.documentId())
        .reference(
            new care.smith.top.model.DocumentReference()
                .dataSourceId(reference.dataSourceId())
                .index(reference.index())
                .documentId(reference.documentId()));
  }

  @Cacheable("dataSourceAdapter")
  public TextAdapter getAdapterForDataSource(String dataSource) throws InstantiationException {
    return TextAdapter.getInstance(
        getDocumentQueryService().getTextAdapterConfig(dataSource).orElseThrow());
  }

  @Cacheable("queryAdapter")
  public TextAdapter getAdapterFromQuery(String organisationId, String repositoryId, UUID queryId)
      throws NoSuchElementException {
    return getDocumentQueryService()
        .getTextAdapter(organisationId, repositoryId, queryId)
        .orElseThrow();
  }

  public List<String> getDocumentIdsForQuery(
      String organisationId, String repositoryId, UUID queryId) throws IOException {
    return new ArrayList<>(
        getDocumentQueryService()
            .getDocumentIdsAndOffsets(organisationId, repositoryId, queryId)
            .keySet());
  }
}
