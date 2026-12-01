package pt.isep.sidis.aircraft.eventsourcing;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Append-only repository for Aircraft domain events.
 * Intentionally exposes only reads and inserts; events must never be updated or deleted.
 */
public interface StoredAircraftEventRepository extends JpaRepository<StoredAircraftEvent, UUID> {

    List<StoredAircraftEvent> findByStreamIdOrderByVersionAsc(String streamId);

    List<StoredAircraftEvent> findByStreamIdAndVersionGreaterThanOrderByVersionAsc(String streamId, long version);

    List<StoredAircraftEvent> findByStreamIdAndOccurredAtLessThanEqualOrderByVersionAsc(String streamId, Instant at);

    List<StoredAircraftEvent> findAllByOrderByStreamIdAscVersionAsc();

    Optional<StoredAircraftEvent> findTopByStreamIdOrderByVersionDesc(String streamId);

    @Query("SELECT DISTINCT e.streamId FROM StoredAircraftEvent e ORDER BY e.streamId")
    List<String> findDistinctStreamIds();
}
