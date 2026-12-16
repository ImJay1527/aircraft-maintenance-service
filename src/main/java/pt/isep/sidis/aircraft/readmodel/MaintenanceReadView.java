package pt.isep.sidis.aircraft.readmodel;

import pt.isep.sidis.aircraft.api.dto.ChecklistItemDTO;
import pt.isep.sidis.aircraft.domain.MaintenanceRecord;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Denormalized CQRS Read-Side view of a MaintenanceRecord.
 * Flattens aircraft, model, template, and checklist fields so query endpoints
 * never need JPA joins against the write database.
 */
public class MaintenanceReadView {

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

    public MaintenanceReadView() {
    }

    public static MaintenanceReadView from(MaintenanceRecord record) {
        MaintenanceReadView view = new MaintenanceReadView();
        view.id = record.getId();
        view.registrationNumber = record.getAircraft().getRegistrationNumber();
        view.modelName = record.getAircraft().getModel().getName();
        view.templateId = record.getTemplate().getId();
        view.templateName = record.getTemplate().getTemplateName();
        view.description = record.getDescription();
        view.startDate = record.getStartDate();
        view.expectedDurationHours = record.getExpectedDurationHours();
        view.status = record.getStatus().name();
        view.component = record.getComponent().name();
        view.createdAt = record.getCreatedAt();
        view.completedAt = record.getCompletedAt();
        view.completionNotes = record.getCompletionNotes();
        view.actualDurationHours = record.getActualDurationHours();
        view.estimatedCost = record.getEstimatedCost();
        view.actualCost = record.getActualCost();
        view.nextMaintenanceDueDate = record.getNextMaintenanceDueDate();
        view.nextMaintenanceDueHours = record.getNextMaintenanceDueHours();
        view.checklist = record.getChecklist().stream().map(ChecklistItemDTO::new).toList();
        view.version = record.getVersion() != null ? record.getVersion() : 0L;
        view.projectedAt = Instant.now();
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
