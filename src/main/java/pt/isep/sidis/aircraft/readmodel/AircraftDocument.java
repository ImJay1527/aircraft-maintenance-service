package pt.isep.sidis.aircraft.readmodel;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import pt.isep.sidis.aircraft.domain.AircraftStatus;
import pt.isep.sidis.aircraft.eventsourcing.AircraftReadView;

import java.time.Instant;
import java.time.LocalDate;

/**
 * MongoDB document for the {@code aircraft_views} CQRS read collection.
 */
@Document(collection = MongoAircraftReadModel.AIRCRAFT_COLLECTION)
public class AircraftDocument {

    @Id
    private String registrationNumber;
    private String modelName;
    private String certificationCategory;
    private int minRunwayLengthMeters;
    private LocalDate manufacturingDate;
    private String status;
    private String activeConfigurationName;
    private int activeCapacity;
    private double totalFlightHours;
    private int numberOfAssignments;
    private long streamVersion;
    private Instant lastModifiedAt;
    private String lastModifiedBy;

    public AircraftDocument() {
    }

    public static AircraftDocument from(AircraftReadView view) {
        AircraftDocument doc = new AircraftDocument();
        doc.registrationNumber = view.getRegistrationNumber();
        doc.modelName = view.getModelName();
        doc.certificationCategory = view.getCertificationCategory();
        doc.minRunwayLengthMeters = view.getMinRunwayLengthMeters();
        doc.manufacturingDate = view.getManufacturingDate();
        doc.status = view.getStatus() != null ? view.getStatus().name() : AircraftStatus.AVAILABLE.name();
        doc.activeConfigurationName = view.getActiveConfigurationName();
        doc.activeCapacity = view.getActiveCapacity();
        doc.totalFlightHours = view.getTotalFlightHours();
        doc.numberOfAssignments = view.getNumberOfAssignments();
        doc.streamVersion = view.getStreamVersion();
        doc.lastModifiedAt = view.getLastModifiedAt();
        doc.lastModifiedBy = view.getLastModifiedBy();
        return doc;
    }

    public AircraftReadView toView() {
        return new AircraftReadView(
                registrationNumber,
                modelName,
                certificationCategory,
                minRunwayLengthMeters,
                manufacturingDate,
                status != null ? AircraftStatus.valueOf(status) : AircraftStatus.AVAILABLE,
                activeConfigurationName,
                activeCapacity,
                totalFlightHours,
                numberOfAssignments,
                streamVersion,
                lastModifiedAt,
                lastModifiedBy
        );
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
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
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
