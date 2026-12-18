package care.smith.top.backend.service.nlp;

import care.smith.top.backend.model.neo4j.ConceptNodeEntity;
import care.smith.top.backend.model.neo4j.DocumentNodeEntity;
import care.smith.top.backend.model.neo4j.PhraseNodeEntity;
import care.smith.top.backend.repository.neo4j.ConceptClusterNodeRepository;
import care.smith.top.backend.repository.neo4j.DocumentNodeRepository;
import care.smith.top.backend.repository.neo4j.PhraseNodeRepository;
import care.smith.top.backend.service.ContentService;
import care.smith.top.model.ConceptCluster;
import care.smith.top.model.ConceptClusterCreationDef;
import care.smith.top.model.PipelineResponse;
import care.smith.top.model.PipelineResponseStatus;
import care.smith.top.top_document_query.adapter.DocumentReference;
import care.smith.top.top_document_query.adapter.TextAdapter;
import care.smith.top.top_document_query.concept_graphs_api.ConceptPipelineManager;
import care.smith.top.top_document_query.concept_graphs_api.model.ConceptGraphEntity;
import care.smith.top.top_document_query.concept_graphs_api.model.PhraseDocumentObject;
import care.smith.top.top_document_query.concept_graphs_api.model.ServerInputBinding;
import care.smith.top.top_document_query.util.NLPUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;
import org.neo4j.cypherdsl.core.Cypher;
import org.neo4j.cypherdsl.core.Node;
import org.neo4j.cypherdsl.core.Statement;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

@Service
public class ConceptClusterService implements ContentService {
  private static final Logger LOGGER = Logger.getLogger(ConceptClusterService.class.getName());

  @Value("${spring.paging.page-size:10}")
  private int pageSize = 10;

  private ConceptPipelineManager pipelineManager = null;
  private final ConceptClusterNodeRepository conceptNodeRepository;
  private final PhraseNodeRepository phraseNodeRepository;
  private final DocumentNodeRepository documentNodeRepository;
  private final HashMap<String, Thread> conceptClusterProcesses;
  private final Map<String, String> importFailures = new ConcurrentHashMap<>();

  public String getImportFailure(String processId) {
    return importFailures.get(processId);
  }

  public ServerInputBinding getServerInputBinding(String processId) {
    var stored =
        pipelineManager
            .getStoredPipelineConfiguration(processId, "en")
            .orElseThrow(() -> new IllegalArgumentException("Missing stored pipeline binding"));
    if (!(stored.input() instanceof ServerInputBinding binding)) {
      throw new IllegalArgumentException(
          "Graph import requires a server binding; ZIP is unsupported");
    }
    return binding;
  }

  public ConceptClusterService(
      @Value("${top.documents.concept-graphs-api.uri}") String conceptGraphsApiUri,
      ConceptClusterNodeRepository conceptNodeRepository,
      PhraseNodeRepository phraseNodeRepository,
      DocumentNodeRepository documentNodeRepository) {
    try {
      pipelineManager = new ConceptPipelineManager(conceptGraphsApiUri);
    } catch (MalformedURLException | URISyntaxException e) {
      LOGGER.severe(
          "Couldn't initialize pipelineManager; document related functions won't be available.");
    }
    conceptClusterProcesses = new HashMap<>();
    this.conceptNodeRepository = conceptNodeRepository;
    this.phraseNodeRepository = phraseNodeRepository;
    this.documentNodeRepository = documentNodeRepository;
  }

  public HashMap<String, Thread> getConceptClusterProcesses() {
    return conceptClusterProcesses;
  }

  public Thread getConceptClusterProcess(String pipelineId) {
    return conceptClusterProcesses.get(pipelineId);
  }

  public Boolean conceptClusterProcessesContainsKey(String pipelineId) {
    if (conceptClusterProcesses.containsKey(pipelineId)) return true;
    if (getCorpusIdsInNeo4j().contains(pipelineId)) {
      conceptClusterProcesses.put(pipelineId, new Thread());
      conceptClusterProcesses.get(pipelineId).start();
      return true;
    }
    return false;
  }

  public HashMap<String, Thread> addToClusterProcesses(
      String pipelineId, Thread clusterCreationThread) {
    conceptClusterProcesses.put(pipelineId, clusterCreationThread);
    return conceptClusterProcesses;
  }

  public Thread removeFromClusterProcesses(String pipelineId) {
    importFailures.remove(pipelineId);
    return conceptClusterProcesses.remove(pipelineId);
  }

