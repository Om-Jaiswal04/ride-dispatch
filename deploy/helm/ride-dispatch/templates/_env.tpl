{{/*
Per-service environment. Values with defaults in application.yml use those placeholders (DB_URL, REDIS_HOST, ...);
everything else uses Spring's relaxed binding (rd.services.trip-service-url -> RD_SERVICES_TRIPSERVICEURL).
Secrets come from .Values.existingSecret; nothing secret is templated.
*/}}
{{- define "rd.secretEnv" -}}
- name: {{ .env }}
  valueFrom:
    secretKeyRef: { name: {{ .root.Values.existingSecret }}, key: {{ .key }} }
{{- end -}}

{{- define "rd.env" -}}
{{- $root := .root -}}
{{- $name := .name -}}
- { name: KAFKA_BOOTSTRAP_SERVERS, value: {{ include "rd.kafka" $root | quote }} }
- { name: REDIS_HOST, value: {{ include "rd.redis" $root | quote }} }
- { name: JWK_SET_URI, value: "http://user-service:8081/.well-known/jwks.json" }
{{- if eq $name "user-service" }}
- { name: DB_URL, value: "jdbc:postgresql://{{ include "rd.postgres" $root }}/users_db" }
- { name: DB_USERNAME, value: user_service }
- { name: DB_PASSWORD, value: user_service }
- { name: RD_AUTH_SIGNINGKEY_PRIVATEKEYPATH, value: /var/run/secrets/rd/signing-key.pem }
{{ include "rd.secretEnv" (dict "root" $root "env" "DISPATCH_CLIENT_SECRET" "key" "dispatch-client-secret") }}
- { name: RD_AUTH_CLIENTS_0_ID, value: dispatch-service }
- { name: RD_AUTH_CLIENTS_0_SECRET, value: "{noop}$(DISPATCH_CLIENT_SECRET)" }
- { name: RD_AUTH_CLIENTS_0_ROLES_0, value: DISPATCHER }
- { name: RD_AUTH_BOOTSTRAPOPERATOR_NAME, value: {{ $root.Values.bootstrapOperator.name | quote }} }
- { name: RD_AUTH_BOOTSTRAPOPERATOR_EMAIL, value: {{ $root.Values.bootstrapOperator.email | quote }} }
- { name: RD_AUTH_BOOTSTRAPOPERATOR_PHONE, value: {{ $root.Values.bootstrapOperator.phone | quote }} }
{{ include "rd.secretEnv" (dict "root" $root "env" "RD_AUTH_BOOTSTRAPOPERATOR_PASSWORD" "key" "operator-password") }}
{{- end }}
{{- if or (eq $name "trip-service") (eq $name "pricing-service") }}
- { name: RD_QUOTES_ACTIVEKEYID, value: k8s }
{{ include "rd.secretEnv" (dict "root" $root "env" "RD_QUOTES_KEYS_K8S" "key" "quote-key") }}
{{- end }}
{{- if eq $name "trip-service" }}
- { name: DB_URL, value: "jdbc:postgresql://{{ include "rd.postgres" $root }}/trips_db" }
- { name: DB_USERNAME, value: trip_service }
- { name: DB_PASSWORD, value: trip_service }
{{- end }}
{{- if eq $name "pricing-service" }}
- { name: KAFKA_STREAMS_STATE_DIR, value: /tmp/kafka-streams }
{{- end }}
{{- if eq $name "payment-service" }}
- { name: DB_URL, value: "jdbc:postgresql://{{ include "rd.postgres" $root }}/payments_db" }
- { name: DB_USERNAME, value: payment_service }
- { name: DB_PASSWORD, value: payment_service }
- { name: PSP_BASE_URL, value: "http://mock-psp:{{ $root.Values.mockPsp.port }}" }
{{ include "rd.secretEnv" (dict "root" $root "env" "PSP_API_KEY" "key" "psp-api-key") }}
{{- end }}
{{- if eq $name "api-gateway" }}
- { name: RD_SERVICES_USERSERVICEURL, value: "http://user-service:8081" }
- { name: RD_SERVICES_TRIPSERVICEURL, value: "http://trip-service:8082" }
- { name: RD_SERVICES_LOCATIONSERVICEURL, value: "http://location-service:8084" }
- { name: RD_SERVICES_DISPATCHSERVICEURL, value: "http://dispatch-service:8086" }
- { name: RD_SERVICES_PRICINGSERVICEURL, value: "http://pricing-service:8087" }
- { name: RD_SERVICES_PAYMENTSERVICEURL, value: "http://payment-service:8089" }
# The ingress controller's pods (k3s pod network): only their X-Forwarded-For is trusted for client addresses.
- { name: RD_TRUSTED_PROXIES, value: '10\.42\.\d+\.\d+' }
{{- end }}
{{- if eq $name "dispatch-service" }}
- { name: TRIP_SERVICE_URL, value: "http://trip-service:8082" }
- { name: TOKEN_URL, value: "http://user-service:8081/api/v1/auth/token" }
{{ include "rd.secretEnv" (dict "root" $root "env" "DISPATCH_CLIENT_SECRET" "key" "dispatch-client-secret") }}
{{- end }}
{{- end -}}
