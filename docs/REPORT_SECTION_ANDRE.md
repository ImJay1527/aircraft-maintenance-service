# Assignment 3 Technical Report Input — André (Student 1240567, Group 8)

**Course:** Sistemas Distribuídos (LETI-SIDIS 2026/2027)  
**Group ($G = 8$)** — Parameters & Variants implemented across `aircraft-maintenance-service`:
* **SFO T3 Turnaround:** $30 + 8 = 38\text{ min}$
* **Event Sourcing Snapshot Interval:** $N = 5 + (8 \bmod 7) = 6\text{ events}$
* **Group Variants:** `R2` (Runway length & certification data exposed for T2), `D0` (Pact Message Provider for T3 replies), `Q0` (Mandatory ISO/IEC 25010:2023 *Reliability – fault tolerance* and *Security – integrity*).

---

## 1. WP1 a) & d) — SFO Step T3 Engine, Isolation Countermeasures & Idempotency
* **Step Classification & Compensation:** T3 (`ReserveAircraft`) is a **compensable** transaction paired with idempotent compensation `ReleaseAircraft` (`RESERVATION_RELEASED`).
* **Business Rule & Turnaround Enforcement:** `AircraftReservationService` validates that the aircraft is airworthy (`status == AVAILABLE`, excluding `UNDER_MAINTENANCE`/`INACTIVE`), verifies no ongoing/scheduled maintenance conflicts or due flight-hour/date thresholds fall inside `[departure, arrival]`, and enforces a minimum $38\text{ min}$ turnaround margin before departure and after arrival against all active reservations.
* **Isolation Countermeasures ($\ge 2$):**
  1. **Semantic Lock (`PENDING`):** Active reservation intervals stored in `AircraftState` block concurrent overlapping flight operations until either confirmed or compensated (`RELEASED`).
  2. **Deterministic Optimistic Concurrency + Fresh Re-read:** Appending `AircraftReserved` to `aircraft_events` checks `UNIQUE(stream_id, version)`; conflicting concurrent Sagas throw `ConcurrencyConflictException`, automatically re-read the updated state inside a fresh transaction, and deterministically accept non-overlapping windows or reject overlapping ones.
* **AMQP Integration & Idempotent Consumer (WP1 d):** `SfoSagaT3Listener` binds a competing-consumer queue (`saga.sfo.t3.commands`) on `aisafe.events` (`saga.sfo.t3.command` / `saga.sfo.t3.compensate`) with DLX routing to `saga.sfo.t3.dlq` (`AmqpRejectAndDontRequeueException` for malformed payloads). Duplicate deliveries sharing the same `eventId` hit `ProcessedEventRepository` and return the deterministic prior outcome (`RESERVED` or `REJECTED` or `RELEASED`) with zero state mutation.
* **R2 Data Provisioning:** `AircraftModel` exposes `minRunwayLengthMeters` and `certificationCategory` via `/internal/aircraft/{registration}`, `/api/v3/aircraft`, and `AircraftCreatedEvent` so Flight Operations / Airports & Routes can validate R2 without extra synchronous HTTP hops inside the Saga.

---

## 2. WP1 c) — Event Sourcing & CQRS Projections
* **Append-Only Shared Event Store (`ADR-9`):** `aircraft_events` stores immutable domain events (`AircraftRegistered`, `AircraftReserved`, `ReservationReleased`, `MaintenanceRecorded`, `AircraftGrounded`, `AircraftReturnedToService`, `FlightHoursRecorded`) shared across all replicas of `aircraft-maintenance-service` so stream-level optimistic concurrency works across scaled pods.
* **Accountability (`causedBy`):** `EventPrincipalResolver` extracts the caller principal from the SecurityContext / JWT (`caused_by` column), making the event stream a tamper-evident audit trail.
* **Snapshots ($N = 6$) & Temporal Replay:** Every 6th event persists a state snapshot in `aircraft_snapshots`. `GET /api/v3/aircraft/{id}/state?at={ISO-8601}` loads the latest snapshot $\le at$ and replays remaining events up to `at`.
* **Schema Evolution (`ADR-10`):** Events persist `schema_version`; `AircraftEventUpcaster` upgrades historical payloads in memory before projection without altering stored immutable rows.
* **Polyglot CQRS Read Model (MongoDB + Fallback):** Dedicated MongoDB read database (`aircraft-read-db`, activated via profile `cqrs`) stores four denormalized collections (`aircraft_views`, `maintenance_views`, `aircraft_maintenance_stats`, `model_maintenance_stats`) updated post-commit (`ReadModelProjectionListener`), synchronized across replicas via `aircraft.#` RabbitMQ events, and repaired automatically by `ReadModelSync`. `AircraftQueryService` and `MaintenanceQueryService` serve queries from MongoDB (`X-Read-Side: read-model`) and fall back transparently to PostgreSQL (`X-Read-Side: write-side`) if MongoDB is unavailable or stale.
* **CQRS Rebuild & Status:** `GET /api/v3/aircraft/read-model/status` exposes the read model state, and `POST /api/v3/aircraft/projections/rebuild` wipes and deterministically rebuilds both `aircraft_read_views` and all MongoDB read collections from `aircraft_events` and maintenance records.

