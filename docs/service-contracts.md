# Service contracts (AISafe – SIDIS 2026/27)

This is the agreement between the three services. **Change it only after all three owners agree**, then copy the
new version to every repo.

## Services

| Service | Repo | Port (container) | Owns |
|---|---|---|---|
| Aircraft & Maintenance | `aircraft-maintenance-service` | 8081 | aircraft models, aircraft, maintenance templates & records |
| Airports & Routes | `airports-routes-service` | 8082 | airports, runways, certifications, flight routes & route history |
| Flight Operations | `flight-operations-service` | 8083 | scheduled flights, aircraft assignment, utilization, fuel efficiency, **login (users)** |

Each service has its **own database**. No service reads another service's tables. Cross-references are by ID only
(`routeId`, `aircraftRegistration`, `iataCode`).

## Security (all services)

* All requests carry `Authorization: Bearer <JWT>` (HS256). The secret comes from env `JWT_SECRET` and **must be
  identical in all services**.
* **Users** log in at `POST /api/auth/login` on flight-operations-service. The token's `role` claim is a
  comma-separated list: `ATCC`, `BACKOFFICE_OPERATOR`, `MAINTENANCE_TECHNICIAN`, `MAINTENANCE_SUPERVISOR`, `ADMIN`.
* **Services** calling each other generate their own token with `role = SERVICE` and `sub = <service name>`
  (`JwtUtils.generateServiceToken`).
* `/internal/**` requires role `SERVICE` → a user token gets 403. Public `/api/**` endpoints use the user roles,
  so a service token gets 403 there.
* Every request is written to the `AUDIT` logger (user, roles, method, URI, status, remote address).

## Internal endpoints other services must provide

All return `200` + JSON, `404` if no replica has the resource. A replica that does not hold the resource locally must
ask its peers **before** answering 404 (so callers can treat 404 as final).

### Aircraft & Maintenance

`GET /internal/aircraft/{registration}`

```json
{
  "registrationNumber": "CS-TPA",
  "status": "AVAILABLE",
  "modelName": "A320neo",
  "maxRange": 6300.0,
  "fuelCapacity": 24000.0,
  "activeCapacity": 160,
  "minRunwayLengthMeters": 2100,
  "certificationCategory": "CAT_C"
}
```
`status` ∈ `AVAILABLE | IN_FLIGHT | UNDER_MAINTENANCE | INACTIVE` (`minRunwayLengthMeters` and `certificationCategory` added in Assignment 3 for R2/T2 validation).

### Airports & Routes

`GET /internal/airports/{iata}`

```json
{ "iataCode": "LIS", "status": "OPERATIONAL", "certifiedModels": ["A320neo", "737 MAX"] }
```
`status` ∈ `OPERATIONAL | CLOSED | UNDER_MAINTENANCE`

`GET /internal/routes/{routeId}`

```json
{
  "routeId": "route-opo-lis",
  "status": "ACTIVE",
  "distanceKm": 277.0,
  "minRangeRequired": 350.0,
  "minCapacityRequired": 100,
  "origin":      { "iataCode": "OPO", "status": "OPERATIONAL", "certifiedModels": ["A320neo"] },
  "destination": { "iataCode": "LIS", "status": "OPERATIONAL", "certifiedModels": ["A320neo"] }
}
```
`status` ∈ `ACTIVE | DEACTIVATED`

### Flight Operations (replica-to-replica only)

