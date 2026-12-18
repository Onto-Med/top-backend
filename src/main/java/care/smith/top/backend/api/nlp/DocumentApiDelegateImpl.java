package care.smith.top.backend.api.nlp;

import static care.smith.top.top_document_query.util.NLPUtils.stringConformity;

import care.smith.top.backend.api.DocumentApiDelegate;
import care.smith.top.backend.service.nlp.DocumentService;
import care.smith.top.backend.service.nlp.PhraseService;
import care.smith.top.backend.util.ApiModelMapper;
import care.smith.top.backend.util.nlp.DocumentRepresentation;
import care.smith.top.model.Document;
import care.smith.top.model.DocumentGatheringMode;
import care.smith.top.model.DocumentImport;
import care.smith.top.model.DocumentPage;
import care.smith.top.top_document_query.adapter.DocumentReference;
import care.smith.top.top_document_query.adapter.TextAdapter;
import care.smith.top.top_document_query.elasticsearch.DocumentEntity;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.*;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

@Service
public class DocumentApiDelegateImpl implements DocumentApiDelegate {
  private final Logger LOGGER = Logger.getLogger(DocumentApiDelegateImpl.class.getName());
  @Autowired private PhraseService phraseService;
  @Autowired private HttpServletRequest request;
  private final DocumentService documentService;
  private final String COLOR_PRE = "$color::";
  private final String COLOR_AFTER = "::color$";

  public DocumentApiDelegateImpl(DocumentService documentService) {
    this.documentService = documentService;
  }