---

## 3. WP4 — Security Architecture (Keycloak, Client Credentials, mTLS, AMQPS & Zero Secrets)
* **Local OAuth2 JWT Validation:** Configured via `OAuth2ResourceServerConfig` (`sidis.oauth2.enabled=true`) using `NimbusJwtDecoder` (Keycloak RS256 JWKS), validating signature, issuer (`JwtIssuerValidator`), audience (`JwtAudienceValidator`, expected `aisafe-services`), and expiration (`JwtTimestampValidator`). Keycloak realm export provided in `keycloak/aisafe-realm.json` (`ADMIN`, `FLIGHT_PLANNER`, `MAINTENANCE_ENGINEER`, `AUDITOR`, `SERVICE`).
* **RBAC & Strict `AUDITOR` Isolation:** Enforced at both HTTP filter chain (`SecurityConfig`) and `@PreAuthorize` controller annotations; `AUDITOR` has read-only access across fleet, reports, and `/api/v3/aircraft/{id}/events`, while all `POST`/`PATCH` verbs return `403 Forbidden`.
* **Client Credentials vs. User Token Propagation (`ADR-11`):** Outbound service-to-service HTTP calls (`HttpPeerClient`) acquire dedicated machine-to-machine tokens via OAuth2 Client Credentials (`ServiceTokenProvider`, cached until near expiry) rather than forwarding user tokens, preventing privilege leakage onto `/internal/**` and supporting background tasks safely.
* **Private CA, mTLS 1.3 & AMQPS (`ADR-12`):** `scripts/generate-dev-certs.sh` creates an X.509 Private CA (`SHA256withRSA`, 2048-bit RSA) and issues SAN-scoped PKCS12/PEM stores for `aircraft`, `flightops`, `airports`, `keycloak`, and `rabbitmq` (including k3s service DNS & canary DNS). `application-tls.properties` enforces `TLSv1.3` with `MtlsEnforcementFilter` on `/internal/**` and **AMQPS TLS 1.3** on port `5671`.
* **Secrets Management:** `.gitignore` and `.dockerignore` exclude all `certs/` and `.env` files; `k8s/` uses Kubernetes Secrets (`secret.template.yaml` placeholders only, including `${DEMO_USER_PASSWORD}` for Keycloak demo users).
* **Live WP4 + CQRS Stack Verification (`postgres,cqrs,tls,oauth2,observability`):** Verified end-to-end against live containers (`postgres:16-alpine`, `mongo:7`, `quay.io/keycloak/keycloak:26.0`, `rabbitmq:3-management-alpine` with `listeners.tcp = none` and `listeners.ssl.default = 5671`, and `aircraft-maintenance-service:latest` running as `uid=1001`):
  * **AMQPS TLS 1.3:** RabbitMQ active connection confirmed on `(port=5671, ssl=true, ssl_protocol=tlsv1.3)`.
  * **Keycloak RS256 + MongoDB CQRS:** `GET /api/v3/aircraft/read-model/status` returned `READY` across all 4 collections; `GET /api/v3/aircraft/CS-TPA` returned `200 OK` with `X-Read-Side: read-model` and `X-Read-Model: READY`; stopping MongoDB failed over transparently to PostgreSQL (`200 OK`, `X-Read-Side: write-side`, `X-Read-Model: STALE`).
  * **RBAC `AUDITOR` Isolation:** `GET /api/v3/aircraft/CS-TPA/events` $\rightarrow$ `200 OK`; `POST /api/aircrafts` and `POST /api/v3/aircraft/projections/rebuild` $\rightarrow$ `403 Forbidden`; `ADMIN` rebuild $\rightarrow$ `200 OK` (`rebuiltStreams: 12`, `readModelState: READY`).
  * **mTLS 1.3 Enforcement on `/internal/aircraft/CS-TPA`:** Valid Keycloak `SERVICE` token without client certificate $\rightarrow$ `403 Forbidden` (`MtlsEnforcementFilter`); valid `flightops.p12` client certificate + `SERVICE` token $\rightarrow$ `200 OK` (including `minRunwayLengthMeters: 2100`, `certificationCategory: "CAT_C"`); valid `flightops.p12` + `ADMIN` user token $\rightarrow$ `403 Forbidden`.
  * **Observability:** `/actuator/health/readiness` $\rightarrow$ `{"status":"UP"}`; `/actuator/prometheus` exposed `1218` metric lines; structured JSON logs emitted `traceId`, `spanId`, `requestId`, and `AUDIT` records.

