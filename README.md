# Aircraft & Maintenance Service (`aircraft-maintenance-service`)

**AISafe Flight Management System** – Distributed Microservice Architecture  
*Sistemas Distribuídos (LETI-SIDIS 2026/2027) – Assignments 1–3 (Group 8)*  
**Author**: André (1240567)  
**Professor**: Orlando Sousa  

---

## 1. Domain Scope & Bounded Context

Decomposed from the monolithic PSOFT legacy application using **Domain-Driven Design (DDD)** principles. This microservice has sole bounded context authority and lifecycle ownership over:
* **Aircraft Models & Specifications:** Model identification, seating capacity, fuel capacity, maximum operational range, and cruise speed.
* **Fleet Inventory & Airworthiness:** Physical aircraft instances, registration numbers, flight hours accumulation, and operational availability status (`AVAILABLE`, `IN_FLIGHT`, `UNDER_MAINTENANCE`, `INACTIVE`).
* **Maintenance Templates & Checklists:** Standardized inspection protocols (Routine A-Check, C-Check, Engine Overhaul, WiFi Retrofit) and dynamic checklists.
* **Maintenance Interventions & Analytics:** Work order execution (`create` $\rightarrow$ `start` $\rightarrow$ `complete`), turnaround times, and aggregated maintenance hour/cost analytics per aircraft.

---

## 2. Distributed Systems Architecture & Theoretical Foundations

The system architecture is grounded in foundational distributed systems theory:

1. **Active Component Cloning & High Availability (Shared Service DB in Assignment 3 — ADR-9):**
   * Eliminates Single Points of Failure at the application tier through active multi-instance replication (`replicas: 2` in `k3s`, or `aircraft-1..3` in local/Compose testing).
   * Adheres strictly to the **Database-per-Service** pattern across microservices (`flight-operations-service` and `airports-routes-service` never touch `aircraft-maintenance-service` databases). In Assignment 3 (`ADR-9` + `ADR-14`), all replicas of `aircraft-maintenance-service` share a dedicated **PostgreSQL Write/Event Store** (`aircraft-db`, enabling atomic `UNIQUE(stream_id, version)` optimistic concurrency across replicas) and a dedicated **MongoDB CQRS Read DB** (`aircraft-read-db`). Legacy per-replica isolated DB mode (`ADR-2`) remains supported for Assignment 1/2 P2P cluster demonstrations.
2. **CAP Theorem (AP) & PACELC (PA/EL):**
   * Prioritizes **Availability** and **Partition Tolerance** ($AP$) over immediate linearizable consistency, as air traffic queries must remain non-blocking even during network degradation.
   * Under non-partitioned operation, prioritizes **Latency** ($EL$) by serving local records with zero network hops.
3. **P2P Unicast Query Forwarding:**
   * When an instance encounters a local cache miss, it queries peer replicas using unicast HTTP GET with bounded connect/read timeouts (1500 ms).
4. **Distributed Loop Prevention ($hop \le 1$):**
   * Routing storms and ping-pong cycles are strictly prevented via the `X-Forwarded-From` header. Any query received with this header restricts lookups to local data only, returning `404 Not Found` if not present and never forwarding further.
5. **Distributed Tracing & Provenance:**
   * Correlation ID (`X-Request-Id`) propagated across all inter-service and peer requests.
   * Lineage headers `X-Instance` (answering node) and `X-Data-Source: local | peer` declare execution provenance.
   * Injected into SLF4J **Mapped Diagnostic Context (MDC)** for centralized log aggregation.
6. **Zero-Trust Security & RBAC (WP4):**
   * Supports **Keycloak / OAuth2 Resource Server** (RS256 local JWT validation with `issuer`, `audience=aisafe-services`, `exp`) via profile `oauth2`, and **OAuth2 Client Credentials** (`ServiceTokenProvider`) for service-to-service calls.
   * Inter-service boundary (`/internal/**`) strictly requires `ROLE_SERVICE` (plus valid mTLS 1.3 client cert when `tls` profile is active); RabbitMQ connections support **AMQPS TLS 1.3**.
   * Public APIs (`/api/**`, `/api/v3/**`) protected via RBAC (`ADMIN`, `FLIGHT_PLANNER`, `MAINTENANCE_ENGINEER`, `AUDITOR` read-only, plus backward-compatible A1/A2 roles).
   * Immutable Event Store records (`causedBy` principal) and `AuditLogFilter` (`AUDIT` logger) provide non-repudiation audit trails.
