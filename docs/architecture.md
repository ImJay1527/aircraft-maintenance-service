# Aircraft & Maintenance Service – Architecture & Distributed Design Document
**Course**: Sistemas Distribuídos (LETI-SIDIS 2026/2027) – ISEP  
**Professor**: Orlando Sousa  
**Student**: André (1240567)  
**Assigned Service**: `aircraft-maintenance-service`  
**Transversal Responsibility**: Component Cloning, Active Replication, P2P Unicast Query Forwarding & Fault Tolerance  

**Contents:** [1. Executive Summary](#1-executive-summary--domain-driven-segregation) · [2. Theoretical Foundations](#2-theoretical-foundations-of-distributed-systems) · [3. FURPS+ Quality](#3-architectural-drivers-furps--isoiec-25010-quality-model) · [4. ADRs](#4-key-architectural-decision-records-adrs) · [5. C4+1 Views](#5-c41-architectural-views) · [6. Performance & Latency](#6-performance--latency-model) · [7. Security & TLS 1.3](#7-security-architecture--rbac-matrix) · [8. Verification](#8-verification--empirical-validation)

---

## 1. Executive Summary & Domain-Driven Segregation

The AISafe air traffic safety and flight scheduling system, originally designed as a monolithic Spring Boot application in PSOFT, has been re-architected and decomposed into three autonomous, domain-aligned microservices communicating exclusively via synchronous HTTP/REST protocols (Eric Evans, *Domain-Driven Design*):

1. **`aircraft-maintenance-service`** (André - 1240567 - This Component):
   Has sole bounded context authority over aircraft models, physical aircraft fleet inventory, operational availability status (`AVAILABLE`, `IN_FLIGHT`, `UNDER_MAINTENANCE`, `INACTIVE`), maintenance templates, checklists, ongoing maintenance work orders, and historical cost/turnaround analytics.
   - Cluster ports: `8081` (Instance 1), `8091` (Instance 2), `8101` (Instance 3).
2. **`airports-routes-service`** (Afonso Sobreiro - 1241013):
   Manages airport infrastructure, runway capabilities, aircraft model certifications, and flight route topologies.
   - Cluster ports: `8082` (Instance 1), `8092` (Instance 2), `8102` (Instance 3).
3. **`flight-operations-service`** (José / Jay - 1240624):
   Coordinates commercial flight scheduling, aircraft assignment to routes, flight dispatching, user authentication (JWT issuer), and operational dashboards.
   - Cluster ports: `8083` (Instance 1), `8093` (Instance 2), `8103` (Instance 3).

### Database-per-Service Pattern
To guarantee spatial and temporal decoupling, the service strictly enforces the **Database-per-Service** pattern. No microservice is permitted to access database tables or connections owned by another microservice. Cross-service references exist exclusively via stable domain business identifiers (`registrationNumber`, `routeId`, `iataCode`). In Assignment 3 (`ADR-9` and `ADR-14`), all replicas of `aircraft-maintenance-service` share this service's own PostgreSQL write/event-store (`aircraft-db`) and dedicated MongoDB CQRS read database (`aircraft-read-db`), while legacy isolated per-instance H2/PostgreSQL topologies remain supported for Assignment 1/2 P2P tests.

---

## 2. Theoretical Foundations of Distributed Systems

The architectural decisions of the `aircraft-maintenance-service` are grounded in established distributed systems theory:

### 2.1 The 8 Fallacies of Distributed Computing (Peter Deutsch & James Gosling)
In monolithic systems, in-process method calls execute in shared memory with guaranteed delivery, sub-microsecond latency, and shared transactional contexts. Decomposing into microservices exposes the system to the 8 Fallacies of Distributed Computing:

1. **The network is reliable:**
   * *Mitigation:* Network calls between replicas and across services are treated as inherently prone to partition or packet loss. The `HttpPeerClient` configures strict connect and read timeouts (1500 ms). Unreachable peers trigger graceful degradation rather than hanging indefinitely. Crucially, the system distinguishes **404 Not Found** (a definitive negative when all active replicas confirm non-existence) from **503 Service Unavailable** (uncertainty caused by an unreachable replica that might hold the resource, prompting the caller to retry with `Retry-After`).
2. **Latency is zero:**
   * *Mitigation:* A **Local-First** query resolution policy ensures that queries for local resources execute with zero network hops (~2 ms). Remote peer hops are only incurred on local misses, with lineage recorded in the `X-Data-Source: peer` header.
3. **Bandwidth is infinite:**
   * *Mitigation:* Payloads exchanged over inter-service boundaries are tailored DTO records (`AircraftInfo`) containing only the attributes required by the contract, avoiding large entity graph serialization.
4. **The network is secure:**
   * *Mitigation:* Zero-Trust perimeter. Every request must present a valid, cryptographically signed JWT token (HMAC-SHA256). Inter-service endpoints (`/internal/**`) are locked down to callers holding `ROLE_SERVICE`.
5. **Topology does not change:**
   * *Mitigation:* Peer topology is decoupled from application code and injected via environment variables (`PEERS`, `PORT`, `INSTANCE_NAME`), enabling dynamic horizontal scaling without code recompilation.
6. **There is only one administrator:**
   * *Mitigation:* Each service owns its deployment pipeline, configuration lifecycle, and database schema migrations independently.
7. **Transport cost is zero:**
   * *Mitigation:* Unicast routing replaces broadcast or flooding. Queries hop at most once ($hop \le 1$), avoiding redundant serialization and network overhead.
8. **The network is homogeneous:**
   * *Mitigation:* Standard HTTP/1.1 REST communication with JSON serialization ensures interoperability across heterogeneous platforms and runtimes.

---

### 2.2 CAP Theorem (Brewer, 2000; Gilbert & Lynch, 2002) & PACELC (Abadi, 2012)
The CAP theorem states that under a network partition ($P$), a distributed system must trade off between Consistency ($C$ - linearizability) and Availability ($A$ - non-blocking responses):

* **Chosen Stance: AP (Availability / Partition Tolerance)**
  * *Rationale:* The aircraft fleet and model catalogs exhibit read-heavy access patterns ($R \gg W$) with low write volatility. In an aviation operations center, flight dispatchers and air traffic controllers must be able to query whether an aircraft exists and verify its seating capacity even if network connectivity between data centers or container bridges is degraded. Blocking air traffic queries due to partition locks is unviable.
* **PACELC Classification: PA/EL**
  * **P/A:** In the event of a network Partition, choose **Availability** over Consistency.
  * **E/L:** Else (when running normally without partition), choose **Latency** over Consistency. Local lookups return immediately without waiting for synchronous distributed two-phase commit (2PC) locks across replicas.

---

### 2.3 Replication Strategy: Active Component Cloning & High Availability
Following Coulouris, Dollimore, Kindberg & Blair (*Distributed Systems: Concepts and Design*):
* **Component Cloning:** Rather than relying on a fragile Primary-Backup (Passive) replication model that introduces failover election delays and master node SPOFs, the service adopts **Active Multi-Instance Component Cloning** (`replicas: 2` in `k3s`, or `aircraft-1..3` locally).
* **Persistence Topology Evolution (Assignment 1/2 $\rightarrow$ Assignment 3):** In Assignment 1/2 (`ADR-2`), each replica bound to an isolated database container (`:5431`, `:5434`, `:5437`) and collaborated via P2P unicast forwarding. In Assignment 3 (`ADR-9` + `ADR-14`), because Event Sourcing (`UNIQUE(stream_id, version)`) and concurrent SFO Saga Step T3 reservations require linearizable per-stream concurrency across replicas, all replicas of `aircraft-maintenance-service` share the service-owned PostgreSQL write/event database (`aircraft-db`) and dedicated MongoDB CQRS read database (`aircraft-read-db`), strictly preserving Database-per-Service isolation from the other two microservices.
* **Broker Single Point of Failure (SPOF) Nuance & Transactional Outbox Mitigation:** Domain transactions never depend synchronously on RabbitMQ availability; events are saved atomically in `outbox_events` and dispatched asynchronously with `SELECT ... FOR UPDATE SKIP LOCKED` and publisher confirms (`waitForConfirmsOrDie`), ensuring at-least-once delivery, zero duplicate multi-replica dispatch, and zero phantom events. In enterprise production, RabbitMQ runs as a 3-node cluster with Quorum Queues (Raft consensus).

---

### 2.4 Distributed Loop Prevention & Causality
A common failure mode in peer-to-peer forwarding networks is the **circular forwarding storm** (infinite ping-pong loop), where Instance A forwards a miss to Instance B, which forwards back to Instance A, rapidly exhausting thread pools and socket descriptors.

* **Loop Invariant:**
  $$\forall \text{ query } q, \quad \text{Hops}(q) \le 1$$
* **Mechanism:**
  1. When Instance A forwards a query to Instance B, it attaches the header:
     `X-Forwarded-From: instance1`
  2. Upon receiving any query, the `InternalAircraftController` inspects `X-Forwarded-From`.
  3. If `X-Forwarded-From` is present, the instance queries **only its local repository**. If not found locally, it immediately returns `404 Not Found` without forwarding.
  4. The query graph forms a strict Directed Acyclic Graph (DAG) with maximum depth 1.

---

### 2.5 Distributed Tracing & Correlation (Lamport Causality & W3C TraceContext)
To maintain observability across distributed asynchronous and synchronous boundaries:
* **Correlation ID (`X-Request-Id`):** Injected at ingress by `RequestTracingFilter` (or propagated from caller) and passed along all downstream peer and inter-service HTTP calls.
* **Instance Lineage (`X-Instance`):** Identifies which specific container instance produced the response (`instance1`, `instance2`, etc.).
* **Data Provenance (`X-Data-Source`):** Declares whether the data was retrieved locally (`local`) or resolved via a distributed peer hop (`peer`).
* **Mapped Diagnostic Context (MDC):** `RequestTracingFilter` injects `requestId` and `instance` into the SLF4J MDC before request execution, ensuring every log line (application and security audit) carries distributed context.

---

### 2.6 Communication Protocols: Unicast REST & Asynchronous AMQP Broker (RabbitMQ)
Following the theoretical curriculum on *Communication Protocols in Distributed Systems* (Prof. Orlando Sousa, Lecture *Understanding Unicast vs. Multicast and Messaging Styles in Modern Distributed Architectures*):

* **Unicast Protocol Selection:**
  * While multicast and broadcast deliver packets to multiple network recipients simultaneously, they introduce network flood risks, packet duplication, lack of native TCP-level flow control in application layers, and unpredictable delivery semantics in containerized virtual bridges.
  * `aircraft-maintenance-service` implements **Unicast Point-to-Point HTTP/REST** communication. Unicast enables targeted, deterministic query forwarding directly to configured peer instances (`aircraft.peers`), ensuring that network traffic is strictly proportional to the number of cache misses ($O(1)$ unicast requests rather than $O(N)$ multicast floods).
* **Messaging Style: Commands (Imperative) vs. Events (Declarative):**
  * **Commands (Synchronous REST):** Represent directed instructions to perform a specific action or retrieve specific state with immediate point-to-point request-response semantics (e.g., `POST /api/maintenance-records`, `GET /internal/aircraft/{reg}`).
  * **Events (Asynchronous AMQP via RabbitMQ):** Represent facts that have already occurred in the domain, broadcast asynchronously via a Topic Exchange (`aisafe.events`) to decouple producers from unknown consumers (`aircraft.status.changed`, `aircraft.created`, `aircraft.maintenance.completed`).
  * In Assignment 2, the architecture combines **External HTTP REST** (for external consumers) with **Asynchronous AMQP Event Publishing** (for decoupled inter-service integration and read-side projection updates).

---

### 2.7 Data Sharding and Partitioning Taxonomy (Academic Project 1 Specification, Slide 15)
Effective data distribution across replicas is essential to eliminate bottlenecks, minimize cross-node traffic, and balance storage workloads:

1. **Data-Based Sharding (Operational Identifier):**
   * Sharding by primary domain identifier: physical aircraft registration number (`registrationNumber`).
   * Demonstrates peer collaboration: `CS-TPY` is partitioned natively on Instance 1 (`:8081`), while `CS-TPX` is partitioned natively on Instance 2 (`:8091`). When either instance is queried for the non-local registration, the unicast forwarding mechanism resolves the partition transparently.
2. **Domain-Based Partitioning:**
   * Strict boundary separation: Aircraft fleet technical specs and maintenance records are isolated within `aircraft-maintenance-service`, completely decoupled from airport runway geometries (`airports-routes-service`) and passenger ticket bookings (`flight-operations-service`).
3. **Temporal Partitioning:**
   * Active operational status (`AVAILABLE`, `IN_FLIGHT`, `UNDER_MAINTENANCE`) and ongoing maintenance work orders are maintained on high-performance operational tables, separated logically from completed historical maintenance logs and archived turnaround analytics.
4. **Geographic / Operational Sharding:**
   * Fleet maintenance instances can be deployed close to major maintenance hubs (e.g., Lisbon or Porto hangar facilities), maintaining local data sovereignty and reducing WAN access latency for ground crew technicians.

---

### 2.8 Data Consistency & Eventual Convergence Lifecycle (P1 Specification, Slide 11)
In distributed systems, enforcing immediate linearizable consistency across all replicas under write operations requires distributed locks or Two-Phase Commit (2PC), severely impairing availability and response time. The service adopts an **Eventual Consistency Lifecycle**:

```
[1. Write Operation]  -->  [2. Propagation Initiated]  -->  [3. Network Delays]  -->  [4. Eventual Convergence]
Client updates status       Replica synchronizes           Varying latency across       Replicas reach identical
on Replica A (e.g.          state with peer nodes          network partitions           consistent state
UNDER_MAINTENANCE)
```

* **Step 1 (Write Operation):** An authorized technician starts a maintenance check on Instance 1 (`POST /api/maintenance-records/{id}/start`). The status of aircraft `CS-TPM` updates immediately to `UNDER_MAINTENANCE` in Instance 1's database.
* **Step 2 & 3 (Propagation & Delays):** Due to network partitions or scheduling delays, peer instances may temporarily hold the prior state.
* **Step 4 (Eventual Convergence):** Periodic health checks, cache expirations, or peer synchronization converge all nodes to the consistent airworthiness state.
* **Aviation Domain Acceptability:** For non-instantaneous ground operations (such as multi-hour scheduled C-Checks or cabin retrofits), temporary eventual consistency is acceptable and prevents fleet management deadlocks.

---

### 2.9 Fault Tolerance & Failure Recovery Taxonomy (P1 Slide 14 & PL3 Slide 14)
The service implements a multi-layered fault tolerance framework based on the **Crash-Stop** and **Crash-Recovery** failure models:

1. **Bounded Peer Timeouts & Fail-Fast Isolation:**
   * When a peer replica becomes unresponsive, `HttpPeerClient` terminates the TCP connection after `1500 ms` (`aircraft.peer-timeout-ms`). This prevents thread pool starvation (Tomcat worker thread exhaustion) and protects the calling instance from cascading latency spikes.
2. **Health Check Probes (Failure Detectors):**
   * Exposes Spring Boot Actuator `/actuator/health` probes. Infrastructure orchestrators (Docker Compose, Kubernetes) continuously monitor container liveness and readiness, automatically isolating failing instances.
3. **Graceful Degradation & Semantic Response Differentiation:**
   * If peer replicas are unreachable during a query miss, the service degrades gracefully: instead of throwing a generic `500 Internal Server Error`, it logs a structured warning. The architecture distinguishes definitive absence (semantic `404 Not Found` when all cluster members respond affirmatively with miss) from partial cluster unreachable states (where critical orchestrators like `flight-operations-service` receive `503 Service Unavailable` with `Retry-After` to avoid false negative assumptions).

---

### 2.10 Command-Query Responsibility Segregation (CQRS) & Read Projections (Assignment 2)
In accordance with the Assignment 2 specification, core domain resources managed by the service (aircraft fleet and maintenance interventions) adopt the **CQRS (Command-Query Responsibility Segregation)** pattern:

* **Command Side (Write Model):**
  * Controllers (`AircraftController`, `MaintenanceRecordController`) invoke **Command Handlers directly** (`AircraftCommandHandler`, `MaintenanceCommandHandler`), ensuring the full write path is governed by explicit commands (`RegisterAircraftCommand`, `UpdateAircraftStatusCommand`, `ScheduleMaintenanceCommand`, `StartMaintenanceCommand`, `CompleteMaintenanceCommand`, `CancelMaintenanceCommand`).
  * Validates domain invariants (e.g. status transition constraints, optimistic locking `@Version` checks) and updates relational aggregates in PostgreSQL / H2.
  * Emits immutable domain events atomically within the database transaction using the **Transactional Outbox Pattern** (`outbox_events` table), preventing phantom events on rollback and eliminating message loss if RabbitMQ is offline.
* **Query Side (Read Operations):**
  * Decoupled from transactional commands. Queries are served efficiently without holding database locks or introducing unnecessary overhead.
* **Consistency Model:**
  * Command execution guarantees strict local consistency (ACID) on the write aggregate.
  * Integration across services proceeds with **Eventual Consistency** via AMQP domain events.

---

### 2.11 Asynchronous Messaging Architecture (RabbitMQ / AMQP Topology)
Inter-service integration is decoupled using RabbitMQ 3 with enterprise messaging patterns:
* **Publish/Subscribe per Replica:** To avoid the competing-consumer pitfall of Work Queues where only one replica receives an event and discards it if the aircraft belongs to another shard, each replica binds its own dedicated queue (`aircraft.events.<instance>`) to the exchange `aisafe.events`.
* **Binding Topology (`flight.#`):** The replica queue binds to `flight.#` to consume flight completion events and update aircraft flight hours upon flight arrival.
* **Dead Letter Exchange (DLX) & Retry Policy:** Queues configure `x-dead-letter-exchange: aisafe.dlx` with routing key `aircraft.events.dlq` (isolated to prevent receiving dead letters from other services). With listener retry capped at 3 attempts and exponential backoff, failing poison messages are rejected without infinite redelivery and parked safely in the DLQ for operator inspection. Malformed JSON payloads are directly rejected to the DLQ (`AmqpRejectAndDontRequeueException`).

---

## 3. Architectural Drivers: Group 8 Variants & ISO/IEC 25010:2023 Quality Model

This service implements Group 8 ($G = 8$) parameters and mandatory variants:
* **SFO T3 Minimum Turnaround:** $30 + 8 = 38\text{ minutes}$ (`aisafe.saga.min-turnaround-minutes=38`)
* **Event Sourcing Snapshot Interval:** $N = 5 + (8 \bmod 7) = 6\text{ events}$ (`aisafe.eventsourcing.snapshot-interval=6`)
* **Assigned Variants:** `R2` (Exposes `minRunwayLengthMeters` and `certificationCategory` for SFO T2 runway/certification checks), `D0` (SFO T3 message contract provider), `Q0` (Mandatory *Reliability – fault tolerance* and *Security – integrity*).

### ISO/IEC 25010:2023 Quality Attribute Scenarios

| Characteristic (ISO/IEC 25010:2023) | Sub-characteristic | Quality Attribute Scenario (Stimulus $\rightarrow$ Response & Measure) | Implemented Mechanism & Evidence |
| :--- | :--- | :--- | :--- |
| **Reliability** *(Mandatory Q0)* | Fault tolerance & Recoverability | Two concurrent flight Sagas attempt to reserve the same aircraft within overlapping $38\text{ min}$ turnaround windows, or a replica crashes mid-operation $\rightarrow$ At most one reservation commits (`RESERVED`); surviving replicas serve queries with zero split-brain. | Shared Event Store (`UNIQUE(stream_id, version)` optimistic concurrency with fresh-transaction retry loop), `AircraftReserved` semantic lock, idempotent `ProcessedEvent` reply replay, Transactional Outbox (`FOR UPDATE SKIP LOCKED` + `waitForConfirmsOrDie`), async MongoDB CQRS bulkhead + 2s failover to PostgreSQL. Verified by `AircraftReservationServiceTest`, `SfoSagaT3ListenerTest`, `OutboxIntegrationTest`, `ThreeInstancesIntegrationTest`, and `ObservabilityReadinessTest`. |
| **Security** *(Mandatory Q0)* | Integrity & Confidentiality | External or internal caller presents an invalid, tampered, expired, or wrong-audience JWT, or attempts privilege escalation (e.g., `AUDITOR` issuing `POST/PATCH`, user token calling `/internal/**`, plaintext HTTP on mTLS) $\rightarrow$ Rejected immediately (`401`/`403`/TLS handshake abort); every state mutation records immutable `causedBy` principal. | Local RS256 OAuth2/Keycloak JWT validation (signature, `iss`, `aud`, `exp`), Client Credentials (`ServiceTokenProvider`), HTTP+Method RBAC, Private CA mTLS 1.3 (`MtlsEnforcementFilter`), AMQPS TLS 1.3, append-only `aircraft_events` audit stream. Verified by `OAuth2KeycloakSecurityTest`, `TlsConfigurationIntegrationTest`. |
| **Maintainability** *(Group Choice)* | Analysability & Modifiability | Historical event schema evolves (e.g., new `AircraftModel` fields) or CQRS read table becomes stale $\rightarrow$ Read views rebuild cleanly from scratch without altering historical event rows. | Explicit `schemaVersion` + `AircraftEventUpcaster` (in-memory upcasting), CQRS projection rebuild endpoint (`POST /api/v3/aircraft/projections/rebuild`), clean non-Lombok separation. Verified by `AircraftV3ControllerTest` and `AircraftEventStoreTest`. |
| **Performance Efficiency** *(Group Choice)* | Time behaviour | High request volume or long aircraft event streams ($> 100$ events) $\rightarrow$ Temporal queries and snapshots avoid full-stream replays; latency tracked at $p50/p95/p99$. | Snapshots every $N=6$ events (`aircraft_snapshots`), local-first reads with bounded $1500\text{ ms}$ peer timeouts, Micrometer HTTP latency histograms (`0.5, 0.95, 0.99`) exposed on `/actuator/prometheus`. |

---

## 4. Key Architectural Decision Records (ADRs)

### ADR-1: Synchronous HTTP/REST Commands & APIs (Assignment 1 Baseline)
* **Status:** Accepted for external client APIs and peer queries. Superseded in Assignment 2 by ADR-7 for inter-service domain event broadcasting.
* **Context:** Enterprise microservices often use asynchronous brokers (Kafka, RabbitMQ). SIDIS Assignment 1 explicitly focused on distributed consistency, replication, and fault tolerance over synchronous HTTP REST.
* **Decision:** All external client interactions and direct point-to-point queries use synchronous HTTP/REST with explicit timeout and error propagation semantics.
* **Consequence:** Clean, standard RESTful contracts with OpenAPI documentation; low cognitive load for client integrations.

### ADR-2: Active Component Cloning with Isolated Databases (Assignment 1/2 Baseline)
* **Status:** **Superseded by ADR-9 in Assignment 3** (retained only for legacy Assignment 1/2 P2P sharding demonstrations).
* **Context:** In Assignment 1/2, each replica ran with an isolated database to demonstrate peer-to-peer query forwarding without a shared database.
* **Decision:** Deploy multiple identical application instances (`aircraft-1`, `aircraft-2`), each coupled to its own persistent database, collaborating peer-to-peer on local cache misses.
* **Consequence:** Superseded in Assignment 3 by **ADR-9** (shared service-owned PostgreSQL Event Store across replicas) and **ADR-14** (dedicated MongoDB CQRS read database) so concurrent Event Sourcing writes and SFO Saga T3 reservations achieve atomic per-stream optimistic concurrency without split-brain.

### ADR-3: Unicast P2P Forwarding with Loop Cutting
* **Status:** Accepted.
* **Context:** A client may connect to any cluster instance. If Instance 1 receives a request for aircraft `CS-TPX` (which is stored on Instance 2), it must transparently locate the entity.
* **Decision:** Instance 1 performs a unicast HTTP GET to Instance 2 with header `X-Forwarded-From: instance1` and service credentials. If Instance 2 finds the record, Instance 1 returns it to the client with `X-Data-Source: peer`. If Instance 2 does not find it, Instance 2 does not forward further and returns 404.
* **Consequence:** Clients receive a definitive response (200 with data or 404) regardless of which instance was initially contacted.

### ADR-4: Strict Inter-Service Security Boundary via Dedicated Roles
* **Status:** Accepted.
* **Context:** Internal query endpoints (`/internal/aircraft/**`) expose technical fleet specifications directly to peer services (`flight-operations-service`). End-users should never directly invoke these endpoints.
* **Decision:** Enforce Spring Security rules where `/internal/**` strictly requires `ROLE_SERVICE`. End-user tokens (e.g., `AIRCRAFT_MECHANIC`, `ATCC`) receive HTTP `403 Forbidden`. Calls between services generate short-lived or pre-shared service tokens with `sub=<service-name>` and `role=SERVICE`.
* **Consequence:** Complete isolation between internal service fabric and external client interactions.

### ADR-5: Pure Java Records & POJOs (No Lombok Overhead)
* **Status:** Accepted.
* **Context:** In distributed systems, binary transparency, clean stack traces, and compiler predictability are paramount.
* **Decision:** Implement all DTOs as Java 21 `record` types and domain entities as explicit POJOs with standard getters/setters and business methods. No Project Lombok dependency in `aircraft-maintenance-service`.
* **Consequence:** Clean, human-readable code that compiles cleanly across all Java 21 distributions without annotation processor conflicts.

### ADR-6: Polyglot Command-Query Responsibility Segregation (CQRS) with Dedicated MongoDB Read Model
* **Status:** Accepted (Refined for Assignment 3 with dedicated MongoDB Read DB).
* **Context:** Co-locating complex write validation logic and append-only Event Sourcing with fleet query/reporting workloads creates database contention and blurs the boundary between write aggregates and read projections.
* **Decision:** Segregate write operations (`AircraftCommandHandler`, `MaintenanceCommandHandler` writing to PostgreSQL / Event Store) from read operations (`AircraftQueryService`, `MaintenanceQueryService`) backed by a dedicated MongoDB read database (`MongoAircraftReadModel`, activated via profile `cqrs` with collections `aircraft_views`, `maintenance_views`, `aircraft_maintenance_stats`, `model_maintenance_stats`). Projections are updated post-commit (`ReadModelProjectionListener`), synchronized across replicas via RabbitMQ `aircraft.#` bindings, rebuilt via `ReadModelSync` / `POST /api/v3/aircraft/projections/rebuild`, and expose `X-Read-Side` / `X-Read-Model` headers with fast failover to PostgreSQL when `STALE` or `DISABLED`.
* **Consequence:** True polyglot CQRS with physically separate Write (PostgreSQL) and Read (MongoDB) stores, O(1) materialized fleet maintenance reports, zero write-transaction coupling to MongoDB availability, and full deterministic rebuild from the Event Store.

### ADR-7: Asynchronous Event Distribution via RabbitMQ (AMQP Topic Exchange)
* **Status:** Accepted (Mandated by SIDIS Assignment 2).
* **Context:** Purely synchronous HTTP communication between services introduces tight temporal coupling, cascading latency, and reduced resilience during network partitions.
* **Decision:** Introduce a message broker (RabbitMQ `3-management`) with a Topic Exchange (`aisafe.events`). State mutations in `aircraft-maintenance-service` emit domain events (`aircraft.status.changed`, `aircraft.created`, `aircraft.maintenance.completed`) published to the broker for asynchronous consumption by `flight-operations-service`. External client endpoints remain HTTP REST.
* **Consequence:** Decoupled inter-service integration, asynchronous broadcast capability, and improved partition tolerance under CAP/PACELC models.

### ADR-8: Resilient Transactional Outbox Pattern with Publisher Confirms & W3C Trace Propagation
* **Status:** Accepted (Mandated for Assignment 2 Distributed Consistency; extended with W3C Trace Context in Assignment 3).
* **Context:** Publishing directly to a message broker during a database transaction risks two critical distributed anomalies: (1) phantom events emitted if the database rolls back, and (2) message loss if the broker is unreachable. Furthermore, because the outbox dispatcher runs asynchronously on a background thread, distributed Jaeger traces would break across the outbox boundary without explicit context persistence.
* **Decision:** Implement the Transactional Outbox Pattern. Domain events are atomically enqueued in an `outbox_events` table within the same business transaction, capturing the active W3C `traceparent`/`tracestate` headers (`OutboxService`). An asynchronous `OutboxDispatcher` claims batches using `SELECT ... FOR UPDATE SKIP LOCKED` (`OutboxEventRepository.findTop50ForUpdateSkipLocked`) so multiple replicas sharing the database never dispatch duplicate pending rows concurrently, restores the parent OpenTelemetry context via `W3CTraceContextPropagator`, uses simple publisher confirms (`waitForConfirmsOrDie(5000)`) to dispatch events to RabbitMQ (with Spring AMQP observation enabled via `RabbitTemplateConfigurer`), and deletes confirmed rows.
* **Consequence:** Guaranteed at-least-once delivery, zero phantom events on database rollback, unbroken end-to-end Jaeger traces across AMQP/Outbox hops, bounded table size, and resilience against transient broker outages without dual-write inconsistencies.

### ADR-9: Shared Event Store Across Service Replicas (Assignment 3 Refinement)
* **Status:** Accepted (Refinement of Assignment 2 Database-per-Instance for Event Sourcing & Sagas).
* **Context:** In Assignment 2, each replica of `aircraft-maintenance-service` maintained its own isolated database instance. In Assignment 3, the Aircraft aggregate uses Event Sourcing (`aircraft_events`) and participates in concurrent distributed Sagas (SFO step T3). If two replicas appended events to separate per-replica databases simultaneously, `UNIQUE(stream_id, version)` optimistic concurrency control could not detect conflicting writes (e.g., two concurrent flights reserving the same aircraft).
* **Decision:** Refine the persistence topology so that the append-only Event Store (`aircraft_events`) and snapshot store (`aircraft_snapshots`, every $N = 6$ events for Group 8) are owned exclusively by `aircraft-maintenance-service` and shared across all its replicas, while strictly preserving the **Database-per-Service** boundary against `flight-operations-service` and `airports-routes-service`. Each stored event also records the authenticated JWT principal (`caused_by`) to serve as a tamper-evident audit log, and CQRS read models (`aircraft_read_views`) can be wiped and rebuilt from scratch by replaying all events.
* **Alternatives Considered:** (1) Keeping per-replica Event Stores and reconciling conflicts via async CRDTs or broker ordering — rejected because conflicting concurrent aircraft reservations must fail deterministically before confirming a Saga; (2) External distributed lock manager (e.g., Redis Redlock) — rejected to avoid extra failure modes and operational overhead when DB unique `(stream_id, version)` provides atomic optimistic concurrency natively.
* **Consequence:** Guarantees strict optimistic concurrency per stream across all replicas and eliminates split-brain reservations, at the cost of making the service's shared PostgreSQL deployment an infrastructure component whose availability is managed via Kubernetes StatefulSets / HA storage and readiness probes.

### ADR-10: Event Schema Versioning & In-Memory Upcasting
* **Status:** Accepted (Assignment 3 Event Sourcing).
* **Context:** Events persisted in `aircraft_events` are immutable and long-lived; future domain changes (e.g., adding `certificationCategory` or renaming payload fields) must not break replay of historical events or temporal queries (`GET /api/v3/aircraft/{id}/state?at=...`).
* **Decision:** Every `StoredAircraftEvent` persists an explicit integer `schema_version` alongside its JSON payload. On load/replay, `AircraftEventUpcaster` upgrades older schema versions in memory to the canonical event representation before calling `AircraftState.apply(...)`.
* **Consequence:** Full backward compatibility and reproducible temporal queries without mutating or rewriting historical rows in the append-only log.

### ADR-11: Local OAuth2 JWT Validation & Client Credentials for Inter-Service Calls
* **Status:** Accepted (Assignment 3 WP4 Security).
* **Context:** Synchronous token introspection per request introduces an availability bottleneck and latency penalty on the Authorization Server (Keycloak). Furthermore, internal asynchronous workers and P2P calls need an explicit machine-to-machine identity rather than masquerading as an anonymous background thread.
* **Decision:** Configure every service as an OAuth2 Resource Server performing **local RS256 JWT validation** using Keycloak's cached JWKS (`signature`, `iss`, `aud=aisafe-services`, `exp`), while outbound service-to-service requests (`ServiceTokenProvider`) acquire short-lived service tokens via the **OAuth2 Client Credentials grant** (`grant_type=client_credentials`).
* **Alternatives Considered:** (1) Propagating the original end-user token directly to `/internal/**` — rejected because user tokens lack `ROLE_SERVICE` privilege segregation and break when background processes (outbox, cluster health, Saga timeouts) run without a user request context; (2) OAuth2 Token Introspection — rejected to eliminate synchronous SPOF calls to Keycloak on every API hit.
* **Consequence:** Zero per-request runtime dependency on Keycloak once JWKS keys are cached, strict isolation between end-user RBAC and `/internal/**` `ROLE_SERVICE`, and clean service accountability in audit logs.

### ADR-12: Private Certificate Authority, Internal mTLS 1.3 & AMQPS TLS 1.3
* **Status:** Accepted (Assignment 3 WP4 Transport Security).
* **Context:** Service-to-service traffic and broker payloads carry flight schedules, airworthiness states, and bearer tokens across container networks. Passwords, private keys, or `.p12` stores must never be committed to Git. Public CAs such as Let's Encrypt do not serve internal cluster DNS names and no longer issue TLS Client Authentication certificates.
* **Decision:** Issue service X.509 certificates signed with **`SHA256withRSA` / 2048-bit RSA** from a dedicated Private CA (`AISafe Private CA`, `scripts/generate-dev-certs.sh`, with SAN entries for cluster DNS names and `EKU=serverAuth,clientAuth`), enforce **mTLS 1.3** (`client-auth: want` at the TLS listener so external `/api/**` clients and Kubernetes HTTPS probes work on port `8081`, combined with `MtlsEnforcementFilter` strictly requiring a CA-verified client certificate on `/internal/**` and rejecting unauthenticated callers with `403`), and configure **AMQPS TLS 1.3** exclusively on port `5671` (`listeners.tcp = none`) for RabbitMQ. All `.p12`/`.crt`/`.key` artefacts are excluded via `.gitignore`/`.dockerignore` and mounted at runtime via Kubernetes Secrets.
* **Consequence:** Compromised pods without a valid CA-signed client certificate cannot call `/internal/**`, AMQP traffic is encrypted end-to-end with TLS 1.3, and zero cryptographic material is leaked in Git history.

### ADR-13: SFO Step T3 Turnaround Engine & Saga Isolation Countermeasures
* **Status:** Accepted (Assignment 3 WP1 a, Group 8 $G = 8$).
* **Context:** Distributed Sagas provide ACD semantics rather than ACID isolation: two concurrent Schedule Flight Operation (SFO) workflows can race to book the same aircraft instance with overlapping windows or insufficient turnaround. Group 8 mandates a minimum turnaround buffer of $38\text{ minutes}$ ($30 + G$).
* **Decision:** Implement two complementary isolation countermeasures inside `AircraftReservationService` (consumed via the competing-consumer queue `saga.sfo.t3.commands` by `SfoSagaT3Listener`): (1) **Semantic Lock (`AircraftReserved` $\rightarrow$ `ReservationReleased`)** persisted as immutable Event Store entries in `AircraftState`, immediately blocking overlapping windows within $\pm 38\text{ min}$ while allowing idempotent `ReleaseAircraft` compensations without physical deletes; and (2) **Optimistic Concurrency Control on the Shared Event Store (`UNIQUE(stream_id, version)`)** wrapped in a fresh-transaction `TransactionTemplate` retry loop (up to 5 attempts) so racing Sagas re-read the updated stream and reject deterministically (`REJECTED`) without split-brain. Duplicate deliveries carrying the same `eventId` are deduplicated via `processed_events` and re-emit the stored deterministic reply.
* **Consequence:** Prevents double-booking races deterministically under concurrent Saga load while remaining safe for at-least-once AMQP redeliveries and reverse-order compensations.

### ADR-14: Polyglot CQRS Read Model with Dedicated MongoDB (`aircraft-read-db`) & Failover
* **Status:** Accepted (Assignment 3 CQRS Read-Side Segregation).
* **Context:** Serving rich fleet queries, maintenance reports, and aggregate turnaround statistics directly from the normalized PostgreSQL write/event database couples read workloads to write/event-store transactions and limits independent read scaling.
* **Decision:** Introduce a dedicated **MongoDB** read database (`aircraft-read-db`, activated by profile `cqrs`, deployed as a `k3s` StatefulSet with `--wiredTigerCacheSizeGB 0.25` and `768Mi` memory limit) managed by `MongoAircraftReadModel` across four denormalized collections (`aircraft_views`, `maintenance_views`, `aircraft_maintenance_stats`, `model_maintenance_stats`). `AircraftQueryService` and `MaintenanceQueryService` serve `GET /api/v3/aircraft/**` and `GET /api/maintenance-records/**` from MongoDB (`X-Read-Side: read-model`, `X-Read-Model: READY`), updated asynchronously on a dedicated bounded executor after commit (`ReadModelProjectionListener`, so write requests and SFO Saga T3 replies never block on MongoDB latency or outages), synchronized across replicas over RabbitMQ (`aircraft.#`), and reconciled/rebuilt via `ReadModelSync` and `POST /api/v3/aircraft/projections/rebuild`. If MongoDB is unreachable or `STALE`, `ReadDatabaseConfig` enforces 2-second timeouts and transparently fails over to PostgreSQL (`X-Read-Side: write-side`, `X-Read-Model: STALE`).
* **Consequence:** True polyglot CQRS with physical read/write isolation, version-guarded idempotent projections, and zero read downtime if the read store is temporarily offline.

### ADR-15: Conservative Airworthiness Grounding on Maintenance Scheduling
* **Status:** Accepted (Safety-First Aviation Domain Policy).
* **Context:** When a maintenance record is created (`POST /api/maintenance-records`) with a future `startDate`, the system can either (a) transition the aircraft to `UNDER_MAINTENANCE` immediately upon scheduling, or (b) keep the aircraft `AVAILABLE` until `PATCH /{id}/start` is called and rely solely on date-window overlap checks.
* **Decision:** Retain immediate fail-closed grounding (`AircraftStatus.UNDER_MAINTENANCE`) on maintenance record creation, applied strictly through Event Sourcing (`MaintenanceCommandHandler` appends `MaintenanceRecorded` and projects the status via `AircraftProjectionService` — `MaintenanceRecordService` never updates `Aircraft` in place), releasing the aircraft back to `AVAILABLE` via `AircraftReturnedToService` upon completion (`completeRecord`) or cancellation (`cancelRecord`). As defense-in-depth, `AircraftReservationService` also evaluates ongoing maintenance date-window overlaps and due-date/due-hours thresholds before confirming SFO Step T3 reservations.
* **Alternatives Considered:** Transitioning to `UNDER_MAINTENANCE` only on `startRecord` would allow flights to be scheduled up to the maintenance start date, increasing fleet utilization, at the cost of requiring automated ground-hold enforcement if a scheduled work order starts late or parts pre-staging removes the aircraft from line service early.
* **Consequence:** Aviation safety is prioritized (fail-closed) and backward compatibility with Assignment 1/2 maintenance lifecycle contracts is preserved; future flights cannot be booked on an aircraft with an open work order until maintenance finishes or is cancelled.

---

## 5. C4+1 Architectural Views

The architectural model follows Philippe Kruchten's **4+1 View Model** (IEEE Software, 1995), represented using the **C4 hierarchy** (Context, Containers, Components, Code, Deployment):

---

### 5.1. View 1: Logical View

#### 5.1.1. C4 Level 1: System Context
Illustrates the AISafe ecosystem boundaries and primary actors.

```mermaid
%% C4 Level 1 - System Context
flowchart TB
    classDef person fill:#08427b,stroke:#052e56,color:#fff;
    classDef system fill:#1168bd,stroke:#0b4884,color:#fff;
    classDef ext fill:#4b5563,stroke:#1f2937,color:#fff;

    mech["Aircraft Mechanic / Technician<br/>[Person]<br/>Performs maintenance & fills checklists"]:::person
    sup["Maintenance Supervisor<br/>[Person]<br/>Reviews turnaround & cost reports"]:::person
    disp["Flight Operations Dispatcher<br/>[Person]<br/>Schedules flights & assigns fleet"]:::person

    aisafe["AISafe Distributed System<br/>[Software System]<br/>Autonomous microservices managing flights, fleet & routes"]:::system

    mech -->|"Executes work orders & logs interventions (HTTP/REST)"| aisafe
    sup -->|"Monitors fleet status & approves templates (HTTP/REST)"| aisafe
    disp -->|"Queries airworthiness & reserves aircraft (HTTP/REST)"| aisafe
```

---

#### 5.1.2. C4 Level 2: Container Diagram (System Topology & Service Boundaries)
Details the decomposed microservices, active replica clones, and independent storage engines.

```mermaid
%% C4 Level 2 - Container Diagram
flowchart LR
    classDef client fill:#08427b,stroke:#052e56,color:#fff;
    classDef am fill:#1168bd,stroke:#0b4884,color:#fff;
    classDef peer fill:#438dd5,stroke:#2e6295,color:#fff;
    classDef db fill:#2e6295,stroke:#11365c,color:#fff,shape:cylinder;

    client["Clients & Operators<br/>(Mechanics, Supervisors, Admins)"]:::client

    subgraph AM["aircraft-maintenance-service (This Component)"]
        direction TB
        am1["aircraft-1<br/>Port :8081"]:::am
        am2["aircraft-2<br/>Port :8091"]:::am
        am3["aircraft-3<br/>Port :8101"]:::am
        db1[("aircraft-db-1<br/>Port :5431 / H2")]:::db
        db2[("aircraft-db-2<br/>Port :5434 / H2")]:::db
        db3[("aircraft-db-3<br/>Port :5437 / H2")]:::db
        am1 --- db1
        am2 --- db2
        am3 --- db3
        am1 <-->|"P2P Unicast Forwarding<br/>GET /internal/aircraft/{reg}<br/>(X-Forwarded-From, SERVICE JWT)"| am2
        am2 <-->|"P2P Unicast Forwarding"| am3
        am1 <-->|"P2P Unicast Forwarding"| am3
    end

    subgraph FO["flight-operations-service"]
        direction TB
        fo1["flightops-1 :8083"]:::peer
        fo2["flightops-2 :8093"]:::peer
    end

    subgraph AR["airports-routes-service"]
        direction TB
        ar1["airports-1 :8082"]:::peer
        ar2["airports-2 :8092"]:::peer
    end

    client -->|"HTTP/REST + User JWT<br/>(/api/aircrafts, /api/maintenance-*) :8081/:8091/:8101"| AM
    fo1 -->|"Inter-Service Airworthiness Query<br/>GET /internal/aircraft/{reg} (SERVICE JWT)"| am1
    fo2 -->|"Inter-Service Airworthiness Query<br/>GET /internal/aircraft/{reg} (SERVICE JWT)"| am2
    fo1 -->|"Inter-Service Route Query<br/>GET /internal/routes/{id}"| AR
```

---

#### 5.1.3. C4 Level 3: Component Diagram (Inside an `aircraft-maintenance-service` Instance)
Details the internal Spring Boot building blocks, filter chains, domain services, and persistence layers.

```mermaid
%% C4 Level 3 - Component Diagram
flowchart TB
    classDef filter fill:#d97706,stroke:#92400e,color:#fff;
    classDef ctrl fill:#1168bd,stroke:#0b4884,color:#fff;
    classDef svc fill:#2563eb,stroke:#1d4ed8,color:#fff;
    classDef repo fill:#475569,stroke:#1e293b,color:#fff;
    classDef db fill:#1e3a8a,stroke:#172554,color:#fff,shape:cylinder;

    httpReq(["Incoming HTTP Request"])

    subgraph Filters["Security & Observability Pipeline"]
        direction LR
        f1["RequestTracingFilter<br/>(Order: HIGHEST)<br/>X-Request-Id, X-Instance, MDC"]:::filter
        f2["AuthTokenFilter<br/>Validate JWT & Populate SecurityContext"]:::filter
        f3["AuditLogFilter<br/>Log audit trail to AUDIT logger"]:::filter
        f1 --> f2 --> f3
    end

    subgraph Controllers["REST Controllers"]
        direction TB
        cInternal["InternalAircraftController<br/>GET /internal/aircraft/{reg}<br/>Role: SERVICE"]:::ctrl
        cAircraft["AircraftController<br/>/api/aircrafts/**<br/>Roles: MECHANIC, ADMIN"]:::ctrl
        cTemplate["MaintenanceTemplateController<br/>/api/maintenance-templates/**<br/>Roles: TECHNICIAN, SUPERVISOR"]:::ctrl
        cRecord["MaintenanceRecordController<br/>/api/maintenance-records/**<br/>Roles: TECHNICIAN, SUPERVISOR"]:::ctrl
    end

    subgraph Services["Domain Services & Peer Coordination"]
        direction TB
        sAircraft["AircraftService<br/>Fleet lifecycle, status transitions, hours"]:::svc
        sTemplate["MaintenanceTemplateService<br/>Checklist management, validation"]:::svc
        sRecord["MaintenanceRecordService<br/>Intervention scheduling, turnaround, cost"]:::svc
        sPeer["HttpPeerClient<br/>(implements PeerClient)<br/>Unicast GET + 1500ms timeout"]:::svc
        cfgCluster["ClusterConfig<br/>Self identity & Peer URLs"]:::svc
    end

    subgraph Persistence["Persistence Tier (Spring Data JPA)"]
        direction LR
        rAircraft[("AircraftRepository")]:::repo
        rModel[("AircraftModelRepository")]:::repo
        rTemplate[("MaintenanceTemplateRepository")]:::repo
        rRecord[("MaintenanceRecordRepository")]:::repo
        dbEngine[("Dedicated DB<br/>(H2 / PostgreSQL 16)")]:::db

        rAircraft --- dbEngine
        rModel --- dbEngine
        rTemplate --- dbEngine
        rRecord --- dbEngine
    end

    httpReq --> Filters --> Controllers

    cInternal --> rAircraft
    cInternal --> sPeer
    sPeer --> cfgCluster
    sPeer -->|"Unicast Forwarding<br/>X-Forwarded-From / SERVICE JWT"| extPeer(["Peer Replica Instance"])

    cAircraft --> sAircraft
    cTemplate --> sTemplate
    cRecord --> sRecord

    sAircraft --> rAircraft
    sAircraft --> rModel
    sTemplate --> rTemplate
    sTemplate --> rModel
    sRecord --> rRecord
    sRecord --> rAircraft
    sRecord --> rTemplate
```

---

### 5.2. View 2: Process View (The "+1" Dynamic Distributed Scenarios)

The dynamic view makes distributed runtime coordination, failure modes, and transaction semantics explicit:

#### Scenario 2.1: Local Cache Hit (Zero Inter-Instance Network Hops)
When an instance already owns the requested aircraft partition in its local database:

```mermaid
%% Sequence Diagram: Local Hit
sequenceDiagram
    autonumber
    participant Caller as Calling Client (Flight Operations / Postman)
    participant Inst1 as aircraft-1 (Port 8081)
    participant DB1 as Database 1 (Local Shard)

    Caller->>Inst1: GET /internal/aircraft/CS-TPA<br/>Authorization: Bearer SERVICE_JWT<br/>X-Request-Id: req-001
    Note over Inst1: RequestTracingFilter: Injects requestId & X-Instance: instance1
    Note over Inst1: AuthTokenFilter: Validates SERVICE role
    Inst1->>DB1: findByRegistrationNumber("CS-TPA")
    DB1-->>Inst1: Aircraft entity (CS-TPA, AVAILABLE, A320neo, 6300km)
    Note over Inst1: Local Hit: Zero network hops required.<br/>Sets header X-Data-Source: local
    Inst1-->>Caller: 200 OK (AircraftInfo JSON)<br/>X-Data-Source: local<br/>X-Instance: instance1<br/>X-Request-Id: req-001
```

---

#### Scenario 2.2: P2P Unicast Query Forwarding Across Replicas
When `aircraft-1` does not store `CS-TPX` locally (it is partitioned on `aircraft-2`):

```mermaid
%% Sequence Diagram: P2P Unicast Forwarding
sequenceDiagram
    autonumber
    participant Caller as Calling Client (Flight Operations)
    participant Inst1 as aircraft-1 (Port 8081)
    participant DB1 as Database 1 (Local Shard)
    participant Inst2 as aircraft-2 (Port 8091)
    participant DB2 as Database 2 (Remote Shard)

    Caller->>Inst1: GET /internal/aircraft/CS-TPX<br/>Authorization: Bearer SERVICE_JWT<br/>X-Request-Id: req-002
    Inst1->>DB1: findByRegistrationNumber("CS-TPX")
    DB1-->>Inst1: Optional.empty() (Local Miss)

    Note over Inst1: Local miss detected.<br/>Inspect X-Forwarded-From (absent).<br/>Initiate unicast peer lookup via HttpPeerClient.

    Inst1->>Inst2: GET /internal/aircraft/CS-TPX<br/>Authorization: Bearer SERVICE_JWT<br/>X-Forwarded-From: instance1<br/>X-Request-Id: req-002
    Inst2->>DB2: findByRegistrationNumber("CS-TPX")
    DB2-->>Inst2: Aircraft entity (CS-TPX, AVAILABLE, A320neo)
    Inst2-->>Inst1: 200 OK (AircraftInfo JSON)<br/>X-Data-Source: local<br/>X-Instance: instance2

    Note over Inst1: Peer response received.<br/>Sets header X-Data-Source: peer
    Inst1-->>Caller: 200 OK (AircraftInfo JSON)<br/>X-Data-Source: peer<br/>X-Instance: instance1<br/>X-Request-Id: req-002
```

---

#### Scenario 2.3: Distributed Loop Prevention (Cutting Infinite Cycles)
Simulating a request for a non-existent aircraft `CS-UNKNOWN` where an incoming query already carries `X-Forwarded-From`:

```mermaid
%% Sequence Diagram: Distributed Loop Prevention
sequenceDiagram
    autonumber
    participant Inst2 as aircraft-2 (Peer Replica)
    participant Inst1 as aircraft-1 (Port 8081)
    participant DB1 as Database 1 (Local Shard)

    Note over Inst2,Inst1: Inst2 experienced a local miss and forwards query to Inst1
    Inst2->>Inst1: GET /internal/aircraft/CS-UNKNOWN<br/>Authorization: Bearer SERVICE_JWT<br/>X-Forwarded-From: instance2<br/>X-Request-Id: req-003
    
    Inst1->>DB1: findByRegistrationNumber("CS-UNKNOWN")
    DB1-->>Inst1: Optional.empty() (Local Miss)

    Note over Inst1: Loop Prevention Check:<br/>X-Forwarded-From is present ("instance2").<br/>CRITICAL: Do NOT forward to any peer! Cut cycle immediately.

    Inst1-->>Inst2: 404 Not Found<br/>X-Instance: instance1<br/>X-Request-Id: req-003
    Note over Inst2: Inst2 receives 404 from all peers.<br/>Returns definitive 404 Not Found to original caller.
```

---

#### Scenario 2.4: Peer Node Failure & Graceful Degradation (Timeout Protection)
When `aircraft-2` has crashed or is partitioned by network failure:

```mermaid
%% Sequence Diagram: Peer Crash & Timeout Protection
sequenceDiagram
    autonumber
    participant Caller as Calling Client
    participant Inst1 as aircraft-1 (Active Replica)
    participant DB1 as Database 1 (Local Shard)
    participant Inst2 as aircraft-2 (Dead / Partitioned Node)

    Caller->>Inst1: GET /internal/aircraft/CS-TPX<br/>Authorization: Bearer SERVICE_JWT<br/>X-Request-Id: req-004
    Inst1->>DB1: findByRegistrationNumber("CS-TPX")
    DB1-->>Inst1: Optional.empty() (Local Miss)

    Inst1-xInst2: GET /internal/aircraft/CS-TPX (Connection Refused / Read Timeout 1500ms)
    Note over Inst1: HttpPeerClient catches RestClientException.<br/>Logs warning: "Failed to retrieve aircraft from peer".<br/>Returns Optional.empty() without thread pool exhaustion.

    Inst1-->>Caller: 404 Not Found<br/>X-Instance: instance1<br/>X-Request-Id: req-004
```

---

#### Scenario 2.5: Cross-Service Airworthiness Verification in Booking Saga with Compensating Actions
How `aircraft-maintenance-service` participates in the flight scheduling Saga orchestrated by `flight-operations-service`:

```mermaid
%% Sequence Diagram: Airworthiness in Booking Saga
sequenceDiagram
    autonumber
    participant Op as Flight Dispatcher
    participant FO as flight-operations-service
    participant AM as aircraft-maintenance-service
    participant AR as airports-routes-service

    Op->>FO: POST /api/flights (Schedule Flight #TP102)<br/>{routeId: 1, aircraftRegistration: "CS-TPM"}
    
    Note over FO: Saga Step 1: Provisionally register flight (State: PENDING)

    Note over FO,AR: Saga Step 2: Validate Route Distance & Certifications
    FO->>AR: GET /internal/routes/1 (SERVICE JWT)
    AR-->>FO: 200 OK [distance: 500km, certifiedModels: ["A320neo"]]

    Note over FO,AM: Saga Step 3: Validate Aircraft Airworthiness
    FO->>AM: GET /internal/aircraft/CS-TPM (SERVICE JWT)
    
    alt Aircraft Under Maintenance or Inactive
        AM-->>FO: 200 OK {"registrationNumber": "CS-TPM", "status": "UNDER_MAINTENANCE"}
        Note over FO: Airworthiness Check FAILS!<br/>Aircraft is grounded for C-Check.<br/>TRIGGER COMPENSATING TRANSACTION:
        Note over FO: Compensator C1: Mark Flight #TP102 as CANCELLED.<br/>Roll back provisional resource reservation.
        FO-->>Op: 422 Unprocessable Entity<br/>{"error": "Aircraft CS-TPM is currently UNDER_MAINTENANCE"}
    else Aircraft Airworthy (AVAILABLE)
        AM-->>FO: 200 OK {"registrationNumber": "CS-TPA", "status": "AVAILABLE", "maxRange": 6300.0}
        Note over FO: All Distributed Invariants Satisfied.<br/>Commit Flight: State -> CONFIRMED.
        FO-->>Op: 201 Created (Flight #TP102 Scheduled)
    end
```

---

### 5.3. View 3: Deployment View (Physical & Virtual Container Topology)

Illustrates the deployment architecture in Docker, container networking on Docker bridge `172.20.0.0/16`, port mappings, and persistent storage volumes:

```mermaid
%% C4 Deployment View: Multi-Instance Docker Deployment
flowchart TB
    classDef ext fill:#334155,stroke:#1e293b,color:#fff;
    classDef app fill:#0284c7,stroke:#0369a1,color:#fff;
    classDef db fill:#16a34a,stroke:#15803d,color:#fff;
    classDef vol fill:#ea580c,stroke:#c2410c,color:#fff,stroke-dasharray: 5 5;

    extClient["External Client / Postman / Peer Microservices"]:::ext

    subgraph Host["Host Machine Network"]
        subgraph DockerBridge["Docker Network: default (Bridge 172.20.0.0/16)"]
            subgraph AppTier["Application Tier (Stateless Clones)"]
                am1["Container: aircraft-1<br/>IP: 172.20.0.10<br/>Host Port: 8081:8081<br/>Profile: instance1,postgres<br/>Healthcheck: GET /actuator/health"]:::app
                am2["Container: aircraft-2<br/>IP: 172.20.0.11<br/>Host Port: 8091:8081<br/>Profile: instance2,postgres<br/>Healthcheck: GET /actuator/health"]:::app
                am3["Container: aircraft-3<br/>IP: 172.20.0.12<br/>Host Port: 8101:8081<br/>Profile: instance3,postgres<br/>Healthcheck: GET /actuator/health"]:::app
            end

            subgraph DatabaseTier["Database Tier (PostgreSQL 16 Alpine)"]
                db1[("Container: aircraft-db-1<br/>IP: 172.20.0.20<br/>Host Port: 5431:5432<br/>Healthcheck: pg_isready")]:::db
                db2[("Container: aircraft-db-2<br/>IP: 172.20.0.21<br/>Host Port: 5434:5432<br/>Healthcheck: pg_isready")]:::db
                db3[("Container: aircraft-db-3<br/>IP: 172.20.0.22<br/>Host Port: 5437:5432<br/>Healthcheck: pg_isready")]:::db
            end

            subgraph Volumes["Docker Named Volumes (Persistent Storage)"]
                vol1[("Volume: aircraft-db-1-data<br/>Mount: /var/lib/postgresql/data")]:::vol
                vol2[("Volume: aircraft-db-2-data<br/>Mount: /var/lib/postgresql/data")]:::vol
                vol3[("Volume: aircraft-db-3-data<br/>Mount: /var/lib/postgresql/data")]:::vol
            end
        end
    end

    extClient -->|"HTTP GET :8081"| am1
    extClient -->|"HTTP GET :8091"| am2
    extClient -->|"HTTP GET :8101"| am3

    am1 <-->|"P2P Forwarding<br/>SERVICE JWT / X-Forwarded-From"| am2
    am2 <-->|"P2P Forwarding"| am3
    am1 <-->|"P2P Forwarding"| am3

    am1 -->|"JDBC: postgresql://aircraft-db-1:5432/aircraft"| db1
    am2 -->|"JDBC: postgresql://aircraft-db-2:5432/aircraft"| db2
    am3 -->|"JDBC: postgresql://aircraft-db-3:5432/aircraft"| db3

    db1 --- vol1
    db2 --- vol2
    db3 --- vol3
```

---

### 5.4. View 4: Implementation View (Core Design Patterns & Code Artifacts)

#### 5.4.1. Distributed Tracing Filter (`RequestTracingFilter.java`)
Executes at `Ordered.HIGHEST_PRECEDENCE` before Spring Security, guaranteeing correlation ID propagation and MDC injection across the entire filter chain:

```java
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestTracingFilter extends OncePerRequestFilter {
    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String INSTANCE_HEADER = "X-Instance";
    public static final String MDC_REQUEST_ID = "requestId";
    public static final String MDC_INSTANCE = "instance";

    private final String instanceName;

    public RequestTracingFilter(@Value("${aircraft.instance-name:instance1}") String instanceName) {
        this.instanceName = instanceName;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = request.getHeader(REQUEST_ID_HEADER);
        if (!StringUtils.hasText(requestId) || requestId.length() > 64) {
            requestId = UUID.randomUUID().toString().substring(0, 8);
        }
        MDC.put(MDC_REQUEST_ID, requestId);
        MDC.put(MDC_INSTANCE, instanceName);
        response.setHeader(REQUEST_ID_HEADER, requestId);
        response.setHeader(INSTANCE_HEADER, instanceName);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_REQUEST_ID);
            MDC.remove(MDC_INSTANCE);
        }
    }
}
```

#### 5.4.2. Peer Client with Bounded Timeouts (`HttpPeerClient.java`)
Implements resilient HTTP client communications with connect/read timeouts:

```java
@Component
public class HttpPeerClient implements PeerClient {
    private final ClusterConfig clusterConfig;
    private final JwtUtils jwtUtils;
    private final RestClient restClient;

    public HttpPeerClient(ClusterConfig clusterConfig, JwtUtils jwtUtils,
                          @Value("${aircraft.peer-timeout-ms:1500}") long timeoutMs) {
        this.clusterConfig = clusterConfig;
        this.jwtUtils = jwtUtils;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(timeoutMs));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public Optional<AircraftInfo> fetchAircraftFromPeers(String registration, String requestId) {
        if (!clusterConfig.hasPeers()) return Optional.empty();
        String token = "Bearer " + jwtUtils.generateServiceToken(clusterConfig.getSelfName());

        for (String peerUrl : clusterConfig.getPeerUrls()) {
            try {
                AircraftInfo info = restClient.get()
                        .uri(peerUrl + "/internal/aircraft/{registration}", registration)
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .header("X-Forwarded-From", clusterConfig.getSelfName())
                        .header("X-Request-Id", requestId != null ? requestId : "")
                        .retrieve()
                        .body(AircraftInfo.class);
                if (info != null) return Optional.of(info);
            } catch (HttpClientErrorException.NotFound e) {
                // Expected if peer does not hold this partition
            } catch (Exception e) {
                log.warn("Peer {} unreachable for aircraft {}: {}", peerUrl, registration, e.getMessage());
            }
        }
        return Optional.empty();
    }
}
```

---

## 6. Performance & Latency Model

In a distributed cluster, network hops represent the primary latency contributor:

$$\text{Latency}_{\text{Total}} = \text{Latency}_{\text{Network}} + \text{Latency}_{\text{Serialization}} + \text{Latency}_{\text{Database}}$$

### Theoretical vs Measured Latency
* **Local Hit (`X-Data-Source: local`):**
  * Network hops: 0
  * Database lookup: Local in-memory H2 / indexed PostgreSQL query (~1-2 ms).
  * Measured response time: **~2.5 ms**.
* **Forwarded Hit (`X-Data-Source: peer`):**
  * Network hops: 1 inter-instance HTTP call + serialization.
  * Measured response time on container bridge: **~5-8 ms**.
  * Expected response time in cross-region WAN: **~50-150 ms** (confirming Deutsch's Fallacy #2: *Latency is not zero*).

### Theoretical Benchmark vs. Empirical Measurements (LETI-SIDIS-PL3, Slide 21)

In the practical session notes (*LETI-SIDIS-PL3: Performance Considerations*, Slide 21), Prof. Orlando Sousa establishes reference thresholds for distributed systems evaluation:

| Metric / Scenario | PL3 Reference Baseline (Slide 21) | Measured Container Cluster | Analysis & Theoretical Validation |
| :--- | :--- | :--- | :--- |
| **Local Response Time** | `~50 ms` | **`2.5 ms`** | Direct database memory/indexed access without network transmission overhead. In local loopback/bridge, network overhead is sub-millisecond. |
| **Forwarded Response Time** | `~200 ms` | **`5.8 ms`** | Incurs 1 inter-instance network hop, TCP socket negotiation, JSON serialization, and peer database lookup. Confirms that forwarded queries take ~2x the time of local queries. In real cross-datacenter WAN, network RTT dominates (~50–200 ms). |
| **Cluster Target Availability** | `99.9%` | **`100%` during normal ops** | With active multi-instance cloning (`aircraft-1`, `aircraft-2`) and health-aware circuit breaking, single node failure leaves the cluster available. |

---

## 7. Security Architecture & RBAC Matrix (WP4)

The system acts as an **OAuth2 Resource Server** (Keycloak realm `aisafe` when `sidis.oauth2.enabled=true`, with local HS256 compatibility mode when disabled), validating every JWT locally across **signature** (RS256 via cached JWKS), **issuer** (`JwtIssuerValidator`), **audience** (`JwtAudienceValidator`, expected `aisafe-services`), and **expiration** (`JwtTimestampValidator`).

### Role-Based Access Control (RBAC) Matrix

| Endpoint Pattern | HTTP Method(s) | Allowed Roles (A3 + Legacy) | Denied Behavior |
| :--- | :--- | :--- | :--- |
| `/actuator/health/**`, `/actuator/info`, `/actuator/prometheus` | `GET` | Anonymous (`permitAll`) for Kubernetes probes & Prometheus | `503` when DB/RabbitMQ readiness fails |
| `/v3/api-docs/**`, `/swagger-ui/**` | `GET` | Anonymous (`permitAll`) | N/A |
| `/internal/**` | `GET` | `ROLE_SERVICE` (plus valid mTLS client cert when `sidis.mtls.enforce-internal=true`) | `401` / `403` |
| `/api/aircrafts/**` | `GET` | `ADMIN`, `AUDITOR`, `FLIGHT_PLANNER`, `MAINTENANCE_ENGINEER`, `AIRCRAFT_MECHANIC`, `MAINTENANCE_SUPERVISOR`, `ATCC` | `401` / `403` |
| `/api/aircrafts/**` | `POST` | `ADMIN`, `AIRCRAFT_MECHANIC` (`AUDITOR` & `FLIGHT_PLANNER` blocked at HTTP filter layer) | `401` / `403` |
| `/api/aircrafts/**` | `PATCH` | `ADMIN`, `MAINTENANCE_ENGINEER`, `MAINTENANCE_TECHNICIAN` | `401` / `403` |
| `/api/maintenance-templates/**` | `GET` | `ADMIN`, `AUDITOR`, `MAINTENANCE_ENGINEER`, `MAINTENANCE_TECHNICIAN`, `MAINTENANCE_SUPERVISOR`, `FLIGHT_PLANNER`, `ATCC` | `401` / `403` |
| `/api/maintenance-templates/**` | `POST`, `PATCH` | `ADMIN`, `MAINTENANCE_ENGINEER`, `MAINTENANCE_TECHNICIAN` | `401` / `403` |
| `/api/maintenance-records/alerts/**`, `/reports/**`, `/ongoing` | `GET` | `ADMIN`, `AUDITOR`, `FLIGHT_PLANNER`, `MAINTENANCE_ENGINEER`, `MAINTENANCE_SUPERVISOR`, `ATCC` (`avg-turnaround` excludes technician; due alerts exclude mechanic/technician) | `401` / `403` |
| `/api/maintenance-records/**` | `POST`, `PATCH` | `ADMIN`, `MAINTENANCE_ENGINEER`, `MAINTENANCE_TECHNICIAN` | `401` / `403` |
| `/api/v3/aircraft/**` | `GET` | `ADMIN`, `AUDITOR`, `FLIGHT_PLANNER`, `MAINTENANCE_ENGINEER`, `MAINTENANCE_SUPERVISOR`, `AIRCRAFT_MECHANIC`, `ATCC` | `401` / `403` |
| `/api/v3/aircraft/{id}/events` | `GET` | `ADMIN`, `AUDITOR`, `MAINTENANCE_ENGINEER`, `MAINTENANCE_SUPERVISOR`, `AIRCRAFT_MECHANIC` | `401` / `403` |
| `/api/v3/aircraft/projections/rebuild` | `POST` | `ADMIN`, `MAINTENANCE_SUPERVISOR` | `401` / `403` |

*Note on `AUDITOR` isolation:* Enforced at both the Spring Security HTTP filter chain (blocking all mutating `POST`/`PATCH` verbs before `@Valid` DTO validation) and controller `@PreAuthorize` guards, guaranteeing strictly read-only inspection across fleet data, reports, and immutable event streams.

### Service-to-Service Authentication: Client Credentials vs User Token Propagation

| Interaction | Selected Mechanism | Rationale |
| :--- | :--- | :--- |
| P2P query forwarding (`aircraft-1` $\rightarrow$ `aircraft-2` `/internal/aircraft/{reg}`) | **OAuth2 Client Credentials** (`ServiceTokenProvider`) | Outbound forwarding executes with client identity (`aircraft-maintenance-service`, role `ROLE_SERVICE`), keeping end-user privileges isolated from `/internal/**` while caching short-lived access tokens cleanly. |
| Outbox / AMQP background publishing | **OAuth2 Client Credentials** (or broker TLS identity) | Asynchronous workers execute outside any HTTP user session; end-user tokens may expire mid-retry or lack service permissions. |
| Direct external client calls (`/api/**`, `/api/v3/**`) | **End-user OAuth2 JWT** (Keycloak) | Preserves individual user roles (`ADMIN`, `FLIGHT_PLANNER`, `MAINTENANCE_ENGINEER`, `AUDITOR`) and records `causedBy` in every persisted Event Store entry (`EventPrincipalResolver`). |

### Audit Trail & Event-Sourced Accountability
Every HTTP request is traced through `RequestTracingFilter` (MDC `traceId`, `spanId`, `requestId`, `sagaId`, `instance`) and `AuditLogFilter` (`AUDIT` logger, formatted as structured JSON when profile `observability` or `k8s` is active). In addition, every domain mutation writes an immutable `StoredAircraftEvent` stamped with `causedBy` extracted from the authenticated JWT principal.

### Encryption in Transit: Private CA, Internal mTLS 1.3 & AMQPS TLS 1.3
1. **Private Certificate Authority (WP4):** `scripts/generate-dev-certs.sh` provisions an isolated X.509 Root CA (`AISafe Private CA`, 2048-bit RSA, **`SHA256withRSA`** signatures) and issues service leaf keystores (`PKCS12`, SANs for `localhost`, `127.0.0.1`, `aircraft`, `aircraft-1..3`, `aircraft-maintenance-service.aisafe.svc.cluster.local`, `flightops`, `airports`, `rabbitmq`, `keycloak`).
2. **Mutual TLS (mTLS 1.3) on `/internal/**`:** When the `tls` profile is active (`application-tls.properties`), Spring SSL Bundles enforce `TLSv1.3` with `client-auth: want` (allowing external `/api/**` clients and Kubernetes HTTPS probes), while `MtlsEnforcementFilter` explicitly requires a verified X.509 client certificate chain on every `/internal/**` request (returning `403` if missing).
3. **AMQPS TLS 1.3 (RabbitMQ):** `application-tls.properties` switches broker connectivity to port `5671` with SSL enabled (`spring.rabbitmq.ssl.*`) backed by the trusted Private CA store.
4. **Zero Secrets in Git:** `.gitignore` and `.dockerignore` strictly exclude `certs/`, `.env`, and runtime keystores; Keycloak realm exports (`keycloak/aisafe-realm.json`) and Kubernetes configs use `${...}` environment placeholders injected via Kubernetes Secrets at deploy time.

---

## 8. Verification & Empirical Validation

The architecture has been empirically validated across multiple automated and interactive suites:

1. **JUnit 5, Mockito, MockMvc & Pact Provider Automated Suite (205/205 Pass with 0 Failures):**
   * **Event Sourcing, Upcasting & Temporal Queries (`AircraftEventStoreTest`, `AircraftEventUpcasterTest`, `AircraftV3ControllerTest`):** Append-only stream optimistic concurrency, $N=6$ snapshots, dedicated in-memory `AircraftEventUpcaster` tests (`schemaVersion` v1 $\rightarrow$ v2 without mutating stored payloads), `GET /api/v3/aircraft/{id}/state?at=...`, immutable audit events (`causedBy`), read-model status (`GET /api/v3/aircraft/read-model/status`), and full CQRS `projections/rebuild`.
   * **Polyglot MongoDB CQRS Read Model (`CqrsReadModelQueryTest`):** Verifies version-guarded upserts in `MongoAircraftReadModel` (`aircraft_views`, `maintenance_views`, materialized `aircraft_maintenance_stats` and `model_maintenance_stats`), `X-Read-Side` / `X-Read-Model` provenance headers, and fast failover to PostgreSQL when MongoDB becomes `STALE` or unavailable.
   * **SFO Step T3, AMQP Idempotency & Pact D0 (`AircraftReservationServiceTest`, `SfoSagaT3ListenerTest`, `SfoSagaT3PactProviderTest`):** Enforces $38\text{ min}$ turnaround buffers, semantic `PENDING` locks, pessimistic/optimistic concurrency under race simulations, idempotent duplicate `eventId` handling (`RESERVED` and `REJECTED`), `ReleaseAircraft` compensation, DLQ poison rejection (`saga.sfo.t3.dlq`), Prometheus T3 metrics, and Pact D0 message contract verification (`RESERVED`, `REJECTED`, `RELEASED`).
   * **OAuth2 / Keycloak & A3 RBAC (`OAuth2KeycloakSecurityTest`, `SecurityIntegrationTest`, `TlsConfigurationIntegrationTest`):** Local RS256 JWKS verification (valid, bad `aud`, bad `iss`, expired, forged signature), Client Credentials token caching, full A3 RBAC matrix (`ADMIN`, `FLIGHT_PLANNER`, `MAINTENANCE_ENGINEER`, `AUDITOR`, `SERVICE`), Private CA PKI generation, and TLS 1.3 mTLS handshake verification.
   * **Observability & Container Readiness (`ObservabilityReadinessTest`, `RequestTracingFilterTest`):** `/actuator/health/liveness`, `/actuator/health/readiness`, `/actuator/prometheus` histogram scraping, `/v3/api-docs` OpenAPI 3.0.0, `X-Saga-Id` propagation, and structured JSON logging (`observability` profile).
   * **CQRS, Outbox & Multi-Instance Replication (`CqrsIntegrationTest`, `OutboxIntegrationTest`, `RabbitMQMessagingTest`, `TwoInstancesIntegrationTest`, `ThreeInstancesIntegrationTest`):** Transactional Outbox confirms, AMQP DLQ handling, multi-node forwarding, loop prevention (`X-Forwarded-From`), and node crash resilience.
2. **Newman / Postman Collection (`postman/aircraft-maintenance.postman_collection.json`):**
   * Validates HTTP and HTTPS/TLS 1.3 flows including A3 `/api/v3/aircraft/**` temporal queries, `R2` fields (`minRunwayLengthMeters`, `certificationCategory`), RBAC enforcement, and Actuator Prometheus/health endpoints.
3. **CI Pipeline (`.github/workflows/ci.yml`):**
   * Least-privilege `contents: read`, validates all Kubernetes (`k8s/*.yaml`) and Backstage (`catalog-info.yaml`) manifests, generates ephemeral test PKI certs at build time, executes `./mvnw -B verify` (all 205 unit, integration, OpenAPI contract, and Pact D0 tests + JAR packaging in one pass), runs the **Newman / Postman** contract suite against a live 2-instance cluster with ephemeral JWTs, verifies non-root container execution (`USER 1001:1001`), runs a **Trivy** container vulnerability scan failing on fixable `CRITICAL` CVEs (`exit-code: '1'`), and publishes versioned OCI images (`:<sha>` and `:latest`) to **GHCR** on pushes to `main`.
