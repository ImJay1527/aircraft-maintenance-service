#!/usr/bin/env bash
# End-to-end k3s deployment script for aircraft-maintenance-service + WP4 infrastructure
# (PostgreSQL Write/Event Store, MongoDB CQRS Read DB, Keycloak 26, RabbitMQ AMQPS TLS 1.3).
#
# Usage:
#   ./scripts/deploy-k3s.sh          # Build image, import into k3s containerd, and deploy stack
#   ./scripts/deploy-k3s.sh --down   # Delete the aisafe namespace resources deployed by this script
#
# Override secrets via environment variables before running (never commit real secrets to Git):
#   DB_PASSWORD=... READ_DB_PASSWORD=... JWT_SECRET=... OAUTH2_CLIENT_SECRET=... DEMO_USER_PASSWORD=...
set -euo pipefail

cd "$(dirname "$0")/.."

if ! command -v k3s >/dev/null 2>&1; then
  echo "ERROR: k3s is not installed. Install it first with: curl -sfL https://get.k3s.io | sh -" >&2
  exit 1
fi

KUBECTL=(sudo k3s kubectl)
NAMESPACE="aisafe"

if [[ "${1:-}" == "--down" ]]; then
  echo "Removing aircraft-maintenance-service & WP4 manifests from namespace '$NAMESPACE'..."
  for f in k8s/deployment.yaml k8s/configmap.yaml k8s/rabbitmq-tls.yaml k8s/keycloak.yaml k8s/mongodb.yaml k8s/postgres.yaml; do
    "${KUBECTL[@]}" delete -f "$f" --ignore-not-found
  done
  exit 0
fi

# 1. Generate local Private CA & PKI certificates with k3s DNS SANs if missing
if [[ ! -f certs/aircraft.p12 || ! -f certs/truststore.p12 || ! -f certs/rabbitmq.key ]]; then
  echo ">> 1. Generating Private CA & PKI certificates..."
  FORCE_LOCAL=1 ./scripts/generate-dev-certs.sh
else
  echo ">> 1. Reusing existing certs/ (delete certs/ to regenerate)."
fi

# 2. Build non-root container image and import into k3s containerd
echo ">> 2. Building aircraft-maintenance-service:latest and importing into k3s containerd..."
docker build -t aircraft-maintenance-service:latest .
docker save aircraft-maintenance-service:latest | sudo k3s ctr images import -

# 3. Ensure namespace, Keycloak realm ConfigMap, and Kubernetes Secrets exist (idempotent)
echo ">> 3. Applying namespace, realm ConfigMap, and Secrets..."
"${KUBECTL[@]}" apply -f k8s/namespace.yaml

"${KUBECTL[@]}" -n "$NAMESPACE" create configmap keycloak-realm-config \
  --from-file=aisafe-realm.json=keycloak/aisafe-realm.json \
  --dry-run=client -o yaml | "${KUBECTL[@]}" apply -f -

"${KUBECTL[@]}" -n "$NAMESPACE" create secret generic aircraft-tls-certs \
  --from-file=aircraft.p12=certs/aircraft.p12 \
  --from-file=truststore.p12=certs/truststore.p12 \
  --dry-run=client -o yaml | "${KUBECTL[@]}" apply -f -

"${KUBECTL[@]}" -n "$NAMESPACE" create secret generic rabbitmq-tls-certs \
  --from-file=ca.crt=certs/ca.crt \
  --from-file=rabbitmq.crt=certs/rabbitmq.crt \
  --from-file=rabbitmq.key=certs/rabbitmq.key \
  --dry-run=client -o yaml | "${KUBECTL[@]}" apply -f -

"${KUBECTL[@]}" -n "$NAMESPACE" create secret generic aircraft-maintenance-secrets \
  --from-literal=DB_USER="${DB_USER:-aircraft}" \
  --from-literal=DB_PASSWORD="${DB_PASSWORD:-aircraft-dev-db}" \
  --from-literal=READ_DB_USER="${READ_DB_USER:-aircraft}" \
  --from-literal=READ_DB_PASSWORD="${READ_DB_PASSWORD:-aircraft-dev-read-db}" \
  --from-literal=JWT_SECRET="${JWT_SECRET:-404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970}" \
  --from-literal=SSL_PASSWORD="${SSL_PASSWORD:-changeit}" \
  --from-literal=OAUTH2_CLIENT_SECRET="${OAUTH2_CLIENT_SECRET:-aircraft-dev-oauth2-secret}" \
  --from-literal=RABBITMQ_USER="${RABBITMQ_USER:-guest}" \
  --from-literal=RABBITMQ_PASSWORD="${RABBITMQ_PASSWORD:-guest}" \
  --dry-run=client -o yaml | "${KUBECTL[@]}" apply -f -

"${KUBECTL[@]}" -n "$NAMESPACE" create secret generic keycloak-secrets \
  --from-literal=KC_BOOTSTRAP_ADMIN_USERNAME="${KC_BOOTSTRAP_ADMIN_USERNAME:-admin}" \
  --from-literal=KC_BOOTSTRAP_ADMIN_PASSWORD="${KC_BOOTSTRAP_ADMIN_PASSWORD:-admin-dev-pass}" \
  --from-literal=FLIGHTOPS_OAUTH2_CLIENT_SECRET="${FLIGHTOPS_OAUTH2_CLIENT_SECRET:-flightops-dev-oauth2-secret}" \
  --from-literal=AIRPORTS_OAUTH2_CLIENT_SECRET="${AIRPORTS_OAUTH2_CLIENT_SECRET:-airports-dev-oauth2-secret}" \
  --from-literal=DEMO_USER_PASSWORD="${DEMO_USER_PASSWORD:-aisafe-demo-pass}" \
  --dry-run=client -o yaml | "${KUBECTL[@]}" apply -f -

# 4. Deploy databases, Keycloak, RabbitMQ AMQPS, and aircraft-maintenance-service replicas
echo ">> 4. Applying k3s workloads..."
"${KUBECTL[@]}" apply -f k8s/postgres.yaml
"${KUBECTL[@]}" apply -f k8s/mongodb.yaml
"${KUBECTL[@]}" apply -f k8s/keycloak.yaml
"${KUBECTL[@]}" apply -f k8s/rabbitmq-tls.yaml
"${KUBECTL[@]}" apply -f k8s/configmap.yaml
"${KUBECTL[@]}" apply -f k8s/deployment.yaml

echo ">> 5. Waiting for rollouts to become ready..."
"${KUBECTL[@]}" -n "$NAMESPACE" rollout status statefulset/aircraft-db --timeout=180s
"${KUBECTL[@]}" -n "$NAMESPACE" rollout status statefulset/aircraft-read-db --timeout=180s
"${KUBECTL[@]}" -n "$NAMESPACE" rollout status deployment/keycloak --timeout=240s
"${KUBECTL[@]}" -n "$NAMESPACE" rollout status deployment/rabbitmq --timeout=180s
"${KUBECTL[@]}" -n "$NAMESPACE" rollout status deployment/aircraft-maintenance-service --timeout=180s

echo ""
echo "Deployment complete. Current pods in namespace '$NAMESPACE':"
"${KUBECTL[@]}" -n "$NAMESPACE" get pods -o wide
