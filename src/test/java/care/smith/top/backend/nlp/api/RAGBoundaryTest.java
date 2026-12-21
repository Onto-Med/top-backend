package care.smith.top.backend.nlp.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import care.smith.top.backend.api.RagApi;
import care.smith.top.backend.api.RagApiController;
import care.smith.top.backend.api.nlp.RAGApiDelegateImpl;
import care.smith.top.backend.api.nlp.RAGExceptionHandler;
import care.smith.top.backend.api.nlp.RAGRequestBodyAdvice;
import care.smith.top.backend.service.nlp.DocumentService;
import care.smith.top.backend.service.nlp.RAGService;
import care.smith.top.model.DocumentReference;
import care.smith.top.model.RAGAnswer;
import care.smith.top.model.RAGCitation;
import care.smith.top.model.RAGFilter;
import care.smith.top.model.RAGScope;
import care.smith.top.model.RAGStatus;
import care.smith.top.top_document_query.concept_graphs_api.RAGRequestException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

class RAGBoundaryTest {
  private static final String QUESTION = "/api/document/rag/question";
  private final RAGService service = mock(RAGService.class);
  private final RAGRequestBodyAdvice bodyAdvice = new RAGRequestBodyAdvice();
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    var mapper = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    mvc =
        MockMvcBuilders.standaloneSetup(
                new RagApiController(new RAGApiDelegateImpl(service, mock(DocumentService.class))),
                new OtherController())
            .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
            .setControllerAdvice(bodyAdvice, new RAGExceptionHandler())
            .build();
  }

  private MockHttpServletRequestBuilder questionPost(String body) {
    return post(QUESTION)
        .param("process", "process")
        .param("q", "question")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  @Test
  void rejectsMalformedOrLegacyBodiesBeforeForwarding() throws Exception {
    for (String body :
        List.of(
            "",
            "{",
            "null",
            "[]",
            "true",
            "{}",
            "{\"scope\":null}",
            "{\"scope\":1}",
            "{\"scope\":true}",
            "{\"scope\":\" corpus\"}",
            "{\"scope\":\"unknown\"}",
            "{\"scope\":\"corpus\",\"documentReferences\":null}",
            "{\"scope\":\"corpus\",\"documentReferences\":[]}",
            "{\"scope\":\"documents\"}",
            "{\"scope\":\"documents\",\"documentReferences\":null}",
            "{\"scope\":\"documents\",\"documentReferences\":{}}",
            "{\"scope\":\"documents\",\"documentReferences\":[null]}",
            "{\"scope\":\"documents\",\"documentReferences\":[1]}",
            "{\"scope\":\"corpus\",\"scope\":\"corpus\"}",
            "{\"scope\":\"corpus\"} {}",
            "{\"scope\":\"corpus\"} true")) {
      mvc.perform(questionPost(body))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400))
          .andExpect(jsonPath("$.message").value("Invalid RAG request"));
    }
    for (String field : List.of("docIds", "doc_ids", "ids", "other")) {
      mvc.perform(questionPost("{\"scope\":\"corpus\",\"" + field + "\":[]}"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400));
    }
    verifyNoInteractions(service);
  }

  @Test
  void identityFieldsMustBePresentNonblankStringsWithoutCoercion() throws Exception {
    for (String field : List.of("dataSourceId", "index", "documentId")) {
      for (String value : List.of("null", "1", "true", "[]", "{}", "\"\"", "\" \\t\"")) {
        var reference =
            new ObjectMapper()
                .createObjectNode()
                .put("dataSourceId", "source")
                .put("index", "backing")
                .put("documentId", "id");
        reference.set(field, new ObjectMapper().readTree(value));
        mvc.perform(
                questionPost(
                    "{\"scope\":\"documents\",\"documentReferences\":[" + reference + "]}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
      }
      var reference =
          new ObjectMapper()
              .createObjectNode()
              .put("dataSourceId", "source")
              .put("index", "backing")
              .put("documentId", "id");
      reference.remove(field);
      mvc.perform(
              questionPost("{\"scope\":\"documents\",\"documentReferences\":[" + reference + "]}"))
          .andExpect(status().isBadRequest());
    }
    mvc.perform(
            questionPost(
                """
                {"scope":"documents","documentReferences":[
                  {"dataSourceId":"s","index":"i","documentId":"d","documentId":"d"}]}
                """))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @Test
  void payloadLimitRejectsRatherThanTruncates() throws Exception {
    mvc.perform(questionPost("{\"scope\":\"corpus\"}" + " ".repeat(2 * 1024 * 1024)))
        .andExpect(status().isPayloadTooLarge())
        .andExpect(jsonPath("$.code").value(413))
        .andExpect(jsonPath("$.message").value("RAG request payload too large"));
    verifyNoInteractions(service);
  }

  @Test
  void rejectsNonUtf8CharsetDeclarationsBeforeForwarding() throws Exception {
    byte[] body =
        """
        {"scope":"documents","documentReferences":[
          {"dataSourceId":"source","index":"backing","documentId":"é"}]}
        """
            .getBytes(StandardCharsets.UTF_8);
    for (String charset : List.of("ISO-8859-1", "UTF-16")) {
      mvc.perform(questionPost("").content(body).contentType("application/json;charset=" + charset))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400))
          .andExpect(jsonPath("$.message").value("Invalid RAG request"));
    }
    // Invalid charset names are rejected by Spring before a controller is selected.
    for (String charset : List.of("private-unsupported-charset", "\"\"")) {
      mvc.perform(questionPost("").content(body).contentType("application/json;charset=" + charset))
          .andExpect(status().isUnsupportedMediaType())
          .andExpect(content().string(""));
    }
    verifyNoInteractions(service);
  }

  @Test
  void defaultAndUtf8CharsetPreserveUnicodeIdentities() throws Exception {
    byte[] body =
        """
        {"scope":"documents","documentReferences":[
          {"dataSourceId":"sü","index":"索引","documentId":"é"}]}
        """
            .getBytes(StandardCharsets.UTF_8);
    for (String contentType : List.of("application/json", "application/json;charset=UTF-8")) {
      mvc.perform(questionPost("").content(body).contentType(contentType))
          .andExpect(status().isOk());
    }
    var filters = ArgumentCaptor.forClass(RAGFilter.class);
    verify(service, times(2))
        .poseQuestionWithFilter(eq("process"), eq("question"), filters.capture());
    for (RAGFilter filter : filters.getAllValues()) {
      assertEquals(List.of(new DocumentReference("sü", "索引", "é")), filter.getDocumentReferences());
    }
  }

  @Test
  void emptyDocumentsAndExplicitCorpusUseTypedPostNeverGet() throws Exception {
    mvc.perform(questionPost("{\"scope\":\"documents\",\"documentReferences\":[]}"))
        .andExpect(status().isOk());
    mvc.perform(questionPost("{\"scope\":\"corpus\"}")).andExpect(status().isOk());
    var filters = ArgumentCaptor.forClass(RAGFilter.class);
    verify(service, times(2))
        .poseQuestionWithFilter(eq("process"), eq("question"), filters.capture());
    assertEquals(RAGScope.DOCUMENTS, filters.getAllValues().get(0).getScope());
    assertEquals(List.of(), filters.getAllValues().get(0).getDocumentReferences());
    assertEquals(RAGScope.CORPUS, filters.getAllValues().get(1).getScope());
    assertNull(filters.getAllValues().get(1).getDocumentReferences());
    verify(service, never()).poseQuestion(anyString(), anyString());
  }

  @Test
  void preservesExactIdentityQuestionAndTypedCitations() throws Exception {
    String question = "  why? & q=other + # / % ü  ";
    var reference = new DocumentReference(" source ", " backing ", " id ");
    var answer =
        new RAGAnswer(
            "Answer [1]",
            RAGScope.DOCUMENTS,
            RAGAnswer.RetrievalOutcomeEnum.SOURCES_FOUND,
            List.of(
                new RAGCitation("passage")
                    .marker("[1]")
                    .reference(reference)
                    .documentName("Name")
                    .snippet("Text")));
    when(service.poseQuestionWithFilter(eq("process"), eq(question), any())).thenReturn(answer);
    mvc.perform(
            questionPost(
                    """
                    {"scope":"documents","documentReferences":[
                      {"dataSourceId":" source ","index":" backing ","documentId":" id ","future":true}]}
                    """)
                .with(request -> {
                  request.setParameter("q", question);
                  return request;
                }))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.scope").value("documents"))
        .andExpect(jsonPath("$.retrievalOutcome").value("sources_found"))
        .andExpect(jsonPath("$.citations[0].reference.documentId").value(" id "))
        .andExpect(jsonPath("$.citations[0].marker").value("[1]"))
        .andExpect(jsonPath("$.citations[0].snippet").value("Text"));
    var filter = ArgumentCaptor.forClass(RAGFilter.class);
    verify(service).poseQuestionWithFilter(eq("process"), eq(question), filter.capture());
    assertEquals(List.of(reference), filter.getValue().getDocumentReferences());
  }

  @Test
  void rejectsUnknownOrAmbiguousQueryKeysForBothQuestionMethods() throws Exception {
    for (boolean post : List.of(false, true)) {
      for (String field :
          List.of("docIds", "doc_ids", "ids", "scope", "documentReferences", "question")) {
        var request =
            post
                ? questionPost("{\"scope\":\"corpus\"}")
                : get(QUESTION).param("process", "process").param("q", "question");
        mvc.perform(request.param(field, "value"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
      }
      for (String field : List.of("process", "q")) {
        var request =
            post
                ? questionPost("{\"scope\":\"corpus\"}")
                : get(QUESTION).param("process", "process").param("q", "question");
        mvc.perform(request.param(field, "same", "same")).andExpect(status().isBadRequest());
      }
    }
    verifyNoInteractions(service);
  }

  @Test
  void getRejectsBodyAndContentTypeEvenWhenBodyIsEmptyOrLengthUnknown() throws Exception {
    for (var request :
        List.of(
            get(QUESTION).content("{\"scope\":\"documents\"}"),
            get(QUESTION).contentType(MediaType.APPLICATION_JSON),
            get(QUESTION).contentType(MediaType.APPLICATION_FORM_URLENCODED),
            get(QUESTION)
                .content("restricted")
                .with(r -> {
                  r.removeHeader("Content-Length");
                  return r;
                }))) {
      mvc.perform(request.param("process", "process").param("q", "question"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400));
    }
    verifyNoInteractions(service);
  }

  @Test
  void questionParametersAreRequiredAndValidatedBeforeNormalization() throws Exception {
    for (boolean post : List.of(false, true)) {
      for (String field : List.of("process", "q")) {
        for (String value : List.of("", " ", "\t")) {
          var request =
              post
                  ? questionPost("{\"scope\":\"corpus\"}")
                  : get(QUESTION).param("process", "process").param("q", "question");
          mvc.perform(
                  request.with(r -> {
                    r.setParameter(field, value);
                    return r;
                  }))
              .andExpect(status().isBadRequest())
              .andExpect(jsonPath("$.code").value(400));
        }
        var request =
            post
                ? questionPost("{\"scope\":\"corpus\"}")
                : get(QUESTION).param("process", "process").param("q", "question");
        mvc.perform(
                request.with(r -> {
                  r.removeParameter(field);
                  return r;
                }))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
      }
    }
    mvc.perform(
            post(QUESTION)
                .param("process", "process")
                .param("q", "question")
                .contentType(MediaType.TEXT_PLAIN)
                .content("secret"))
        .andExpect(status().isUnsupportedMediaType());
    verifyNoInteractions(service);
  }

  @Test
  void getAndStatusPassTypedValuesThroughWithoutCapabilityRewriting() throws Exception {
    String question = "  a & b + % # ?  ";
    var answer =
        new RAGAnswer(
            "None", RAGScope.CORPUS, RAGAnswer.RetrievalOutcomeEnum.NO_SOURCES, List.of());
    when(service.poseQuestion("process", question)).thenReturn(answer);
    mvc.perform(get(QUESTION).param("process", "process").param("q", question))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.scope").value("corpus"))
        .andExpect(jsonPath("$.retrievalOutcome").value("no_sources"))
        .andExpect(jsonPath("$.citations").isEmpty());
    verify(service).poseQuestion("process", question);
    for (boolean support : List.of(false, true)) {
      when(service.getStatus("process"))
          .thenReturn(new RAGStatus(support).active(true).name("Name"));
      mvc.perform(get("/api/document/rag/status").param("process", "process"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.supportsExactDocumentScope").value(support))
          .andExpect(jsonPath("$.active").value(true))
          .andExpect(jsonPath("$.name").value("Name"));
    }
    verify(service, never()).poseQuestionWithFilter(anyString(), anyString(), any());
  }

  @Test
  void upstreamStatusesAndFailureReasonsHaveControlledSafeErrors() throws Exception {
    for (int upstream :
        new int[] {400, 401, 403, 404, 409, 413, 429, 500, 503, 200, 201, 302, 399, 600, 499}) {
      int expected = upstream >= 400 && upstream <= 599 && upstream != 499 ? upstream : 502;
      expectFailure(RAGRequestException.Reason.UPSTREAM_HTTP, upstream, expected);
    }
    expectFailure(RAGRequestException.Reason.UPSTREAM_HTTP, null, 502);
    expectFailure(RAGRequestException.Reason.VALIDATION, null, 400);
    expectFailure(RAGRequestException.Reason.CAPABILITY_UNAVAILABLE, null, 409);
    expectFailure(RAGRequestException.Reason.TRANSPORT, null, 502);
    expectFailure(RAGRequestException.Reason.INVALID_RESPONSE, null, 502);
    expectFailure(RAGRequestException.Reason.INVALID_RESPONSE, 404, 404);
    expectFailure(RAGRequestException.Reason.INVALID_RESPONSE, 200, 502);
    expectFailure(RAGRequestException.Reason.INVALID_RESPONSE, 500, 502);
  }

  private void expectFailure(RAGRequestException.Reason reason, Integer upstream, int expected)
      throws Exception {
    var exception = mock(RAGRequestException.class);
    when(exception.getReason()).thenReturn(reason);
    when(exception.getUpstreamStatus()).thenReturn(upstream);
    when(exception.getMessage()).thenReturn("PRIVATE upstream URL question references body");
    assertEquals(expected, new RAGExceptionHandler().upstream(exception).getStatusCode().value());
    verify(exception, never()).getMessage();
    doThrow(exception).when(service).poseQuestion(anyString(), anyString());
    var result =
        mvc.perform(get(QUESTION).param("process", "process").param("q", "PRIVATE"))
            .andExpect(status().is(expected))
            .andExpect(jsonPath("$.code").value(expected))
            .andExpect(jsonPath("$.message").isString())
            .andReturn();
    String body = result.getResponse().getContentAsString();
    assertFalse(body.contains("PRIVATE"));
    assertFalse(body.contains("upstream URL"));
  }

  @Test
  void adviceDoesNotChangeOtherControllerBindingOrInitAndUploadParameters() throws Exception {
    mvc.perform(
            post("/other")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scope\":\"corpus\",\"legacyIgnored\":true}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.scope").value("corpus"));
    assertFalse(
        bodyAdvice.supports(
            new MethodParameter(OtherController.class.getMethod("other", RAGFilter.class), 0),
            RAGFilter.class,
            MappingJackson2HttpMessageConverter.class));
    assertFalse(
        bodyAdvice.supports(
            new MethodParameter(
                RagApi.class.getMethod("initializeRAG", String.class, Boolean.class, Object.class),
                2),
            Object.class,
            MappingJackson2HttpMessageConverter.class));
    assertFalse(
        bodyAdvice.supports(
            new MethodParameter(OtherController.class.getMethod("upload", MultipartFile.class), 0),
            MultipartFile.class,
            MappingJackson2HttpMessageConverter.class));
    verifyNoInteractions(service);
  }

  @RestController
  static class OtherController {
    @PostMapping("/other")
    public RAGFilter other(@RequestBody RAGFilter filter) {
      return filter;
    }

    public void upload(MultipartFile file) {}
  }
}
