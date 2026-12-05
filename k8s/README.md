# Kubernetes Deployment Guide (`aircraft-maintenance-service`)

These manifests prepare `aircraft-maintenance-service` for a single-node local Kubernetes cluster (`minikube`, `kind`, or `k3s`) with:
- **2 replicas** (`replicas: 2`) sharing the dedicated `aircraft-db` PostgreSQL StatefulSet (per ADR-9 for Event Sourcing optimistic concurrency across replicas)
- **Non-root container execution** (`runAsNonRoot: true`, `runAsUser: 1001`, `allowPrivilegeEscalation: false`, capabilities dropped)
- **Low student-laptop resource footprints** (`requests: 100m/256Mi`, `limits: 500m/512Mi`)
- **Kubernetes Liveness & Readiness Probes** (`/actuator/health/liveness` and `/actuator/health/readiness` checking DB + RabbitMQ)
- **Zero Secrets in Git**: PKI certificates and credentials are injected strictly via Kubernetes Secrets at deploy time.

## 1. Generate Local Private CA & PKI Certificates
```bash
FORCE_LOCAL=1 ./scripts/generate-dev-certs.sh
```

## 2. Create Kubernetes Secrets (Out-of-Band, Never Committed)
```bash
kubectl apply -f k8s/namespace.yaml

kubectl -n aisafe create secret generic aircraft-tls-certs \
  --from-file=aircraft.p12=certs/aircraft.p12 \
  --from-file=truststore.p12=certs/truststore.p12

kubectl -n aisafe create secret generic aircraft-maintenance-secrets \
  --from-literal=DB_USER=aircraft \
  --from-literal=DB_PASSWORD=change-me-db \
  --from-literal=JWT_SECRET=change-me-at-least-64-hex-chars-secret \
  --from-literal=SSL_PASSWORD=changeit \
  --from-literal=OAUTH2_CLIENT_SECRET=change-me-keycloak-secret \
  --from-literal=RABBITMQ_USER=guest \
  --from-literal=RABBITMQ_PASSWORD=guest
```

## 3. Deploy Database, ConfigMap, and Microservice Replicas
```bash
docker build -t aircraft-maintenance-service:latest .
kubectl apply -f k8s/postgres.yaml
kubectl apply -f k8s/configmap.yaml
kubectl apply -f k8s/deployment.yaml
kubectl -n aisafe rollout status deployment/aircraft-maintenance-service
```
