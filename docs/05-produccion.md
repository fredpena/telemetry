# 05 — Arquitectura de Producción: mismo servidor vs. servidor separado

## ¿Por qué separar la telemetría de la aplicación?

En el laboratorio, todo corre en un solo servidor porque es lo más simple para aprender. En producción, esto crea problemas serios:

| Problema | Descripción |
|----------|-------------|
| **Contaminación de recursos** | Loki y Tempo compiten con la app por CPU y memoria |
| **Pérdida de datos al caer la app** | Si el servidor cae, los datos de telemetría del incidente también se pierden |
| **Acceso al post-mortem** | Para investigar una caída necesitas los datos, pero el servidor puede estar inaccesible |
| **Escalabilidad** | El servidor de la app escala horizontalmente; la telemetría necesita su propia estrategia |
| **Seguridad** | Grafana (UI pública) en el mismo server que la app es una superficie de ataque extra |

---

## Arquitectura: mismo servidor (laboratorio)

```
┌──────────────────────────────────────────────┐
│              UN SOLO SERVIDOR                │
│                                              │
│  ┌────────────┐    ┌────────────────────┐   │
│  │ Spring Boot│    │   Stack Telemetría  │   │
│  │   :8080   │───→│  Alloy  :4317/4318 │   │
│  └────────────┘    │  Tempo  :3200      │   │
│        │           │  Loki   :3100      │   │
│        │ scraping  │  Prom.  :9090      │   │
│        └──────────→│  Grafana:3000      │   │
│                    └────────────────────┘   │
└──────────────────────────────────────────────┘

Configuración:
  OTEL_EXPORTER_HOST=localhost
  Alloy: config.alloy (Tempo y Loki locales)
```

**Cuándo usar:** desarrollo local, laboratorios, proyectos pequeños sin SLA.

---

## Arquitectura: servidor separado (producción)

```
┌──────────────────────────────┐    ┌───────────────────────────────────┐
│     SERVIDOR APLICACIÓN      │    │      SERVIDOR TELEMETRÍA           │
│          (IP: 10.0.0.10)     │    │           (IP: 10.0.0.20)         │
│                              │    │                                   │
│  ┌────────────────────┐     │    │  ┌──────────────────────────────┐ │
│  │   Spring Boot      │     │    │  │  Alloy (central) :4317/4318  │ │
│  │   :8080            │─────┼────┼─→│  Tempo           :3200       │ │
│  └────────────────────┘     │    │  │  Loki            :3100       │ │
│         │                   │    │  │  Prometheus      :9090       │ │
│  ┌──────▼─────────────┐     │    │  │  AlertManager    :9093       │ │
│  │  Alloy (agente)    │     │    │  │  Grafana         :3000       │ │
│  │  :4317/:4318       │─────┼────┘  └──────────────────────────────┘ │
│  └────────────────────┘     │                    ▲                    │
│                              │                    │ scraping           │
└──────────────────────────────┘                    │                   │
                                            Prometheus scrape           │
                                            10.0.0.10:8080             │
                                                                       │
└──────────────────────────────────────────────────────────────────────┘
```

**Qué cambia:**
1. La app usa `OTEL_EXPORTER_HOST=10.0.0.20` (IP del servidor de telemetría)
2. Alloy en el servidor de app usa `agent.alloy` (apunta a Alloy central remoto)
3. Prometheus hace scraping a la IP del servidor de app

---

## Cómo migrar de mismo servidor a servidor separado

### Paso 1: Solo cambiar la variable de entorno

En el servidor de la app, cambiar:
```bash
# Antes
OTEL_EXPORTER_HOST=localhost

# Después
OTEL_EXPORTER_HOST=10.0.0.20  # IP del servidor de telemetría
```

Esto es suficiente si no usas Alloy como agente local (la app empuja directo al Alloy central).

### Paso 2 (opcional): Alloy como agente local

Si quieres buffering y recolección de logs de Docker, instalar Alloy en el servidor de la app:

