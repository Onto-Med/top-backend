package care.smith.top.backend.nlp.api;

import static org.junit.jupiter.api.Assertions.*;

import care.smith.top.backend.service.nlp.DocumentQueryService;
import care.smith.top.model.DataSource;
import care.smith.top.model.QueryType;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DocumentQueryDataSourceTitleTest {
  private DataSource map(String title) {
    TextAdapterConfig config = new TextAdapterConfig();
    config.setId("Stable_Source-ID");
    config.setTitle(title);
    config.setIndex(new String[] {"documents", "archive"});
    DocumentQueryService service =
        new DocumentQueryService() {
          @Override
          public List<TextAdapterConfig> getTextAdapterConfigs() {
            return List.of(config);
          }
        };
    DataSource source = service.getDataSources().getFirst();
    assertEquals("Stable_Source-ID", source.getId());
    assertEquals(QueryType.CONCEPT, source.getQueryType());
    assertEquals(Set.of("documents", "archive"), source.getIndices());
    return source;
  }

  @Test
  void configuredTitleIsDisplayOnlyAndPreservedVerbatim() {
    assertEquals("Readable source", map("Readable source").getTitle());
    assertEquals("  Readable source  ", map("  Readable source  ").getTitle());
  }

  @Test
  void absentNullEmptyAndWhitespaceTitlesKeepLegacyFallback() {
    assertEquals("Stable Source-ID", map(null).getTitle());
    assertEquals("Stable Source-ID", map("").getTitle());
    assertEquals("Stable Source-ID", map(" \t\n").getTitle());
  }
}
