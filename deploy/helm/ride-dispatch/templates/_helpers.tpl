{{/* Common labels. */}}
{{- define "rd.labels" -}}
app.kubernetes.io/part-of: ride-dispatch
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ .Chart.Name }}-{{ .Chart.Version }}
{{- end -}}

{{/* Image of a component: <registry>/<name>:<tag>. */}}
{{- define "rd.image" -}}
{{ .root.Values.image.registry }}/{{ .name }}:{{ .root.Values.image.tag }}
{{- end -}}

{{/* In-cluster addresses of the shared infrastructure. */}}
{{- define "rd.kafka" -}}rd-kafka:9092{{- end -}}
{{- define "rd.redis" -}}rd-redis{{- end -}}
{{- define "rd.postgres" -}}rd-postgres:5432{{- end -}}
