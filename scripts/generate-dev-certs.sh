#!/usr/bin/env bash
# Generates or imports the AISafe Private CA and mTLS/TLS 1.3 PKI (WP4).
# Certificates and private keys are written ONLY to gitignored certs/ (never committed to Git).
#
#   certs/ca.p12           Private CA keypair (used only to sign service certs; never mounted in pods)
#   certs/ca.crt           Private CA certificate (PEM)
#   certs/truststore.p12   Truststore containing only AISafe Private CA
#   certs/<svc>.p12        PKCS12 keystore (keypair + CA chain, EKU=serverAuth,clientAuth) for mTLS
#   certs/rabbitmq.crt/key PEM keypair for RabbitMQ AMQPS (port 5671)
#
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
OUT="$ROOT_DIR/certs"
SHARED_CERTS="$ROOT_DIR/../flight-operations-service/certs"
PASS="${SSL_PASSWORD:?Set SSL_PASSWORD in environment before generating certificates}"
SERVICES=(aircraft flightops airports keycloak rabbitmq)

mkdir -p "$OUT"

# Import from shared team directory only if requested explicitly (FORCE_LOCAL=1 skips import)
if [[ "${FORCE_LOCAL:-0}" != "1" && -f "$SHARED_CERTS/aircraft.p12" && -f "$SHARED_CERTS/truststore.p12" && -f "$SHARED_CERTS/ca.crt" ]]; then
  echo "Importing shared AISafe PKI from $SHARED_CERTS..."
  cp "$SHARED_CERTS/ca.crt" "$OUT/ca.crt"
  cp "$SHARED_CERTS/truststore.p12" "$OUT/truststore.p12"
  cp "$SHARED_CERTS/aircraft.p12" "$OUT/aircraft.p12"
  echo "Certificates successfully imported into $OUT"
  exit 0
fi

cd "$OUT"

if [[ -f ca.p12 && -f ca.crt && -f truststore.p12 ]]; then
  echo "-> Reusing existing AISafe Private CA in $OUT"
  for svc in "${SERVICES[@]}"; do rm -f "$svc.p12" "$svc.crt" "$svc.csr" "$svc.key"; done
else
  rm -f ./*.p12 ./*.crt ./*.csr ./*.key
  echo "-> Generating AISafe Private CA (SHA256withRSA)..."
  keytool -genkeypair -alias ca -keyalg RSA -keysize 2048 -sigalg SHA256withRSA -validity 3650 \
    -dname "CN=AISafe Private CA, O=ISEP SIDIS" -ext bc:c \
    -keystore ca.p12 -storetype PKCS12 -storepass "$PASS"
  keytool -exportcert -alias ca -keystore ca.p12 -storepass "$PASS" -rfc -file ca.crt
  keytool -importcert -noprompt -alias aisafe-ca -file ca.crt \
    -keystore truststore.p12 -storetype PKCS12 -storepass "$PASS"
fi

for svc in "${SERVICES[@]}"; do
  echo "-> Issuing mTLS certificate for '$svc' (SHA256withRSA, serverAuth + clientAuth)..."
  K8S_SAN=""
  case "$svc" in
    aircraft)
      K8S_SAN+=",dns:aircraft-maintenance-service,dns:aircraft-maintenance-service.aisafe.svc.cluster.local"
      ;;
    flightops)
      K8S_SAN+=",dns:flight-operations-service,dns:flight-operations-service.aisafe.svc.cluster.local,dns:flight-operations-canary,dns:flight-operations-canary.aisafe.svc.cluster.local"
      ;;
    airports)
      K8S_SAN+=",dns:airports-routes-service,dns:airports-routes-service.aisafe.svc.cluster.local"
      ;;
  esac
  for i in $(seq 0 9); do
    K8S_SAN+=",dns:$svc-$i.$svc-peers,dns:$svc-$i.$svc-peers.aisafe.svc.cluster.local"
  done
  keytool -genkeypair -alias "$svc" -keyalg RSA -keysize 2048 -sigalg SHA256withRSA -validity 825 \
    -dname "CN=$svc, O=ISEP SIDIS" \
    -keystore "$svc.p12" -storetype PKCS12 -storepass "$PASS"
  keytool -certreq -alias "$svc" -keystore "$svc.p12" -storepass "$PASS" -file "$svc.csr"
  keytool -gencert -alias ca -keystore ca.p12 -storepass "$PASS" -sigalg SHA256withRSA -rfc -validity 825 \
    -infile "$svc.csr" -outfile "$svc.crt" \
    -ext "SAN=dns:localhost,ip:127.0.0.1,dns:$svc,dns:$svc.aisafe.svc.cluster.local,dns:$svc-1,dns:$svc-2,dns:$svc-3$K8S_SAN" \
    -ext "KU=digitalSignature,keyEncipherment" -ext "EKU=serverAuth,clientAuth"
  keytool -importcert -noprompt -alias aisafe-ca -file ca.crt -keystore "$svc.p12" -storepass "$PASS"
  keytool -importcert -noprompt -alias "$svc" -file "$svc.crt" -keystore "$svc.p12" -storepass "$PASS"
  rm -f "$svc.csr"
done

# Export PEM key for RabbitMQ AMQPS if openssl is available
if command -v openssl >/dev/null 2>&1; then
  openssl pkcs12 -in rabbitmq.p12 -passin "pass:$PASS" -nocerts -nodes 2>/dev/null | openssl pkey -out rabbitmq.key
  chmod 644 rabbitmq.key
fi

echo "Done. Private CA and mTLS certificates generated in $OUT (excluded from Git)."
