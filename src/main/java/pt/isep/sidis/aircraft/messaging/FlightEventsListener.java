package pt.isep.sidis.aircraft.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.aircraft.domain.Aircraft;
import pt.isep.sidis.aircraft.domain.AircraftStatus;
import pt.isep.sidis.aircraft.eventsourcing.AircraftEventStore;
import pt.isep.sidis.aircraft.eventsourcing.AircraftEventTypes;
import pt.isep.sidis.aircraft.eventsourcing.AircraftProjectionService;
import pt.isep.sidis.aircraft.eventsourcing.AircraftReadViewRepository;
import pt.isep.sidis.aircraft.messaging.events.*;
import pt.isep.sidis.aircraft.readmodel.AircraftReadModel;
import pt.isep.sidis.aircraft.readmodel.MaintenanceReadView;
import pt.isep.sidis.aircraft.readmodel.ReadModelState;
import pt.isep.sidis.aircraft.repositories.AircraftRepository;
import pt.isep.sidis.aircraft.repositories.MaintenanceRecordRepository;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * AMQP Message Consumer for events arriving via RabbitMQ topic exchange.
 * Handles incoming flight events from flight-operations-service.
 */
@Component
public class FlightEventsListener {

    private static final Logger logger = LoggerFactory.getLogger(FlightEventsListener.class);

    private final AircraftRepository aircraftRepository;
    private final DomainEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final ProcessedEventRepository processedEventRepository;
    private final AircraftEventStore eventStore;
    private final AircraftProjectionService projectionService;
    private final AircraftReadViewRepository readViewRepository;
    private final MaintenanceRecordRepository maintenanceRecordRepository;
    private final AircraftReadModel readModel;

    public FlightEventsListener(AircraftRepository aircraftRepository,
                                DomainEventPublisher eventPublisher,
                                ObjectMapper objectMapper,
                                ProcessedEventRepository processedEventRepository,
                                AircraftEventStore eventStore,
                                AircraftProjectionService projectionService,
                                AircraftReadViewRepository readViewRepository,
                                MaintenanceRecordRepository maintenanceRecordRepository,
                                AircraftReadModel readModel) {
        this.aircraftRepository = aircraftRepository;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.processedEventRepository = processedEventRepository;
        this.eventStore = eventStore;
        this.projectionService = projectionService;
        this.readViewRepository = readViewRepository;
        this.maintenanceRecordRepository = maintenanceRecordRepository;
        this.readModel = readModel;
    }

