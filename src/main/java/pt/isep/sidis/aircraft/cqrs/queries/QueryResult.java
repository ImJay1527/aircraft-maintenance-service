package pt.isep.sidis.aircraft.cqrs.queries;

import org.springframework.http.ResponseEntity;
import pt.isep.sidis.aircraft.readmodel.ReadModelState;

/**
 * Wraps a CQRS query answer together with provenance headers so callers and demos can verify
 * whether the response came from the MongoDB read model or fell back to the PostgreSQL write side.
 */
public record QueryResult<T>(T data, String readSide, ReadModelState readModelState) {

    public static final String HEADER_READ_SIDE = "X-Read-Side";
    public static final String HEADER_READ_MODEL = "X-Read-Model";
    public static final String SIDE_READ_MODEL = "read-model";
    public static final String SIDE_WRITE_SIDE = "write-side";

    public static <T> QueryResult<T> fromReadModel(T data, ReadModelState state) {
        return new QueryResult<>(data, SIDE_READ_MODEL, state);
    }

    public static <T> QueryResult<T> fromWriteSide(T data, ReadModelState state) {
        return new QueryResult<>(data, SIDE_WRITE_SIDE, state);
    }

    public ResponseEntity<T> toOkResponse() {
        return ResponseEntity.ok()
                .header(HEADER_READ_SIDE, readSide)
                .header(HEADER_READ_MODEL, readModelState.name())
                .body(data);
    }
}
