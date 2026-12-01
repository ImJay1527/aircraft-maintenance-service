package pt.isep.sidis.aircraft.common.exceptions;

/**
 * Thrown when an append to an event stream fails due to an optimistic concurrency conflict
 * (actual stream version differs from expectedVersion).
 */
public class ConcurrencyConflictException extends RuntimeException {

    public ConcurrencyConflictException(String streamId, long expectedVersion) {
        super("Optimistic concurrency conflict on stream '" + streamId
                + "' for expected version " + expectedVersion);
    }
}
