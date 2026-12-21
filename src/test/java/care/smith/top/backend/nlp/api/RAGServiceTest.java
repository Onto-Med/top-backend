package care.smith.top.backend.nlp.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import care.smith.top.backend.service.nlp.RAGService;
import care.smith.top.model.RAGAnswer;
import care.smith.top.model.RAGFilter;
import care.smith.top.model.RAGScope;
import care.smith.top.model.RAGStatus;
import care.smith.top.top_document_query.concept_graphs_api.RAGManager;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class RAGServiceTest {
  @Test
  void typedForwardingPreservesDtosAndDoesNotAddPreflightOrFallback() {
    // Avoid constructing any client: execute only the existing service forwarding methods.
    var manager = mock(RAGManager.class);
    var service = mock(RAGService.class, CALLS_REAL_METHODS);
    ReflectionTestUtils.setField(service, "ragManager", manager);
    var filter = new RAGFilter(RAGScope.DOCUMENTS).documentReferences(List.of());
    var answer =
        new RAGAnswer(
            "None", RAGScope.DOCUMENTS, RAGAnswer.RetrievalOutcomeEnum.NO_SOURCES, List.of());
    String question = "  q & + % # ?  ";
    when(manager.poseQuestion("process", question, filter)).thenReturn(answer);
    assertSame(answer, service.poseQuestionWithFilter("process", question, filter));
    verify(manager).poseQuestion("process", question, filter);
    verifyNoMoreInteractions(manager);

    when(manager.poseQuestion("process", question)).thenReturn(answer);
    assertSame(answer, service.poseQuestion("process", question));
    verify(manager).poseQuestion("process", question);
    verifyNoMoreInteractions(manager);

    var status = new RAGStatus(true).active(true);
    when(manager.getRAGStatus("process")).thenReturn(status);
    assertSame(status, service.getStatus("process"));
    verify(manager).getRAGStatus("process");
    verifyNoMoreInteractions(manager);
  }
}
