# 01 — Métricas con Prometheus y Micrometer

## ¿Qué es una métrica?

Una métrica es una **medición numérica capturada en el tiempo**. A diferencia de los logs (texto libre) o las trazas (evento individual), las métricas son **agregadas**: representan el estado de un sistema a lo largo del tiempo, no una sola petición.

```
Tiempo →
  t=0s   t=15s  t=30s  t=45s  ...
   │      │      │      │
   5      8      3      12      ← valores de una métrica (ej: req/s)
```

---

## Tipos de métricas en Prometheus

### Counter
Solo sube. Nunca baja (excepto reinicio). Cuenta ocurrencias acumuladas.

```
demo_orders_created_total = 1247  (desde el inicio del proceso)
```

**Cuándo usar:** eventos que se acumulan — peticiones, errores, bytes enviados.

**Error común:** usar counter cuando quieres un gauge. Un counter nunca puede representar "cuántos usuarios están conectados ahora".

**Query útil:** no uses el valor absoluto, usa `rate()`:
```promql
rate(demo_orders_created_total[5m])  # pedidos por segundo en los últimos 5 minutos
```

---

### Gauge
Sube y baja. Representa un valor en un momento dado.

```
jvm_memory_used_bytes = 134217728  (128 MB en uso ahora mismo)
hikaricp_connections_active = 5    (5 conexiones de DB activas)
```

**Cuándo usar:** valores que pueden subir y bajar — memoria, CPU, conexiones activas, temperatura.

**Query útil:** se usa directamente, no con `rate()`:
```promql
jvm_memory_used_bytes{area="heap"}  # memoria heap usada
```

---

### Histogram
Agrupa observaciones en cubetas (buckets) predefinidas. Permite calcular percentiles.

```
http_server_requests_seconds_bucket{le="0.1"}  = 823   # peticiones ≤ 100ms
http_server_requests_seconds_bucket{le="0.5"}  = 1200  # peticiones ≤ 500ms
http_server_requests_seconds_bucket{le="1.0"}  = 1247  # peticiones ≤ 1s
http_server_requests_seconds_bucket{le="+Inf"} = 1250  # todas las peticiones
http_server_requests_seconds_sum              = 312.5  # suma de todas las duraciones
http_server_requests_seconds_count            = 1250   # total de peticiones
```

**Cuándo usar:** latencias, tamaños de respuesta — cualquier cosa donde los percentiles importan.

**Query útil:**
```promql
# Latencia P95 de las peticiones HTTP
histogram_quantile(0.95, sum(rate(http_server_requests_seconds_bucket[5m])) by (le))
```

---

### Summary
Similar al histogram pero calcula percentiles **en el cliente** (en la app). Los percentiles se calculan sobre una ventana deslizante.

**Cuándo usar:** cuando el histograma no es viable porque los buckets no se conocen de antemano. En la práctica, **el histogram es preferible** porque permite agregación entre instancias.

---

## El problema del promedio

```
Peticiones en 1 minuto: 100ms, 110ms, 95ms, 105ms, ... 2000ms

Promedio = 130ms  ← parece bien
P95      = 950ms  ← el 5% de usuarios espera casi 1 segundo
P99      = 2000ms ← el 1% de usuarios espera 2 segundos
```

**Siempre monitorear percentiles, nunca solo el promedio.**

El promedio enmascara los problemas de los usuarios más afectados.

---

## Cardinalidad: el talón de Aquiles de las métricas

La cardinalidad es el **número de combinaciones únicas de etiquetas (labels)** de una métrica.

```
# Baja cardinalidad (bueno)
http_requests_total{method="GET", status="200"}    # pocas combinaciones
http_requests_total{method="POST", status="500"}

# Alta cardinalidad (peligroso)
http_requests_total{user_id="u-12345"}   # millones de usuarios = millones de series
http_requests_total{request_id="abc-..."}  # único por petición = NUNCA hacer esto
```

**Regla:** los labels deben tener valores finitos y conocidos.  
**Nunca poner en labels:** user_id, request_id, email, IP de usuario, timestamp.

En Prometheus, cada combinación única de labels crea una **time series**. Con alta cardinalidad, la memoria de Prometheus explota.

---

## Micrometer: capa de abstracción sobre las métricas

Micrometer es para las métricas lo que SLF4J es para los logs: una API agnóstica del backend.

```java
// Tu código usa la API de Micrometer...
Counter.builder("orders.created").register(registry).increment();

// Micrometer traduce a la sintaxis de cada backend:
// Prometheus → orders_created_total 1.0
// DataDog    → orders.created:1|c
// CloudWatch → ...
```

### Los tres enfoques en este proyecto

```java
// 1. Anotación declarativa — más simple, instrumenta todo el método
@Timed(value = "demo_create_seconds", description = "Tiempo de creación")
public String createOrder(String productId) { ... }

// 2. Counter — registrado en el constructor (patrón recomendado)
private final Counter ordersCreated = Counter.builder("demo_orders_created_total")
    .description("Pedidos creados exitosamente")
    .register(registry);

public void onSuccess() {
    ordersCreated.increment();
}

// 3. Timer con histograma — máximo control
private final Timer processingTimer = Timer.builder("demo_processing_seconds")
    .register(registry);

public String process() {
    return processingTimer.record(() -> {
        // código que se mide
        return "resultado";
    });
}
```