  public PipelineResponse deleteCompletePipelineAndResults(String pipelineId) {
    PipelineResponse pipelineResponse = new PipelineResponse().pipelineId(pipelineId);
    try {
      if (conceptClusterProcessesContainsKey(pipelineId)) {
        if (getConceptClusterProcess(pipelineId).isAlive())
          getConceptClusterProcess(pipelineId).interrupt();
        removeFromClusterProcesses(pipelineId);
      }
      evictConceptsFromCache(pipelineId);
      removeClustersFromNeo4j(pipelineId);
    } catch (Exception e) {
      return pipelineResponse
          .status(PipelineResponseStatus.FAILED)
          .response("Pipeline could not be deleted. -- " + e.getMessage());
    }
    return pipelineResponse.status(PipelineResponseStatus.SUCCESSFUL).response("Pipeline deleted.");
  }

  static Statement conceptWithId(String id) {
    Node concept =
        Cypher.node("Concept").named("concept").withProperties("conceptId", Cypher.literalOf(id));
    return Cypher.match(concept).returning(concept).build();
  }

  @Override
  public long count() {
    return conceptNodeRepository.count();
  }

  @CacheEvict(value = "concepts", allEntries = true)
  public void evictAllConceptsFromCache() {}

  @CacheEvict(value = "concepts", key = "{#corpusId}")
  public void evictConceptsFromCache(String corpusId) {}

  @Cacheable(value = "concepts")
  public Page<ConceptCluster> concepts() {
    return conceptsForPage(null, null);
  }

  @Cacheable(value = "concepts", key = "{#corpusId}")
  public Page<ConceptCluster> concepts(String corpusId) {
    return conceptsForPage(NLPUtils.stringConformity(corpusId), null);
  }

  public Page<ConceptCluster> conceptsForPage(String corpusId, Integer page) {
    List<ConceptCluster> conceptClusterList =
        conceptNodeRepository.findAll().stream()
            .filter(conceptNodeEntity ->
                corpusId == null || Objects.equals(conceptNodeEntity.corpusId(), corpusId))
            .sorted(Comparator.comparing(ConceptNodeEntity::conceptId))
            .map(ConceptNodeEntity::toApiModel)
            .collect(Collectors.toList());
    return new PageImpl<>(conceptClusterList, getPageRequestOf(page), conceptClusterList.size());
  }

  public ConceptCluster conceptById(String conceptId, String corpusId) {
    return conceptNodeRepository
        .findOne(conceptWithId(conceptId))
        .filter(conceptNodeEntity ->
            corpusId == null || Objects.equals(conceptNodeEntity.corpusId(), corpusId))
        .orElse(ConceptNodeEntity.nullConceptNode())
        .toApiModel();
  }

  public Page<ConceptCluster> conceptsByDocumentId(
      DocumentReference reference, String corpusId, Integer page) {
    List<ConceptCluster> conceptClusterList =
        conceptNodeRepository
            .getConceptNodesByDocumentIdAndCorpusId(
                reference.documentId(), reference.dataSourceId(), reference.index(), corpusId)
            .stream()
            .sorted(Comparator.comparing(ConceptNodeEntity::conceptId))
            .map(ConceptNodeEntity::toApiModel)
            .collect(Collectors.toList());
    return new PageImpl<>(conceptClusterList, getPageRequestOf(page), conceptClusterList.size());
  }

  public Page<ConceptCluster> conceptsByLabels(List<String> labels, String corpusId, Integer page) {
    List<ConceptCluster> conceptClusterList =
        conceptNodeRepository.getConceptNodesByLabels(labels).stream()
            .filter(conceptNodeEntity ->
                corpusId == null || Objects.equals(conceptNodeEntity.corpusId(), corpusId))
            .sorted(Comparator.comparing(ConceptNodeEntity::conceptId))
            .map(ConceptNodeEntity::toApiModel)
            .collect(Collectors.toList());
    return new PageImpl<>(conceptClusterList, getPageRequestOf(page), conceptClusterList.size());
  }

  public Page<ConceptCluster> conceptsByPhraseIds(
      List<String> phraseIds, String corpusId, Integer page) {
    List<ConceptCluster> conceptClusterList =
        conceptNodeRepository.getConceptNodesByPhrases(phraseIds).stream()
            .filter(conceptNodeEntity ->
                corpusId == null || Objects.equals(conceptNodeEntity.corpusId(), corpusId))
            .sorted(Comparator.comparing(ConceptNodeEntity::conceptId))
            .map(ConceptNodeEntity::toApiModel)
            .collect(Collectors.toList());
    return new PageImpl<>(conceptClusterList, getPageRequestOf(page), conceptClusterList.size());
  }

