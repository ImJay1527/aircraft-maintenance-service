package pt.isep.sidis.aircraft.eventsourcing;

/**
 * Canonical domain event types stored in the Aircraft Event Store.
 */
public final class AircraftEventTypes {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    public static final String AIRCRAFT_REGISTERED = "AircraftRegistered";
    public static final String AIRCRAFT_STATUS_CHANGED = "AircraftStatusChanged";
    public static final String FLIGHT_HOURS_RECORDED = "FlightHoursRecorded";
    public static final String MAINTENANCE_RECORDED = "MaintenanceRecorded";
    public static final String AIRCRAFT_GROUNDED = "AircraftGrounded";
    public static final String AIRCRAFT_RETURNED_TO_SERVICE = "AircraftReturnedToService";
    public static final String AIRCRAFT_RESERVED = "AircraftReserved";
    public static final String RESERVATION_RELEASED = "ReservationReleased";

    private AircraftEventTypes() {
    }
}
