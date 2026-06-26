# 02 — Trazas Distribuidas con OpenTelemetry y Tempo

## ¿Qué es una traza distribuida?

Una traza representa el **viaje completo de una petición** a través de un sistema. Cada operación individual dentro de ese viaje se llama **span**.

```
Petición: POST /api/orders
│
└── Span: OrderController.createOrder          [0ms → 320ms]
    │
    ├── Span: OrderService.createOrder         [5ms → 315ms]
    │   │
    │   └── Span: OrderService.processOrder   [10ms → 305ms]
    │           (latencia de negocio: 295ms)
    │
    └── Span: HTTP Response                    [316ms → 320ms]
```

Esta representación se llama **gantt chart de trazas** y es la vista principal en Grafana Tempo.

---

## Modelo de datos: Trace, Span, Context

### Trace
Una traza agrupa todos los spans de una petición. Se identifica con un `traceId` único (128 bits / 32 hex chars):

```
traceId: 4bf92f3577b34da6a3ce929d0e0e4736
```

### Span
Un span representa una operación individual. Contiene:

| Campo | Descripción | Ejemplo |
|-------|-------------|---------|
| `spanId` | Identificador del span (64 bits) | `00f067aa0ba902b7` |
| `parentSpanId` | Span padre (null si es raíz) | `a3ce929d0e0e4736` |
| `name` | Nombre de la operación | `POST /api/orders` |
| `startTime` | Timestamp de inicio | `2025-06-23T10:00:00.000Z` |
| `duration` | Duración en ms/ns | `320ms` |
| `status` | OK / ERROR / UNSET | `OK` |
| `attributes` | Metadatos clave-valor | `http.method=POST` |
| `events` | Eventos dentro del span | excepción capturada |

### Context Propagation
Cuando la petición cruza un límite (HTTP, mensaje, etc.), el contexto se propaga en los headers:

```
W3C TraceContext (estándar):
  traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01

Formato: versión-traceId-spanId-flags
```

Spring Boot con `spring-boot-starter-opentelemetry` propaga esto automáticamente en todas las llamadas HTTP salientes.

---

## OpenTelemetry (OTel): el estándar abierto

OpenTelemetry es un estándar **neutral de proveedor** para la instrumentación de observabilidad. Surgió de la fusión de OpenTracing y OpenCensus (2019).

```
┌─────────────────────────────────────────────────────────────┐
│                    OpenTelemetry                             │
│                                                             │
│  API          SDK           OTLP              Backends      │
│  ────         ────          ────              ────────      │
│  Código de    Implementa    Protocolo de      Jaeger        │
│  instrumenta  la API        transporte        Zipkin        │
│  ción         (buffers,     (gRPC/HTTP)       Tempo         │
│  (anotaciones exportadores,                   DataDog       │
│  spans, etc.) samplers)                       NewRelic      │
│                                               Honeycomb     │
└─────────────────────────────────────────────────────────────┘
```

**Beneficio clave:** cambias de Tempo a Jaeger sin tocar el código de la app. Solo cambias el exportador.

### Auto-instrumentación en Spring Boot

`spring-boot-starter-opentelemetry` instrumenta automáticamente:
- Peticiones HTTP entrantes y salientes
- JDBC (queries a base de datos)
- Mensajería (Kafka, RabbitMQ)
- Schedulers y tareas asíncronas
- Cache (Redis, Caffeine)

**No necesitas escribir código** para obtener trazas de estos componentes.

---

## Sampling: el control del volumen

En producción, registrar el 100% de las trazas es inviable (costo, almacenamiento). El **sampling** controla qué porcentaje se retiene.

### Tipos de sampling

```
Head-based sampling (más común):
  La decisión de muestrear se toma AL INICIO del span raíz.
  
  Probabilístico: cada petición tiene una probabilidad fija de ser muestreada
    probability: 0.1  → 10% de las peticiones se registran
  
  Rate limiting: X trazas por segundo como máximo

Tail-based sampling (avanzado):
  La decisión se toma AL FINAL, cuando se conoce el resultado.
  Permite retener siempre los errores aunque el sampling sea bajo.
  Implementado en el colector (Alloy/OTel Collector).
```

### Configuración en este proyecto

```yaml
# application.yml
management:
  tracing:
    sampling:
      probability: 1.0  # 100% — solo para desarrollo/laboratorio
```

**En producción:**
```yaml
probability: 0.05  # 5% — suficiente para la mayoría de sistemas
```

Con el sampling por defecto, **los errores siempre se retienen** gracias a las capacidades de tail-based sampling de Alloy.

---

## Correlación: de métrica a traza a log

La observabilidad real viene de poder **navegar entre señales**:

