package pt.isep.sidis.aircraft.readmodel;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.query.Query;
import pt.isep.sidis.aircraft.api.MaintenanceRecordModelAssembler;
import pt.isep.sidis.aircraft.api.dto.MaintenanceCostSummaryDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceHoursSummaryDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceRecordResponseDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceTurnaroundSummaryDTO;
import pt.isep.sidis.aircraft.cqrs.queries.AircraftQueryService;
import pt.isep.sidis.aircraft.cqrs.queries.MaintenanceQueryService;
import pt.isep.sidis.aircraft.cqrs.queries.QueryResult;
import pt.isep.sidis.aircraft.domain.*;
import pt.isep.sidis.aircraft.eventsourcing.AircraftProjectionService;
import pt.isep.sidis.aircraft.eventsourcing.AircraftReadView;
import pt.isep.sidis.aircraft.services.MaintenanceRecordService;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CqrsReadModelQueryTest {

    @Mock
    private MongoTemplate mongoTemplate;

    @Mock
    private IndexOperations indexOperations;

    @Mock
    private AircraftReadModel mockReadModel;

    @Mock
    private AircraftProjectionService projectionService;

    @Mock
    private MaintenanceRecordService writeMaintenanceService;

    private MongoAircraftReadModel mongoReadModel;
    private AircraftQueryService aircraftQueryService;
    private MaintenanceQueryService maintenanceQueryService;

    @BeforeEach
    void setUp() {
        mongoReadModel = new MongoAircraftReadModel(mongoTemplate);
        aircraftQueryService = new AircraftQueryService(mockReadModel, projectionService);
        maintenanceQueryService = new MaintenanceQueryService(
                mockReadModel, writeMaintenanceService, new MaintenanceRecordModelAssembler());
    }

    @Test
    void mongoReadModelShouldIgnoreOlderAircraftVersionAndPersistNewerVersion() {
        AircraftDocument newerExisting = new AircraftDocument();
        newerExisting.setRegistrationNumber("CS-TPA");
        newerExisting.setStreamVersion(5L);

        when(mongoTemplate.findById("CS-TPA", AircraftDocument.class, MongoAircraftReadModel.AIRCRAFT_COLLECTION))
                .thenReturn(newerExisting);

        AircraftReadView staleView = sampleAircraftView("CS-TPA", 3L, AircraftStatus.AVAILABLE);
        mongoReadModel.projectAircraft(staleView);
        verify(mongoTemplate, never()).save(any(AircraftDocument.class), eq(MongoAircraftReadModel.AIRCRAFT_COLLECTION));

        AircraftReadView freshView = sampleAircraftView("CS-TPA", 6L, AircraftStatus.UNDER_MAINTENANCE);
        mongoReadModel.projectAircraft(freshView);

        ArgumentCaptor<AircraftDocument> captor = ArgumentCaptor.forClass(AircraftDocument.class);
        verify(mongoTemplate).save(captor.capture(), eq(MongoAircraftReadModel.AIRCRAFT_COLLECTION));
        assertThat(captor.getValue().getStreamVersion()).isEqualTo(6L);
        assertThat(captor.getValue().getStatus()).isEqualTo("UNDER_MAINTENANCE");
    }

    @Test
    void mongoReadModelReplaceAllShouldTransitionToReadyAndMaterializeStats() {
        when(mongoTemplate.indexOps(MongoAircraftReadModel.MAINTENANCE_COLLECTION)).thenReturn(indexOperations);

        MaintenanceDocument completedDoc = new MaintenanceDocument();
        completedDoc.setId(10L);
        completedDoc.setRegistrationNumber("CS-TPA");
        completedDoc.setModelName("A320neo");
        completedDoc.setStatus("COMPLETED");
        completedDoc.setExpectedDurationHours(8.0);
        completedDoc.setActualDurationHours(6.0);
        completedDoc.setEstimatedCost(2000.0);
        completedDoc.setActualCost(1800.0);
        completedDoc.setVersion(2L);

        when(mongoTemplate.find(any(Query.class), eq(MaintenanceDocument.class), eq(MongoAircraftReadModel.MAINTENANCE_COLLECTION)))
                .thenReturn(List.of(completedDoc));

        AircraftReadView aircraftView = sampleAircraftView("CS-TPA", 2L, AircraftStatus.AVAILABLE);
        MaintenanceReadView maintView = completedDoc.toView();

        mongoReadModel.replaceAll(List.of(aircraftView), List.of(maintView));

        assertThat(mongoReadModel.state()).isEqualTo(ReadModelState.READY);
        assertThat(mongoReadModel.lastSync()).isNotNull();

        ArgumentCaptor<AircraftMaintenanceStatsDocument> aircraftStatsCaptor =
                ArgumentCaptor.forClass(AircraftMaintenanceStatsDocument.class);
        verify(mongoTemplate).save(aircraftStatsCaptor.capture(), eq(MongoAircraftReadModel.AIRCRAFT_STATS_COLLECTION));
        assertThat(aircraftStatsCaptor.getValue().getRegistrationNumber()).isEqualTo("CS-TPA");
        assertThat(aircraftStatsCaptor.getValue().getTotalExpectedHours()).isEqualTo(8.0);
        assertThat(aircraftStatsCaptor.getValue().getTotalActualCost()).isEqualTo(1800.0);

        ArgumentCaptor<ModelMaintenanceStatsDocument> modelStatsCaptor =
                ArgumentCaptor.forClass(ModelMaintenanceStatsDocument.class);
        verify(mongoTemplate).save(modelStatsCaptor.capture(), eq(MongoAircraftReadModel.MODEL_STATS_COLLECTION));
        assertThat(modelStatsCaptor.getValue().getModelName()).isEqualTo("A320neo");
        assertThat(modelStatsCaptor.getValue().getAvgTurnaroundHours()).isEqualTo(6.0);
    }

    @Test
    void mongoReadModelShouldMarkStaleAndThrowWhenMongoFailsDuringRead() {
        when(mongoTemplate.indexOps(MongoAircraftReadModel.MAINTENANCE_COLLECTION)).thenReturn(indexOperations);
        mongoReadModel.replaceAll(List.of(), List.of());
        assertThat(mongoReadModel.state()).isEqualTo(ReadModelState.READY);

        when(mongoTemplate.findById("CS-TPA", AircraftDocument.class, MongoAircraftReadModel.AIRCRAFT_COLLECTION))
                .thenThrow(new DataAccessResourceFailureException("MongoDB connection refused"));

        assertThatThrownBy(() -> mongoReadModel.findAircraft("CS-TPA"))
                .isInstanceOf(ReadModelUnavailableException.class);
        assertThat(mongoReadModel.state()).isEqualTo(ReadModelState.STALE);
    }

    @Test
    void aircraftQueryServiceShouldReadFromMongoWhenReadyAndFallbackWhenUnavailable() {
        AircraftReadView view = sampleAircraftView("CS-TPA", 4L, AircraftStatus.AVAILABLE);

        when(mockReadModel.isReady()).thenReturn(true);
        when(mockReadModel.state()).thenReturn(ReadModelState.READY);
        when(mockReadModel.findAircraft("CS-TPA")).thenReturn(Optional.of(view));

        QueryResult<AircraftReadView> fromMongo = aircraftQueryService.getByRegistration("CS-TPA");
        assertThat(fromMongo.readSide()).isEqualTo(QueryResult.SIDE_READ_MODEL);
        assertThat(fromMongo.readModelState()).isEqualTo(ReadModelState.READY);
        assertThat(fromMongo.data().getRegistrationNumber()).isEqualTo("CS-TPA");
        verifyNoInteractions(projectionService);

        // Now simulate MongoDB read failure -> transparent fallback to write side
        when(mockReadModel.findAircraft("CS-TPA")).thenThrow(new ReadModelUnavailableException("Mongo down"));
        when(mockReadModel.state()).thenReturn(ReadModelState.STALE);
        when(projectionService.findReadView("CS-TPA")).thenReturn(view);

        QueryResult<AircraftReadView> fallback = aircraftQueryService.getByRegistration("CS-TPA");
        assertThat(fallback.readSide()).isEqualTo(QueryResult.SIDE_WRITE_SIDE);
        assertThat(fallback.readModelState()).isEqualTo(ReadModelState.STALE);
        assertThat(fallback.data().getRegistrationNumber()).isEqualTo("CS-TPA");
    }

    @Test
    void maintenanceQueryServiceShouldServeReportsFromReadModelWhenReadyAndFallbackWhenStale() {
        when(mockReadModel.isReady()).thenReturn(true);
        when(mockReadModel.state()).thenReturn(ReadModelState.READY);
        when(mockReadModel.getTotalMaintenanceHoursPerAircraft())
                .thenReturn(List.of(new MaintenanceHoursSummaryDTO("CS-TPA", 12.0)));
        when(mockReadModel.getCostReportPerAircraft())
                .thenReturn(List.of(new MaintenanceCostSummaryDTO("CS-TPA", 3000.0, 2800.0)));
        when(mockReadModel.getAverageTurnaroundPerAircraftModel())
                .thenReturn(List.of(new MaintenanceTurnaroundSummaryDTO("A320neo", 5.5)));

        QueryResult<List<MaintenanceHoursSummaryDTO>> hours = maintenanceQueryService.getTotalMaintenanceHours();
        assertThat(hours.readSide()).isEqualTo(QueryResult.SIDE_READ_MODEL);
        assertThat(hours.data()).hasSize(1);
        assertThat(hours.data().get(0).getTotalHours()).isEqualTo(12.0);

        QueryResult<List<MaintenanceCostSummaryDTO>> costs = maintenanceQueryService.getCostReportPerAircraft();
        assertThat(costs.readSide()).isEqualTo(QueryResult.SIDE_READ_MODEL);
        assertThat(costs.data().get(0).getActualCost()).isEqualTo(2800.0);

        QueryResult<List<MaintenanceTurnaroundSummaryDTO>> turnaround = maintenanceQueryService.getAverageTurnaround();
        assertThat(turnaround.readSide()).isEqualTo(QueryResult.SIDE_READ_MODEL);
        assertThat(turnaround.data().get(0).getAvgDurationHours()).isEqualTo(5.5);

        // Fallback when read model is STALE
        when(mockReadModel.isReady()).thenReturn(false);
        when(mockReadModel.state()).thenReturn(ReadModelState.STALE);
        when(writeMaintenanceService.getTotalMaintenanceHoursPerAircraft())
                .thenReturn(List.of(new MaintenanceRecordService.MaintenanceHoursSummary("CS-TPA", 12.0)));

        QueryResult<List<MaintenanceHoursSummaryDTO>> fallback = maintenanceQueryService.getTotalMaintenanceHours();
        assertThat(fallback.readSide()).isEqualTo(QueryResult.SIDE_WRITE_SIDE);
        assertThat(fallback.readModelState()).isEqualTo(ReadModelState.STALE);
        assertThat(fallback.data()).hasSize(1);
    }

    @Test
    void maintenanceQueryServiceShouldBuildHateoasLinksFromReadView() {
        MaintenanceReadView view = new MaintenanceReadView();
        view.setId(42L);
        view.setRegistrationNumber("CS-TPA");
        view.setModelName("A320neo");
        view.setTemplateId(1L);
        view.setTemplateName("A-Check");
        view.setStatus("PLANNED");
        view.setComponent("ENGINE");
        view.setStartDate(LocalDate.now());
        view.setExpectedDurationHours(4.0);
        view.setChecklist(List.of());
        view.setVersion(0L);

        when(mockReadModel.isReady()).thenReturn(true);
        when(mockReadModel.state()).thenReturn(ReadModelState.READY);
        when(mockReadModel.findMaintenanceById(42L)).thenReturn(Optional.of(view));

        QueryResult<MaintenanceRecordResponseDTO> res = maintenanceQueryService.getRecordById(42L);
        assertThat(res.readSide()).isEqualTo(QueryResult.SIDE_READ_MODEL);
        assertThat(res.data().getId()).isEqualTo(42L);
        assertThat(res.data().getLink("self")).isPresent();
        assertThat(res.data().getLink("start")).isPresent();
        assertThat(res.data().getLink("cancel")).isPresent();
    }

    @Test
    void projectionListenerDispatchesAsynchronouslyWithoutBlockingWriteOrSagaThread() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);

        when(mockReadModel.state()).thenReturn(ReadModelState.READY);
        doAnswer(invocation -> {
            started.countDown();
            unblock.await(5, TimeUnit.SECONDS);
            finished.countDown();
            return null;
        }).when(mockReadModel).projectAircraft(any(AircraftReadView.class));

        ReadModelProjectionListener listener = new ReadModelProjectionListener(mockReadModel);
        try {
            long t0 = System.nanoTime();
            listener.onAircraftProjected(new ReadModelProjectionListener.AircraftProjectedEvent(
                    sampleAircraftView("CS-TPA", 7L, AircraftStatus.AVAILABLE)));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

            // Must return immediately without waiting for slow/down MongoDB
            assertThat(elapsedMs).isLessThan(500L);
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();

            unblock.countDown();
            assertThat(finished.await(2, TimeUnit.SECONDS)).isTrue();
        } finally {
            listener.shutdown();
        }
    }

    private AircraftReadView sampleAircraftView(String reg, long version, AircraftStatus status) {
        return new AircraftReadView(
                reg, "A320neo", "CAT_C", 2100, LocalDate.of(2023, 1, 1),
                status, "Economy", 160, 120.0, 4, version, Instant.now(), "admin"
        );
    }
}