  @Override
  public ResponseEntity<DocumentPage> getDocuments(
      String dataSource,
      String index,
      String corpusId,
      String name,
      List<String> documentIds,
      List<String> phraseIds,
      List<String> conceptClusterIds,
      List<String> phraseText,
      DocumentGatheringMode gatheringMode,
      Boolean exemplarOnly,
      Integer page,
      List<String> include) {
    requireIndex(index);
    page -= 1;
    TextAdapter adapter;
    if ((phraseIds != null && !phraseIds.isEmpty())
        || (conceptClusterIds != null && !conceptClusterIds.isEmpty())
        || (phraseText != null && !phraseText.isEmpty())) {
      DocumentSelection.requireScalar(request, "corpusId", corpusId);
    }
    String sourceId = stringConformity(dataSource);
    try {
      adapter = documentService.getAdapterForDataSource(sourceId).forIndex(index);
    } catch (IllegalArgumentException e) {
      throw new InvalidDocumentSelectionException(e.getMessage());
    } catch (InstantiationException e) {
      LOGGER.severe("The text adapter '" + sourceId + "' could not be initialized.");
      return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
    }
    exemplarOnly = (exemplarOnly != null) ? exemplarOnly : false;

    // Neo4j filters are 'phraseIds', 'conceptClusterIds', 'phraseText'
    boolean neo4jFilterOn = false;
    Set<DocumentReference> finalReferences = new HashSet<>();
    if (phraseIds != null && !phraseIds.isEmpty()) {
      finalReferences.addAll(
          documentService
              .getDocumentsForPhraseIds(Set.copyOf(phraseIds), corpusId, exemplarOnly)
              .stream()
              .map(DocumentApiDelegateImpl::referenceOf)
              .collect(Collectors.toSet()));
      neo4jFilterOn = true;
    }
    if (conceptClusterIds != null && !conceptClusterIds.isEmpty()) {
      // 'gatheringMode' is only relevant for getting documents by 'conceptClusterIds'
      Set<DocumentReference> conceptClusterIdSet =
          documentService
              .getDocumentsForConceptIds(
                  Set.copyOf(conceptClusterIds), corpusId, exemplarOnly, gatheringMode)
              .stream()
              .map(DocumentApiDelegateImpl::referenceOf)
              .collect(Collectors.toSet());
      if (neo4jFilterOn) {
        finalReferences.retainAll(conceptClusterIdSet);
      } else {
        finalReferences.addAll(conceptClusterIdSet);
      }
      neo4jFilterOn = true;
    }
    if (phraseText != null && !phraseText.isEmpty()) {
      Set<DocumentReference> phraseTextSet =
          documentService
              .getDocumentsForPhraseTexts(Set.copyOf(phraseText), corpusId, exemplarOnly)
              .stream()
              .map(DocumentApiDelegateImpl::referenceOf)
              .collect(Collectors.toSet());
      if (neo4jFilterOn) {
        finalReferences.retainAll(phraseTextSet);
      } else {
        finalReferences.addAll(phraseTextSet);
      }
      neo4jFilterOn = true;
    }

    boolean esFilterOn = !(documentIds == null || documentIds.isEmpty());
    Page<Document> documentPage;
    try {
      if (!neo4jFilterOn && !esFilterOn) {
        if (name == null || name.trim().isEmpty()) {
          documentPage =
              adapter
                  .getAllIndexedDocumentsPaged(page, true)
                  .map(hit -> DocumentService.attachReference(hit.document(), hit.reference()));
        } else {
          // ToDo: wildcard '*' is hard-coded into ElasticSearchAdapter method, so right now 'name'
          // becomes 'name*'
          documentPage =
              adapter
                  .getIndexedDocumentsByNamePaged(name, page, true)
                  .map(hit -> DocumentService.attachReference(hit.document(), hit.reference()));
        }
      } else if (!neo4jFilterOn) {
        documentPage =
            adapter
                .getIndexedDocumentsByIdsPaged(Set.copyOf(documentIds), page, true)
                .map(hit -> DocumentService.attachReference(hit.document(), hit.reference()));
      } else {
        String selectedSource = adapter.getConfig().getId();
        finalReferences.removeIf(ref ->
            !selectedSource.equals(ref.dataSourceId())
                || (esFilterOn && !documentIds.contains(ref.documentId())));
        documentPage = documentService.getDocumentsForReferences(adapter, finalReferences, page);
      }
    } catch (IOException e) {
      LOGGER.fine("Server Instance could not be reached/queried.");
      return ResponseEntity.of(Optional.of(new DocumentPage()));
    } catch (ElasticsearchException e) {
      LOGGER.fine("Elasticsearch Server threw an exception: '" + e.getMessage() + "'.");
      if (Objects.equals(e.response().error().type(), "index_not_found_exception")) {
        LOGGER.finest("Index Not Found : '" + index + "'.");
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
      }
      return ResponseEntity.of(Optional.of(new DocumentPage()));
    }
    if (documentPage != null) {
      return ResponseEntity.ok(ApiModelMapper.toDocumentPage(documentPage));
    }
    return ResponseEntity.ok(new DocumentPage());
  }

  @Override
  public ResponseEntity<Document> getSingleDocumentById(
      String documentId,
      String dataSource,
      String index,
      String corpusId,
      List<String> highlightConcepts,
      List<String> offsets,
      List<String> include) {
    requireIndex(index);
    TextAdapter adapter;
    if (highlightConcepts != null && !highlightConcepts.isEmpty()) {
      DocumentSelection.requireScalar(request, "corpusId", corpusId);
    }
    String sourceId = stringConformity(dataSource);
    try {
      adapter = documentService.getAdapterForDataSource(sourceId);
    } catch (InstantiationException e) {
      LOGGER.severe("The text adapter '" + sourceId + "' could not be initialized.");
      return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
    }

    try {
      Document document;
      DocumentReference reference;
      try {
        reference = new DocumentReference(adapter.getConfig().getId(), index, documentId);
        document = adapter.getDocument(reference, false).orElseThrow();
        DocumentService.attachReference(document, reference);
      } catch (IllegalArgumentException e) {
        throw new InvalidDocumentSelectionException(e.getMessage());
      }
      if (highlightConcepts == null) highlightConcepts = new ArrayList<>();
      if (offsets == null) offsets = new ArrayList<>();

      DocumentRepresentation documentRepresentation =
          DocumentRepresentation.of(document).addHighlightForOffsetsFromString(offsets, 1);
      highlightConcepts.forEach(highlightString -> {
        String[] parsedString = parseHighlightString(highlightString);
        String conceptId = parsedString[0];
        String startTag = parsedString[1];
        String endTag = parsedString[2];
        documentRepresentation.addHighlightForCodePointOffsets(
            phraseService.getAllOffsetsForConceptInDocument(reference, corpusId, conceptId),
            startTag,
            endTag,
            0);
      });

      return ResponseEntity.ok(documentRepresentation.buildDocument());
    } catch (IOException e) {
      LOGGER.fine("Server Instance could not be reached/queried.");
      return ResponseEntity.of(Optional.ofNullable(DocumentEntity.nullDocument()));
    } catch (NoSuchElementException e) {
      LOGGER.fine(String.format("No document found with id: '%s'", documentId));
      return ResponseEntity.of(Optional.ofNullable(DocumentEntity.nullDocument()));
    }
  }

