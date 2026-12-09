package care.smith.top.backend.nlp.api;

import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import care.smith.top.backend.api.nlp.DocumentApiDelegateImpl;
import care.smith.top.backend.service.nlp.DocumentService;
import care.smith.top.backend.util.AbstractNLPTest;
import care.smith.top.model.Document;
import care.smith.top.model.DocumentGatheringMode;
import care.smith.top.model.DocumentPage;
import care.smith.top.top_document_query.adapter.DocumentReference;
import care.smith.top.top_document_query.adapter.IndexedDocument;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.ResponseEntity;

class DocumentApiDelegateImplTest extends AbstractNLPTest {
  private static DocumentApiDelegateImpl documentApi;
  private static DocumentService service;
  private final String exampleDatasource = "exampledatasource";

  // This delegate uses mocks only; leave inherited container seed data untouched.
  @Override
  public void resetState() {}

  @BeforeAll
  static void setUp() throws IOException, InstantiationException {
    service = mockedDocumentService();
    var adapter = service.getAdapterForDataSource("exampledatasource");
    var config = new TextAdapterConfig();
    config.setId("exampledatasource");
    when(adapter.getConfig()).thenReturn(config);
    when(adapter.forIndex("index")).thenReturn(adapter);
    when(adapter.getAllIndexedDocumentsPaged(-1, true)).thenReturn(indexedPage(documents1_2));
    when(adapter.getIndexedDocumentsByNamePaged("Document", -1, true))
        .thenReturn(indexedPage(documents1_2));
    when(adapter.getIndexedDocumentsByIdsPaged(Set.of("d1"), -1, true))
        .thenReturn(indexedPage(documents1));
    documentApi = new DocumentApiDelegateImpl(service);
  }

  private static Page<IndexedDocument> indexedPage(Set<Document> documents) {
    return new PageImpl<>(
        documents.stream()
            .map(document -> {
              var reference = document.getReference();
              return new IndexedDocument(
                  new DocumentReference(
                      reference.getDataSourceId(), reference.getIndex(), reference.getDocumentId()),
                  document);
            })
            .toList());
  }

  @Test
  void getDocuments() throws IOException, InstantiationException {
    ResponseEntity<DocumentPage> response1 =
        documentApi.getDocuments(
            exampleDatasource,
            "index",
            exampleDatasource,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            0,
            null);
    Assertions.assertEquals(
        documents1_2, Set.copyOf(Objects.requireNonNull(response1.getBody()).getContent()));

    ResponseEntity<DocumentPage> response2 =
        documentApi.getDocuments(
            exampleDatasource,
            "index",
            exampleDatasource,
            "Document",
            null,
            null,
            null,
            null,
            null,
            null,
            0,
            null);
    Assertions.assertEquals(
        documents1_2, Set.copyOf(Objects.requireNonNull(response2.getBody()).getContent()));

    ResponseEntity<DocumentPage> response3 =
        documentApi.getDocuments(
            exampleDatasource,
            "index",
            exampleDatasource,
            null,
            List.of("d1"),
            null,
            null,
            null,
            null,
            null,
            0,
            null);
    Assertions.assertEquals(
        documents1, Set.copyOf(Objects.requireNonNull(response3.getBody()).getContent()));

    ResponseEntity<DocumentPage> response4 =
        documentApi.getDocuments(
            exampleDatasource,
            "index",
            exampleDatasource,
            null,
            null,
            List.of("p1", "p2"),
            null,
            null,
            null,
            null,
            0,
            null);
    Assertions.assertEquals(
        documents1_2, Set.copyOf(Objects.requireNonNull(response4.getBody()).getContent()));

    ResponseEntity<DocumentPage> response5 =
        documentApi.getDocuments(
            exampleDatasource,
            "index",
            exampleDatasource,
            null,
            null,
            List.of("p1", "p2"),
            null,
            null,
            null,
            true,
            0,
            null);
    Assertions.assertEquals(
        documents2, Set.copyOf(Objects.requireNonNull(response5.getBody()).getContent()));

    ResponseEntity<DocumentPage> response6 =
        documentApi.getDocuments(
            exampleDatasource,
            "index",
            exampleDatasource,
            null,
            null,
            null,
            List.of("c1", "c2"),
            null,
            DocumentGatheringMode.INTERSECTION,
            null,
            0,
            null);
    Assertions.assertEquals(
        documents2, Set.copyOf(Objects.requireNonNull(response6.getBody()).getContent()));

    ResponseEntity<DocumentPage> response7 =
        documentApi.getDocuments(
            exampleDatasource,
            "index",
            exampleDatasource,
            null,
            List.of("d1"),
            null,
            List.of("c1", "c2"),
            null,
            DocumentGatheringMode.UNION,
            null,
            0,
            null);
    Assertions.assertEquals(
        documents1, Set.copyOf(Objects.requireNonNull(response7.getBody()).getContent()));

    var adapter = service.getAdapterForDataSource(exampleDatasource);
    var reference1 = new DocumentReference(exampleDatasource, "index", "d1");
    var reference2 = new DocumentReference(exampleDatasource, "index", "d2");
    verify(service).getDocumentsForReferences(adapter, Set.of(reference1, reference2), -1);
    verify(service, times(2)).getDocumentsForReferences(adapter, Set.of(reference2), -1);
    verify(service).getDocumentsForReferences(adapter, Set.of(reference1), -1);
    // Explicit non-graph ID filters also retain concrete hit provenance.
    verify(adapter).getIndexedDocumentsByIdsPaged(Set.of("d1"), -1, true);
  }

  @Test
  void getSingleDocumentById() {
    ResponseEntity<Document> response1 =
        documentApi.getSingleDocumentById("d1", exampleDatasource, "index", null, null, null, null);
    Assertions.assertEquals(documents1, Set.of(Objects.requireNonNull(response1.getBody())));
    ResponseEntity<Document> response2 =
        documentApi.getSingleDocumentById("d2", exampleDatasource, "index", null, null, null, null);
    Assertions.assertEquals(documents2, Set.of(Objects.requireNonNull(response2.getBody())));
  }
}