    @RabbitListener(queues = "${aisafe.rabbitmq.aircraft-queue:aircraft.events.${aircraft.instance-name:instance1}}",
                    autoStartup = "${aisafe.rabbitmq.listener.auto-startup:false}")
    @Transactional
    public void onAmqpMessage(Message message,
                              @Header(name = AmqpHeaders.RECEIVED_ROUTING_KEY, required = false) String routingKey) throws Exception {
        if (routingKey == null) {
            routingKey = "";
        }

        try {
            if ("flight.completed".equalsIgnoreCase(routingKey)) {
                FlightCompletedEvent event = objectMapper.readValue(message.getBody(), FlightCompletedEvent.class);
                if ((event.eventId() == null || event.eventId().isBlank()) && message.getMessageProperties().getHeaders().containsKey("eventId")) {
                    String headerEventId = String.valueOf(message.getMessageProperties().getHeaders().get("eventId"));
                    event = new FlightCompletedEvent(
                            headerEventId,
                            event.eventType(),
                            event.occurredAt(),
                            event.flightId(),
                            event.flightNumber(),
                            event.aircraftRegistration(),
                            event.originAirportIata(),
                            event.destinationAirportIata(),
                            event.durationHours()
                    );
                }
                onFlightCompleted(event);
            } else if (routingKey.startsWith("aircraft.")) {
                onPeerAircraftEvent(message, routingKey);
            } else {
                logger.debug("Cleanly ignored non-target AMQP event with routing key: {}", routingKey);
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            logger.error("Rejecting poisoned AMQP message (unparseable payload) for routing key [{}]: {}", routingKey, e.getMessage());
            throw new org.springframework.amqp.AmqpRejectAndDontRequeueException("Poison message unparseable for routing key: " + routingKey, e);
        } catch (Exception e) {
            logger.warn("Failed to process AMQP message with routing key [{}]: {}", routingKey, e.getMessage());
            throw e;
        }
    }

    @Transactional
    public void onFlightCompleted(FlightCompletedEvent event) {
        String reg = event.aircraftRegistration();
        logger.info("Received AMQP FlightCompletedEvent: flight {} on aircraft {} (duration: {} hrs)",
                event.flightNumber(), reg, event.durationHours());

        if (reg == null || reg.isBlank() || event.durationHours() == null || event.durationHours() <= 0) {
            logger.debug("Discarding invalid FlightCompletedEvent: {}", event);
            return;
        }

        // Idempotent consumer: prevent double counting flight hours on duplicated redeliveries
        String eventId = event.eventId();
        if (eventId != null && !eventId.isBlank()) {
            if (processedEventRepository.existsByEventId(eventId)) {
                logger.info("Discarding duplicate FlightCompletedEvent with eventId [{}] (idempotent consumer)", eventId);
                return;
            }
            processedEventRepository.save(new ProcessedEvent(
                    eventId,
                    event.eventType() != null ? event.eventType() : "FlightCompletedEvent",
                    java.time.Instant.now()
            ));
        }

        Optional<Aircraft> opt = aircraftRepository.findByRegistrationNumber(reg.toUpperCase());
        if (opt.isPresent()) {
            Aircraft aircraft = opt.get();
            String regUpper = aircraft.getRegistrationNumber();
            long expectedVersion = projectionService.ensureEventStreamInitialized(aircraft);
            AircraftStatus oldStatus = aircraft.getStatus();
            boolean statusChanged = (oldStatus == AircraftStatus.IN_FLIGHT);
            AircraftStatus nextStatus = statusChanged ? AircraftStatus.AVAILABLE : oldStatus;

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("flightId", event.flightId());
            payload.put("flightNumber", event.flightNumber());
            payload.put("hoursAdded", event.durationHours());
            payload.put("newStatus", nextStatus.name());

            eventStore.appendEvent(regUpper, expectedVersion, AircraftEventTypes.FLIGHT_HOURS_RECORDED,
                    payload, eventId != null ? eventId : event.flightNumber());
            Aircraft updated = projectionService.syncFromEventStore(regUpper);

            // Re-publish status changed event only if the status actually changed
            if (statusChanged) {
                eventPublisher.publishAircraftStatusChanged(new AircraftStatusChangedEvent(
                        updated.getRegistrationNumber(),
                        oldStatus.name(),
                        updated.getStatus().name(),
                        updated.getTotalFlightHours()
                ));
            }

            logger.info("Updated aircraft {} total flight hours to {} after flight {}",
                    updated.getRegistrationNumber(), updated.getTotalFlightHours(), event.flightNumber());
        } else {
            logger.debug("Aircraft {} not managed by this local instance shard; event ignored.", reg);
        }
    }

    /**
     * Keeps this replica's CQRS Read Model synchronized when peer replicas publish aircraft or maintenance events.
     */
    private void onPeerAircraftEvent(Message message, String routingKey) throws Exception {
        if (readModel.state() == ReadModelState.DISABLED) {
            return;
        }
        var tree = objectMapper.readTree(message.getBody());
        String reg = tree.hasNonNull("registration")
                ? tree.get("registration").asText()
                : (tree.hasNonNull("aircraftRegistration") ? tree.get("aircraftRegistration").asText() : null);

        if (reg != null && !reg.isBlank()) {
            readViewRepository.findById(reg.trim().toUpperCase())
                    .ifPresent(readModel::projectAircraft);
        }
        if (routingKey.startsWith("aircraft.maintenance.") && tree.hasNonNull("recordId")) {
            long recordId = tree.get("recordId").asLong();
            maintenanceRecordRepository.findById(recordId)
                    .map(MaintenanceReadView::from)
                    .ifPresent(readModel::projectMaintenance);
        }
        logger.debug("Synced local CQRS read model for peer event [{}] (registration={})", routingKey, reg);
    }
}
