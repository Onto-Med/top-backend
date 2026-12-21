package care.smith.top.backend.api.nlp;

import care.smith.top.backend.api.RagApi;
import care.smith.top.backend.api.RagApiController;
import care.smith.top.model.RAGFilter;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

/** Validate presence and raw JSON types before generated DTO binding loses that information. */
@ControllerAdvice(assignableTypes = RagApiController.class)
public class RAGRequestBodyAdvice extends RequestBodyAdviceAdapter {
  static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
  private static final ObjectMapper STRICT_JSON =
      new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

  @Override
  public boolean supports(
      MethodParameter parameter,
      Type targetType,
      Class<? extends HttpMessageConverter<?>> converterType) {
    return parameter.getParameterType() == RAGFilter.class
        && RagApi.class.isAssignableFrom(parameter.getContainingClass())
        && "poseQuestionToRAGWithFilter".equals(parameter.getMethod().getName());
  }

  @Override
  public HttpInputMessage beforeBodyRead(
      HttpInputMessage input,
      MethodParameter parameter,
      Type targetType,
      Class<? extends HttpMessageConverter<?>> converterType) {
    // Spring may use a Reader for other charsets while raw Jackson parsing autodetects bytes.
    // Accept only an absent charset or UTF-8 declaration so both paths retain exact identities.
    try {
      var contentType = input.getHeaders().getContentType();
      if (contentType != null
          && contentType.getCharset() != null
          && !StandardCharsets.UTF_8.equals(contentType.getCharset())) {
        throw invalid();
      }
    } catch (IllegalArgumentException e) {
      throw invalid();
    }
    byte[] bytes;
    try {
      bytes = input.getBody().readNBytes(MAX_BODY_BYTES + 1);
    } catch (IOException e) {
      throw invalid();
    }
    if (bytes.length > MAX_BODY_BYTES) {
      throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
    }
    try (JsonParser parser = STRICT_JSON.createParser(bytes)) {
      JsonNode root = STRICT_JSON.readTree(parser);
      if (root == null || !root.isObject() || parser.nextToken() != null) throw invalid();
      var fields = root.fieldNames();
      while (fields.hasNext()) {
        if (!Set.of("scope", "documentReferences").contains(fields.next())) throw invalid();
      }
      JsonNode scope = root.get("scope");
      if (scope == null || !scope.isTextual()) throw invalid();
      if ("corpus".equals(scope.textValue())) {
        if (root.has("documentReferences")) throw invalid();
      } else if ("documents".equals(scope.textValue())) {
        JsonNode references = root.get("documentReferences");
        if (references == null || !references.isArray()) throw invalid();
        for (JsonNode reference : references) {
          if (!reference.isObject()) throw invalid();
          for (String field : Set.of("dataSourceId", "index", "documentId")) {
            JsonNode identity = reference.get(field);
            if (identity == null || !identity.isTextual() || identity.textValue().isBlank()) {
              throw invalid();
            }
          }
        }
      } else {
        throw invalid();
      }
    } catch (IOException e) {
      throw invalid();
    }
    // Replay the original bytes through the normal converter and @Valid path.
    return new HttpInputMessage() {
      @Override
      public HttpHeaders getHeaders() {
        return input.getHeaders();
      }

      @Override
      public ByteArrayInputStream getBody() {
        return new ByteArrayInputStream(bytes);
      }
    };
  }

  private static ResponseStatusException invalid() {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST);
  }
}
