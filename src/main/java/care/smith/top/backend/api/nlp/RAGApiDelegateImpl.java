package care.smith.top.backend.api.nlp;

import care.smith.top.backend.api.RagApiDelegate;
import care.smith.top.backend.service.nlp.DocumentService;
import care.smith.top.backend.service.nlp.RAGService;
import care.smith.top.model.RAGAnswer;
import care.smith.top.model.RAGFilter;
import care.smith.top.model.RAGStatus;
import care.smith.top.top_document_query.util.NLPUtils;
import java.io.IOException;
import java.util.Set;
import org.json.JSONObject;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

@Service
public class RAGApiDelegateImpl implements RagApiDelegate {
  private final RAGService ragService;

  public RAGApiDelegateImpl(RAGService ragService, DocumentService documentService) {
    this.ragService = ragService;
  }

  @Override
  @PreAuthorize("hasRole('ADMIN')")
  public ResponseEntity<String> initializeRAG(String process, Boolean force, Object body) {
    String finalProcess = NLPUtils.stringConformity(process);
    return ResponseEntity.ok(ragService.initializeRAG(finalProcess, force, (JSONObject) body));
  }

  @Override
  public ResponseEntity<RAGAnswer> poseQuestionToRAG(String process, String q) {
    validateQuestion(process, q, true);
    String finalProcess = NLPUtils.stringConformity(process);
    return ResponseEntity.ok(ragService.poseQuestion(finalProcess, q));
  }

  @Override
  public ResponseEntity<RAGAnswer> poseQuestionToRAGWithFilter(
      String process, String q, RAGFilter ragFilter) {
    validateQuestion(process, q, false);
    String finalProcess = NLPUtils.stringConformity(process);
    return ResponseEntity.ok(ragService.poseQuestionWithFilter(finalProcess, q, ragFilter));
  }

  private static void validateQuestion(String process, String question, boolean corpusGet) {
    if (process == null || process.isBlank() || question == null || question.isBlank()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
    if (RequestContextHolder.getRequestAttributes()
        instanceof ServletRequestAttributes attributes) {
      var request = attributes.getRequest();
      for (var entry : request.getParameterMap().entrySet()) {
        if (!Set.of("process", "q").contains(entry.getKey()) || entry.getValue().length != 1) {
          throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
      }
      // A GET must never silently discard restriction content, even with no declared length.
      if (corpusGet) {
        if (request.getContentType() != null || request.getContentLengthLong() > 0) {
          throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        try {
          if (request.getInputStream().read() != -1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
          }
        } catch (IOException e) {
          throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
      }
    }
  }

  @Override
  public ResponseEntity<RAGStatus> getStatusOfRAG(String process) {
    String finalProcess = NLPUtils.stringConformity(process);
    return ResponseEntity.ok(ragService.getStatus(finalProcess));
  }
}