| Endpoint | Does (local data only, never forwards) |
|---|---|
| `GET /internal/flights/{flightNumber}` | one flight or 404 |
| `GET /internal/flights?aircraft=REG` | flights of an aircraft |
| `GET /internal/flights/active[?aircraft=REG]` | non-cancelled flights |
| `GET /internal/flights/departures/{iata}?hours=N` | upcoming departures |
| `PATCH /internal/flights/{flightNumber}/cancel` | cancelled flight, 404 if not here, 409 if not cancellable |
| `POST /internal/flights` `{routeId, aircraftRegistration, departureTime, arrivalTime}` | books the flight on THIS instance (the aircraft's owner - sharding by registration); 201 + flight, or the same 4xx a normal booking gets |
| `POST /internal/replicas` `{flight, with revision}` | stores or updates this instance's copy of a flight (replication); kept only if newer (higher revision); 204 |
| `GET /internal/replicas?for=NAME` | the flights here that instance NAME should also hold (its catch-up after a restart, and the periodic repair) |
| `GET /internal/cluster/status` | this instance's status (health, load, flights as owner / backup, peers); gathered by `GET /api/cluster/overview` for the dashboard |

Every flight is kept on the first `flightops.replication.factor` (default 2) instances of its aircraft's
rendezvous-hash ranking; the flight JSON exchanged on these endpoints carries a `revision` number.

## Shared bootstrap data

So the sample data lines up across services, use these fixed identifiers:

| Kind | IDs |
|---|---|
| Routes | `route-opo-lis` (OPO→LIS, 277 km, min range 350, min capacity 100), `route-lis-mad` (LIS→MAD, 502 km, 600, 150), `route-mad-opo` (MAD→OPO, 420 km, 500, 120) |
| Airports | `OPO`, `LIS`, `MAD` (operational, certified for at least `A320neo` and `737 MAX`) |
| Aircraft | `CS-TPA` (A320neo), `CS-TPB` (737 MAX), `CS-TPC` (A320neo), `CS-TPD` (777X), `CS-TPE` (A350) |
| Models | same specs as the PSOFT bootstrap (e.g. A320neo: fuel 24000, range 6300; 737 MAX: fuel 26000, range 6500) |

---

## Assignment 3 Extensions (Group 8: R2, A0, F3, D0, Q0)

### Security Updates (WP4)
* **OAuth2 / Keycloak:** Realm `aisafe`, audience `aisafe-services`, roles `ADMIN`, `FLIGHT_PLANNER`, `MAINTENANCE_ENGINEER`, `AUDITOR` (strictly read-only), and `SERVICE` (Client Credentials grant for internal calls).
* **Encryption in transit:** mTLS 1.3 between internal services (`/internal/**`) using Private CA certificates (`scripts/generate-dev-certs.sh`) and AMQPS TLS 1.3 (`port 5671`) on RabbitMQ.

### SFO Orchestrated Saga AMQP Contract (WP1 a & d, Pact D0)
* **Exchange:** `aisafe.events` (`TopicExchange`, durable)
* **Rule:** Every command and compensation uses a fresh `eventId` for consumer idempotency (`ProcessedEvent`); competing-consumer queues avoid duplicate step execution across replicas.

#### Step T2 (`airports-routes-service` — enforces `R2`: longest runway >= `minRunwayLengthMeters` & `certificationCategory`)
* **Command Queue:** `saga.sfo.t2.commands` (DLQ: `saga.sfo.t2.dlq`)
* **Routing Keys:** `saga.sfo.t2.command`, `saga.sfo.t2.compensate`, `saga.sfo.t2.reply`
* **Command JSON:**
  ```json
  {
    "sagaId": "saga-1234",
    "eventId": "evt-t2-1",
    "step": "T2",
    "action": "ReserveSlot",
    "routeId": "route-lis-hor",
    "flightNumber": "TP1825",
    "departure": "2026-12-22T10:00:00Z",
    "arrival": "2026-12-22T12:00:00Z",
    "certificationCategory": "CAT_C",
    "minRunwayLengthMeters": 2100
  }
  ```
  *(Compensation uses `"action": "ReleaseSlot"` with a new `eventId`.)*
* **Reply JSON (`saga.sfo.t2.reply`):**
  ```json
  {
    "sagaId": "saga-1234",
    "eventId": "evt-t2-1",
    "step": "T2",
    "routeId": "route-lis-hor",
    "result": "RESERVED",
    "reason": "...",
    "occurredAt": "2026-12-09T15:50:00Z"
  }
  ```
  (`result` ∈ `RESERVED | REJECTED | RELEASED`)

#### Step T3 (`aircraft-maintenance-service` — enforces `38 min` turnaround & airworthiness; Pact Provider D0)
* **Command Queue:** `saga.sfo.t3.commands` (DLQ: `saga.sfo.t3.dlq`)
* **Routing Keys:** `saga.sfo.t3.command`, `saga.sfo.t3.compensate`, `saga.sfo.t3.reply`
* **Command JSON:**
  ```json
  {
    "sagaId": "saga-1234",
    "eventId": "evt-t3-1",
    "step": "T3",
    "action": "ReserveAircraft",
    "aircraftRegistration": "CS-TPA",
    "flightNumber": "TP1825",
    "departure": "2026-12-22T10:00:00Z",
    "arrival": "2026-12-22T12:00:00Z",
    "reason": null
  }
  ```
  *(Compensation uses `"action": "ReleaseAircraft"` with a new `eventId`.)*
* **Reply JSON (`saga.sfo.t3.reply`, `correlationId = sagaId`):**
  ```json
  {
    "sagaId": "saga-1234",
    "eventId": "evt-t3-1",
    "step": "T3",
    "aircraftRegistration": "CS-TPA",
    "result": "RESERVED",
    "reason": "Aircraft reserved for flight window",
    "occurredAt": "2026-12-09T15:50:00Z"
  }
  ```
  (`result` ∈ `RESERVED | REJECTED | RELEASED`)

### Shared R2 & Event Bootstrap (Group 8)
* **AircraftCreatedEvent (`aircraft.created`):** carries `minRunwayLengthMeters` and `certificationCategory` so `flight-operations-service` maintains local copies without synchronous HTTP lookups during Sagas.
* **Model Specs:** `A320neo` (`CAT_C`, `minRunwayLengthMeters = 2100`), `737 MAX` (`CAT_C`, `2300`), `A350` (`CAT_E`, `2800`), `777X` (`CAT_E`, `3100`).
* **R2 Compensation Test Route:** `HOR` (Horta, runway `1700 m`, `CAT_C`) + `route-lis-hor` — an `A320neo` (`2100 m > 1700 m`) is rejected in T2 by R2, triggering Saga compensation.
