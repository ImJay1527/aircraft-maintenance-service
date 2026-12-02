package pt.isep.sidis.aircraft.eventsourcing;

import jakarta.persistence.*;
import pt.isep.sidis.aircraft.domain.AircraftStatus;

import java.time.Instant;
import java.time.LocalDate;

/**
 * CQRS Read-Side Materialized Projection fed strictly by the Aircraft Event Store.
 * Can be deleted and rebuilt from scratch at any time by replaying all events.
 */
@Entity
@Table(name = "aircraft_read_views")
public class AircraftReadView {

    @Id
    @Column(name = "registration_number", length = 20, nullable = false)
    private String registrationNumber;

    @Column(nullable = false)
    private String modelName;

    @Column(nullable = false)
    private String certificationCategory = "CAT_C";

    @Column(nullable = false)
    private int minRunwayLengthMeters = 2100;

    @Column(nullable = false)
    private LocalDate manufacturingDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AircraftStatus status;

    @Column(nullable = false)
    private String activeConfigurationName;

    @Column(nullable = false)
    private int activeCapacity;

    @Column(nullable = false)
    private double totalFlightHours;

    @Column(nullable = false)
    private int numberOfAssignments;

    @Column(nullable = false)
    private long streamVersion;

    @Column
    private Instant lastModifiedAt;

    @Column(length = 150)
    private String lastModifiedBy;

    protected AircraftReadView() {
    }

    public AircraftReadView(String registrationNumber,
                            String modelName,
                            String certificationCategory,
                            int minRunwayLengthMeters,
                            LocalDate manufacturingDate,
                            AircraftStatus status,
                            String activeConfigurationName,
                            int activeCapacity,
                            double totalFlightHours,
                            int numberOfAssignments,
                            long streamVersion,
                            Instant lastModifiedAt,
                            String lastModifiedBy) {
        this.registrationNumber = registrationNumber;
        this.modelName = modelName;
        this.certificationCategory = certificationCategory != null ? certificationCategory : "CAT_C";
        this.minRunwayLengthMeters = minRunwayLengthMeters > 0 ? minRunwayLengthMeters : 2100;
        this.manufacturingDate = manufacturingDate;
        this.status = status;
        this.activeConfigurationName = activeConfigurationName;
        this.activeCapacity = activeCapacity;
        this.totalFlightHours = totalFlightHours;
        this.numberOfAssignments = numberOfAssignments;
        this.streamVersion = streamVersion;
        this.lastModifiedAt = lastModifiedAt;
        this.lastModifiedBy = lastModifiedBy;
    }

    public String getRegistrationNumber() { return registrationNumber; }
    public void setRegistrationNumber(String registrationNumber) { this.registrationNumber = registrationNumber; }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public String getCertificationCategory() { return certificationCategory; }
    public void setCertificationCategory(String certificationCategory) { this.certificationCategory = certificationCategory; }
    public int getMinRunwayLengthMeters() { return minRunwayLengthMeters; }
    public void setMinRunwayLengthMeters(int minRunwayLengthMeters) { this.minRunwayLengthMeters = minRunwayLengthMeters; }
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
    public long getStreamVersion() { return streamVersion; }
    public void setStreamVersion(long streamVersion) { this.streamVersion = streamVersion; }
    public Instant getLastModifiedAt() { return lastModifiedAt; }
    public void setLastModifiedAt(Instant lastModifiedAt) { this.lastModifiedAt = lastModifiedAt; }
    public String getLastModifiedBy() { return lastModifiedBy; }
    public void setLastModifiedBy(String lastModifiedBy) { this.lastModifiedBy = lastModifiedBy; }
}