Ver implementación: [`OrderService.java`](../src/main/java/edu/pucmm/monitoring/service/OrderService.java)

---

## Tags globales con MeterRegistryCustomizer

Sin tags globales, cada métrica sería anónima. No sabrías de qué app o entorno viene.

```java
// TelemetryConfig.java
@Bean
MeterRegistryCustomizer<MeterRegistry> commonTags(TelemetryProperties props) {
    return registry -> registry.config().commonTags(
        "application", props.application(),   // "monitoring-demo"
        "environment", props.environment()    // "local"
    );
}
```

**Resultado:** todas las métricas llevan estos tags automáticamente:
```
http_server_requests_seconds_count{application="monitoring-demo", environment="local", ...}
demo_orders_created_total{application="monitoring-demo", environment="local"}
```

Ver implementación: [`TelemetryConfig.java`](../src/main/java/edu/pucmm/monitoring/config/TelemetryConfig.java)

---

## PromQL: el lenguaje de consulta de Prometheus

### Selectores básicos

```promql
# Todas las series de una métrica
http_server_requests_seconds_count

# Filtrar por label exacto
http_server_requests_seconds_count{application="monitoring-demo"}

# Filtrar por regex
http_server_requests_seconds_count{status=~"5.."}  # todos los 5xx

# Excluir
http_server_requests_seconds_count{status!="200"}
```

### Funciones de rate

```promql
# Tasa de cambio por segundo en una ventana de 5 minutos
rate(http_server_requests_seconds_count[5m])

# Para counters que aumentan rápido (más preciso)
irate(http_server_requests_seconds_count[5m])
```

### Agregaciones

```promql
# Suma por URI
sum by (uri) (rate(http_server_requests_seconds_count[5m]))

# Total ignorando todas las etiquetas
sum(rate(http_server_requests_seconds_count[5m]))
```

### Percentiles con histograma

```promql
# P50 (mediana)
histogram_quantile(0.50, sum(rate(http_server_requests_seconds_bucket[5m])) by (le))

# P95
histogram_quantile(0.95, sum(rate(http_server_requests_seconds_bucket[5m])) by (le))

# P99
histogram_quantile(0.99, sum(rate(http_server_requests_seconds_bucket[5m])) by (le))
```

---

## Laboratorio 01 — Métricas

### Prerequisitos
- Stack de Docker corriendo: `docker compose up -d`
- App Spring Boot corriendo: `./mvnw spring-boot:run`

### Paso 1: Ver métricas crudas

```bash
# Ver todas las métricas de la app
curl http://localhost:8080/actuator/prometheus

# Filtrar solo las métricas custom de demo
curl http://localhost:8080/actuator/prometheus | grep "demo_"

# Filtrar métricas HTTP
curl http://localhost:8080/actuator/prometheus | grep "http_server_requests"
```

**Observa:** ¿Qué tipos de métricas ves? ¿Counter, Gauge, Histogram?

### Paso 2: Generar tráfico y ver cambios

```bash
# Generar varios pedidos
for i in {1..20}; do
  curl -s -X POST "http://localhost:8080/api/orders?productId=PROD-$(($i % 5))" > /dev/null
done

# Ver el contador crecer
curl http://localhost:8080/actuator/prometheus | grep "demo_orders_created"
```

**Pregunta:** ¿El valor del counter es la tasa o el total acumulado?

### Paso 3: Explorar en Prometheus UI

1. Ir a `http://localhost:9090`
2. En el cuadro de búsqueda, escribe: `demo_orders_created_total`
3. Ejecuta y ve el valor
4. Ahora prueba: `rate(demo_orders_created_total[5m])`

**Pregunta:** ¿Cuál es la diferencia entre los dos resultados?

### Paso 4: Histograma y percentiles

```bash
# Generar tráfico mezclado (normal y lento)
for i in {1..10}; do
  curl -s -X POST "http://localhost:8080/api/orders?productId=PROD-001" > /dev/null
  curl -s http://localhost:8080/api/orders/slow > /dev/null &
done
wait
```

En Prometheus, ejecuta:
```promql
histogram_quantile(0.95, sum(rate(http_server_requests_seconds_bucket[2m])) by (le, uri))
```

**Observa:** ¿Qué URI tiene la latencia P95 más alta? ¿Por qué?

### Paso 5: En Grafana

1. Ir a `http://localhost:3000` (admin/admin)
2. Abrir el dashboard **Spring Boot Starter**
3. Observar: JVM memory, HTTP request rate, error rate
4. Generar un error: `curl http://localhost:8080/api/orders/error`
5. Observar cómo cambia el panel de error rate

### Preguntas de reflexión

1. ¿Por qué Spring Boot Actuator expone `/actuator/prometheus` y no solo `/metrics`?
2. ¿Qué pasaría si agregas `{user_id="..."}` como label a una métrica con millones de usuarios?
3. El endpoint `/api/orders/slow` tarda entre 1-3 segundos. ¿Cómo se refleja eso en el histograma vs. el promedio?
4. ¿Cuál es la diferencia entre `sum(rate(...))` y `rate(sum(...))`?

---

← Anterior: [00 — Observabilidad](./00-observabilidad.md) | → Siguiente: [02 — Trazas Distribuidas](./02-trazas.md)