  public Page<ConceptCluster> conceptsByLabelsAndPhrases(
      List<String> labels, List<String> phraseIds, String corpusId, Integer page) {
    Set<String> retainIds =
        conceptNodeRepository.getConceptNodesByLabels(labels).stream()
            .filter(conceptNodeEntity ->
                corpusId == null || Objects.equals(conceptNodeEntity.corpusId(), corpusId))
            .map(ConceptNodeEntity::conceptId)
            .collect(Collectors.toSet());
    List<ConceptCluster> conceptClusterPhraseList =
        conceptNodeRepository.getConceptNodesByPhrases(phraseIds).stream()
            .sorted(Comparator.comparing(ConceptNodeEntity::conceptId))
            .filter(conceptNodeEntity -> retainIds.contains(conceptNodeEntity.conceptId()))
            .map(ConceptNodeEntity::toApiModel)
            .collect(Collectors.toList());
    return new PageImpl<>(
        conceptClusterPhraseList, getPageRequestOf(page), conceptClusterPhraseList.size());
  }

  public List<String> getCorpusIdsInNeo4j() {
    return conceptNodeRepository.getCorpusIds();
  }

  public Pair<String, Thread> createSpecificGraphsInNeo4j(
      String processName, ConceptClusterCreationDef creationDef, TextAdapter adapter) {
    Map<String, ConceptGraphEntity> graphs =
        pipelineManager.getConceptGraphs(processName, creationDef.getGraphIds());
    ServerInputBinding binding = getServerInputBinding(processName);
    importFailures.remove(processName);
    Thread t =
        new Thread(() -> {
          try {
            if (!binding.dataSourceId().equals(adapter.getConfig().getId())) {
              throw new IllegalArgumentException("Adapter source does not match stored binding");
            }
            Map<DocumentReference, care.smith.top.model.Document> documents = new HashMap<>();
            // Preflight every graph, including excluded nodes, before any persistence.
            for (ConceptGraphEntity graph : graphs.values()) {
              for (var node : graph.getNodes()) {
                for (PhraseDocumentObject document : node.getDocuments()) {
                  document.validateProvenance(); // Also covers setter-built DTOs.
                  DocumentReference reference = document.getReference();
                  if (reference == null)
                    throw new IllegalArgumentException(
                        "ZIP/upload graph documents are unsupported");
                  if (!binding.dataSourceId().equals(reference.dataSourceId())) {
                    throw new IllegalArgumentException(
                        "Graph reference source does not match stored binding");
                  }
                  if (!documents.containsKey(reference)) {
                    var hydrated =
                        adapter
                            .getDocument(reference, true)
                            .orElseThrow(() ->
                                new IllegalArgumentException(
                                    "Missing or inaccessible document: " + reference));
                    documents.put(reference, hydrated);
                  }
                }
              }
            }
            graphs.forEach((gId, graph) ->
                createGraphInNeo4j(
                    gId,
                    processName,
                    graph,
                    documents,
                    creationDef.getPhraseExclusions() == null
                        ? List.of()
                        : creationDef.getPhraseExclusions()));
          } catch (Exception e) {
            importFailures.put(processName, e.toString());
            LOGGER.warning("Concept import failed: " + e);
          }
        });
    t.start();
    return new ImmutablePair<>(processName, t);
  }

  public void removeClustersFromNeo4j(String pipelineId) {
    conceptNodeRepository.removeAllNodesForCorpusId(pipelineId);
  }

  public void setPipelineResponseStatus(
      PipelineResponse pipelineResponse, String statusStr, String msgStr) {
    String response = "";
    try {
      ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
      response =
          mapper.writeValueAsString(
              new Object() {
                private final String status = statusStr;
                private final String message = msgStr;

                @SuppressWarnings("unused")
                public String getMessage() {
                  return message;
                }

                @SuppressWarnings("unused")
                public String getStatus() {
                  return status;
                }
              });
    } catch (JsonProcessingException e) {
      e.printStackTrace();
    }
    pipelineResponse.response(response);
  }

