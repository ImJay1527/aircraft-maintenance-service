# Kubernetes (k3s) Deployment Guide (`aircraft-maintenance-service` + WP4 Infra)

These manifests target **k3s** (single-node Kubernetes cluster) with:
- **2 replicas** (`replicas: 2`) sharing the dedicated `aircraft-db` PostgreSQL Write/Event-Store StatefulSet and the dedicated `aircraft-read-db` MongoDB CQRS Read-Model StatefulSet (`local-path` default `StorageClass` in `k3s`)
- **WP4 Infrastructure**: **Keycloak** (`keycloak.yaml` importing `keycloak/aisafe-realm.json`) and **RabbitMQ AMQPS TLS 1.3** (`rabbitmq-tls.yaml` on port `5671` with plain TCP disabled)
- **Non-root container execution** (`runAsNonRoot: true`, `runAsUser: 1001`, `allowPrivilegeEscalation: false`, capabilities dropped)
- **Low student-laptop resource footprints** (`requests: 100m/256Mi`, `limits: 500m/512Mi`)
- **Liveness & Readiness Probes** (`/actuator/health/liveness` and `/actuator/health/readiness` checking DB + RabbitMQ)
- **Zero Secrets in Git**: PKI certificates and credentials are injected strictly via Kubernetes Secrets at deploy time.

## Quick Start (One-Command Deployment on k3s)
```bash
# Deploy the full stack (Private CA certs + image import + Postgres + MongoDB + Keycloak + RabbitMQ AMQPS + 2 replicas):
./scripts/deploy-k3s.sh

# Tear down workloads:
./scripts/deploy-k3s.sh --down
```

Or follow the manual steps below:

## 1. Generate Local Private CA & PKI Certificates (with k3s Service SANs)
```bash
FORCE_LOCAL=1 ./scripts/generate-dev-certs.sh
```

## 2. Build Docker Image and Import into k3s `containerd`
Since `k3s` uses `containerd` instead of the Docker daemon directly, import the locally built image without needing an external registry:
```bash
docker build -t aircraft-maintenance-service:latest .
docker save aircraft-maintenance-service:latest | sudo k3s ctr images import -
```

## 3. Create Kubernetes Secrets & Realm ConfigMap (Out-of-Band, Never Committed)
```bash
k3s kubectl apply -f k8s/namespace.yaml

k3s kubectl -n aisafe create configmap keycloak-realm-config \
  --from-file=aisafe-realm.json=keycloak/aisafe-realm.json

k3s kubectl -n aisafe create secret generic aircraft-tls-certs \
  --from-file=aircraft.p12=certs/aircraft.p12 \
  --from-file=truststore.p12=certs/truststore.p12

k3s kubectl -n aisafe create secret generic rabbitmq-tls-certs \
  --from-file=ca.crt=certs/ca.crt \
  --from-file=rabbitmq.crt=certs/rabbitmq.crt \
  --from-file=rabbitmq.key=certs/rabbitmq.key

k3s kubectl -n aisafe create secret generic aircraft-maintenance-secrets \
  --from-literal=DB_USER=aircraft \
  --from-literal=DB_PASSWORD=change-me-db \
  --from-literal=READ_DB_USER=aircraft \
  --from-literal=READ_DB_PASSWORD=change-me-read-db \
  --from-literal=JWT_SECRET=change-me-at-least-64-hex-chars-secret \
  --from-literal=SSL_PASSWORD=change-me-ssl-pass \
  --from-literal=OAUTH2_CLIENT_SECRET=change-me-aircraft-secret \
  --from-literal=RABBITMQ_USER=change-me-rmq-user \
  --from-literal=RABBITMQ_PASSWORD=change-me-rmq-pass

k3s kubectl -n aisafe create secret generic keycloak-secrets \
  --from-literal=KC_BOOTSTRAP_ADMIN_USERNAME=admin \
  --from-literal=KC_BOOTSTRAP_ADMIN_PASSWORD=change-me-kc-admin \
  --from-literal=FLIGHTOPS_OAUTH2_CLIENT_SECRET=change-me-flightops-secret \
  --from-literal=AIRPORTS_OAUTH2_CLIENT_SECRET=change-me-airports-secret \
  --from-literal=DEMO_USER_PASSWORD=change-me-demo-pass
```

## 4. Deploy Database, Keycloak, RabbitMQ AMQPS, and Microservice Replicas on k3s
```bash
k3s kubectl apply -f k8s/postgres.yaml
k3s kubectl apply -f k8s/mongodb.yaml
k3s kubectl apply -f k8s/keycloak.yaml
k3s kubectl apply -f k8s/rabbitmq-tls.yaml
k3s kubectl apply -f k8s/configmap.yaml
k3s kubectl apply -f k8s/deployment.yaml

k3s kubectl -n aisafe rollout status statefulset/aircraft-db
k3s kubectl -n aisafe rollout status statefulset/aircraft-read-db
k3s kubectl -n aisafe rollout status deployment/keycloak
k3s kubectl -n aisafe rollout status deployment/rabbitmq
k3s kubectl -n aisafe rollout status deployment/aircraft-maintenance-service
```

## 5. DLQ Inspection & Reprocessing Procedure
When messages are routed to `saga.sfo.t3.dlq` or `aircraft.events.dlq` after exhausting retries or failing payload validation:
```bash
k3s kubectl -n aisafe port-forward svc/rabbitmq 15672:15672

# Non-destructive inspection (shows eventId, original routing key, x-death reason, traceparent, payload):
./scripts/reprocess-dlq.sh inspect saga.sfo.t3.dlq

# Dry-run preview before replaying:
DRY_RUN=1 ./scripts/reprocess-dlq.sh replay saga.sfo.t3.dlq

# Replay back to exchange aisafe.events (idempotent via ProcessedEvent):
./scripts/reprocess-dlq.sh replay saga.sfo.t3.dlq
```
