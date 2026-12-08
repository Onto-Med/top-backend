package care.smith.top.backend.nlp.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import care.smith.top.backend.api.DocumentApiController;
import care.smith.top.backend.api.nlp.DocumentApiDelegateImpl;
import care.smith.top.backend.api.nlp.DocumentSelectionExceptionHandler;
import care.smith.top.backend.configuration.converter.GatheringModeConverter;
import care.smith.top.backend.service.nlp.DocumentQueryService;
import care.smith.top.backend.service.nlp.DocumentService;
import care.smith.top.backend.service.nlp.PhraseService;
import care.smith.top.model.Document;
import care.smith.top.model.DocumentImport;
import care.smith.top.model.QueryType;
import care.smith.top.top_document_query.adapter.DocumentReference;
import care.smith.top.top_document_query.adapter.IndexSelection;
import care.smith.top.top_document_query.adapter.IndexedDocument;
import care.smith.top.top_document_query.adapter.TextAdapter;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.format.support.FormattingConversionService;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DocumentSelectionTest {
  private final DocumentService service = mock(DocumentService.class);
  private final TextAdapter root = mock(TextAdapter.class);
  private final TextAdapter scoped = mock(TextAdapter.class);
  private final TextAdapterConfig config = new TextAdapterConfig();
  private final DocumentApiDelegateImpl delegate = new DocumentApiDelegateImpl(service);
  private MockMvc mvc;

  @BeforeEach
  void setUp() throws Exception {
    FormattingConversionService conversionService = new DefaultFormattingConversionService();
    conversionService.addConverter(new GatheringModeConverter());
    config.setConfigVersion(2);
    config.setId("source");
    config.setIndex(new String[] {"allowed"});
    when(service.getAdapterForDataSource("source")).thenReturn(root);
    when(root.forIndex(anyString()))
        .thenAnswer(invocation -> {
          String selectedIndex = invocation.getArgument(0, String.class);
          IndexSelection.select(config, List.of(selectedIndex)).singleIndex();
          return scoped;
        });
    when(scoped.getAllIndexedDocumentsPaged(anyInt(), anyBoolean())).thenReturn(Page.empty());
    mvc =
        MockMvcBuilders.standaloneSetup(new DocumentApiController(delegate))
            .setConversionService(conversionService)
            .setControllerAdvice(new DocumentSelectionExceptionHandler())
            .build();
  }

  @Test
  void requiresIndexEvenForOneChoice() throws Exception {
    mvc.perform(get("/api/document").param("dataSource", "source"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
    verifyNoInteractions(root);
  }

  @Test
  void rejectsBlankListAndDisallowedSelections() throws Exception {
    for (String index : List.of("", " ", "allowed,other", "[allowed]", "other")) {
      mvc.perform(get("/api/document").param("dataSource", "source").param("index", index))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400));
    }
    verifyNoInteractions(scoped);
  }

  @Test
  void rejectsRepeatedIndexEvenWhenValuesAreIdentical() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addParameter("index", "allowed", "allowed");
    ReflectionTestUtils.setField(delegate, "request", request);
    mvc.perform(
            get("/api/document").param("dataSource", "source").param("index", "allowed", "allowed"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
    verifyNoInteractions(root);
  }

  @Test
  void explicitChoiceUsesScopedAdapterWithoutChangingConfiguration() throws Exception {
    mvc.perform(get("/api/document").param("dataSource", "source").param("index", "allowed"))
        .andExpect(status().isOk());
    verify(scoped).getAllIndexedDocumentsPaged(0, true);
    verify(root, never()).getAllIndexedDocumentsPaged(anyInt(), anyBoolean());
    assertArrayEquals(new String[] {"allowed"}, config.getIndex());
  }

  @Test
  void ordinaryListingsPreserveConcreteHitReferencesAndPageMetadata() throws Exception {
    var reference = new DocumentReference("source", "backing-index", "es-id");
    for (String filter : List.of("", "name", "documentIds")) {
      // Fresh DTO per branch: mapping one response must not mask missing mapping in another.
      // Neither the selected alias nor the business/display ID is concrete hit identity.
      var hit = new IndexedDocument(reference, new Document().id("business-id").name("Title"));
      var page = new PageImpl<>(List.of(hit), PageRequest.of(0, 10), 23);
      when(scoped.getAllIndexedDocumentsPaged(0, true)).thenReturn(page);
      when(scoped.getIndexedDocumentsByNamePaged("Title", 0, true)).thenReturn(page);
      when(scoped.getIndexedDocumentsByIdsPaged(Set.of("es-id"), 0, true)).thenReturn(page);
      var request = get("/api/document").param("dataSource", "source").param("index", "allowed");
      if (!filter.isEmpty()) request.param(filter, filter.equals("name") ? "Title" : "es-id");
      mvc.perform(request)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.content[0].id").value("es-id"))
          .andExpect(jsonPath("$.content[0].name").value("Title"))
          .andExpect(jsonPath("$.content[0].reference.dataSourceId").value("source"))
          .andExpect(jsonPath("$.content[0].reference.index").value("backing-index"))
          .andExpect(jsonPath("$.content[0].reference.documentId").value("es-id"))
          .andExpect(jsonPath("$.totalElements").value(23));
    }
    verify(scoped).getAllIndexedDocumentsPaged(0, true);
    verify(scoped).getIndexedDocumentsByNamePaged("Title", 0, true);
    verify(scoped).getIndexedDocumentsByIdsPaged(Set.of("es-id"), 0, true);
    verify(scoped, never()).getAllDocumentsPaged(anyInt(), anyBoolean());
    verify(scoped, never()).getDocumentsByNamePaged(anyString(), anyInt(), anyBoolean());
    verify(scoped, never()).getDocumentsByIdsPaged(anyCollection(), anyInt(), anyBoolean());
  }

  @Test
  void importForwardsExplicitDestinationWithoutRequiringResponseProvenance() {
    Document document = new Document().id("id").text("text");
    when(root.importDocuments(eq("allowed"), any(Document[].class), isNull()))
        .thenReturn(new DocumentImport());
    delegate.importDocuments("source", "allowed", null, List.of(document));
    verify(root).importDocuments("allowed", new Document[] {document}, null);
    verify(root, never()).importDocuments(any(Document[].class), any());
  }

  @Test
  void exactLookupUsesReferenceRatherThanScopingToConcreteBackingIndex() throws Exception {
    when(root.getConfig()).thenReturn(config);
    DocumentReference reference = new DocumentReference("source", "backing-index", "id");
    when(root.getDocument(reference, false)).thenReturn(Optional.empty());
    delegate.getSingleDocumentById("id", "source", "backing-index", null, null, null, null);
    verify(root).getDocument(reference, false);
    verify(root, never()).forIndex(anyString());
  }

  @Test
  void graphFiltersAndConceptHighlightsRequireExplicitScalarCorpus() throws Exception {
    for (String filter : List.of("phraseIds", "conceptClusterIds", "phraseText")) {
      mvc.perform(
              get("/api/document")
                  .param("dataSource", "source")
                  .param("index", "allowed")
                  .param(filter, "value"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400));
      for (String invalid : List.of("", " ", "one,two", "[one]")) {
        mvc.perform(
                get("/api/document")
                    .param("dataSource", "source")
                    .param("index", "allowed")
                    .param(filter, "value")
                    .param("corpusId", invalid))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
      }
    }
    for (String corpus : java.util.Arrays.asList(null, "", " ", "one,two", "[one]")) {
      assertThrows(
          care.smith.top.backend.api.nlp.InvalidDocumentSelectionException.class,
          () ->
              delegate.getSingleDocumentById(
                  "id", "source", "backing", corpus, List.of("concept"), null, null));
    }
    var request = new MockHttpServletRequest();
    request.addParameter("corpusId", "pipeline", "pipeline");
    ReflectionTestUtils.setField(delegate, "request", request);
    assertThrows(
        care.smith.top.backend.api.nlp.InvalidDocumentSelectionException.class,
        () ->
            delegate.getSingleDocumentById(
                "id", "source", "backing", "pipeline", List.of("concept"), null, null));
    verifyNoInteractions(root);
  }

  @Test
  void graphListingUsesCorpusIndependentlyOfSource() throws Exception {
    when(service.getDocumentsForPhraseIds(Set.of("phrase"), "pipeline", false))
        .thenReturn(List.of());
    when(scoped.getConfig()).thenReturn(config);
    when(service.getDocumentsForReferences(scoped, Set.of(), 0)).thenReturn(Page.empty());
    mvc.perform(
            get("/api/document")
                .param("dataSource", "source")
                .param("index", "allowed")
                .param("phraseIds", "phrase")
                .param("corpusId", "pipeline"))
        .andExpect(status().isOk());
    verify(service).getDocumentsForPhraseIds(Set.of("phrase"), "pipeline", false);
    verify(service).getAdapterForDataSource("source");
  }

  @Test
  void conceptOffsetLookupReceivesExactReferenceAndIndependentCorpus() throws Exception {
    var phrases = mock(PhraseService.class);
    ReflectionTestUtils.setField(delegate, "phraseService", phrases);
    when(root.getConfig()).thenReturn(config);
    var reference = new DocumentReference("source", "backing", "es-id");
    when(root.getDocument(reference, false))
        .thenReturn(Optional.of(new Document().id("business-id").text("text")));
    delegate.getSingleDocumentById(
        "es-id", "source", "backing", "pipeline", List.of("concept"), null, null);
    verify(phrases).getAllOffsetsForConceptInDocument(reference, "pipeline", "concept");
    verify(root, never()).forIndex(anyString());
  }

  @Test
  void callerOffsetsDoNotRequireGraphCorpus() throws Exception {
    when(root.getConfig()).thenReturn(config);
    var reference = new DocumentReference("source", "backing", "id");
    when(root.getDocument(reference, false))
        .thenReturn(Optional.of(new Document().id("id").text("text")));
    assertNotNull(
        delegate
            .getSingleDocumentById("id", "source", "backing", null, null, List.of("0-4"), null)
            .getBody());
  }

  @Test
  void discoveryExposesOnlyConfiguredChoicesAlongsideExistingMetadata() {
    DocumentQueryService queries = spy(new DocumentQueryService());
    doReturn(List.of(config)).when(queries).getTextAdapterConfigs();
    var source = queries.getDataSources().getFirst();
    assertEquals("source", source.getId());
    assertEquals(QueryType.CONCEPT, source.getQueryType());
    assertEquals(Set.of("allowed"), source.getIndices());
  }
}