  private void createGraphInNeo4j(
      String graphId,
      String processId,
      ConceptGraphEntity conceptGraph,
      Map<DocumentReference, care.smith.top.model.Document> documents,
      List<String> exclude) {
    Map<DocumentReference, List<String>> documentId2PhraseIdMap = new HashMap<>();
    Optional<ConceptNodeEntity> existingConcept =
        conceptNodeRepository.findByCorpusIdAndConceptId(processId, graphId);
    Map<String, PhraseNodeEntity> phraseNodeEntityMap = new HashMap<>();
    Map<String, PhraseDocumentObject[]> phraseDocumentObjectsMap = new HashMap<>();

    Arrays.stream(conceptGraph.getNodes())
        .filter(node -> !exclude.contains(node.getId()))
        .forEach(phraseNodeObject -> {
          Arrays.stream(phraseNodeObject.getDocuments())
              .forEach(documentObject -> {
                documentId2PhraseIdMap
                    .computeIfAbsent(documentObject.getReference(), key -> new ArrayList<>())
                    .add(phraseNodeObject.getId());
              });
          phraseNodeEntityMap.put(
              phraseNodeObject.getId(),
              existingConcept.stream()
                  .flatMap(c -> c.conceptPhrases().stream())
                  .filter(p -> Objects.equals(p.phraseId(), phraseNodeObject.getId()))
                  .findFirst()
                  .orElseGet(() ->
                      new PhraseNodeEntity(
                          null, false, phraseNodeObject.getLabel(), phraseNodeObject.getId())));
          phraseDocumentObjectsMap.put(phraseNodeObject.getId(), phraseNodeObject.getDocuments());
        });

    // Save Concept Nodes (and by extension, create relationships 'PHRASE--IN_CONCEPT->CONCEPT' as
    // well as Phrase nodes)
    if (existingConcept.isEmpty()) {
      List<String> labels =
          phraseDocumentObjectsMap.entrySet().stream()
              .sorted(
                  Collections.reverseOrder(
                      Comparator.comparingInt(entry -> entry.getValue().length)))
              .filter(nodeEntry -> phraseNodeEntityMap.containsKey(nodeEntry.getKey()))
              .map(nodeEntry -> phraseNodeEntityMap.get(nodeEntry.getKey()).phraseText())
              .limit(3)
              .collect(Collectors.toList());
      conceptNodeRepository.save(
          new ConceptNodeEntity(
              graphId, processId, labels, new HashSet<>(phraseNodeEntityMap.values())));
    } else {
      ConceptNodeEntity concept = existingConcept.get();
      phraseNodeEntityMap.values().forEach(concept::addPhrase);
      conceptNodeRepository.save(concept);
    }

    // Create Relations between Phrases 'PHRASE<-HAS_NEIGHBOR->PHRASE'
    Arrays.stream(conceptGraph.getAdjacency())
        .filter(adjacencyObject -> !exclude.contains(adjacencyObject.getId()))
        .forEach(adjacencyObject -> {
          phraseNodeEntityMap
              .get(adjacencyObject.getId())
              .addNeighbors(
                  Arrays.stream(adjacencyObject.getNeighbors())
                      .filter(phraseNodeNeighbors -> !exclude.contains(phraseNodeNeighbors.getId()))
                      .map(neighbor -> phraseNodeEntityMap.get(neighbor.getId()))
                      .collect(Collectors.toSet()));
          phraseNodeRepository.save(phraseNodeEntityMap.get(adjacencyObject.getId()));
        });

    // Save Document Nodes and by extension relationships 'DOCUMENT--HAS_PHRASE->PHRASE'
    documentId2PhraseIdMap.forEach((reference, phraseIds) -> {
      DocumentNodeEntity document =
          documentNodeRepository
              .findById(DocumentNodeEntity.identity(reference))
              .orElseGet(
                  () -> new DocumentNodeEntity(reference, documents.get(reference).getName()));
      phraseIds.stream()
          .distinct()
          .forEach(phraseId ->
              document.addPhrases(
                  phraseNodeEntityMap.get(phraseId),
                  Arrays.stream(phraseDocumentObjectsMap.get(phraseId))
                      .filter(pdo -> reference.equals(pdo.getReference()))
                      .flatMap(pdo ->
                          pdo.getOffsets() == null ? Stream.empty() : pdo.getOffsets().stream())
                      .collect(Collectors.toList())));
      documentNodeRepository.save(document);
    });
  }

  private Pageable getPageRequestOf(Integer page) {
    if (page == null) return Pageable.unpaged();
    return PageRequest.of(page <= 0 ? 0 : page - 1, pageSize);
  }
}
