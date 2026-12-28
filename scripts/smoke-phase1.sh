#!/usr/bin/env bash
# End-to-end smoke test for Phase 1, through the API gateway, against running services and infrastructure.
#
#   docker compose -f infra/docker-compose.yml up -d
#   ./gradlew :services:user-service:bootRun   # (each in its own terminal; bootRun uses the 'local' profile)
#   ./gradlew :services:trip-service:bootRun
#   ./gradlew :services:pricing-service:bootRun   # quotes (Phase 5: rides are requested with a signed quote)
#   ./gradlew :services:api-gateway:bootRun
#   scripts/smoke-phase1.sh
#
# Requires: curl, python3. Exits non-zero on the first failed check.
set -euo pipefail

GW="${GATEWAY_URL:-http://localhost:8080}"
RUN="$(date +%s)-$RANDOM"
PASS=0

STATUS=""; BODY=""; HEADERS=""
call() { # METHOD PATH TOKEN BODY [HEADER...]
  local method=$1 path=$2 token=$3 body=$4; shift 4
  local args=(-s -X "$method" "$GW$path" -D /tmp/rd-smoke-headers -o /tmp/rd-smoke-body -w '%{http_code}')
  [[ -n "$token" ]] && args+=(-H "Authorization: Bearer $token")
  [[ -n "$body" ]] && args+=(-H 'Content-Type: application/json' --data "$body")
  for h in "$@"; do args+=(-H "$h"); done
  STATUS=$(curl "${args[@]}")
  BODY=$(cat /tmp/rd-smoke-body)
  HEADERS=$(tr -d '\r' < /tmp/rd-smoke-headers)
}
field() { python3 -c "import sys,json; d=json.loads(sys.argv[1]); print(eval('d'+sys.argv[2]))" "$BODY" "$1"; }
header() { printf '%s\n' "$HEADERS" | awk -v h="$(echo "$1" | tr 'A-Z' 'a-z')" -F': ' 'tolower($1)==h {print $2}'; }
check() { # DESCRIPTION CONDITION...
  local description=$1; shift
  if "$@"; then PASS=$((PASS + 1)); echo "  ok   $description"; else
    echo "  FAIL $description"; echo "       status=$STATUS body=$BODY"; exit 1; fi
}
is() { [[ "$1" == "$2" ]]; }

echo "Phase 1 smoke test against $GW"

echo "-- accounts"
RIDER_EMAIL="rider-$RUN@example.com"
call POST /api/v1/auth/signup "" "{\"role\":\"RIDER\",\"name\":\"Smoke Rider\",\"email\":\"$RIDER_EMAIL\",\"phone\":\"+9198$(printf '%08d' $((RANDOM * RANDOM % 100000000)))\",\"password\":\"correct-horse-battery\"}"
check "rider signs up (201)" is "$STATUS" 201
call POST /api/v1/auth/login "" "{\"email\":\"$RIDER_EMAIL\",\"password\":\"correct-horse-battery\"}"
check "rider logs in (200)" is "$STATUS" 200
RIDER_TOKEN=$(field "['access_token']"); RIDER_REFRESH=$(field "['refresh_token']")
call GET /api/v1/users/me "$RIDER_TOKEN" ""
check "GET /users/me returns the rider" is "$(field "['email']")" "$RIDER_EMAIL"

DRIVER_EMAIL="driver-$RUN@example.com"
call POST /api/v1/auth/signup "" "{\"role\":\"DRIVER\",\"name\":\"Smoke Driver\",\"email\":\"$DRIVER_EMAIL\",\"phone\":\"+9197$(printf '%08d' $((RANDOM * RANDOM % 100000000)))\",\"password\":\"correct-horse-battery\",\"vehicle\":{\"type\":\"ECONOMY\",\"plate\":\"KA$(printf '%08d' $((RANDOM * RANDOM % 100000000)))\"}}"
check "driver signs up with a vehicle (201)" is "$STATUS" 201
call POST /api/v1/auth/login "" "{\"email\":\"$DRIVER_EMAIL\",\"password\":\"correct-horse-battery\"}"
DRIVER_TOKEN=$(field "['access_token']")

