# 04 — Alertas con Prometheus y AlertManager

## ¿Qué es una alerta?

Una alerta es una **notificación automática** que se dispara cuando una métrica viola un umbral definido durante un período de tiempo. Las alertas son el puente entre la observabilidad pasiva (dashboards) y la respuesta activa (incidentes).

```
Prometheus evalúa la regla cada 15s
    │
    ├── condición FALSA → estado: inactive
    │
    └── condición VERDADERA →
            ├── < "for" time → estado: pending
            └── ≥ "for" time → estado: firing
                                    │
                                    └── AlertManager → notificación
```

---

## Anatomía de una regla de alerta

```yaml
# prometheus/rules/app-alerts.yml

groups:
  - name: infraestructura          # Nombre del grupo de alertas
    rules:
      - alert: HighErrorRate       # Nombre de la alerta (único)
        
        expr: |                    # Expresión PromQL — debe ser > 0 para activarse
          (
            sum(rate(http_server_requests_seconds_count{status=~"5.."}[5m]))
            /
            clamp_min(sum(rate(http_server_requests_seconds_count[5m])), 0.001)
          ) > 0.05
        
        for: 2m                    # Debe cumplirse durante 2 minutos continuos
                                   # Evita "flapping" (alertas que entran y salen)
        
        labels:                    # Etiquetas para enrutamiento en AlertManager
          severity: warning
          service: monitoring-demo
        
        annotations:               # Texto descriptivo para el equipo
          summary: "Tasa de errores HTTP superior al 5%"
          description: "La tasa de 5xx supera el 5% en los últimos 5 minutos."
```

### El campo `for` es crítico

```
Sin "for":
  Error en 1 petición → alerta dispara → 1 segundo después se recupera → alerta se va
  → Notificación inútil, "flapping"

Con "for: 2m":
  Error rate > 5% durante menos de 2 min → pending (no notifica)
  Error rate > 5% durante 2 min continuos → firing (notifica)
  → Solo alertas reales llegan al equipo
```

---

## AlertManager: gestión y enrutamiento de alertas

Prometheus **detecta** las alertas. AlertManager las **gestiona**.

```
Prometheus ──alertas──→ AlertManager
                              │
                    ┌─────────┼──────────┐
                    │         │          │
                 email      Slack    PagerDuty
                (crítico) (warning) (on-call)
```

### Conceptos de AlertManager

**Routing (enrutamiento):** árbol de reglas que decide qué receptor recibe qué alerta según sus labels.

**Grouping (agrupación):** combina múltiples alertas relacionadas en un solo mensaje.
```yaml
group_by: ["alertname", "service"]
# "AppDown" del servicio A y "AppDown" del servicio B → 1 mensaje
```

**Silencing:** suprimir alertas temporalmente durante mantenimiento.
```bash
# Silenciar todas las alertas del servicio durante 2 horas
amtool silence add service="monitoring-demo" --duration=2h --comment="Deploy en progreso"
```

**Inhibition:** cuando hay una alerta crítica, suprimir las advertencias relacionadas.
```yaml
inhibit_rules:
  - source_matchers: [severity = critical]
    target_matchers: [severity = warning]
    equal: [service]
# Si "AppDown" (critical) está activo, suprimir "HighLatency" (warning) del mismo servicio
```

---

## Diseño de alertas: qué NO hacer

### Demasiadas alertas → alerta fatigue

Si el equipo recibe 200 alertas por día, aprende a ignorarlas. Cuando llega la real, también la ignoran.

**Regla:** cada alerta debe:
1. Requerir acción inmediata
2. Tener un runbook claro
3. Poder ser atendida en horario de trabajo (o despertar a alguien si es crítica)

### Alertar sobre síntomas, no sobre causas

```
Mal: "CPU > 90% por 5 minutos"          → causa (puede no impactar al usuario)
Bien: "Error rate > 5% por 2 minutos"   → síntoma (usuario afectado)
Bien: "Latencia P95 > 1s por 5 minutos" → síntoma (usuario afectado)
```

Un usuario no experimenta la CPU alta. Experimenta errores y latencia.

### El peligro de los umbrales estáticos

```
"Alertar si requests/s < 100"  ← ¿Y si hay mantenimiento programado?
"Alertar si CPU > 90%"        ← ¿Y durante el batch nocturno?
```

Mejor: alertas basadas en cambios relativos (anomaly detection) o en SLOs.

---

## SLO-based alerting: el enfoque moderno

En lugar de alertar sobre métricas individuales, alertar sobre el **presupuesto de error** del SLO.

```
SLO: 99.9% de disponibilidad en 30 días
Error budget: 0.1% = 43.2 minutos de downtime en 30 días

Burn rate: ¿a qué velocidad se está consumiendo el presupuesto?
  burn_rate = actual_error_rate / slo_error_rate
  
  burn_rate = 1 → se consume el presupuesto exactamente en 30 días (bien)
  burn_rate = 10 → se consume en 3 días (despertar a alguien)
  burn_rate = 100 → se consume en 7.2 horas (incidente P0)
```

