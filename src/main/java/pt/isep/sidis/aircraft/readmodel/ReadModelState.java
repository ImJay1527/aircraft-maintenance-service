package pt.isep.sidis.aircraft.readmodel;

/**
 * Operational state of the CQRS Read Model.
 */
public enum ReadModelState {
    /** Read model is synced with the write side and serving queries. */
    READY,
    /** Initial sync or full rebuild is in progress. */
    BUILDING,
    /** Read database failed or fell behind; queries fall back to the write side. */
    STALE,
    /** Dedicated MongoDB read model is disabled (profile "cqrs" not active). */
    DISABLED
}
