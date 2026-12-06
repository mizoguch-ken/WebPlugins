package ken.mizoguch.webviewer.webauto;

/**
 * Categorized runtime exception carrying a machine-readable {@link #code()} for event envelopes
 * and tool results.
 */
final class WebAutoException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code_;

    WebAutoException(String code, String message) {
        super(message);
        code_ = (code != null) ? code : "error";
    }

    WebAutoException(String code, String message, Throwable cause) {
        super(message, cause);
        code_ = (code != null) ? code : "error";
    }

    String code() {
        return code_;
    }
}
