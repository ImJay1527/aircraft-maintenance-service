#!/usr/bin/env bash
# End-to-end k3s deployment script for aircraft-maintenance-service + WP4 infrastructure
# (PostgreSQL Write/Event Store, MongoDB CQRS Read DB, Keycloak 26, RabbitMQ AMQPS TLS 1.3).
#
# Usage:
#   ./scripts/deploy-k3s.sh          # Build image, import into k3s containerd, and deploy stack
#   ./scripts/deploy-k3s.sh --down   # Delete workloads (keeps PVCs/data)
#   ./scripts/deploy-k3s.sh --purge  # Delete the entire aisafe namespace (including PVCs and Secrets)
#
# Required secrets must be supplied via a local gitignored .env file or exported in the environment
# (never hardcoded in Git):
#   DB_PASSWORD, READ_DB_PASSWORD, JWT_SECRET, SSL_PASSWORD, OAUTH2_CLIENT_SECRET,
#   RABBITMQ_USER, RABBITMQ_PASSWORD, KC_BOOTSTRAP_ADMIN_PASSWORD,
#   FLIGHTOPS_OAUTH2_CLIENT_SECRET, AIRPORTS_OAUTH2_CLIENT_SECRET, DEMO_USER_PASSWORD
set -euo pipefail

cd "$(dirname "$0")/.."

if ! command -v k3s >/dev/null 2>&1; then
  echo "ERROR: k3s is not installed. Install it first with: curl -sfL https://get.k3s.io | sh -" >&2
  exit 1
fi

KUBECTL=(sudo k3s kubectl)
NAMESPACE="aisafe"

if [[ "${1:-}" == "--down" ]]; then
  echo "Removing aircraft-maintenance-service & WP4 workloads from namespace '$NAMESPACE' (PVCs kept; use --purge to wipe volumes)..."
  for f in k8s/deployment.yaml k8s/configmap.yaml k8s/rabbitmq-tls.yaml k8s/keycloak.yaml k8s/mongodb.yaml k8s/postgres.yaml; do
    "${KUBECTL[@]}" delete -f "$f" --ignore-not-found
  done
  exit 0
fi

if [[ "${1:-}" == "--purge" ]]; then
  echo "Deleting entire namespace '$NAMESPACE' (workloads, Secrets, and database PVCs)..."
  "${KUBECTL[@]}" delete namespace "$NAMESPACE" --ignore-not-found
  exit 0
fi

# Load local .env if present (gitignored)
if [[ -f .env ]]; then
  set -a
  # shellcheck disable=SC1091
  source .env
  set +a
fi

# Validate required secrets (fail closed, zero hardcoded defaults in Git)
: "${DB_PASSWORD:?Set DB_PASSWORD in .env or environment}"
: "${READ_DB_PASSWORD:?Set READ_DB_PASSWORD in .env or environment}"
: "${JWT_SECRET:?Set JWT_SECRET in .env or environment}"
: "${SSL_PASSWORD:?Set SSL_PASSWORD in .env or environment}"
: "${OAUTH2_CLIENT_SECRET:?Set OAUTH2_CLIENT_SECRET in .env or environment}"
: "${RABBITMQ_USER:?Set RABBITMQ_USER in .env or environment}"
: "${RABBITMQ_PASSWORD:?Set RABBITMQ_PASSWORD in .env or environment}"
: "${KC_BOOTSTRAP_ADMIN_PASSWORD:?Set KC_BOOTSTRAP_ADMIN_PASSWORD in .env or environment}"
: "${FLIGHTOPS_OAUTH2_CLIENT_SECRET:?Set FLIGHTOPS_OAUTH2_CLIENT_SECRET in .env or environment}"
: "${AIRPORTS_OAUTH2_CLIENT_SECRET:?Set AIRPORTS_OAUTH2_CLIENT_SECRET in .env or environment}"
: "${DEMO_USER_PASSWORD:?Set DEMO_USER_PASSWORD in .env or environment}"

# 1. Generate local Private CA & PKI certificates with k3s DNS SANs if missing
if [[ ! -f certs/aircraft.p12 || ! -f certs/truststore.p12 || ! -f certs/rabbitmq.key ]]; then
  echo ">> 1. Generating Private CA & PKI certificates..."
  FORCE_LOCAL=1 SSL_PASSWORD="$SSL_PASSWORD" ./scripts/generate-dev-certs.sh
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
  --from-literal=DB_PASSWORD="$DB_PASSWORD" \
  --from-literal=READ_DB_USER="${READ_DB_USER:-aircraft}" \
  --from-literal=READ_DB_PASSWORD="$READ_DB_PASSWORD" \
  --from-literal=JWT_SECRET="$JWT_SECRET" \
  --from-literal=SSL_PASSWORD="$SSL_PASSWORD" \
  --from-literal=OAUTH2_CLIENT_SECRET="$OAUTH2_CLIENT_SECRET" \
  --from-literal=RABBITMQ_USER="$RABBITMQ_USER" \
  --from-literal=RABBITMQ_PASSWORD="$RABBITMQ_PASSWORD" \
  --dry-run=client -o yaml | "${KUBECTL[@]}" apply -f -

"${KUBECTL[@]}" -n "$NAMESPACE" create secret generic keycloak-secrets \
  --from-literal=KC_BOOTSTRAP_ADMIN_USERNAME="${KC_BOOTSTRAP_ADMIN_USERNAME:-admin}" \
  --from-literal=KC_BOOTSTRAP_ADMIN_PASSWORD="$KC_BOOTSTRAP_ADMIN_PASSWORD" \
  --from-literal=FLIGHTOPS_OAUTH2_CLIENT_SECRET="$FLIGHTOPS_OAUTH2_CLIENT_SECRET" \
  --from-literal=AIRPORTS_OAUTH2_CLIENT_SECRET="$AIRPORTS_OAUTH2_CLIENT_SECRET" \
  --from-literal=DEMO_USER_PASSWORD="$DEMO_USER_PASSWORD" \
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
