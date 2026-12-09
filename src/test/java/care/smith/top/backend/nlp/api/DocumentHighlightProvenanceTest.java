package care.smith.top.backend.nlp.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import care.smith.top.backend.api.nlp.DocumentApiDelegateImpl;
import care.smith.top.backend.service.nlp.*;
import care.smith.top.backend.util.nlp.*;
import care.smith.top.model.Document;
import care.smith.top.top_document_query.adapter.*;
import care.smith.top.top_document_query.adapter.config.TextAdapterConfig;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class DocumentHighlightProvenanceTest {
  @Test
  void graphCodePointsHighlightOriginalUnicodeBomCrLfAndMidWordWithoutShifting() {
    var reference =
        new care.smith.top.model.DocumentReference()
            .dataSourceId("source")
            .index("backing")
            .documentId("es-id");
    String text = "\uFEFF😀\r\nabcdef\nΩ end";
    var original =
        new Document()
            .id("es-id")
            .reference(reference)
            .name("title")
            .label("label")
            .score(0.5f)
            .text(text);
    var representation =
        DocumentRepresentation.of(original)
            .addHighlightForCodePointOffsets(
                List.of(new DocumentOffset(1, 2), new DocumentOffset(5, 7)), "<b>", "</b>", 0);
    var result = representation.buildDocument();
    assertEquals(
        "<div ref='documentText'>\uFEFF<b>😀</b>\r\na<b>bc</b>def\nΩ end</div>",
        result.getHighlightedText());
    assertEquals(text, result.getText());
    assertEquals("es-id", result.getId());
    assertEquals(reference, result.getReference());
    assertEquals("label", result.getLabel());
    assertEquals("title", result.getName());
    assertEquals(0.5f, result.getScore());
    assertEquals(result, representation.buildDocument(), "Rendering must not mutate offsets");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            DocumentRepresentation.of(original)
                .addHighlightForCodePointOffsets(
                    List.of(new DocumentOffset(0, 100)), "<b>", "</b>", 0));
  }

  @Test
  void duplicateGraphRangeKeepsCallerLegacyCorrectionInEitherInsertionOrder() {
    var original = new Document().text("😀 abc def ");
    String expected = "<div ref='documentText'>😀 <caller>abc</caller> def </div>";
    for (boolean callerFirst : List.of(true, false)) {
      var representation = DocumentRepresentation.of(original);
      if (callerFirst) {
        representation.addHighlightForOffset(new DocumentOffset(4, 7), "<caller>", "</caller>", 1);
      }
      // Code points 3-6 become the same UTF-16 range 4-7, which needs legacy correction.
      representation.addHighlightForCodePointOffsets(
          List.of(new DocumentOffset(3, 6)), "<graph>", "</graph>", 0);
      if (!callerFirst) {
        representation.addHighlightForOffset(new DocumentOffset(4, 7), "<caller>", "</caller>", 1);
      }
      assertEquals(expected, representation.buildDocument().getHighlightedText());
      assertEquals(expected, representation.buildDocument().getHighlightedText());
    }
  }

  @Test
  void delegateUsesExactReferenceSeparateCorpusAndOriginalTextNotBusinessId() throws Exception {
    var documents = mock(DocumentService.class);
    var phrases = mock(PhraseService.class);
    var adapter = mock(TextAdapter.class);
    var config = new TextAdapterConfig();
    config.setId("source");
    config.setIndex(new String[] {"allowed-alias"});
    when(adapter.getConfig()).thenReturn(config);
    when(documents.getAdapterForDataSource("source")).thenReturn(adapter);
    var ref = new DocumentReference("source", "backing", "es-id");
    when(adapter.getDocument(ref, false))
        .thenReturn(
            Optional.of(new Document().id("business-id").text("\uFEFF😀\nword").label("label")));
    when(phrases.getAllOffsetsForConceptInDocument(ref, "different-corpus", "concept"))
        .thenReturn(List.of(new DocumentOffset(1, 2)));
    var api = new DocumentApiDelegateImpl(documents);
    ReflectionTestUtils.setField(api, "phraseService", phrases);
    var result =
        api.getSingleDocumentById(
                "es-id", "source", "backing", "different-corpus", List.of("concept"), null, null)
            .getBody();
    assertNotNull(result);
    assertEquals("es-id", result.getId());
    assertEquals("backing", result.getReference().getIndex());
    assertEquals("label", result.getLabel());
    assertTrue(result.getHighlightedText().contains(">😀</span>\nword"));
    verify(phrases).getAllOffsetsForConceptInDocument(ref, "different-corpus", "concept");
    verify(adapter, never()).forIndex(anyString());
    when(adapter.getDocument(ref, false)).thenReturn(Optional.empty());
    clearInvocations(phrases);
    api.getSingleDocumentById(
        "es-id", "source", "backing", "different-corpus", List.of("concept"), null, null);
    verifyNoInteractions(phrases);
    verify(adapter, never()).getDocumentById(anyString(), anyBoolean());
  }

  @Test
  void callerOffsetsRemainLegacyUtf16AndNeedNoCorpus() throws Exception {
    var documents = mock(DocumentService.class);
    var adapter = mock(TextAdapter.class);
    var config = new TextAdapterConfig();
    config.setId("source");
    when(adapter.getConfig()).thenReturn(config);
    when(documents.getAdapterForDataSource("source")).thenReturn(adapter);
    when(adapter.getDocument(any(), eq(false)))
        .thenReturn(Optional.of(new Document().text("😀 word ")));
    var api = new DocumentApiDelegateImpl(documents);
    var result =
        api.getSingleDocumentById("id", "source", "index", null, null, List.of("3-7"), null)
            .getBody();
    assertNotNull(result);
    assertTrue(result.getHighlightedText().contains(">word</span>"));
  }
}
