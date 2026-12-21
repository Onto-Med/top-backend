package care.smith.top.backend.api.nlp;

import care.smith.top.backend.api.RagApiController;
import care.smith.top.model.ErrorResponse;
import care.smith.top.top_document_query.concept_graphs_api.RAGRequestException;
import jakarta.validation.ConstraintViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/** RAG-only safe errors: never expose parser, transport, request or upstream text. */
@RestControllerAdvice(assignableTypes = RagApiController.class)
public class RAGExceptionHandler {
  @ExceptionHandler(RAGRequestException.class)
  public ResponseEntity<ErrorResponse> upstream(RAGRequestException exception) {
    int status =
        switch (exception.getReason()) {
          case VALIDATION -> 400;
          case CAPABILITY_UNAVAILABLE -> 409;
          case TRANSPORT -> 502;
          case INVALID_RESPONSE ->
              Integer.valueOf(404).equals(exception.getUpstreamStatus()) ? 404 : 502;
          case UPSTREAM_HTTP -> {
            Integer upstream = exception.getUpstreamStatus();
            yield upstream != null
                    && upstream >= 400
                    && upstream <= 599
                    && HttpStatus.resolve(upstream) != null
                ? upstream
                : 502;
          }
        };
    return error(status);
  }

  @ExceptionHandler({
    HttpMessageNotReadableException.class,
    MissingServletRequestParameterException.class,
    MethodArgumentNotValidException.class,
    HandlerMethodValidationException.class,
    MethodArgumentTypeMismatchException.class,
    ConstraintViolationException.class
  })
  public ResponseEntity<ErrorResponse> invalidRequest() {
    return error(400);
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  public ResponseEntity<ErrorResponse> unsupportedContent() {
    return error(415);
  }

  @ExceptionHandler(ResponseStatusException.class)
  public ResponseEntity<ErrorResponse> ingress(ResponseStatusException exception) {
    int status = exception.getStatusCode().value();
    return error(status == 400 || status == 413 ? status : 502);
  }

  private static ResponseEntity<ErrorResponse> error(int status) {
    String message =
        switch (status) {
          case 400 -> "Invalid RAG request";
          case 401 -> "RAG authentication required";
          case 403 -> "RAG request forbidden";
          case 404 -> "RAG process not found";
          case 409 -> "RAG execution unavailable or incompatible";
          case 413 -> "RAG request payload too large";
          case 415 -> "Unsupported RAG content type";
          default -> "RAG upstream request failed";
        };
    return ResponseEntity.status(status).body(new ErrorResponse(status, message));
  }
}
