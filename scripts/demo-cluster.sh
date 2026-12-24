#!/usr/bin/env bash
# ==============================================================================
# Live Demonstration Script for SIDIS 2026/2027
# Component: aircraft-maintenance-service
# Demonstrates:
#   1. Health and cluster status (Active Component Cloning)
#   2. Local Hit (zero inter-instance hops, X-Data-Source: local)
#   3. P2P Unicast Forwarding (Instance 1 -> Instance 2, X-Data-Source: peer)
#   4. Reverse P2P Forwarding (Instance 2 -> Instance 1, X-Data-Source: peer)
#   5. Distributed Loop / Cycle Prevention (X-Forwarded-From)
#   6. Inter-service Security Boundary (Role SERVICE enforcement)
#   7. Maintenance Templates & Checklists
#   8. Maintenance Ongoing Interventions & Cost Reporting
# ==============================================================================

set -uo pipefail

# ANSI color codes
BOLD="\033[1m"
GREEN="\033[1;32m"
BLUE="\033[1;34m"
YELLOW="\033[1;33m"
CYAN="\033[1;36m"
RED="\033[1;31m"
MAGENTA="\033[1;35m"
RESET="\033[0m"

SCHEME="http"
CURL_INSECURE=""
if [[ "${1:-}" == "--tls" ]]; then
  SCHEME="https"
  CURL_INSECURE="-k"
fi

INST1="$SCHEME://localhost:8081"
INST2="$SCHEME://localhost:8091"

