package pt.isep.sidis.aircraft.readmodel;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import pt.isep.sidis.aircraft.api.dto.ChecklistItemDTO;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * MongoDB document for the {@code maintenance_views} CQRS read collection.
 */
@Document(collection = MongoAircraftReadModel.MAINTENANCE_COLLECTION)
public class MaintenanceDocument {

    @Id
    private Long id;
    private String registrationNumber;
    private String modelName;
    private Long templateId;
    private String templateName;
    private String description;
    private LocalDate startDate;
    private Double expectedDurationHours;
    private String status;
    private String component;
    private LocalDateTime createdAt;
    private LocalDateTime completedAt;
    private String completionNotes;
    private Double actualDurationHours;
    private Double estimatedCost;
    private Double actualCost;
    private LocalDate nextMaintenanceDueDate;
    private Double nextMaintenanceDueHours;
    private List<ChecklistItemDTO> checklist;
    private Long version;
    private Instant projectedAt;

    public MaintenanceDocument() {
    }

    public static MaintenanceDocument from(MaintenanceReadView view) {
        MaintenanceDocument doc = new MaintenanceDocument();
        doc.id = view.getId();
        doc.registrationNumber = view.getRegistrationNumber();
        doc.modelName = view.getModelName();
        doc.templateId = view.getTemplateId();
        doc.templateName = view.getTemplateName();
        doc.description = view.getDescription();
        doc.startDate = view.getStartDate();
        doc.expectedDurationHours = view.getExpectedDurationHours();
        doc.status = view.getStatus();
        doc.component = view.getComponent();
        doc.createdAt = view.getCreatedAt();
        doc.completedAt = view.getCompletedAt();
        doc.completionNotes = view.getCompletionNotes();
        doc.actualDurationHours = view.getActualDurationHours();
        doc.estimatedCost = view.getEstimatedCost();
        doc.actualCost = view.getActualCost();
        doc.nextMaintenanceDueDate = view.getNextMaintenanceDueDate();
        doc.nextMaintenanceDueHours = view.getNextMaintenanceDueHours();
        doc.checklist = view.getChecklist();
        doc.version = view.getVersion() != null ? view.getVersion() : 0L;
        doc.projectedAt = view.getProjectedAt() != null ? view.getProjectedAt() : Instant.now();
        return doc;
    }

    public MaintenanceReadView toView() {
        MaintenanceReadView view = new MaintenanceReadView();
        view.setId(id);
        view.setRegistrationNumber(registrationNumber);
        view.setModelName(modelName);
        view.setTemplateId(templateId);
        view.setTemplateName(templateName);
        view.setDescription(description);
        view.setStartDate(startDate);
        view.setExpectedDurationHours(expectedDurationHours);
        view.setStatus(status);
        view.setComponent(component);
        view.setCreatedAt(createdAt);
        view.setCompletedAt(completedAt);
        view.setCompletionNotes(completionNotes);
        view.setActualDurationHours(actualDurationHours);
        view.setEstimatedCost(estimatedCost);
        view.setActualCost(actualCost);
        view.setNextMaintenanceDueDate(nextMaintenanceDueDate);
        view.setNextMaintenanceDueHours(nextMaintenanceDueHours);
        view.setChecklist(checklist != null ? checklist : List.of());
        view.setVersion(version);
        view.setProjectedAt(projectedAt);
        return view;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getRegistrationNumber() { return registrationNumber; }
    public void setRegistrationNumber(String registrationNumber) { this.registrationNumber = registrationNumber; }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public Long getTemplateId() { return templateId; }
    public void setTemplateId(Long templateId) { this.templateId = templateId; }
    public String getTemplateName() { return templateName; }
    public void setTemplateName(String templateName) { this.templateName = templateName; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public LocalDate getStartDate() { return startDate; }
    public void setStartDate(LocalDate startDate) { this.startDate = startDate; }
    public Double getExpectedDurationHours() { return expectedDurationHours; }
    public void setExpectedDurationHours(Double expectedDurationHours) { this.expectedDurationHours = expectedDurationHours; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getComponent() { return component; }
    public void setComponent(String component) { this.component = component; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getCompletedAt() { return completedAt; }
    public void setCompletedAt(LocalDateTime completedAt) { this.completedAt = completedAt; }
    public String getCompletionNotes() { return completionNotes; }
    public void setCompletionNotes(String completionNotes) { this.completionNotes = completionNotes; }
    public Double getActualDurationHours() { return actualDurationHours; }
    public void setActualDurationHours(Double actualDurationHours) { this.actualDurationHours = actualDurationHours; }
    public Double getEstimatedCost() { return estimatedCost; }
    public void setEstimatedCost(Double estimatedCost) { this.estimatedCost = estimatedCost; }
    public Double getActualCost() { return actualCost; }
    public void setActualCost(Double actualCost) { this.actualCost = actualCost; }
    public LocalDate getNextMaintenanceDueDate() { return nextMaintenanceDueDate; }
    public void setNextMaintenanceDueDate(LocalDate nextMaintenanceDueDate) { this.nextMaintenanceDueDate = nextMaintenanceDueDate; }
    public Double getNextMaintenanceDueHours() { return nextMaintenanceDueHours; }
    public void setNextMaintenanceDueHours(Double nextMaintenanceDueHours) { this.nextMaintenanceDueHours = nextMaintenanceDueHours; }
    public List<ChecklistItemDTO> getChecklist() { return checklist; }
    public void setChecklist(List<ChecklistItemDTO> checklist) { this.checklist = checklist; }
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
    public Instant getProjectedAt() { return projectedAt; }
    public void setProjectedAt(Instant projectedAt) { this.projectedAt = projectedAt; }
}