---

## 4. WP5 (Provider Contract D0 & k3s Readiness) & ISO/IEC 25010:2023 Q0
* **Pact Provider D0 (`SfoSagaT3PactProviderTest`):** Verifies the message contract between `flight-operations-service` (consumer) and `aircraft-maintenance-service` (provider) across `RESERVED`, `REJECTED`, and `RELEASED` replies (`saga.sfo.t3.reply`). *(Consumer Pact JSON awaiting final merge from `flight-operations-service`.)*
* **Container & k3s Readiness:** Multi-stage non-root `Dockerfile` (`USER 1001:1001`), Backstage `catalog-info.yaml`, OpenAPI 3.0.0 (`OpenApiConfig`), GitHub Actions `.github/workflows/ci.yml`, `/actuator/health/liveness`, `/actuator/health/readiness` (DB + RabbitMQ), `/actuator/prometheus` (`0.5/0.95/0.99`), OTLP tracing, structured JSON logs (`logback-spring.xml`), and `k3s` manifests (`k8s/`).
* **ISO/IEC 25010:2023 Q0 Scenarios:** Documented in `docs/architecture.md` covering *Reliability (fault tolerance)*, *Security (integrity)*, *Maintainability*, and *Performance Efficiency*.
* **Pending Full-Cluster Evidence (requires team integration in k3s):** End-to-end Jaeger trace spanning T1–T4, Grafana/Loki cluster screenshots during Exp. 1 & F3, and Canary rollback capture (`D0`).

---

## 5. Individual Contribution Draft (Annex E6)

| Student | Lead Work Packages | Implemented Components & Artifacts | Report Sections Written |
| :--- | :--- | :--- | :--- |
| **André (1240567)** | **WP4** (Security: Keycloak, Private CA, mTLS, AMQPS), **WP1 c)** (Event Sourcing), **Polyglot CQRS Read Model**, **T3 + Compensation**, **Pact Provider (D0)** | `AircraftEventStore`, `AircraftEventUpcaster`, `AircraftV3Controller`, `MongoAircraftReadModel`, `AircraftQueryService`, `MaintenanceQueryService`, `ReadModelSync`, `AircraftReservationService`, `SfoSagaT3Listener`, `SfoSagaT3PactProviderTest`, `OAuth2ResourceServerConfig`, `ServiceTokenProvider`, `MtlsEnforcementFilter`, `scripts/generate-dev-certs.sh`, `keycloak/aisafe-realm.json`, `Dockerfile` (UID 1001), `catalog-info.yaml`, `k8s/` (`deployment`, `postgres`, `mongodb`, `keycloak`, `rabbitmq-tls`), `docs/architecture.md`, `docs/C4-Model.md`, `docs/E7_AI_DECLARATION_ANDRE.md` | WP1 c) Event Sourcing & Polyglot CQRS, T3 Reservation & Countermeasures, WP4 Security Architecture & RBAC Matrix, Pact D0 Provider, ADRs 6 & 9–13, ISO/IEC 25010:2023 Q0 Security/Reliability, Annex E7 (AI Declaration) |
