package care.smith.top.backend.api;

import static org.junit.jupiter.api.Assertions.*;

import care.smith.top.model.*;
import care.smith.top.top_document_query.adapter.config.QueryExpansionConfig;
import care.smith.top.top_document_query.concept_graphs_api.model.QueryExpansionProfileEntity;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class QueryExpansionApiDelegateImplTest {
  // Exercise draft generation directly, without Spring, external services or containers.
  private QueryExpansionGeneratedEntityDrafts generate(QueryExpansionResponse response)
      throws ReflectiveOperationException {
    Class<?> contextType =
        Class.forName(QueryExpansionApiDelegateImpl.class.getName() + "$QueryExpansionContext");
    var constructor = contextType.getDeclaredConstructors()[0];
    constructor.setAccessible(true);
    Object context =
        constructor.newInstance(
            "test", new QueryExpansionProfileEntity(), List.of(), new QueryExpansionConfig());
    return ReflectionTestUtils.invokeMethod(
        new QueryExpansionApiDelegateImpl(),
        "createGeneratedEntityDrafts",
        Map.of(),
        response,
        context);
  }

  private SingleConcept generateConcept(List<String> terms, String label, String language)
      throws ReflectiveOperationException {
    var drafts =
        generate(
            new QueryExpansionResponse()
                .language(language)
                .concepts(
                    List.of(
                        new QueryExpansionConcept()
                            .id("concept")
                            .category("diagnosis")
                            .label(label)
                            .terms(terms))));
    assertEquals(2, drafts.getSingleConcepts().size());
    assertNoSynonyms(drafts.getSingleConcepts().getFirst());
    return drafts.getSingleConcepts().get(1);
  }

  private void assertNoSynonyms(SingleConcept concept) {
    assertTrue(concept.getSynonyms() == null || concept.getSynonyms().isEmpty());
  }

  @Test
  void retainsVariantsInOrderWithTheTitleLanguageAndNoCrossConceptMixing() throws Exception {
    var drafts =
        generate(
            new QueryExpansionResponse()
                .language("de")
                .concepts(
                    List.of(
                        new QueryExpansionConcept()
                            .id("a")
                            .category("diagnosis")
                            .terms(
                                List.of(
                                    "Myokarditis",
                                    " Herzmuskelentzündung ",
                                    "Entzündung des Myokards")),
                        new QueryExpansionConcept()
                            .id("b")
                            .category("diagnosis")
                            .terms(List.of("Perikarditis", "Herzbeutelentzündung")))));
    var first = drafts.getSingleConcepts().get(1);
    assertEquals("Myokarditis", first.getTitles().getFirst().getText());
    assertEquals(
        List.of(
            new LocalisableText().lang("de").text("Herzmuskelentzündung"),
            new LocalisableText().lang("de").text("Entzündung des Myokards")),
        first.getSynonyms());
    assertEquals(
        List.of(new LocalisableText().lang("de").text("Herzbeutelentzündung")),
        drafts.getSingleConcepts().get(2).getSynonyms());
    assertNoSynonyms(drafts.getSingleConcepts().getFirst());
  }

  @Test
  void trimsVariantsAndIgnoresCaseDuplicatesNullsAndBlanks() throws Exception {
    var draft =
        generateConcept(
            Arrays.asList(
                " Myocarditis ",
                "myocarditis",
                null,
                " ",
                " Inflammation ",
                "INFLAMMATION",
                "Carditis"),
            "Unused label",
            null);
    assertEquals(" Myocarditis ", draft.getTitles().getFirst().getText());
    assertEquals(
        List.of(
            new LocalisableText().lang("en").text("Inflammation"),
            new LocalisableText().lang("en").text("Carditis")),
        draft.getSynonyms());
  }

  @Test
  void invalidFirstTermUsesLabelWithoutLosingLaterTerms() throws Exception {
    for (String invalid : Arrays.asList(null, "", " \t")) {
      var draft = generateConcept(Arrays.asList(invalid, " label ", " Variant "), "Label", "en");
      assertEquals("Label", draft.getTitles().getFirst().getText());
      assertEquals(List.of(new LocalisableText().lang("en").text("Variant")), draft.getSynonyms());
    }
  }

  @Test
  void absentTermsKeepLabelOrGenericFallbackWithoutInventingVariants() throws Exception {
    for (List<String> terms :
        Arrays.<List<String>>asList(null, List.of(), Arrays.asList(null, " "))) {
      var draft = generateConcept(terms, "Label", "en");
      assertEquals("Label", draft.getTitles().getFirst().getText());
      assertNoSynonyms(draft);
    }
    var fallback = generateConcept(null, " ", "en");
    assertEquals("Query expansion concept", fallback.getTitles().getFirst().getText());
    assertNoSynonyms(fallback);
    assertNoSynonyms(generateConcept(List.of("Only term"), "Label", "en"));
  }

  @Test
  void expansionsFallbackStillCreatesSeparateTermsWithoutVariants() throws Exception {
    var drafts =
        generate(
            new QueryExpansionResponse()
                .expansions(
                    Map.of(
                        "diagnosis",
                        List.of(
                            new QueryExpansionCandidate().category("diagnosis").term("Myocarditis"),
                            new QueryExpansionCandidate().category("diagnosis").term("MYOCARDITIS"),
                            new QueryExpansionCandidate().category("diagnosis").term("Carditis"),
                            new QueryExpansionCandidate().category("synonym").term("Skipped")))));
    assertEquals(
        List.of("diagnosis", "Myocarditis", "Carditis"),
        drafts.getSingleConcepts().stream()
            .map(draft -> draft.getTitles().getFirst().getText())
            .toList());
    drafts.getSingleConcepts().forEach(this::assertNoSynonyms);
  }

  @Test
  void synonymCategoryIsStillSkipped() throws Exception {
    var drafts =
        generate(
            new QueryExpansionResponse()
                .concepts(
                    List.of(
                        new QueryExpansionConcept()
                            .id("a")
                            .category(" Synonyms ")
                            .terms(List.of("Original", "Variant")))));
    assertTrue(drafts.getSingleConcepts().isEmpty());
    assertTrue(drafts.getCompositeConcepts().isEmpty());
  }
}
