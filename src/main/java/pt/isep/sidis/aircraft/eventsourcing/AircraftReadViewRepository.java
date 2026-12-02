package pt.isep.sidis.aircraft.eventsourcing;

import org.springframework.data.jpa.repository.JpaRepository;

public interface AircraftReadViewRepository extends JpaRepository<AircraftReadView, String> {
}