```
1. Dashboard → métrica anómala (error rate alto en /api/orders)
   ↓
2. Prometheus Exemplars → click en punto de la gráfica → traza en Tempo
   ↓  
3. Tempo → ver gantt chart de la petición que falló
   ↓
4. Tempo → click en "View Logs" → logs de Loki filtrados por traceId
   ↓
5. Loki → ver el mensaje de error exacto con el stack trace
```

Esta correlación se configura en Grafana (`datasources.yml`) y requiere:
1. Métricas con **exemplars** (Prometheus → Tempo)
2. Logs con **traceId** (Loki → Tempo via derived fields)
3. Trazas con **service.name** (Tempo → Loki via tracesToLogs)

En los logs de Spring Boot + OTel, el traceId aparece automáticamente:
```
2025-06-23T10:00:00 INFO  [monitoring-demo,4bf92f3577b34da6a3ce929d0e0e4736,00f067aa0ba902b7] OrderService - Pedido creado
```

---

## TraceQL: el lenguaje de consulta de Tempo

```traceql
# Todas las trazas del servicio
{resource.service.name="monitoring-demo"}

# Trazas lentas (más de 500ms de duración total)
{resource.service.name="monitoring-demo" && duration>500ms}

# Trazas con errores
{resource.service.name="monitoring-demo" && status=error}

# Por endpoint específico
{resource.service.name="monitoring-demo" && span.http.route="/api/orders/slow"}

# Trazas del último minuto con error en un span específico
{span.http.status_code>=500} | select(span.http.url, span.http.method)
```

---

## OTLP: el protocolo de transporte

OTLP (OpenTelemetry Protocol) es el formato estándar para transportar trazas, métricas y logs.

```
Formatos disponibles:
  OTLP/gRPC  → puerto 4317 (más eficiente, multiplexado)
  OTLP/HTTP  → puerto 4318 (más compatible con firewalls)

Encoding:
  Protocol Buffers (binario, comprimido) — por defecto
  JSON — disponible para debugging
```

En `application.yml`:
```yaml
management.otlp:
  tracing:
    export:
      endpoint: http://localhost:4318/v1/traces  # OTLP HTTP
```

Para gRPC (más eficiente):
```yaml
      endpoint: http://localhost:4317  # OTLP gRPC (sin path)
```

---

## Laboratorio 02 — Trazas

### Paso 1: Generar una traza

```bash
# Crear un pedido (genera una traza completa)
curl -v -X POST "http://localhost:8080/api/orders?productId=PROD-001"

# En los logs de la app, observa el traceId:
# [monitoring-demo,<traceId>,<spanId>]
```

### Paso 2: Ver la traza en Tempo

1. Ir a `http://localhost:3000`
2. En el menú: **Explore** → seleccionar data source **Tempo**
3. En **Search**: Service Name = `monitoring-demo`
4. Click en **Run query**
5. Click en cualquier traza para ver el gantt chart

**Observa:** ¿Cuántos spans tiene una petición simple? ¿Qué operaciones se instrumentaron automáticamente?

### Paso 3: Comparar traza normal vs. lenta

```bash
# Traza normal
curl -X POST "http://localhost:8080/api/orders?productId=PROD-001"

# Traza lenta
curl http://localhost:8080/api/orders/slow
```

En Tempo, busca con:
```traceql
{resource.service.name="monitoring-demo" && duration>500ms}
```

**Observa:** ¿En qué span está el tiempo extra? ¿Controller o Service?

### Paso 4: Traza de error

```bash
curl http://localhost:8080/api/orders/error
```

En Tempo:
```traceql
{resource.service.name="monitoring-demo" && status=error}
```

**Observa:** ¿El span de error tiene información sobre la excepción? ¿Qué `status` tiene?

### Paso 5: Correlación traza → log

1. Encuentra una traza en Tempo
2. Copia el `traceId`
3. Ve a **Explore** → **Loki**
4. Busca: `{service_name="monitoring-demo"} | traceId="<el traceId copiado>"`

**Observa:** ¿Puedes ver los logs exactos de esa petición específica?

### Paso 6: Navegar desde métrica a traza

1. Ve a **Explore** → **Prometheus**
2. Ejecuta: `rate(http_server_requests_seconds_count{application="monitoring-demo"}[1m])`
3. Cambia la vista a **Exemplars** (hay un toggle en la parte superior del panel)
4. Click en un punto de la gráfica → debería abrir la traza en Tempo

### Preguntas de reflexión

1. ¿Por qué el `traceId` de una petición HTTP aparece en todos los logs de esa petición? ¿Cómo llega ahí?
2. Si tienes 1000 req/s y sampling del 10%, ¿cuántas trazas por segundo se guardan? ¿Es suficiente para detectar errores?
3. ¿Qué información da el gantt chart que NO puedes obtener de las métricas?
4. ¿Cómo funciona la propagación del traceId cuando la app llama a una API externa?

---

← Anterior: [01 — Métricas](./01-metricas.md) | → Siguiente: [03 — Logs con Loki](./03-logs.md)
