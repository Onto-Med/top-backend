package care.smith.top.backend.nlp.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import care.smith.top.backend.api.nlp.DocumentApiDelegateImpl;
import care.smith.top.backend.service.nlp.DocumentService;
import care.smith.top.model.*;
import care.smith.top.top_document_query.adapter.TextAdapter;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;

class DocumentListingProvenanceTest {
  private Document graph(String source, String index, String esId) {
    return new Document()
        .id("business-id")
        .reference(new DocumentReference().dataSourceId(source).index(index).documentId(esId));
  }

  @Test
  void intersectsFullReferencesThenFiltersSourceAndExplicitEsIdsBeforePaging() throws Exception {
    DocumentService service = mock(DocumentService.class);
    TextAdapter root = mock(TextAdapter.class), selected = mock(TextAdapter.class);
    TextAdapterConfig config = new TextAdapterConfig();
    config.setId("source-a");
    when(service.getAdapterForDataSource("source-a")).thenReturn(root);
    when(root.forIndex("allowed-alias")).thenReturn(selected);
    when(selected.getConfig()).thenReturn(config);
    Document a = graph("source-a", "backing-a", "same");
    Document b = graph("source-a", "backing-b", "same");
    Document otherSource = graph("source-b", "backing-a", "same");
    Document unwantedId = graph("source-a", "backing-a", "other");
    when(service.getDocumentsForPhraseIds(Set.of("phrase"), "unrelated-corpus", false))
        .thenReturn(List.of(a, b, otherSource, unwantedId));
    when(service.getDocumentsForConceptIds(
            Set.of("concept"), "unrelated-corpus", false, DocumentGatheringMode.INTERSECTION))
        .thenReturn(List.of(b, otherSource, unwantedId));
    when(service.getDocumentsForPhraseTexts(Set.of("text"), "unrelated-corpus", false))
        .thenReturn(List.of(a, b, otherSource, unwantedId));
    when(service.getDocumentsForReferences(eq(selected), anySet(), eq(2))).thenReturn(Page.empty());
    new DocumentApiDelegateImpl(service)
        .getDocuments(
            "source-a",
            "allowed-alias",
            "unrelated-corpus",
            "ignored-as-before",
            List.of("same"),
            List.of("phrase"),
            List.of("concept"),
            List.of("text"),
            DocumentGatheringMode.INTERSECTION,
            false,
            3,
            null);
    ArgumentCaptor<Set<care.smith.top.top_document_query.adapter.DocumentReference>> refs =
        ArgumentCaptor.forClass(Set.class);
    verify(service).getDocumentsForReferences(eq(selected), refs.capture(), eq(2));
    assertEquals(
        Set.of(
            new care.smith.top.top_document_query.adapter.DocumentReference(
                "source-a", "backing-b", "same")),
        refs.getValue());
    verify(selected, never()).getDocumentsByIdsPaged(any(), anyInt(), anyBoolean());
    verify(root, never()).forIndex("backing-b");
  }

  @Test
  void ordinaryReadsKeepTheirExistingNameIdPagingAndCorpusOptionalBehavior() throws Exception {
    DocumentService service = mock(DocumentService.class);
    TextAdapter adapter = mock(TextAdapter.class);
    when(service.getAdapterForDataSource("source")).thenReturn(adapter);
    when(adapter.forIndex("index")).thenReturn(adapter);
    when(adapter.getIndexedDocumentsByNamePaged("title", 1, true)).thenReturn(Page.empty());
    when(adapter.getIndexedDocumentsByIdsPaged(Set.of("id"), 0, true)).thenReturn(Page.empty());
    var api = new DocumentApiDelegateImpl(service);
    api.getDocuments("source", "index", null, "title", null, null, null, null, null, null, 2, null);
    api.getDocuments(
        "source", "index", null, "ignored", List.of("id"), null, null, null, null, null, 1, null);
    verify(adapter).getIndexedDocumentsByNamePaged("title", 1, true);
    verify(adapter).getIndexedDocumentsByIdsPaged(Set.of("id"), 0, true);
    verify(service, never()).getDocumentsForReferences(any(), anySet(), anyInt());
  }
}
