package care.smith.top.backend.api.nlp;

import jakarta.servlet.http.HttpServletRequest;

/** Scalar validation only; adapter scope/allowlist validation belongs to the library. */
final class DocumentSelection {
  private DocumentSelection() {}

  static void requireScalar(HttpServletRequest request, String name, String value) {
    String[] values = request == null ? null : request.getParameterValues(name);
    if (value == null
        || value.isBlank()
        || value.contains(",")
        || value.contains("[")
        || value.contains("]")
        || (values != null && values.length != 1)) {
      throw new InvalidDocumentSelectionException("Select exactly one nonblank " + name);
    }
  }
}
