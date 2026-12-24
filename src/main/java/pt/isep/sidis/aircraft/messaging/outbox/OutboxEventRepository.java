package pt.isep.sidis.aircraft.messaging.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /**
     * Claims up to 50 pending outbox rows with row-level locking so multiple replicas
     * sharing the same PostgreSQL database do not publish the same pending events concurrently.
     */
    @Query(
            value = "SELECT * FROM outbox_events WHERE status = :status ORDER BY id ASC FETCH FIRST 50 ROWS ONLY FOR UPDATE SKIP LOCKED",
            nativeQuery = true
    )
    List<OutboxEvent> findTop50ForUpdateSkipLocked(@Param("status") String status);

    List<OutboxEvent> findTop50ByStatusOrderByIdAsc(String status);
}
