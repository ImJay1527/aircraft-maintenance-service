package pt.isep.sidis.aircraft.readmodel;

/**
 * Thrown when the dedicated read database cannot serve a query, triggering a transparent fallback to the write side.
 */
public class ReadModelUnavailableException extends RuntimeException {

    public ReadModelUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    public ReadModelUnavailableException(String message) {
        super(message);
    }
}
