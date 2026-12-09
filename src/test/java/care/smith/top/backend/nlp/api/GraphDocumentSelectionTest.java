package care.smith.top.backend.nlp.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import care.smith.top.backend.api.ConceptclusterApiController;
import care.smith.top.backend.api.PhraseApiController;
import care.smith.top.backend.api.nlp.*;
import care.smith.top.backend.service.nlp.*;
import care.smith.top.model.Document;
import care.smith.top.top_document_query.adapter.DocumentReference;
import care.smith.top.top_document_query.adapter.TextAdapter;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class GraphDocumentSelectionTest {
  private final DocumentService documents = mock(DocumentService.class);
  private final PhraseService phrases = mock(PhraseService.class);
  private final ConceptClusterService clusters = mock(ConceptClusterService.class);
  private final TextAdapter adapter = mock(TextAdapter.class);
  private final PhraseApiDelegateImpl phraseApi = new PhraseApiDelegateImpl(phrases, documents);
  private final ConceptClusterApiDelegateImpl clusterApi =
      new ConceptClusterApiDelegateImpl(documents, clusters);
  private MockMvc mvc;

  @BeforeEach
  void setUp() throws Exception {
    when(documents.getAdapterForDataSource(anyString())).thenReturn(adapter);
    when(clusters.conceptsByDocumentId(any(), anyString(), anyInt())).thenReturn(Page.empty());
    mvc =
        MockMvcBuilders.standaloneSetup(
                new PhraseApiController(phraseApi), new ConceptclusterApiController(clusterApi))
            .setControllerAdvice(new DocumentSelectionExceptionHandler())
            .build();
  }

  @Test
  void exactReferencesSurviveAliasAllowedLookupAndBusinessIdMismatch() throws Exception {
    // The configured alias is deliberately NOT the requested concrete backing index.
    for (DocumentReference reference :
        List.of(
            new DocumentReference("source-a", "backing-1", "es-id"),
            new DocumentReference("source-a", "backing-2", "es-id"),
            new DocumentReference("source-b", "backing-1", "es-id"))) {
      var config = new TextAdapterConfig();
      config.setId(reference.dataSourceId());
      config.setIndex(new String[] {"allowed-alias"});
      when(adapter.getConfig()).thenReturn(config);
      when(adapter.getDocument(reference, true))
          .thenReturn(Optional.of(new Document().id("different-business-id").text("text")));
      phraseApi.getPhrasesByDocumentId(
          "es-id", reference.dataSourceId(), reference.index(), null, "unrelated-corpus", null, 1);
      clusterApi.getConceptClusterByDocumentId(
          "es-id", reference.dataSourceId(), reference.index(), null, "unrelated-corpus", 1);
      verify(phrases).getPhrasesForDocument(reference, "unrelated-corpus", false);
      verify(clusters).conceptsByDocumentId(reference, "unrelated-corpus", 1);
      verify(adapter, times(2)).getDocument(reference, true);
    }
    verify(adapter, never()).forIndex(anyString());
    verify(adapter, never()).getDocumentById(anyString(), anyBoolean());
  }

  @Test
  void missingBlankOrListSelectionsHaveDocumented400AcrossControllers() throws Exception {
    for (String endpoint : List.of("/api/phrase/document/id", "/api/conceptcluster/document/id")) {
      mvc.perform(get(endpoint).param("dataSource", "source").param("index", "backing"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400));
      for (String invalid : List.of("", " ", "one,two", "[one]")) {
        mvc.perform(
                get(endpoint)
                    .param("dataSource", "source")
                    .param("index", "backing")
                    .param("corpusId", invalid))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
        mvc.perform(
                get(endpoint)
                    .param("dataSource", "source")
                    .param("index", invalid)
                    .param("corpusId", "corpus"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
      }
      mvc.perform(get(endpoint).param("dataSource", "source").param("corpusId", "corpus"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400));
    }
    verifyNoInteractions(adapter, phrases, clusters);
  }

  @Test
  void repeatedScalarsAreRejectedEvenWhenEqual() {
    for (String parameter : List.of("index", "corpusId")) {
      var request = new MockHttpServletRequest();
      request.addParameter(parameter, "same", "same");
      ReflectionTestUtils.setField(phraseApi, "request", request);
      ReflectionTestUtils.setField(clusterApi, "request", request);
      assertThrows(
          InvalidDocumentSelectionException.class,
          () -> phraseApi.getPhrasesByDocumentId("id", "source", "index", null, "corpus", null, 1));
      assertThrows(
          InvalidDocumentSelectionException.class,
          () ->
              clusterApi.getConceptClusterByDocumentId("id", "source", "index", null, "corpus", 1));
    }
    verifyNoInteractions(documents);
  }

  @Test
  void adapterRejectionIsMappedWithoutGraphLookup() throws Exception {
    var config = new TextAdapterConfig();
    config.setId("source");
    when(adapter.getConfig()).thenReturn(config);
    when(adapter.getDocument(any(), anyBoolean()))
        .thenThrow(new IllegalArgumentException("outside scope"));
    for (String endpoint : List.of("/api/phrase/document/id", "/api/conceptcluster/document/id")) {
      mvc.perform(
              get(endpoint)
                  .param("dataSource", "source")
                  .param("index", "inaccessible")
                  .param("corpusId", "unrelated-corpus"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400));
    }
    verifyNoInteractions(phrases, clusters);
  }

  @Test
  void pureGraphEndpointsStillAllowUnscopedRequestsWithoutTextLookup() {
    when(clusters.conceptsForPage(null, 1)).thenReturn(Page.empty());
    assertEquals(200, phraseApi.getPhrases(null, null, null, 1).getStatusCode().value());
    assertEquals(
        200,
        clusterApi.getConceptClusters(null, null, false, null, 1, null).getStatusCode().value());
    verify(phrases).getAllPhrases();
    verify(clusters).conceptsForPage(null, 1);
    verifyNoInteractions(documents, adapter);
  }

  @Test
  void unresolvedExactReferenceDoesNotJoinGraph() throws Exception {
    var config = new TextAdapterConfig();
    config.setId("source");
    when(adapter.getConfig()).thenReturn(config);
    when(adapter.getDocument(any(), anyBoolean())).thenReturn(Optional.empty());
    phraseApi.getPhrasesByDocumentId("id", "source", "backing", null, "corpus", null, 1);
    clusterApi.getConceptClusterByDocumentId("id", "source", "backing", null, "corpus", 1);
    verifyNoInteractions(phrases, clusters);
  }
}