echo "-- quotes and rides"
TRIP='{"pickup":{"lat":12.9756,"lng":77.6066},"dropoff":{"lat":12.9352,"lng":77.6245},"vehicleType":"ECONOMY"}'
quote() { call POST /api/v1/quotes "$RIDER_TOKEN" "$TRIP"; RIDE="{\"quote\":\"$(field "['quote']")\"}"; }
quote
check "rider gets a signed quote with an INR fare" is "$STATUS/$(field "['fare']['currency']")" "200/INR"
call POST /api/v1/rides "" "$RIDE" "Idempotency-Key: smoke-$RUN-1"
check "no token -> 401 at the gateway" is "$STATUS" 401
call POST /api/v1/rides "$DRIVER_TOKEN" "$RIDE" "Idempotency-Key: smoke-$RUN-1"
check "driver cannot request a ride (403)" is "$STATUS" 403
call POST /api/v1/rides "$RIDER_TOKEN" "$RIDE" "Idempotency-Key: smoke-$RUN-1"
check "rider requests a ride (202)" is "$STATUS" 202
RIDE_ID=$(field "['id']")
check "ride is SEARCHING with an INR estimate" is "$(field "['status']")/$(field "['estimatedFare']['currency']")" "SEARCHING/INR"
call POST /api/v1/rides "$RIDER_TOKEN" "$RIDE" "Idempotency-Key: smoke-$RUN-1"
check "retry with same key replays the same ride" is "$(field "['id']")/$(header Idempotent-Replayed)" "$RIDE_ID/true"
call POST /api/v1/rides "$RIDER_TOKEN" "$RIDE" "Idempotency-Key: smoke-$RUN-2"
check "second active ride -> 409 RIDE_ALREADY_ACTIVE" is "$STATUS/$(field "['code']")" "409/RIDE_ALREADY_ACTIVE"
call GET "/api/v1/rides/$RIDE_ID" "$RIDER_TOKEN" ""
check "rider reads the ride" is "$STATUS" 200
call POST "/api/v1/rides/$RIDE_ID/cancel" "$RIDER_TOKEN" '{"reason":"smoke test"}'
check "rider cancels (CANCELLED)" is "$(field "['status']")" "CANCELLED"
call POST /api/v1/rides "$RIDER_TOKEN" "$RIDE" "Idempotency-Key: smoke-$RUN-3"
check "a quote buys one ride -> 409 QUOTE_ALREADY_USED" is "$STATUS/$(field "['code']")" "409/QUOTE_ALREADY_USED"
quote
call POST /api/v1/rides "$RIDER_TOKEN" "${RIDE/\"quote\":\"q1/\"quote\":\"q1x}" "Idempotency-Key: smoke-$RUN-4"
check "a tampered quote -> 422 INVALID_QUOTE" is "$STATUS/$(field "['code']")" "422/INVALID_QUOTE"
call POST /api/v1/rides "$RIDER_TOKEN" "$RIDE" "Idempotency-Key: smoke-$RUN-3"
check "after cancelling, a new ride is accepted" is "$STATUS" 202
call GET "/api/v1/riders/me/rides?limit=10" "$RIDER_TOKEN" ""
check "history lists both rides, newest first" is "$(field "[\"items\"].__len__()")/$(field "['items'][1]['id']")" "2/$RIDE_ID"

echo "-- sessions and edge"
call POST /api/v1/auth/refresh "" "{\"refreshToken\":\"$RIDER_REFRESH\"}"
check "refresh rotates the token" is "$STATUS" 200
call POST /api/v1/auth/refresh "" "{\"refreshToken\":\"$RIDER_REFRESH\"}"
check "replaying the old refresh token -> 401" is "$STATUS" 401
call GET /api/v1/unknown "$RIDER_TOKEN" ""
check "unknown route -> 404 problem+json" is "$STATUS/$(header Content-Type | cut -d';' -f1)" "404/application/problem+json"

echo "PASSED: $PASS checks"