  @Override
  public ResponseEntity<DocumentPage> getDocumentsForQuery(
      String organisationId, String repositoryId, UUID queryId, Integer page) {
    page -= 1;
    TextAdapter adapter;
    try {
      adapter = documentService.getAdapterFromQuery(organisationId, repositoryId, queryId);
    } catch (NoSuchElementException e) {
      LOGGER.severe(
          String.format(
              "The text adapter for 'organisation: %s', 'repository: %s' and 'query: %s' could not"
                  + " be found.",
              organisationId, repositoryId, queryId.toString()));
      return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
    }
    try {
      return ResponseEntity.ok(
          ApiModelMapper.toDocumentPage(
              adapter.getDocumentsByIdsPaged(
                  documentService.getDocumentIdsForQuery(organisationId, repositoryId, queryId),
                  page,
                  true)));
    } catch (IOException e) {
      LOGGER.fine("Server Instance could not be reached/queried.");
      return ResponseEntity.ok(new DocumentPage());
    }
  }

  @Override
  @PreAuthorize("hasRole('ADMIN')")
  public ResponseEntity<DocumentImport> importDocuments(
      String dataSource, String index, String language, List<@Valid Document> documents) {
    requireIndex(index);
    String finalDataSource = stringConformity(dataSource);
    try {
      TextAdapter adapter = documentService.getAdapterForDataSource(finalDataSource);
      DocumentImport importResult =
          adapter.importDocuments(index, documents.toArray(new Document[0]), language);
      return ResponseEntity.ok(importResult);
    } catch (IllegalArgumentException e) {
      throw new InvalidDocumentSelectionException(e.getMessage());
    } catch (InstantiationException e) {
      LOGGER.severe("The text adapter '" + finalDataSource + "' could not be initialized.");
    }
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
  }

  private static DocumentReference referenceOf(Document document) {
    var ref =
        Objects.requireNonNull(document.getReference(), "Graph document reference is required");
    return new DocumentReference(ref.getDataSourceId(), ref.getIndex(), ref.getDocumentId());
  }

  private void requireIndex(String index) {
    DocumentSelection.requireScalar(request, "index", index);
  }

  private String[] parseHighlightString(String highlightString) {
    String conceptId;
    String[] colors;
    if (highlightString.startsWith(COLOR_PRE)) {
      colors =
          highlightString
              .substring(COLOR_PRE.length(), highlightString.lastIndexOf(COLOR_AFTER))
              .split("\\|");
      conceptId =
          highlightString.substring(
              highlightString.lastIndexOf(COLOR_AFTER) + COLOR_AFTER.length());
    } else {
      colors = new String[] {"yellow", "black"};
      conceptId = highlightString;
    }

    String colorBackgroundValue = colors[0];
    String colorForegroundValue = colors.length > 1 ? colors[1] : "black";
    return new String[] {
      conceptId,
      String.format(
          "<span style=\"background: %s; color: %s; padding: 2px; border-radius: 5px\">",
          colorBackgroundValue, colorForegroundValue),
      "</span>"
    };
  }
}