7. **Event Sourcing, Polyglot CQRS Read Model & SFO T3 Engine (WP1, Group 8):**
   * Append-only event stream (`aircraft_events`) with optimistic concurrency, snapshots every **$N = 6$ events**, in-memory event schema upcasting, and temporal state reconstruction (`/api/v3/aircraft/{id}/state?at=...`).
   * **Polyglot CQRS Read Model (`cqrs` profile):** Dedicated MongoDB read database (`aircraft-read-db`, `k8s/mongodb.yaml`) with 4 denormalized collections (`aircraft_views`, `maintenance_views`, `aircraft_maintenance_stats`, `model_maintenance_stats`), updated post-commit (`ReadModelProjectionListener`) and across replicas via RabbitMQ `aircraft.#` bindings, with fast failover to PostgreSQL (`X-Read-Side` / `X-Read-Model` headers) and `GET /api/v3/aircraft/read-model/status`.
   * `AircraftReservationService` enforces Group 8 **$38\text{ min}$** turnaround buffers, semantic `PENDING` locks, and R2 model specs (`minRunwayLengthMeters`, `certificationCategory`).
8. **Observability & Container Hardening (WP2 & WP5):**
   * Non-root multi-stage container (`USER 1001:1001`), Kubernetes liveness/readiness probes, `/actuator/prometheus` p50/p95/p99 histograms, OpenTelemetry OTLP tracing, and structured JSON logging (`observability` profile).

---

## 3. Port Allocation & Multi-Instance Cluster Scheme

| Component / Replica | Application Port | Database Engine & Port | Peer URLs | Active Profile |
| :--- | :--- | :--- | :--- | :--- |
| **Instance 1 (`aircraft-1`)** | `http://localhost:8081` | PostgreSQL: `5431` / H2 mem | `http://localhost:8091,8101` | `instance1` |
| **Instance 2 (`aircraft-2`)** | `http://localhost:8091` | PostgreSQL: `5434` / H2 mem | `http://localhost:8081,8101` | `instance2` |
| **Instance 3 (`aircraft-3`)** | `http://localhost:8101` | PostgreSQL: `5437` / H2 mem | `http://localhost:8081,8091` | `instance3` |

---

## 4. How to Run the Service

### Option A: Local Multi-Instance Cluster (Recommended for Rapid Testing)
Starts multiple instances locally in the background using lightweight in-memory H2:

```bash
# Start 2 instances (8081 and 8091):
./scripts/run-local.sh

# Start 3 instances (8081, 8091, 8101):
./scripts/run-local.sh -n 3

# With HTTPS / TLS 1.3 encryption in transit:
./scripts/run-local.sh --tls

# With PostgreSQL instead of H2:
./scripts/run-local.sh --postgres
```

### Option B: Docker Compose Multi-Container Cluster
Builds multi-stage Docker images (Temurin 21) and orchestrates 3 instances with independent PostgreSQL databases:

```bash
# Start 3 instances with dedicated PostgreSQL databases:
./scripts/run-docker.sh

# Or with lightweight in-memory H2 (no database containers needed):
./scripts/run-docker.sh --h2

# Stop cluster:
./scripts/run-docker.sh down
```

### Option C: Single Instance via Maven (Including Assignment 3 Profiles)
```bash
export JAVA_HOME=/path/to/jdk-21

# Default local profile:
./mvnw spring-boot:run

# Generate local Private CA & PKI certificates (never committed to Git):
SSL_PASSWORD=change-me-ssl-pass FORCE_LOCAL=1 ./scripts/generate-dev-certs.sh

# Run with PostgreSQL, MongoDB CQRS Read Model, TLS 1.3 mTLS + AMQPS, Keycloak OAuth2, and Observability:
./mvnw spring-boot:run -Dspring-boot.run.profiles=postgres,cqrs,tls,oauth2,observability
```
Keycloak realm import configuration is provided in `keycloak/aisafe-realm.json` (credentials injected via environment variables / Kubernetes Secrets).

### Option D: Kubernetes (`k3s`) Production-Like Deployment (Assignment 3 — WP4 & WP5)
Deploys **2 non-root replicas** (`USER 1001:1001`, `startupProbe`/`livenessProbe`/`readinessProbe`), shared PostgreSQL Write/Event Store (`aircraft-db`), MongoDB CQRS Read DB (`aircraft-read-db`), Keycloak 26 (realm `aisafe`), and RabbitMQ AMQPS TLS 1.3 (`5671`):

