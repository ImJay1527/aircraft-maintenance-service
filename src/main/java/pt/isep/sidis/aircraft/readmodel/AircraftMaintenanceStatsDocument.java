package pt.isep.sidis.aircraft.readmodel;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Materialized per-aircraft maintenance statistics document stored in MongoDB
 * so fleet hours and cost reports are answered directly without SQL aggregations.
 */
@Document(collection = MongoAircraftReadModel.AIRCRAFT_STATS_COLLECTION)
public class AircraftMaintenanceStatsDocument {

    @Id
    private String registrationNumber;
    private double totalExpectedHours;
    private Double totalEstimatedCost;
    private Double totalActualCost;

    public AircraftMaintenanceStatsDocument() {
    }

    public AircraftMaintenanceStatsDocument(String registrationNumber,
                                            double totalExpectedHours,
                                            Double totalEstimatedCost,
                                            Double totalActualCost) {
        this.registrationNumber = registrationNumber;
        this.totalExpectedHours = totalExpectedHours;
        this.totalEstimatedCost = totalEstimatedCost;
        this.totalActualCost = totalActualCost;
    }

    public String getRegistrationNumber() { return registrationNumber; }
    public void setRegistrationNumber(String registrationNumber) { this.registrationNumber = registrationNumber; }
    public double getTotalExpectedHours() { return totalExpectedHours; }
    public void setTotalExpectedHours(double totalExpectedHours) { this.totalExpectedHours = totalExpectedHours; }
    public Double getTotalEstimatedCost() { return totalEstimatedCost; }
    public void setTotalEstimatedCost(Double totalEstimatedCost) { this.totalEstimatedCost = totalEstimatedCost; }
    public Double getTotalActualCost() { return totalActualCost; }
    public void setTotalActualCost(Double totalActualCost) { this.totalActualCost = totalActualCost; }
}
