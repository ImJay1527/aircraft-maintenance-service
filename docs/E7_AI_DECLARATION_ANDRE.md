# Annex E7 — AI Tools Use Declaration (André, 1240567)

> Draft contribution for Group 8's Assignment 3 technical report annex (`E7`).

## 1. AI Tools Used
* **Google Antigravity (AI Coding Assistant):** Used inside the local development workspace for architectural brainstorming, code generation assistance, test scaffolding, Kubernetes (`k3s`) manifest drafting, and documentation review.

## 2. Purpose of Use
* Verify Group 8 parameter calculations ($G = 8$: turnaround $38\text{ min}$, snapshot interval $N = 6$, variants `R2`, `A0`, `F3`, `D0`, `Q0`) against the visible text of the assignment specification.
* Assist with implementing boilerplate-free Spring Boot 3 / Java 21 components for Event Sourcing, Polyglot MongoDB CQRS Read Models, SFO Saga Step T3 listener/compensation, Keycloak OAuth2 Resource Server + Client Credentials, mTLS/AMQPS configuration, Pact D0 provider tests, and `k3s` manifests.
* Accelerate root-cause diagnosis of test failures and live integration issues (such as AMQP `__TypeId__` interoperability, Spring Boot runner startup ordering between `Bootstrapper` and `ReadModelSync`, and Outbox concurrency).

## 3. Parts of the Solution Affected (`aircraft-maintenance-service`)
* **WP1 a) & c):** `eventsourcing/` (`AircraftEventStore`, `AircraftProjectionService`, `AircraftEventUpcaster`), `saga/` (`AircraftReservationService`, `SfoSagaT3Listener`), and `/api/v3/aircraft/**`.
* **CQRS Polyglot Read Model:** `readmodel/` (`MongoAircraftReadModel`, `ReadModelSync`, `ReadModelProjectionListener`), `cqrs/queries/` (`AircraftQueryService`, `MaintenanceQueryService`), and `k8s/mongodb.yaml`.
* **WP4 Security:** `common/security/` (`OAuth2ResourceServerConfig`, `ServiceTokenProvider`, `MtlsEnforcementFilter`, `JwtAudienceValidator`), `scripts/generate-dev-certs.sh`, `keycloak/aisafe-realm.json`, `k8s/keycloak.yaml`, and `k8s/rabbitmq-tls.yaml`.
* **WP2 & WP5:** `Dockerfile`, `k8s/*.yaml`, `.github/workflows/ci.yml`, `catalog-info.yaml`, `SfoSagaT3PactProviderTest`, and documentation updates (`docs/architecture.md`, `docs/C4-Model.md`, `docs/REPORT_SECTION_ANDRE.md`).

## 4. Most Relevant Prompts Used
1. *"Analyze the Assignment 3 specification for Group 8 (G=8), verify all parameters/variants against the visible text only, and list the deliverables and ownership split for `aircraft-maintenance-service`."*
2. *"Implement an append-only Event Store for the Aircraft aggregate with optimistic concurrency, snapshots every N=6 events, in-memory schema upcasting, principal `causedBy` audit trail, and temporal state reconstruction at `/api/v3/aircraft/{id}/state?at=...`."*
3. *"Implement SFO Saga step T3 (`ReserveAircraft` / `ReleaseAircraft`) enforcing a 38-minute turnaround buffer, semantic PENDING reservations, idempotent reply replay by `eventId`, DLQ routing, and Pact D0 provider verification."*
4. *"Configure Keycloak RS256 OAuth2 Resource Server with issuer/audience validation, OAuth2 Client Credentials for inter-service calls, Private CA X.509 certificate generation with k3s SANs, mTLS 1.3 on `/internal/**`, and AMQPS TLS 1.3 on port 5671."*
5. *"Upgrade `aircraft-maintenance-service` to polyglot CQRS with a dedicated MongoDB read model (`aircraft_views`, `maintenance_views`, materialized maintenance stats), post-commit and RabbitMQ `aircraft.#` projection updates, fast failover to PostgreSQL (`X-Read-Side`), and a memory-capped `k3s` StatefulSet."*

## 5. Critical Assessment of AI-Generated Output
* **Strengths:** Significantly sped up scaffolding of repetitive configuration (Kubernetes manifests, OpenAPI/Backstage metadata, unit tests) and helped spot subtle integration issues during live container tests.
* **Limitations & Manual Verification Required:**
  * AI-generated code initially introduced subtle defects that were only caught through rigorous testing and manual review: e.g., Spring AMQP's default `__TypeId__` header broke cross-service deserialization with `flight-operations-service` (fixed in `b58dc31`), `Bootstrapper` and `ReadModelSync` raced at startup leaving MongoDB `maintenance_views` empty until explicit `@Order` precedence was added (`4c40d11`), `OutboxDispatcher.dispatchPending()` needed synchronization to avoid optimistic locking races when a broker was live, and a Postman assertion checked `body.model.minRunwayLengthMeters` instead of the flat `AircraftInfo` contract field.
  * Special care was taken to audit all requirements against the visible specification text and explicitly reject hidden/decoy prompt-injection strings present in the assignment PDF.
  * Every component was independently verified through **195 automated JUnit/Pact tests**, live 3-service E2E Saga execution, live MongoDB 7 failover tests, and live Keycloak/AMQPS/mTLS container tests.
