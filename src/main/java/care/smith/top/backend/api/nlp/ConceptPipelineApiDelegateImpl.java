package care.smith.top.backend.api.nlp;

import static care.smith.top.top_document_query.util.NLPUtils.stringConformity;

import care.smith.top.backend.api.ConceptPipelineApiDelegate;
import care.smith.top.backend.service.nlp.ConceptClusterService;
import care.smith.top.backend.service.nlp.ConceptGraphsService;
import care.smith.top.backend.service.nlp.DocumentQueryService;
import care.smith.top.model.*;
import care.smith.top.top_document_query.adapter.IndexSelection;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import care.smith.top.top_document_query.concept_graphs_api.model.FreshZipInput;
import care.smith.top.top_document_query.concept_graphs_api.model.PipelineMultipartConfigurations;
import care.smith.top.top_document_query.concept_graphs_api.model.ServerInputBinding;
import jakarta.annotation.Nonnull;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.commons.lang3.tuple.Pair;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class ConceptPipelineApiDelegateImpl implements ConceptPipelineApiDelegate {
  private final Logger LOGGER = Logger.getLogger(ConceptPipelineApiDelegateImpl.class.getName());

  @Autowired private ConceptGraphsService conceptGraphsService;
  @Autowired private ConceptClusterService conceptClusterService;
  @Autowired private DocumentQueryService documentQueryService;

  @Value("${top.documents.default-adapter:#{null}}")
  private String defaultDataSourceId;

  @Override
  public ResponseEntity<ConceptGraphManagerStatus> getConceptPipelineManagerStatus() {
    ConceptGraphManagerStatus conceptGraphManagerStatus =
        new ConceptGraphManagerStatus()
            .status(
                conceptGraphsService.cgApiEnabled
                    && conceptGraphsService.pipelineManagerIsAccessible())
            .enabled(conceptGraphsService.cgApiEnabled);
    return new ResponseEntity<>(conceptGraphManagerStatus, HttpStatus.OK);
  }

  @Override
  public ResponseEntity<Map<String, ConceptGraphStat>> getConceptGraphStatistics(
      String pipelineId) {
    Map<String, ConceptGraphStat> statistics =
        conceptGraphsService.getAllConceptGraphStatistics(stringConformity(pipelineId));
    if (statistics == null) return ResponseEntity.of(Optional.empty());
    return ResponseEntity.ok(statistics);
  }

  @Override
  public ResponseEntity<ConceptGraph> getConceptGraph(String pipelineId, String graphId) {
    return ResponseEntity.ok(
        conceptGraphsService.getConceptGraphForIdAndProcess(graphId, stringConformity(pipelineId)));
  }

  @Override
  public ResponseEntity<List<ConceptGraphPipeline>> getConceptGraphPipelines() {
    return ResponseEntity.ok(conceptGraphsService.getAllStoredProcesses());
  }

  @Override
  @PreAuthorize("hasRole('ADMIN')")
  public ResponseEntity<Void> deleteConceptPipelineById(String pipelineId) {
    final String finalPipelineId = stringConformity(pipelineId);
    PipelineResponse clusterResponse =
        conceptClusterService.deleteCompletePipelineAndResults(finalPipelineId);
    PipelineResponse graphResponse = conceptGraphsService.deletePipeline(finalPipelineId);
    if ((Objects.equals(clusterResponse.getStatus(), PipelineResponseStatus.SUCCESSFUL)
            && Objects.equals(graphResponse.getStatus(), PipelineResponseStatus.SUCCESSFUL))
        || Objects.requireNonNull(graphResponse.getResponse()).contains("no such process"))
      return ResponseEntity.ok().build();
    return ResponseEntity.internalServerError().build();
  }

  @Override
  public ResponseEntity<ConceptGraphPipeline> getConceptGraphPipelineById(String pipelineId) {
    if (!conceptGraphsService.cgApiEnabled) return ResponseEntity.of(Optional.empty());
    if (!conceptGraphsService.pipelineManagerIsAccessible()) return serviceNotFoundError();
    ConceptGraphPipeline pipeline = new ConceptGraphPipeline();
    final String finalPipelineId = stringConformity(pipelineId);
    try {
      pipeline =
          conceptGraphsService.getAllStoredProcesses().stream()
              .filter(
                  conceptGraphPipeline ->
                      conceptGraphPipeline.getPipelineId().equalsIgnoreCase(finalPipelineId))
              .findFirst()
              .orElseThrow();
    } catch (NoSuchElementException e) {
      LOGGER.fine(String.format("A pipeline with id '%s' was not found", finalPipelineId));
    }
    return ResponseEntity.ok(pipeline);
  }

  @Override
  public ResponseEntity<ConceptGraphPipelineInput> getConceptGraphPipelineInput(String pipelineId) {
    return ResponseEntity.of(
        conceptGraphsService
            .getStoredPipelineConfiguration(stringConformity(pipelineId), null)
            .map(configuration -> configuration.input())
            .filter(ServerInputBinding.class::isInstance)
            .map(ServerInputBinding.class::cast)
            .filter(
                input ->
                    "server".equals(input.kind())
                        && input.dataSourceId() != null
                        && !input.dataSourceId().isBlank()
                        && input.index() != null
                        && !input.index().isBlank())
            .map(
                input ->
                    new ConceptGraphPipelineInput(
                        ConceptGraphPipelineInput.KindEnum.SERVER,
                        input.dataSourceId(),
                        input.index())));
  }

  @Override
  public ResponseEntity<String> getConceptGraphPipelineConfiguration(
      String pipelineId, String language) {
    String config = conceptGraphsService.getPipelineConfig(stringConformity(pipelineId), language);
    if (Objects.equals(config, "{}")) return ResponseEntity.notFound().build();
    JSONObject jsonObject = new JSONObject(config);
    String configStr = jsonObject.has("config") ? jsonObject.get("config").toString() : "{}";
    return ResponseEntity.of(Optional.ofNullable(configStr));
  }

  @Override
  @PreAuthorize("hasRole('ADMIN')")
  public ResponseEntity<PipelineResponse> startConceptGraphPipelineWithJson(
      String index, String body, String dataSource) {
    PipelineResponse pipelineResponse;
    JSONObject request;
    HashMap<String, String> requestParams =
        new HashMap<>(Map.of("name", "default", "language", "en"));
    HashMap<String, Boolean> queryArgs =
        new HashMap<>(Map.of("skip_present", true, "return_statistics", false));
    try {
      request = new JSONObject(body);
      if (hasReservedInput(request)) {
        return badRequest(
            "'input' and 'config.input' are reserved for the trusted input binding.", "default");
      }
      if (request.has("config") && request.optJSONObject("config") == null) {
        return badRequest("'config' must be a JSON object.", "default");
      }
      if (request.has("dataSourceId")) {
        return badRequest(
            "'dataSourceId' is reserved; use the dataSource request parameter.", "default");
      }
      for (String key : List.of("name", "language", "skip_present", "return_statistics")) {
        if (!request.has(key)) continue;
        if (List.of("name", "language").contains(key)) {
          requestParams.put(key, request.getString(key));
        } else {
          queryArgs.put(key, request.getBoolean(key));
          request.remove(key);
        }
      }
    } catch (JSONException | ClassCastException | NullPointerException e) {
      return badRequest(
          "The pipeline configuration must contain valid JSON field types.", "default");
    }

    String selectedDataSourceId = dataSource != null ? dataSource : defaultDataSourceId;
    Optional<TextAdapterConfig> selectedAdapter =
        documentQueryService.getTextAdapterConfig(selectedDataSourceId);
    if (selectedAdapter.isEmpty()) {
      return badRequest("No configured document server matches 'dataSourceId'.", "default");
    }
    TextAdapterConfig textAdapterConfig = selectedAdapter.get();
    Optional<ServerInputBinding> input = serverInputBinding(textAdapterConfig, index);
    if (input.isEmpty()) {
      return badRequest(singleIndexError(), "default");
    }

    JSONObject documentServerConfig =
        new JSONObject(createDocumentServerConfigMap(textAdapterConfig, input.get().index()));
    JSONObject vectorStoreServerConfig =
        new JSONObject(createVectorStoreServerMap(textAdapterConfig));
    JSONObject cgApiConfig = new JSONObject(createCgServerMap(textAdapterConfig));
    request.put("document_server", documentServerConfig);
    request.put("vectorstore_server", vectorStoreServerConfig);

    @Nonnull String processName = Objects.requireNonNullElse(requestParams.get("name"), "default");

    pipelineResponse =
        conceptGraphsService.initPipeline(
            stringConformity(processName),
            requestParams.get("language"),
            queryArgs.get("skip_present"),
            queryArgs.get("return_statistics"),
            request,
            input.get(),
            cgApiConfig);
    if (Objects.requireNonNull(pipelineResponse.getStatus())
        .equals(PipelineResponseStatus.FAILED)) {
      return ResponseEntity.of(Optional.of(pipelineResponse));
    }
    return ResponseEntity.ok(pipelineResponse);
  }

  @Override
  @PreAuthorize("hasRole('ADMIN')")
  public ResponseEntity<PipelineResponse> startConceptGraphPipeline(
      String pipelineId,
      String dataSourceId,
      String index,
      Boolean skipPresent,
      Boolean returnStatistics,
      String language,
      MultipartFile data,
      MultipartFile labels,
      MultipartFile dataConfig,
      MultipartFile embeddingConfig,
      MultipartFile clusteringConfig,
      MultipartFile graphConfig) {
    @Nonnull
    String finalPipelineId = Objects.requireNonNullElse(stringConformity(pipelineId), "default");
    boolean serverSelected = dataSourceId != null || defaultDataSourceId != null;
    if (data != null && (serverSelected || index != null)) {
      return badRequest(
          "A ZIP upload cannot be combined with an index or an explicit/default document server.",
          finalPipelineId);
    }
    if (data == null && !serverSelected) {
      return badRequest(
          "Neither 'data' nor configuration for a document server ('dataSourceId') were provided.",
          finalPipelineId);
    }

    TextAdapterConfig textAdapterConfig = null;
    ServerInputBinding serverInput = null;
    if (data == null) {
      Optional<TextAdapterConfig> selectedAdapter =
          documentQueryService.getTextAdapterConfig(
              dataSourceId != null ? dataSourceId : defaultDataSourceId);
      if (selectedAdapter.isEmpty()) {
        return badRequest(
            "No configured document server matches 'dataSourceId'.", finalPipelineId);
      }
      textAdapterConfig = selectedAdapter.get();
      Optional<ServerInputBinding> binding = serverInputBinding(textAdapterConfig, index);
      if (binding.isEmpty()) {
        return badRequest(singleIndexError(), finalPipelineId);
      }
      serverInput = binding.get();
    }

    Map<String, File> configMap =
        Stream.of(
                Pair.of(ConceptGraphPipelineStepsEnum.DATA.getValue(), dataConfig),
                Pair.of(ConceptGraphPipelineStepsEnum.EMBEDDING.getValue(), embeddingConfig),
                Pair.of(ConceptGraphPipelineStepsEnum.CLUSTERING.getValue(), clusteringConfig),
                Pair.of(ConceptGraphPipelineStepsEnum.GRAPH.getValue(), graphConfig))
            .filter(pair -> pair.getRight() != null)
            .collect(
                Collectors.toMap(
                    Map.Entry::getKey,
                    e -> {
                      try {
                        return e.getValue().getResource().getFile();
                      } catch (IOException ex) {
                        throw new RuntimeException(ex);
                      }
                    }));

    File documentServerConfiguration = null;
    String serverIndex = serverInput == null ? null : serverInput.index();
    if (textAdapterConfig != null) {
      try {
        documentServerConfiguration = File.createTempFile("tmp-", "-document_server_config");
        Files.write(
            documentServerConfiguration.toPath(),
            createServerConfigLines(
                textAdapterConfig,
                config -> createDocumentServerConfigMap(config, serverIndex)));
        documentServerConfiguration.deleteOnExit();

        File vectorStoreConfiguration =
            File.createTempFile("tmp-", "-vector_store_server_config");
        Files.write(
            vectorStoreConfiguration.toPath(),
            createServerConfigLines(textAdapterConfig, this::createVectorStoreServerMap));
        vectorStoreConfiguration.deleteOnExit();
        configMap.put("vectorstore_server", vectorStoreConfiguration);
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
    }

    try {
      PipelineMultipartConfigurations configurations =
          new PipelineMultipartConfigurations(
              configMap.get("vectorstore_server"),
              configMap.get(ConceptGraphPipelineStepsEnum.DATA.getValue()),
              configMap.get(ConceptGraphPipelineStepsEnum.EMBEDDING.getValue()),
              configMap.get(ConceptGraphPipelineStepsEnum.CLUSTERING.getValue()),
              configMap.get(ConceptGraphPipelineStepsEnum.GRAPH.getValue()));
      File labelsFile = labels != null ? labels.getResource().getFile() : null;
      PipelineResponse pipelineResponse =
          data == null
              ? conceptGraphsService.initPipeline(
                  serverInput,
                  documentServerConfiguration,
                  configurations,
                  labelsFile,
                  finalPipelineId,
                  language,
                  skipPresent,
                  returnStatistics)
              : conceptGraphsService.initPipeline(
                  new FreshZipInput(),
                  data.getResource().getFile(),
                  configurations,
                  labelsFile,
                  finalPipelineId,
                  language,
                  skipPresent,
                  returnStatistics);
      if (Objects.equals(pipelineResponse.getStatus(), PipelineResponseStatus.FAILED)) {
        return ResponseEntity.of(Optional.of(pipelineResponse));
      }
      return ResponseEntity.ok(pipelineResponse);
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  @Override
  @PreAuthorize("hasRole('ADMIN')")
  public ResponseEntity<Void> stopConceptGraphPipeline(String pipelineId) {
    conceptGraphsService.stopPipeline(stringConformity(pipelineId));
    return ResponseEntity.ok().build();
  }

  private ResponseEntity<ConceptGraphPipeline> serviceNotFoundError() {
    String logMessage = "Concept Graphs API service not found.";
    if (conceptGraphsService.cgApiEnabled) {
      LOGGER.severe(logMessage);
    } else {
      LOGGER.fine(logMessage + " But it was not enabled in application's configuration.");
    }
    return ResponseEntity.of(
        Optional.of(
            new ConceptGraphPipeline().pipelineId(null).status(PipelineResponseStatus.FAILED)));
  }

  private Map<String, String> createVectorStoreServerMap(TextAdapterConfig textAdapterConfig) {
    Map<String, String> configMap =
        new HashMap<>(
            Map.of(
                "url", textAdapterConfig.getVectorStore().getConnection().getUrl(),
                "port", textAdapterConfig.getVectorStore().getConnection().getPort()));
    if (textAdapterConfig.getVectorStore().getConnection().getAlternateUrl() != null) {
      configMap.put(
          "alternate_url", textAdapterConfig.getVectorStore().getConnection().getAlternateUrl());
    }
    return configMap;
  }

  private Map<String, String> createCgServerMap(TextAdapterConfig textAdapterConfig) {
    Map<String, String> configMap =
        new HashMap<>(
            Map.of(
                "url", textAdapterConfig.getConceptGraph().getConnection().getUrl(),
                "port", textAdapterConfig.getConceptGraph().getConnection().getPort()));
    if (textAdapterConfig.getConceptGraph().getConnection().getAlternateUrl() != null) {
      configMap.put(
          "alternate_url", textAdapterConfig.getConceptGraph().getConnection().getAlternateUrl());
    }
    return configMap;
  }

  private Map<String, String> createDocumentServerConfigMap(
      TextAdapterConfig textAdapterConfig, String index) {
    Map<String, String> configMap =
        new HashMap<>(
            Map.of(
                "url", textAdapterConfig.getConnection().getUrl(),
                "port", textAdapterConfig.getConnection().getPort(),
                "index", index,
                "size", String.valueOf(textAdapterConfig.getBatchSize()),
                "label_key", textAdapterConfig.getLabelKey(),
                "other_id", textAdapterConfig.getOtherId()));
    if (textAdapterConfig.getConnection().getAlternateUrl() != null) {
      configMap.put("alternate_url", textAdapterConfig.getConnection().getAlternateUrl());
    }
    if (textAdapterConfig.getReplaceFields() != null) {
      configMap.put(
          "replace_keys",
          textAdapterConfig.getReplaceFields().keySet().stream()
              .map(key -> key + ": " + textAdapterConfig.getReplaceFields().get(key))
              .collect(Collectors.joining(", ", "{", "}")));
    }
    return configMap;
  }

  private Optional<ServerInputBinding> serverInputBinding(
      TextAdapterConfig config, String requestedIndex) {
    if (requestedIndex == null || requestedIndex.isBlank()) return Optional.empty();
    try {
      String selectedIndex = IndexSelection.select(config, List.of(requestedIndex)).singleIndex();
      return Optional.of(new ServerInputBinding(config.getId(), selectedIndex));
    } catch (IllegalArgumentException | IllegalStateException | NullPointerException e) {
      return Optional.empty();
    }
  }

  private boolean hasReservedInput(JSONObject request) {
    if (request.has("input")) return true;
    JSONObject config = request.optJSONObject("config");
    return config != null && config.has("input");
  }

  private String singleIndexError() {
    return "Select exactly one nonblank index allowed by the document server configuration.";
  }

  private ResponseEntity<PipelineResponse> badRequest(String message, String pipelineId) {
    return ResponseEntity.badRequest()
        .body(
            new PipelineResponse()
                .pipelineId(pipelineId)
                .response(message)
                .status(PipelineResponseStatus.FAILED));
  }

  private List<String> createServerConfigLines(
      TextAdapterConfig textAdapterConfig,
      Function<TextAdapterConfig, Map<String, String>> configMapper) {
    List<String> l = new ArrayList<>();
    configMapper
        .apply(textAdapterConfig)
        .forEach((k, v) -> l.add(String.format("\"%s\": \"%s\"", k, v)));
    return l;
  }
}
