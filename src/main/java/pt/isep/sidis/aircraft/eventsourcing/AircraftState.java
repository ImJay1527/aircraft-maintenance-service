package pt.isep.sidis.aircraft.eventsourcing;

import pt.isep.sidis.aircraft.domain.AircraftStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Event-sourced state projection of an Aircraft instance aggregate.
 * State is derived strictly by folding immutable events from the event stream.
 */
public class AircraftState {

    public record ReservationWindow(
            String reservationId,
            String flightNumber,
            Instant departureTime,
            Instant arrivalTime
    ) {
    }

    private String registrationNumber;
    private String modelName;
    private LocalDate manufacturingDate;
    private AircraftStatus status;
    private String activeConfigurationName = "Economy";
    private int activeCapacity = 160;
    private double totalFlightHours = 0.0;
    private int numberOfAssignments = 0;
    private long version = 0L;
    private Instant lastModifiedAt;
    private String lastModifiedBy;
    private Map<String, ReservationWindow> activeReservations = new LinkedHashMap<>();

    public AircraftState() {
    }

    public void apply(String eventType,
                      Map<String, Object> payload,
                      long eventVersion,
                      String causedBy,
                      Instant occurredAt) {
        switch (eventType) {
            case AircraftEventTypes.AIRCRAFT_REGISTERED -> {
                this.registrationNumber = str(payload.get("registrationNumber"));
                this.modelName = str(payload.get("modelName"));
                String mfgDateStr = str(payload.get("manufacturingDate"));
                this.manufacturingDate = mfgDateStr != null ? LocalDate.parse(mfgDateStr) : LocalDate.now();
                String statusStr = str(payload.get("status"));
                this.status = statusStr != null ? AircraftStatus.valueOf(statusStr) : AircraftStatus.AVAILABLE;
                String config = str(payload.get("activeConfigurationName"));
                if (config != null) {
                    this.activeConfigurationName = config;
                }
                if (payload.get("activeCapacity") instanceof Number n) {
                    this.activeCapacity = n.intValue();
                }
                if (payload.get("initialFlightHours") instanceof Number n) {
                    this.totalFlightHours = n.doubleValue();
                }
            }
            case AircraftEventTypes.AIRCRAFT_STATUS_CHANGED -> {
                String newStatus = str(payload.get("newStatus"));
                if (newStatus != null) {
                    this.status = AircraftStatus.valueOf(newStatus);
                }
            }
            case AircraftEventTypes.FLIGHT_HOURS_RECORDED -> {
                if (payload.get("hoursAdded") instanceof Number n && n.doubleValue() > 0) {
                    this.totalFlightHours += n.doubleValue();
                }
                String newStatus = str(payload.get("newStatus"));
                if (newStatus != null) {
                    this.status = AircraftStatus.valueOf(newStatus);
                }
            }
            case AircraftEventTypes.MAINTENANCE_RECORDED -> {
                this.status = AircraftStatus.UNDER_MAINTENANCE;
            }
            case AircraftEventTypes.AIRCRAFT_GROUNDED -> {
                String newStatus = str(payload.get("newStatus"));
                this.status = newStatus != null ? AircraftStatus.valueOf(newStatus) : AircraftStatus.UNDER_MAINTENANCE;
            }
            case AircraftEventTypes.AIRCRAFT_RETURNED_TO_SERVICE -> {
                String newStatus = str(payload.get("newStatus"));
                this.status = newStatus != null ? AircraftStatus.valueOf(newStatus) : AircraftStatus.AVAILABLE;
            }
            case AircraftEventTypes.AIRCRAFT_RESERVED -> {
                String resId = str(payload.get("reservationId"));
                String flightNumber = str(payload.get("flightNumber"));
                Instant dep = Instant.parse(str(payload.get("departureTime")));
                Instant arr = Instant.parse(str(payload.get("arrivalTime")));
                if (resId != null) {
                    this.activeReservations.put(resId, new ReservationWindow(resId, flightNumber, dep, arr));
                    this.numberOfAssignments++;
                }
            }
            case AircraftEventTypes.RESERVATION_RELEASED -> {
                String resId = str(payload.get("reservationId"));
                if (resId != null && this.activeReservations.remove(resId) != null) {
                    if (this.numberOfAssignments > 0) {
                        this.numberOfAssignments--;
                    }
                }
            }
            default -> throw new IllegalArgumentException("Unknown aircraft event type: " + eventType);
        }

        this.version = eventVersion;
        this.lastModifiedBy = causedBy;
        this.lastModifiedAt = occurredAt;
    }

    private static String str(Object value) {
        return value != null ? String.valueOf(value) : null;
    }

    public String getRegistrationNumber() { return registrationNumber; }
    public void setRegistrationNumber(String registrationNumber) { this.registrationNumber = registrationNumber; }

    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }

    public LocalDate getManufacturingDate() { return manufacturingDate; }
    public void setManufacturingDate(LocalDate manufacturingDate) { this.manufacturingDate = manufacturingDate; }

    public AircraftStatus getStatus() { return status; }
    public void setStatus(AircraftStatus status) { this.status = status; }

    public String getActiveConfigurationName() { return activeConfigurationName; }
    public void setActiveConfigurationName(String activeConfigurationName) { this.activeConfigurationName = activeConfigurationName; }

    public int getActiveCapacity() { return activeCapacity; }
    public void setActiveCapacity(int activeCapacity) { this.activeCapacity = activeCapacity; }

    public double getTotalFlightHours() { return totalFlightHours; }
    public void setTotalFlightHours(double totalFlightHours) { this.totalFlightHours = totalFlightHours; }

    public int getNumberOfAssignments() { return numberOfAssignments; }
    public void setNumberOfAssignments(int numberOfAssignments) { this.numberOfAssignments = numberOfAssignments; }

    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }

    public Instant getLastModifiedAt() { return lastModifiedAt; }
    public void setLastModifiedAt(Instant lastModifiedAt) { this.lastModifiedAt = lastModifiedAt; }

    public String getLastModifiedBy() { return lastModifiedBy; }
    public void setLastModifiedBy(String lastModifiedBy) { this.lastModifiedBy = lastModifiedBy; }

    public Map<String, ReservationWindow> getActiveReservations() { return activeReservations; }
    public void setActiveReservations(Map<String, ReservationWindow> activeReservations) {
        this.activeReservations = activeReservations != null ? activeReservations : new LinkedHashMap<>();
    }
}
