package care.smith.top.backend.nlp.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import care.smith.top.backend.api.nlp.ConceptPipelineApiDelegateImpl;
import care.smith.top.backend.service.nlp.ConceptClusterService;
import care.smith.top.backend.service.nlp.ConceptGraphsService;
import care.smith.top.backend.service.nlp.DocumentQueryService;
import care.smith.top.model.PipelineResponse;
import care.smith.top.model.PipelineResponseStatus;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import care.smith.top.top_document_query.concept_graphs_api.ConceptPipelineManager;
import care.smith.top.top_document_query.concept_graphs_api.model.FreshZipInput;
import care.smith.top.top_document_query.concept_graphs_api.model.PipelineMultipartConfigurations;
import care.smith.top.top_document_query.concept_graphs_api.model.ServerInputBinding;
import care.smith.top.top_document_query.concept_graphs_api.model.StoredPipelineConfiguration;
import java.io.File;
import java.nio.file.Files;
import java.util.Map;
import java.util.Optional;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.multipart.MultipartFile;

class ConceptPipelineInputBindingTest {
  private final ConceptGraphsService conceptGraphsService = mock(ConceptGraphsService.class);
  private final ConceptClusterService conceptClusterService = mock(ConceptClusterService.class);
  private final DocumentQueryService documentQueryService = mock(DocumentQueryService.class);
  private ConceptPipelineApiDelegateImpl delegate;

  @TempDir File temporaryDirectory;

  @BeforeEach
  void setUp() {
    delegate = new ConceptPipelineApiDelegateImpl();
    ReflectionTestUtils.setField(delegate, "conceptGraphsService", conceptGraphsService);
    ReflectionTestUtils.setField(delegate, "conceptClusterService", conceptClusterService);
    ReflectionTestUtils.setField(delegate, "documentQueryService", documentQueryService);
    ReflectionTestUtils.setField(delegate, "defaultDataSourceId", null);
  }

  @Test
  void rejectsMalformedWrongTypeAndReservedJsonBeforeSideEffects() {
    for (String request :
        new String[] {
          "{broken",
          "{\"name\":7}",
          "{\"config\":7}",
          "{\"input\":{}}",
          "{\"config\":{\"input\":{}}}",
          "{\"dataSourceId\":\"source\"}"
        }) {
      assertThat(delegate.startConceptGraphPipelineWithJson(null, request, null).getStatusCode())
          .isEqualTo(HttpStatus.BAD_REQUEST);
    }
    verifyNoInteractions(documentQueryService, conceptGraphsService);
  }

  @Test
  void rejectsEveryInvalidIndexShapeBeforeFilesOrManager() {
    String[][] invalidIndexes = {
      null, new String[0], new String[] {"a", "b"}, new String[] {null}, new String[] {"  "}
    };
    for (String[] indexes : invalidIndexes) {
      reset(documentQueryService, conceptGraphsService);
      TextAdapterConfig config = mock(TextAdapterConfig.class);
      when(config.getId()).thenReturn("trusted-source");
      when(config.getIndex()).thenReturn(indexes);
      when(documentQueryService.getTextAdapterConfig("requested-source"))
          .thenReturn(Optional.of(config));
      MultipartFile dataConfig = mock(MultipartFile.class);

      var response =
          delegate.startConceptGraphPipeline(
              "pipeline",
              "requested-source",
              null,
              true,
              false,
              "en",
              null,
              null,
              dataConfig,
              null,
              null,
              null);

      assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
      verifyNoInteractions(dataConfig, conceptGraphsService);
    }
  }

  @Test
  void rejectsInvalidIndexForJsonDefaultBeforeManager() {
    ReflectionTestUtils.setField(delegate, "defaultDataSourceId", "default-source");
    TextAdapterConfig config = mock(TextAdapterConfig.class);
    when(config.getId()).thenReturn("trusted-source");
    when(config.getIndex()).thenReturn(new String[] {"one", "two"});
    when(documentQueryService.getTextAdapterConfig("default-source"))
        .thenReturn(Optional.of(config));

    var response = delegate.startConceptGraphPipelineWithJson(null, "{}", null);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    verifyNoInteractions(conceptGraphsService);
  }

