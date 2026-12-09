# Kubernetes (k3s) Deployment Guide (`aircraft-maintenance-service`)

These manifests target **k3s** (single-node Kubernetes cluster) with:
- **2 replicas** (`replicas: 2`) sharing the dedicated `aircraft-db` PostgreSQL StatefulSet (`local-path` default `StorageClass` in `k3s`, per ADR-9 for Event Sourcing optimistic concurrency across replicas)
- **Non-root container execution** (`runAsNonRoot: true`, `runAsUser: 1001`, `allowPrivilegeEscalation: false`, capabilities dropped)
- **Low student-laptop resource footprints** (`requests: 100m/256Mi`, `limits: 500m/512Mi`)
- **Liveness & Readiness Probes** (`/actuator/health/liveness` and `/actuator/health/readiness` checking DB + RabbitMQ)
- **Zero Secrets in Git**: PKI certificates and credentials are injected strictly via Kubernetes Secrets at deploy time.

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

## 3. Create Kubernetes Secrets (Out-of-Band, Never Committed)
```bash
# If using standard kubectl on Arch/Linux with k3s:
# export KUBECONFIG=/etc/rancher/k3s/k3s.yaml

k3s kubectl apply -f k8s/namespace.yaml

k3s kubectl -n aisafe create secret generic aircraft-tls-certs \
  --from-file=aircraft.p12=certs/aircraft.p12 \
  --from-file=truststore.p12=certs/truststore.p12

k3s kubectl -n aisafe create secret generic aircraft-maintenance-secrets \
  --from-literal=DB_USER=aircraft \
  --from-literal=DB_PASSWORD=change-me-db \
  --from-literal=JWT_SECRET=change-me-at-least-64-hex-chars-secret \
  --from-literal=SSL_PASSWORD=changeit \
  --from-literal=OAUTH2_CLIENT_SECRET=change-me-keycloak-secret \
  --from-literal=RABBITMQ_USER=guest \
  --from-literal=RABBITMQ_PASSWORD=guest
```

## 4. Deploy Database, ConfigMap, and Microservice Replicas on k3s
```bash
k3s kubectl apply -f k8s/postgres.yaml
k3s kubectl apply -f k8s/configmap.yaml
k3s kubectl apply -f k8s/deployment.yaml
k3s kubectl -n aisafe rollout status deployment/aircraft-maintenance-service
```
