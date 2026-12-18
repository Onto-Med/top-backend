package care.smith.top.backend.nlp.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import care.smith.top.backend.service.nlp.DocumentService;
import care.smith.top.top_document_query.adapter.DocumentReference;
import care.smith.top.top_document_query.adapter.config.*;
import care.smith.top.top_document_query.adapter.elasticsearch.ElasticsearchAdapter;
import care.smith.top.top_document_query.elasticsearch.DocumentEntity;
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.*;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.util.ObjectBuilder;
import java.util.*;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class ExactDocumentListingTest {
  @Test
  void exactTupleQueryRetainsAliasScopeAndServerPagingAndHydratesActualHitIdentity()
      throws Exception {
    var client = mock(ElasticsearchClient.class);
    String originalText = String.join(" ", Collections.nCopies(35, "word")) + " beyond-preview";
    List<SearchRequest> requests = new ArrayList<>();
    when(client.search(any(Function.class), eq(DocumentEntity.class)))
        .thenAnswer(invocation -> {
          Function<SearchRequest.Builder, ObjectBuilder<SearchRequest>> fn =
              invocation.getArgument(0);
          requests.add(fn.apply(new SearchRequest.Builder()).build());
          return SearchResponse.of(r ->
              r.took(1)
                  .timedOut(false)
                  .shards(s -> s.total(1).successful(1).failed(0))
                  .hits(h ->
                      h.total(t ->
                              t.value(3)
                                  .relation(
                                      co.elastic.clients.elasticsearch.core.search.TotalHitsRelation
                                          .Eq))
                          .hits(
                              List.of(
                                  Hit.of(hit ->
                                      hit.index("backing-b")
                                          .id("same")
                                          .source(
                                              new DocumentEntity()
                                                  .setId("business-id")
                                                  .setName("title")
                                                  .setText(originalText)))))));
        });
    var config = new TextAdapterConfig();
    config.setConfigVersion(2);
    config.setId("source");
    config.setIndex(new String[] {"allowed-alias", "unselected-alias"});
    config.setBatchSize(1);
    var connection = new Connection();
    connection.setEndpoints(List.of("https://localhost:9200"));
    config.setConnection(connection);
    var root = new ElasticsearchAdapter(config, client);
    var selected = root.forIndex("allowed-alias");
    var service = new DocumentService(null, null);
    var refs =
        Set.of(
            new DocumentReference("source", "backing-a", "same"),
            new DocumentReference("source", "backing-a", "only-a"),
            new DocumentReference("source", "backing-b", "same"),
            new DocumentReference("other-source", "backing-x", "same"));
    var page = service.getDocumentsForReferences(selected, refs, 2);
    assertEquals(3, page.getTotalElements());
    assertEquals(2, page.getNumber());
    var result = page.getContent().getFirst();
    assertEquals("same", result.getId());
    assertEquals("backing-b", result.getReference().getIndex());
    assertEquals("source", result.getReference().getDataSourceId());
    assertEquals("same", result.getReference().getDocumentId());
    assertEquals(String.join(" ", Collections.nCopies(30, "word")), result.getText());
    assertNotEquals(originalText, result.getText());
    SearchRequest request = requests.getFirst();
    assertEquals(List.of("allowed-alias"), request.index());
    assertEquals(2, request.from());
    assertEquals(1, request.size());
    assertTrue(request.trackTotalHits().enabled());
    var query = request.query().bool();
    assertEquals("1", query.minimumShouldMatch());
    assertEquals(2, query.should().size());
    Set<String> indices = new HashSet<>();
    query
        .should()
        .forEach(clause -> {
          var filters = clause.bool().filter();
          assertEquals("_index", filters.get(0).term().field());
          indices.add(filters.get(0).term().value().stringValue());
          assertEquals(
              filters.get(0).term().value().stringValue().equals("backing-a")
                  ? Set.of("same", "only-a")
                  : Set.of("same"),
              Set.copyOf(filters.get(1).ids().values()));
        });
    assertEquals(Set.of("backing-a", "backing-b"), indices);
    assertThrows(IllegalArgumentException.class, () -> selected.forIndex("backing-b"));
  }

  @Test
  void missingOriginalAndEmptyReferencesDoNotFallbackToIdOrBroaderScope() throws Exception {
    var adapter = mock(ElasticsearchAdapter.class);
    var config = new TextAdapterConfig();
    config.setId("source");
    when(adapter.getConfig()).thenReturn(config);
    when(adapter.searchIndexedDocuments(any(), eq(0), eq(true)))
        .thenReturn(org.springframework.data.domain.Page.empty());
    var service = new DocumentService(null, null);
    assertTrue(
        service
            .getDocumentsForReferences(
                adapter, Set.of(new DocumentReference("source", "missing-original", "same")), 0)
            .isEmpty());
    var emptyPage = service.getDocumentsForReferences(adapter, Set.of(), 2);
    assertTrue(emptyPage.isEmpty());
    assertEquals(2, emptyPage.getNumber());
    assertEquals(config.getBatchSize(), emptyPage.getSize());
    assertTrue(
        service
            .getDocumentsForReferences(
                adapter, Set.of(new DocumentReference("wrong-source", "backing", "same")), 0)
            .isEmpty());
    verify(adapter, times(1)).searchIndexedDocuments(any(), eq(0), eq(true));
    verify(adapter, never()).forIndex(anyString());
    verify(adapter, never()).getDocumentById(anyString(), anyBoolean());
    verify(adapter, never()).getDocumentsByIdsPaged(any(), anyInt(), anyBoolean());
  }
}
