package pt.isep.sidis.aircraft.readmodel;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Materialized per-aircraft-model maintenance statistics document stored in MongoDB
 * for O(1) model cost and average turnaround reports.
 */
@Document(collection = MongoAircraftReadModel.MODEL_STATS_COLLECTION)
public class ModelMaintenanceStatsDocument {

    @Id
    private String modelName;
    private Double totalEstimatedCost;
    private Double totalActualCost;
    private Double avgTurnaroundHours;

    public ModelMaintenanceStatsDocument() {
    }

    public ModelMaintenanceStatsDocument(String modelName,
                                         Double totalEstimatedCost,
                                         Double totalActualCost,
                                         Double avgTurnaroundHours) {
        this.modelName = modelName;
        this.totalEstimatedCost = totalEstimatedCost;
        this.totalActualCost = totalActualCost;
        this.avgTurnaroundHours = avgTurnaroundHours;
    }

    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public Double getTotalEstimatedCost() { return totalEstimatedCost; }
    public void setTotalEstimatedCost(Double totalEstimatedCost) { this.totalEstimatedCost = totalEstimatedCost; }
    public Double getTotalActualCost() { return totalActualCost; }
    public void setTotalActualCost(Double totalActualCost) { this.totalActualCost = totalActualCost; }
    public Double getAvgTurnaroundHours() { return avgTurnaroundHours; }
    public void setAvgTurnaroundHours(Double avgTurnaroundHours) { this.avgTurnaroundHours = avgTurnaroundHours; }
}