  @Test
  void rejectsZipCombinedWithExplicitOrDefaultServerBeforeSideEffects() {
    MultipartFile explicitData = mock(MultipartFile.class);
    assertThat(
            delegate
                .startConceptGraphPipeline(
                    "pipeline",
                    "explicit-source",
                    null,
                    true,
                    false,
                    "en",
                    explicitData,
                    null,
                    null,
                    null,
                    null,
                    null)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    MultipartFile indexedData = mock(MultipartFile.class);
    assertThat(
            delegate
                .startConceptGraphPipeline(
                    "pipeline",
                    null,
                    "explicit-index",
                    true,
                    false,
                    "en",
                    indexedData,
                    null,
                    null,
                    null,
                    null,
                    null)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    ReflectionTestUtils.setField(delegate, "defaultDataSourceId", "default-source");
    MultipartFile defaultData = mock(MultipartFile.class);
    assertThat(
            delegate
                .startConceptGraphPipeline(
                    "pipeline",
                    null,
                    null,
                    true,
                    false,
                    "en",
                    defaultData,
                    null,
                    null,
                    null,
                    null,
                    null)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    verifyNoInteractions(
        explicitData, indexedData, defaultData, documentQueryService, conceptGraphsService);
  }

  @Test
  void zipOnlyUsesFreshZipInputWithoutLookingUpDefaultServer() throws Exception {
    File zip = file("documents.zip");
    MultipartFile data = multipart(zip);
    when(conceptGraphsService.initPipeline(
            any(FreshZipInput.class),
            eq(zip),
            any(PipelineMultipartConfigurations.class),
            isNull(),
            eq("pipeline"),
            eq("en"),
            eq(true),
            eq(false)))
        .thenReturn(successful("pipeline"));

    var response =
        delegate.startConceptGraphPipeline(
            "pipeline", null, null, true, false, "en", data, null, null, null, null, null);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    verifyNoInteractions(documentQueryService);
  }

  @Test
  void defaultServerMultipartPassesExactTrustedBindingAndConfigurations() throws Exception {
    ReflectionTestUtils.setField(delegate, "defaultDataSourceId", "requested-default");
    TextAdapterConfig adapter = completeAdapter("trusted\\source", " index\\value ");
    when(documentQueryService.getTextAdapterConfig("requested-default"))
        .thenReturn(Optional.of(adapter));
    File labels = file("labels.txt");
    File dataConfig = file("data.yml");
    File embeddingConfig = file("embedding.yml");
    File clusteringConfig = file("clustering.yml");
    File graphConfig = file("graph.yml");
    when(conceptGraphsService.initPipeline(
            any(ServerInputBinding.class),
            any(File.class),
            any(PipelineMultipartConfigurations.class),
            eq(labels),
            eq("pipeline"),
            eq("en"),
            eq(true),
            eq(false)))
        .thenReturn(successful("pipeline"));

    var response =
        delegate.startConceptGraphPipeline(
            "pipeline",
            null,
            null,
            true,
            false,
            "en",
            null,
            multipart(labels),
            multipart(dataConfig),
            multipart(embeddingConfig),
            multipart(clusteringConfig),
            multipart(graphConfig));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    ArgumentCaptor<ServerInputBinding> binding = ArgumentCaptor.forClass(ServerInputBinding.class);
    ArgumentCaptor<File> documentServer = ArgumentCaptor.forClass(File.class);
    ArgumentCaptor<PipelineMultipartConfigurations> configurations =
        ArgumentCaptor.forClass(PipelineMultipartConfigurations.class);
    verify(conceptGraphsService)
        .initPipeline(
            binding.capture(),
            documentServer.capture(),
            configurations.capture(),
            eq(labels),
            eq("pipeline"),
            eq("en"),
            eq(true),
            eq(false));
    assertThat(binding.getValue().dataSourceId()).isEqualTo("trusted\\source");
    assertThat(binding.getValue().index()).isEqualTo(" index\\value ");
    assertThat(Files.readString(documentServer.getValue().toPath()))
        .contains("\"index\": \" index\\value \"");
    assertThat(configurations.getValue().vectorstoreServer()).isNotNull();
    assertThat(configurations.getValue().data()).isEqualTo(dataConfig);
    assertThat(configurations.getValue().embedding()).isEqualTo(embeddingConfig);
    assertThat(configurations.getValue().clustering()).isEqualTo(clusteringConfig);
    assertThat(configurations.getValue().graph()).isEqualTo(graphConfig);
  }

  @Test
  void jsonBindingUsesTrustedIdentityAndPreservesCallerFields() {
    TextAdapterConfig config = completeAdapter("trusted\\source", " index\\value ");
    when(documentQueryService.getTextAdapterConfig("requested-alias"))
        .thenReturn(Optional.of(config));
    when(conceptGraphsService.initPipeline(
            anyString(),
            anyString(),
            anyBoolean(),
            anyBoolean(),
            any(JSONObject.class),
            any(ServerInputBinding.class),
            any(JSONObject.class)))
        .thenReturn(successful("pipeline"));

    var response =
        delegate.startConceptGraphPipelineWithJson(
            " index\\value ",
            "{\"name\":\"pipeline\",\"language\":\"en\",\"custom\":17,"
                + "\"config\":{\"note\":\"a\\\\b\",\"keep\":true}}",
            "requested-alias");

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    ArgumentCaptor<ServerInputBinding> binding = ArgumentCaptor.forClass(ServerInputBinding.class);
    ArgumentCaptor<JSONObject> body = ArgumentCaptor.forClass(JSONObject.class);
    verify(conceptGraphsService)
        .initPipeline(
            eq("pipeline"),
            eq("en"),
            eq(true),
            eq(false),
            body.capture(),
            binding.capture(),
            any(JSONObject.class));
    assertThat(binding.getValue().dataSourceId()).isEqualTo("trusted\\source");
    assertThat(binding.getValue().index()).isEqualTo(" index\\value ");
    assertThat(body.getValue().getInt("custom")).isEqualTo(17);
    assertThat(body.getValue().getJSONObject("config").toMap())
        .containsExactlyInAnyOrderEntriesOf(Map.of("note", "a\\b", "keep", true));
    assertThat(body.getValue().has("input")).isFalse();
  }

  @Test
  void storedConfigurationProjectionUsesTypedManagerResponse() {
    ConceptPipelineManager manager = mock(ConceptPipelineManager.class);
    ConceptGraphsService service = new ConceptGraphsService("http://localhost:9010", true);
    ReflectionTestUtils.setField(service, "pipelineManager", manager);
    when(manager.getStoredPipelineConfiguration("pipeline", "en"))
        .thenReturn(
            Optional.of(
                new StoredPipelineConfiguration(
                    "pipeline",
                    "en",
                    new ServerInputBinding("source", "index"),
                    Map.of("graph", Map.of("threshold", 0.5)))));

    JSONObject projection = new JSONObject(service.getPipelineConfig("pipeline", "en"));

    assertThat(projection.keySet()).containsExactly("config");
    assertThat(projection.getJSONObject("config").getJSONObject("graph").getDouble("threshold"))
        .isEqualTo(0.5);
  }

  private TextAdapterConfig completeAdapter(String id, String index) {
    TextAdapterConfig config = mock(TextAdapterConfig.class, RETURNS_DEEP_STUBS);
    when(config.getId()).thenReturn(id);
    when(config.getIndex()).thenReturn(new String[] {index});
    when(config.getConnection().getUrl()).thenReturn("http://documents");
    when(config.getConnection().getPort()).thenReturn("9200");
    when(config.getLabelKey()).thenReturn("label");
    when(config.getOtherId()).thenReturn("id");
    when(config.getVectorStore().getConnection().getUrl()).thenReturn("http://vectors");
    when(config.getVectorStore().getConnection().getPort()).thenReturn("9201");
    when(config.getConceptGraph().getConnection().getUrl()).thenReturn("http://graphs");
    when(config.getConceptGraph().getConnection().getPort()).thenReturn("9010");
    return config;
  }

  private File file(String name) throws Exception {
    File file = new File(temporaryDirectory, name);
    Files.writeString(file.toPath(), name);
    return file;
  }

  private MultipartFile multipart(File file) throws Exception {
    MultipartFile multipart = mock(MultipartFile.class);
    when(multipart.getResource()).thenReturn(new FileSystemResource(file));
    return multipart;
  }

  private PipelineResponse successful(String pipelineId) {
    return new PipelineResponse()
        .pipelineId(pipelineId)
        .status(PipelineResponseStatus.SUCCESSFUL)
        .response("accepted");
  }
}