```bash
# 1. Install k3s (if not already installed):
curl -sfL https://get.k3s.io | sh -

# 2. Create a local gitignored .env with all required secrets (never commit real secrets to Git), then deploy:
./scripts/deploy-k3s.sh

# Tear down workloads (keeps PVCs) or purge entire aisafe namespace (deletes PVCs & Secrets):
./scripts/deploy-k3s.sh --down
./scripts/deploy-k3s.sh --purge
```
Full step-by-step `k3s` instructions and the DLQ inspection/reprocessing runbook (`./scripts/reprocess-dlq.sh`) are documented in [k8s/README.md](k8s/README.md).

---

## 5. Live Demonstration & Verification

### 1. Interactive Cluster Demonstration Script
With instances running, execute the automated demonstration script to validate distributed scenarios live:
```bash
# HTTP:
./scripts/demo-cluster.sh

# HTTPS / TLS 1.3:
./scripts/demo-cluster.sh --tls
```
*Outputs color-coded validation of Local Hit, P2P Forwarding, Reverse Forwarding, Loop Prevention, Security Boundary, and Maintenance Reports.*

### 2. JUnit & Pact Automated Test Suite (205 Tests)
```bash
SSL_PASSWORD=test-ephemeral-keystore-pass FORCE_LOCAL=1 ./scripts/generate-dev-certs.sh
./mvnw clean test
```
*Executes 205 unit, integration, OpenAPI contract, and Pact D0 contract tests covering Event Sourcing (N=6 snapshots, temporal queries, dedicated `AircraftEventUpcasterTest`, CQRS rebuild), Polyglot MongoDB CQRS Read Model (`MongoAircraftReadModel`, async `ReadModelProjectionListener` bulkhead, `AircraftQueryService`, `MaintenanceQueryService`, failover to write side), SFO Step T3 (38-min turnaround, isolation countermeasures, AMQP listener, idempotency, `requestedBy` actor audit, DLQ, Pact D0 consumer-generated contract verification), W3C `traceparent`/`tracestate` propagation across AMQP and Outbox (`FOR UPDATE SKIP LOCKED`), OAuth2/Keycloak JWKS & RBAC matrix, TLS 1.3 mTLS, Observability probes/Prometheus, 3-instance cluster replication, Outbox, and RabbitMQ messaging.*

### 3. Newman / Postman Collection
```bash
# Plain HTTP:
npx -y newman run postman/aircraft-maintenance.postman_collection.json -e postman/local.postman_environment.json

# HTTPS / TLS 1.3 (verifying trusted CA certificate):
npx -y newman run postman/aircraft-maintenance.postman_collection.json -e postman/local-https.postman_environment.json --ssl-extra-ca-certs certs/ca.crt
```
*Validates full contract compliance, Assignment 3 `/api/v3/aircraft/**` Event Sourcing endpoints, R2 aircraft specifications, Actuator probes/Prometheus, and RBAC security.*

---

## 6. Project Documentation Index

* [docs/architecture.md](docs/architecture.md): **Comprehensive Architectural & Distributed Design Document** (Group 8 parameters & variants, ISO/IEC 25010:2023 Q0 scenarios, ADRs 1–15, Kruchten's 4+1 views, WP4 security & PKI architecture).
* [docs/openapi.json](docs/openapi.json): **OpenAPI 3.0 Specification** (exported from `/v3/api-docs` and verified by `OpenApiContractTest`).
* [docs/C4-Model.md](docs/C4-Model.md): **C4+1 Model Diagrams** (Context, Container, Component, Deployment, and Sequence diagrams).
* [docs/AMQP_CONTRACT.md](docs/AMQP_CONTRACT.md): **AMQP, SFO Saga Step T3 & DLQ Runbook** (Exchanges, DLQs, Domain Events, W3C `traceparent`, & Pact D0 Reply Schema).
* [docs/service-contracts.md](docs/service-contracts.md): **Inter-Service REST & Saga Contract Agreement** (Shared across all 3 microservices).
* [k8s/README.md](k8s/README.md): **Kubernetes (`k3s`) Deployment & DLQ Reprocessing Guide**.
* [catalog-info.yaml](catalog-info.yaml): **Backstage Service Catalogue Descriptor**.
* [keycloak/aisafe-realm.json](keycloak/aisafe-realm.json): **Keycloak Realm Export** (`aisafe`, RBAC roles, service accounts, and audience mapper).
* [requests.http](requests.http): **IntelliJ HTTP Client Requests** for manual API and `/api/v3/aircraft/**` execution.