```bash
# Copiar agent.alloy al servidor de la app
scp telemetry/alloy/agent.alloy user@10.0.0.10:~/

# Ejecutar Alloy agente en el servidor de la app
docker run -d \
  --name alloy-agent \
  -v ~/agent.alloy:/etc/alloy/config.alloy \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -p 4317:4317 \
  -p 4318:4318 \
  -e CENTRAL_ALLOY_OTLP_GRPC_ENDPOINT=10.0.0.20:4317 \
  -e CENTRAL_LOKI_PUSH_URL=http://10.0.0.20:3100/loki/api/v1/push \
  -e DEPLOYMENT_ENVIRONMENT=prod \
  grafana/alloy:latest run /etc/alloy/config.alloy
```

La app sigue usando `OTEL_EXPORTER_HOST=localhost` (apunta al Alloy agente local).

### Paso 3: Actualizar Prometheus

En el servidor de telemetría, editar `prometheus.yml`:
```yaml
scrape_configs:
  - job_name: app
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["10.0.0.10:8080"]  # IP del servidor de la app
        labels:
          environment: prod
```

---

## Múltiples instancias de la app

Si tienes 3 instancias (horizontal scaling):

```yaml
# prometheus.yml
scrape_configs:
  - job_name: app
    metrics_path: /actuator/prometheus
    static_configs:
      - targets:
          - "10.0.0.10:8080"  # instancia 1
          - "10.0.0.11:8080"  # instancia 2
          - "10.0.0.12:8080"  # instancia 3
        labels:
          environment: prod
```

Prometheus agrega las métricas de las 3 instancias. Las queries PromQL suman automáticamente:
```promql
# Total de peticiones de TODAS las instancias
sum(rate(http_server_requests_seconds_count{job="app"}[5m]))

# Por instancia individual (label "instance" lo añade Prometheus automáticamente)
sum by (instance) (rate(http_server_requests_seconds_count{job="app"}[5m]))
```

---

## Múltiples ambientes (dev, staging, prod)

El proyecto de producción (clima-call) usa múltiples ambientes en un solo Prometheus:

```yaml
# Enfoque producción: un Prometheus, múltiples environments
scrape_configs:
  - job_name: app
    static_configs:
      - targets: ["dev.empresa.com:8080"]
        labels:
          environment: dev
      - targets: ["staging.empresa.com:8080"]
        labels:
          environment: staging
      - targets: ["prod.empresa.com:8080"]
        labels:
          environment: prod
```

**Ventaja:** un solo Grafana muestra todos los ambientes, con filtro por `environment`.

**Desventaja:** un solo punto de fallo para toda la observabilidad.

**Alternativa enterprise:** un Prometheus por ambiente, federación o Thanos/Cortex para consultas globales.

---

## Retención de datos y costos

| Componente | Retención recomendada | Almacenamiento estimado |
|------------|----------------------|------------------------|
| Prometheus | 15 días | ~50MB/día por 1000 series |
| Tempo | 7 días | ~1GB/día por 1000 trazas/min |
| Loki | 30 días | ~500MB/día por 10K logs/min |
| Grafana | N/A (solo UI) | Mínimo |

**En producción real:** usar almacenamiento en la nube para Loki (S3) y Tempo (S3/GCS) para escalar sin límite.

---

## Seguridad en producción

### Grafana
```bash
# NO usar admin/admin en producción
GF_SECURITY_ADMIN_PASSWORD=<contraseña segura>
GF_AUTH_ANONYMOUS_ENABLED=false

# Usar HTTPS
GF_SERVER_PROTOCOL=https
GF_SERVER_CERT_FILE=/etc/grafana/cert.pem
GF_SERVER_CERT_KEY=/etc/grafana/key.pem
```

### Prometheus
```yaml
# Limitar acceso al scraping solo desde IPs conocidas
web.listen-address: "127.0.0.1:9090"  # Solo acceso local (con reverse proxy)
```

### OTLP (Alloy)
```alloy
# En producción: habilitar autenticación en el receptor OTLP
otelcol.receiver.otlp "app" {
  http {
    endpoint = "0.0.0.0:4318"
    # TLS y autenticación en producción
  }
}
```