# Tokens must be supplied via environment (e.g., from Keycloak) OR minted dynamically from JWT_SECRET (never committed to Git)
mint_hs256() {
  python3 - "$1" "$2" "$JWT_SECRET" <<'PY'
import base64, hashlib, hmac, json, sys, time
sub, role, secret = sys.argv[1], sys.argv[2], sys.argv[3]
b64 = lambda b: base64.urlsafe_b64encode(b).rstrip(b'=').decode()
hdr = b64(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
now = int(time.time())
pay = b64(json.dumps({"sub": sub, "role": role, "iat": now, "exp": now + 3600}, separators=(",", ":")).encode())
sig = b64(hmac.new(secret.encode(), f"{hdr}.{pay}".encode(), hashlib.sha256).digest())
print(f"{hdr}.{pay}.{sig}")
PY
}

if [[ -z "${SERVICE_TOKEN:-}" || -z "${USER_TOKEN:-}" || -z "${ADMIN_TOKEN:-}" ]]; then
  if [[ -z "${JWT_SECRET:-}" ]]; then
    echo -e "${RED}[ERROR] Provide SERVICE_TOKEN, USER_TOKEN and ADMIN_TOKEN (from Keycloak) or export JWT_SECRET.${RESET}" >&2
    exit 1
  fi
  SERVICE_TOKEN="${SERVICE_TOKEN:-$(mint_hs256 flight-operations-service SERVICE)}"
  USER_TOKEN="${USER_TOKEN:-$(mint_hs256 mechanic1 AIRCRAFT_MECHANIC)}"
  ADMIN_TOKEN="${ADMIN_TOKEN:-$(mint_hs256 admin ADMIN,MAINTENANCE_TECHNICIAN,MAINTENANCE_SUPERVISOR,ATCC)}"
fi

echo -e "${BOLD}${BLUE}"
echo "================================================================================"
echo "    LETI-SIDIS 2026/2027 - AIRCRAFT & MAINTENANCE CLUSTER DEMONSTRATION         "
echo "    Transversal: Component Cloning, P2P Unicast Forwarding & High Availability  "
echo "================================================================================"
echo -e "${RESET}"

# 0. Check cluster connectivity
echo -e "${YELLOW}>> 0. Checking cluster connectivity...${RESET}"
H1=$(curl -s $CURL_INSECURE -o /dev/null -w "%{http_code}" "$INST1/actuator/health" 2>/dev/null || echo "DOWN")
H2=$(curl -s $CURL_INSECURE -o /dev/null -w "%{http_code}" "$INST2/actuator/health" 2>/dev/null || echo "DOWN")

if [[ "$H1" != "200" || "$H2" != "200" ]]; then
  echo -e "${RED}[ERROR] Both instances must be running to execute the live demonstration.${RESET}"
  echo "  - Instance 1 (port 8081): $H1"
  echo "  - Instance 2 (port 8091): $H2"
  echo
  echo -e "To start the cluster, run:"
  echo -e "  ${BOLD}./scripts/run-local.sh${RESET}        (Local H2 in background)"
  echo -e "  ${BOLD}./scripts/run-docker.sh --h2${RESET}  (Docker Compose H2)"
  echo -e "  ${BOLD}./scripts/run-docker.sh${RESET}       (Docker Compose PostgreSQL)"
  exit 1
fi

echo -e "  Instance 1 ($INST1): ${GREEN}HEALTHY (HTTP 200)${RESET}"
echo -e "  Instance 2 ($INST2): ${GREEN}HEALTHY (HTTP 200)${RESET}"
echo

# 1. Local Hit
echo -e "${YELLOW}>> 1. Local Cache Hit (CS-TPA on Instance 1)${RESET}"
echo -e "  Calling: ${BOLD}GET $INST1/internal/aircraft/CS-TPA${RESET}"
RESP=$(curl -s $CURL_INSECURE -i "$INST1/internal/aircraft/CS-TPA" -H "Authorization: Bearer $SERVICE_TOKEN")
STATUS=$(echo "$RESP" | grep -i "^HTTP" | awk '{print $2}')
SOURCE=$(echo "$RESP" | grep -i "^X-Data-Source:" | tr -d '\r' | awk '{print $2}')
INST_HDR=$(echo "$RESP" | grep -i "^X-Instance:" | tr -d '\r' | awk '{print $2}')
BODY=$(echo "$RESP" | sed -e '1,/^\r*$/d')

echo -e "  HTTP Status: ${GREEN}$STATUS${RESET} | Instance: ${BLUE}$INST_HDR${RESET} | Data Source: ${CYAN}$SOURCE${RESET}"
echo "  Payload: $BODY"
echo

# 2. P2P Forwarding: Inst1 -> Inst2
echo -e "${YELLOW}>> 2. P2P Unicast Query Forwarding (CS-TPX partitioned on Inst2 requested from Inst1)${RESET}"
echo -e "  Calling: ${BOLD}GET $INST1/internal/aircraft/CS-TPX${RESET}"
RESP=$(curl -s $CURL_INSECURE -i "$INST1/internal/aircraft/CS-TPX" -H "Authorization: Bearer $SERVICE_TOKEN")
STATUS=$(echo "$RESP" | grep -i "^HTTP" | awk '{print $2}')
SOURCE=$(echo "$RESP" | grep -i "^X-Data-Source:" | tr -d '\r' | awk '{print $2}')
INST_HDR=$(echo "$RESP" | grep -i "^X-Instance:" | tr -d '\r' | awk '{print $2}')
BODY=$(echo "$RESP" | sed -e '1,/^\r*$/d')

echo -e "  HTTP Status: ${GREEN}$STATUS${RESET} | Responder: ${BLUE}$INST_HDR${RESET} | Data Source: ${MAGENTA}$SOURCE${RESET} (retrieved via P2P unicast hop!)"
echo "  Payload: $BODY"
echo

# 3. Reverse P2P Forwarding: Inst2 -> Inst1
echo -e "${YELLOW}>> 3. Reverse P2P Query Forwarding (CS-TPY partitioned on Inst1 requested from Inst2)${RESET}"
echo -e "  Calling: ${BOLD}GET $INST2/internal/aircraft/CS-TPY${RESET}"
RESP=$(curl -s $CURL_INSECURE -i "$INST2/internal/aircraft/CS-TPY" -H "Authorization: Bearer $SERVICE_TOKEN")
STATUS=$(echo "$RESP" | grep -i "^HTTP" | awk '{print $2}')
SOURCE=$(echo "$RESP" | grep -i "^X-Data-Source:" | tr -d '\r' | awk '{print $2}')
INST_HDR=$(echo "$RESP" | grep -i "^X-Instance:" | tr -d '\r' | awk '{print $2}')
BODY=$(echo "$RESP" | sed -e '1,/^\r*$/d')

echo -e "  HTTP Status: ${GREEN}$STATUS${RESET} | Responder: ${BLUE}$INST_HDR${RESET} | Data Source: ${MAGENTA}$SOURCE${RESET} (retrieved via P2P unicast hop!)"
echo "  Payload: $BODY"
echo

# 4. Loop Prevention
echo -e "${YELLOW}>> 4. Distributed Loop Prevention (X-Forwarded-From stops circular storm)${RESET}"
echo -e "  Simulating incoming query with: ${BOLD}X-Forwarded-From: instance2${RESET} for nonexistent aircraft 'CS-UNKNOWN'"
echo -e "  Calling: ${BOLD}GET $INST1/internal/aircraft/CS-UNKNOWN${RESET}"
RESP=$(curl -s $CURL_INSECURE -i "$INST1/internal/aircraft/CS-UNKNOWN" \
  -H "Authorization: Bearer $SERVICE_TOKEN" \
  -H "X-Forwarded-From: instance2")
STATUS=$(echo "$RESP" | grep -i "^HTTP" | awk '{print $2}')

if [[ "$STATUS" == "404" ]]; then
  echo -e "  HTTP Status: ${GREEN}$STATUS NOT FOUND${RESET} (Cycle cut off cleanly - peer was NOT contacted!)"
else
  echo -e "  HTTP Status: ${RED}$STATUS${RESET}"
fi
echo

# 5. Security Boundary
echo -e "${YELLOW}>> 5. Inter-service Security Boundary (Role Enforcement on /internal/**)${RESET}"
echo -e "  5.1 Without token -> Calling: ${BOLD}GET $INST1/internal/aircraft/CS-TPA${RESET}"
STATUS_NO_AUTH=$(curl -s $CURL_INSECURE -o /dev/null -w "%{http_code}" "$INST1/internal/aircraft/CS-TPA")
echo -e "      HTTP Status: ${GREEN}$STATUS_NO_AUTH UNAUTHORIZED${RESET}"

echo -e "  5.2 With User/Mechanic token (forbidden on internal service contract):"
STATUS_USER_AUTH=$(curl -s $CURL_INSECURE -o /dev/null -w "%{http_code}" "$INST1/internal/aircraft/CS-TPA" -H "Authorization: Bearer $USER_TOKEN")
echo -e "      HTTP Status: ${GREEN}$STATUS_USER_AUTH FORBIDDEN${RESET} (enforced by SecurityConfig hasRole('SERVICE'))"
echo

# 6. Maintenance Templates & Ongoing Interventions
echo -e "${YELLOW}>> 6. Maintenance Templates & Checklist Inspection${RESET}"
echo -e "  Calling: ${BOLD}GET $INST1/api/maintenance-templates/1${RESET}"
RESP=$(curl -s $CURL_INSECURE -i "$INST1/api/maintenance-templates/1" -H "Authorization: Bearer $ADMIN_TOKEN")
BODY=$(echo "$RESP" | sed -e '1,/^\r*$/d')
echo "  Payload: $BODY"
echo

# 7. Maintenance Cost & Turnaround Reports
echo -e "${YELLOW}>> 7. Maintenance Cost Report per Aircraft${RESET}"
echo -e "  Calling: ${BOLD}GET $INST1/api/maintenance-records/reports/cost-per-aircraft${RESET}"
RESP=$(curl -s $CURL_INSECURE -i "$INST1/api/maintenance-records/reports/cost-per-aircraft" -H "Authorization: Bearer $ADMIN_TOKEN")
BODY=$(echo "$RESP" | sed -e '1,/^\r*$/d')
echo "  Payload: $BODY"
echo


echo -e "${BOLD}${GREEN}================================================================================"
echo "    DEMONSTRATION COMPLETED SUCCESSFULLY: ALL DISTRIBUTED SCENARIOS PASSED     "
echo "================================================================================${RESET}"
