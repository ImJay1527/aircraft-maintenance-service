package pt.isep.sidis.aircraft.api;

import org.springframework.hateoas.server.mvc.RepresentationModelAssemblerSupport;
import org.springframework.stereotype.Component;
import pt.isep.sidis.aircraft.api.dto.*;
import pt.isep.sidis.aircraft.domain.MaintenanceRecord;
import pt.isep.sidis.aircraft.domain.MaintenanceStatus;
import pt.isep.sidis.aircraft.readmodel.MaintenanceReadView;

import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@Component
public class MaintenanceRecordModelAssembler
        extends RepresentationModelAssemblerSupport<MaintenanceRecord, MaintenanceRecordResponseDTO> {

    public MaintenanceRecordModelAssembler() {
        super(MaintenanceRecordController.class, MaintenanceRecordResponseDTO.class);
    }

    @Override
    public MaintenanceRecordResponseDTO toModel(MaintenanceRecord record) {
        MaintenanceRecordResponseDTO dto = new MaintenanceRecordResponseDTO(record);
        return addHateoasLinks(dto, record.getId(), record.getAircraft().getRegistrationNumber(), record.getStatus());
    }

    public MaintenanceRecordResponseDTO toModel(MaintenanceReadView view) {
        MaintenanceRecordResponseDTO dto = new MaintenanceRecordResponseDTO(view);
        MaintenanceStatus status = view.getStatus() != null ? MaintenanceStatus.valueOf(view.getStatus()) : null;
        return addHateoasLinks(dto, view.getId(), view.getRegistrationNumber(), status);
    }

    private MaintenanceRecordResponseDTO addHateoasLinks(MaintenanceRecordResponseDTO dto,
                                                         Long id,
                                                         String registrationNumber,
                                                         MaintenanceStatus status) {
        MaintenanceRecordController ctrl = methodOn(MaintenanceRecordController.class);

        dto.add(linkTo(ctrl.getRecordById(id)).withSelfRel());
        dto.add(linkTo(ctrl.getRecordsForAircraft(registrationNumber)).withRel("aircraft-records"));

        if (status == MaintenanceStatus.PLANNED) {
            dto.add(linkTo(ctrl.startRecord(id, new VersionedActionDTO())).withRel("start"));
            dto.add(linkTo(ctrl.cancelRecord(id, new CancelMaintenanceRecordDTO())).withRel("cancel"));
        }

        if (status == MaintenanceStatus.IN_PROGRESS) {
            dto.add(linkTo(ctrl.completeRecord(id, new CompleteMaintenanceRecordDTO())).withRel("complete"));
            dto.add(linkTo(ctrl.cancelRecord(id, new CancelMaintenanceRecordDTO())).withRel("cancel"));
        }

        return dto;
    }
}