### Regla general
- Grafana: acceso web externo (HTTPS + autenticación)
- Prometheus, Loki, Tempo, Alloy: acceso interno solo (no exponer puertos al público)
- Usar un reverse proxy (nginx, Caddy) con autenticación básica o SSO

---

## Checklist de observabilidad para producción

### Métricas
- [ ] Los 4 Golden Signals configurados (Latency, Traffic, Errors, Saturation)
- [ ] Tags `application` y `environment` en todas las métricas
- [ ] Histogramas con percentiles para latencia
- [ ] Alertas con `for` adecuado (mínimo 2 minutos)
- [ ] AlertManager con receptor real (email/Slack)
- [ ] Retención de Prometheus ≥ 15 días

### Trazas
- [ ] Sampling configurado correctamente (5-10% en prod)
- [ ] Propagación de contexto verificada en todas las llamadas externas
- [ ] Correlación con logs (traceId en logs)
- [ ] Retención de Tempo ≥ 7 días

### Logs
- [ ] Logs estructurados (no texto libre)
- [ ] Niveles correctos (no DEBUG en producción)
- [ ] traceId en cada línea de log
- [ ] Retención de Loki ≥ 30 días
- [ ] Sin datos sensibles en logs (PII, contraseñas, tokens)

### Dashboards
- [ ] Dashboard de salud del servicio (error rate, latencia, disponibilidad)
- [ ] Dashboard de negocio (métricas custom)
- [ ] Dashboard unificado (métricas + trazas + logs en una vista)
- [ ] Runbooks enlazados desde las alertas

---

## Laboratorio 05 — Simulación de servidor separado

En este ejercicio simularás el escenario de servidor separado usando solo variables de entorno.

### Paso 1: Entender el flujo actual

```bash
# Ver adónde está enviando la app sus trazas
curl http://localhost:8080/actuator/info
# O ver la configuración activa
grep -A 5 "OTEL_EXPORTER_HOST" src/main/resources/application.yml
```

### Paso 2: Verificar que Alloy recibe los datos

```bash
# Ver métricas de Alloy (cuántas trazas y logs ha recibido)
curl http://localhost:12345/metrics | grep otelcol_receiver_accepted
```

### Paso 3: Ver el UI de diagnóstico de Alloy

1. Ir a `http://localhost:12345`
2. Observar: componentes activos, pipelines de datos, errores

### Paso 4: Simular separación de servidor con hosts alternativos

En el archivo `docker-compose.yml`, el servicio `app` (si está descomentado) usaría:
```yaml
environment:
  OTEL_EXPORTER_HOST: alloy  # nombre del servicio Docker = hostname interno
```

Desde el host (fuera de Docker), la app usa:
```bash
OTEL_EXPORTER_HOST=localhost  # localhost en el host apunta al puerto 4318 mapeado de Alloy
```

**Pregunta:** ¿Qué cambiarías si la app estuviera en `10.0.0.50` y Alloy en `10.0.0.100`?

### Paso 5: Probar resiliencia

```bash
# Detener Alloy mientras la app sigue corriendo
docker stop alloy

# Generar tráfico
for i in {1..10}; do
  curl -s -X POST "http://localhost:8080/api/orders?productId=PROD-001"
done

# ¿Qué pasa con las trazas y logs? ¿Y con las métricas?
docker start alloy
```

**Observa y reflexiona:**
- ¿Se pierden las métricas durante el downtime de Alloy?
- ¿Se pierden las trazas?
- ¿Por qué las métricas son más resilientes que las trazas en este escenario?

### Preguntas de reflexión

1. ¿Por qué los logs se pierden si Alloy cae pero las métricas no?
2. Tienes 5 servidores de app y 1 servidor de telemetría. ¿Necesitas 5 Prometheus o 1?
3. ¿Por qué en producción NO se expone el puerto 9090 de Prometheus al internet?
4. En un sistema de microservicios con 20 servicios, ¿cómo organizarías los dashboards de Grafana?

---

← Anterior: [04 — Alertas](./04-alertas.md)