Este enfoque lo describen en detalle los libros de Google SRE.

---

## Las alertas de este proyecto explicadas

### AppDown (critical)
```yaml
expr: up{job="app"} == 0
for: 1m
```
`up` es una métrica generada por Prometheus: vale 1 si el target responde, 0 si no. Si la app no responde durante 1 minuto, alerta crítica.

### HighErrorRate (warning)
```yaml
expr: |
  (
    sum(rate(http_server_requests_seconds_count{status=~"5.."}[5m]))
    /
    clamp_min(sum(rate(http_server_requests_seconds_count[5m])), 0.001)
  ) > 0.05
```
`clamp_min(..., 0.001)` evita la división por cero cuando no hay tráfico.  
`> 0.05` = más del 5% de las peticiones son errores 5xx.

### HighLatencyP95 (warning)
```yaml
expr: |
  histogram_quantile(
    0.95,
    sum(rate(http_server_requests_seconds_bucket[5m])) by (le, uri)
  ) > 1.0
```
P95 > 1 segundo: el 5% más lento de los usuarios espera más de 1 segundo.

---

## Laboratorio 04 — Alertas

### Paso 1: Ver el estado de las alertas

1. Ir a `http://localhost:9090` (Prometheus UI)
2. Click en **Alerts** (menú superior)

Deberías ver tus reglas. Estado: `inactive` (sin tráfico todavía).

### Paso 2: Disparar la alerta de error rate

```bash
# Generar errores de forma continua durante 3 minutos
for i in {1..180}; do
  curl -s http://localhost:8080/api/orders/error > /dev/null || true
  sleep 1
done &

# También algo de tráfico normal (para que el ratio tenga sentido)
for i in {1..180}; do
  curl -s -X POST "http://localhost:8080/api/orders?productId=PROD-001" > /dev/null
  sleep 1
done &
```

En Prometheus → Alerts, observa la alerta `HighErrorRate` cambiar de `inactive` a `pending` a `firing`.

**Pregunta:** ¿Cuánto tiempo tarda en pasar de `pending` a `firing`? ¿Por qué?

### Paso 3: Ver la alerta en AlertManager

1. Ir a `http://localhost:9093` (AlertManager UI)
2. Ver la alerta activa con sus labels y annotations

### Paso 4: Evaluar una expresión de alerta manualmente

En Prometheus → **Graph**, ejecuta la expr de la alerta:
```promql
(
  sum(rate(http_server_requests_seconds_count{status=~"5.."}[5m]))
  /
  clamp_min(sum(rate(http_server_requests_seconds_count[5m])), 0.001)
)
```

**Observa:** el valor numérico. ¿Está por encima de 0.05 (5%)?

### Paso 5: Disparar la alerta de latencia

```bash
# Generar muchas peticiones lentas
for i in {1..50}; do
  curl -s http://localhost:8080/api/orders/slow > /dev/null &
done
wait
```

Busca en Prometheus la alerta `HighLatencyP95`.

### Paso 6: Ver alertas en Grafana

1. Ir a `http://localhost:3000`
2. Menú izquierdo → **Alerting** → **Alert rules**

Grafana muestra el estado de todas las reglas de Prometheus.

### Paso 7: Crear tu propia regla de alerta

Edita [`telemetry/prometheus/rules/app-alerts.yml`](../telemetry/prometheus/rules/app-alerts.yml) y añade:

```yaml
- alert: OrderProcessingVerySlowP99
  expr: |
    histogram_quantile(
      0.99,
      sum(rate(demo_order_processing_seconds_bucket[5m])) by (le)
    ) > 0.45
  for: 1m
  labels:
    severity: info
    service: monitoring-demo
  annotations:
    summary: "P99 de procesamiento de pedidos superior a 450ms"
    description: "El percentil 99 del tiempo de procesamiento supera 450ms."
```

Recarga la configuración de Prometheus sin reiniciar:
```bash
curl -X POST http://localhost:9090/-/reload
```

### Preguntas de reflexión

1. ¿Por qué se usa `clamp_min(..., 0.001)` en la expresión de error rate en lugar de `/`?
2. Si configuras `for: 0s`, ¿qué problema puede ocurrir con una app que tiene tráfico variable?
3. Tienes una alerta que dispara 50 veces al día pero nadie la atiende. ¿Qué harías?
4. ¿Cuál es la diferencia entre silenciar una alerta y eliminar la regla?
5. Si tu SLO es 99.5% de uptime en 30 días, ¿cuántos minutos de downtime tienes de presupuesto?

---

← Anterior: [03 — Logs](./03-logs.md) | → Siguiente: [05 — Arquitectura de Producción](./05-produccion.md)
