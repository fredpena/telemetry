# 03 — Logs con Loki y OpenTelemetry

## ¿Qué es un log?

Un log es un **registro de texto de un evento específico** que ocurrió en un momento determinado. Es la señal de observabilidad más antigua y también la más verbosa.

```
2025-06-23T10:00:00.123Z  INFO  [monitoring-demo,4bf92f3577b34da6a3ce929d0e0e4736,00f067aa0ba902b7]
edu.pucmm.monitoring.service.OrderService - Pedido ORD-1750680000123 creado para PROD-001
```

---

## Logs estructurados vs. no estructurados

### No estructurado (texto libre — evitar)
```
2025-06-23 10:00:00 INFO OrderService - Pedido creado para usuario 12345 producto PROD-001 en 245ms
```

**Problema:** para buscar todos los pedidos de un producto, necesitas regex complejos.

### Estructurado (JSON / campos clave-valor — preferir)
```json
{
  "timestamp": "2025-06-23T10:00:00.123Z",
  "level": "INFO",
  "logger": "edu.pucmm.monitoring.service.OrderService",
  "message": "Pedido creado exitosamente",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "spanId": "00f067aa0ba902b7",
  "orderId": "ORD-1750680000123",
  "productId": "PROD-001",
  "durationMs": 245
}
```

**Beneficio:** búsquedas exactas, filtros por campo, parseo automático, métricas derivadas de logs.

---

## Loki vs. Elasticsearch: filosofía diferente

| | Loki | Elasticsearch |
|--|------|---------------|
| **Indexación** | Solo los labels | Contenido completo |
| **Almacenamiento** | Eficiente (solo índice de labels) | Costoso (índice de todo) |
| **Búsqueda** | Rápida en labels, regex en contenido | Rápida en todo |
| **Costo en prod** | Bajo | Alto |
| **Cardinalidad** | Limitada (bajo cardinalidad en labels) | Alta |
| **Query** | LogQL | Lucene / KQL |

**Loki está optimizado para:** "dame los logs de este servicio en este rango de tiempo".  
**Elasticsearch está optimizado para:** "busca este texto en todos los logs de todos los servicios".

La apuesta de Loki: el 90% de las búsquedas de logs empiezan por "dame los logs de X servicio/ambiente", no por "busca este texto en todo". Eso lo hace muy eficiente para ese caso.

---

## Labels en Loki: el diseño más importante

Los labels en Loki son como los tags en Prometheus: **solo los campos de bajo cardinalidad deben ser labels**.

### Labels correctos (bajo cardinalidad)
```
service_name = "monitoring-demo"   # pocos valores únicos
environment  = "local"             # local, dev, staging, prod
level        = "ERROR"             # DEBUG, INFO, WARN, ERROR
```

### Labels incorrectos (alta cardinalidad — NO hacer)
```
user_id    = "u-12345"    # millones de valores → Loki explota
request_id = "abc-xyz..." # único por petición → catástrofe
order_id   = "ORD-..."    # millones → problema
```

Los valores únicos van como **structured_metadata** (indexación ligera) o en el cuerpo del log.

---

## El flujo de logs en este proyecto

```
Spring Boot (SLF4J)
    │ logs vía Log Appender OTel
    ▼
OpenTelemetry SDK (spring-boot-starter-opentelemetry)
    │ OTLP HTTP → localhost:4318/v1/logs
    ▼
Grafana Alloy
    │ transforma a formato Loki
    │ añade labels (service.name, deployment.environment)
    │ extrae traceId, spanId como structured_metadata
    ▼
Loki
    │ almacena en /var/loki/chunks
    ▼
Grafana (consultas LogQL)
```

### ¿Por qué no escribir directo a Loki desde la app?

Podrías usar un Loki appender directamente, pero Alloy como intermediario da:
1. **Buffering**: si Loki cae, Alloy guarda los logs
2. **Transformación**: enriquecer logs con contexto (labels de Docker, etc.)
3. **Multi-destino**: enviar los mismos logs a Loki Y a S3 simultáneamente
4. **Decoupling**: cambias Loki por otro backend sin tocar la app

---

## LogQL: el lenguaje de consulta de Loki

### Selección de streams (siempre empieza con labels)

```logql
# Todos los logs de la app (filtra por label)
{service_name="monitoring-demo"}

# Múltiples labels
{service_name="monitoring-demo", level="ERROR"}

# Regex en label value
{service_name=~"monitoring.*"}
```

### Filtros de contenido

```logql
# Contiene string
{service_name="monitoring-demo"} |= "ERROR"

# No contiene
{service_name="monitoring-demo"} != "DEBUG"

# Regex
{service_name="monitoring-demo"} |~ "Pedido .* creado"

# Parseo JSON (para logs estructurados)
{service_name="monitoring-demo"} | json | productId="PROD-001"
```

### Métricas derivadas de logs

```logql
# Tasa de logs de error por segundo
sum(rate({service_name="monitoring-demo"} |= "ERROR" [5m]))

# Contar por nivel
sum by (level) (
  rate({service_name="monitoring-demo"}[5m])
)
```

### Búsqueda por traceId (correlación log → traza)

```logql
# Todos los logs de una petición específica
{service_name="monitoring-demo"} | json | traceId="4bf92f3577b34da6a3ce929d0e0e4736"
```

---

## Niveles de log y cuándo usarlos

| Nivel | Cuándo usar | ¿Alerta? |
|-------|-------------|---------|
| `TRACE` | Detalles muy finos para debugging local. **Nunca en producción.** | No |
| `DEBUG` | Información de flujo útil para desarrollo. Desactivar en prod. | No |
| `INFO` | Eventos de negocio relevantes: inicio, fin, cambios de estado. | No |
| `WARN` | Situación inusual pero el sistema sigue funcionando. | A veces |
| `ERROR` | Fallo que impacta al usuario. Requiere investigación. | Sí |

**Regla de oro:** si nadie va a leer el log, no lo escribas. Cada log tiene un costo.

### En este proyecto

```java
// OrderService.java
log.info("Iniciando creación de pedido para producto: {}", productId);   // INFO: evento
log.warn("Iniciando operación lenta (simulación de cuello de botella)"); // WARN: degradación
log.error("Error al crear pedido para producto {}: {}", productId, e.getMessage()); // ERROR: fallo
```

---

## Logging vs. Métricas: ¿cuándo usar cada uno?

| Caso | Usar |
|------|------|
| ¿Cuántos pedidos por segundo? | Métrica (Counter) |
| ¿Cuál fue el error exacto del pedido 12345? | Log |
| ¿Cuál es la latencia P95? | Métrica (Histogram) |
| ¿Qué parámetros envió el usuario que causó el error? | Log |
| ¿Está la app disponible? | Métrica (up gauge) |
| ¿Qué stack trace causó la excepción? | Log |

**Métrica:** cuando necesitas agregar en el tiempo.  
**Log:** cuando necesitas el detalle de un evento individual.

---

## Laboratorio 03 — Logs

### Paso 1: Ver logs en tiempo real

1. Ir a `http://localhost:3000` → **Explore** → seleccionar **Loki**
2. Cambiar vista a **Live** (toggle arriba a la derecha)
3. Query: `{service_name="monitoring-demo"}`

```bash
# Generar actividad desde otra terminal
for i in {1..5}; do
  curl -s -X POST "http://localhost:8080/api/orders?productId=PROD-$i"
  sleep 1
done
```

**Observa:** los logs aparecen en tiempo real en Grafana.

### Paso 2: Filtrar por nivel

```logql
# Solo errores
{service_name="monitoring-demo"} |= "ERROR"
```

```bash
# Generar errores
for i in {1..3}; do
  curl -s http://localhost:8080/api/orders/error || true
done
```

**Observa:** ¿Puedes ver el mensaje de error y la excepción?

### Paso 3: Logs por tipo de evento

```logql
# Operaciones lentas
{service_name="monitoring-demo"} |= "lento"

# Solo pedidos creados exitosamente
{service_name="monitoring-demo"} |= "Pedido" |= "creado"
```

### Paso 4: Correlación log → traza

1. Genera un pedido: `curl -X POST "http://localhost:8080/api/orders?productId=PROD-001"`
2. En los logs de la terminal de Spring Boot, observa la línea:
   ```
   [monitoring-demo,<traceId>,<spanId>] OrderService - Pedido creado...
   ```
3. Copia el `traceId`
4. En Loki: `{service_name="monitoring-demo"} | traceId="<traceId>"`
5. En Tempo: busca por ese traceId

**Observa:** puedes ver TODOS los logs de esa petición específica, en orden cronológico.

### Paso 5: Métricas derivadas de logs

En Loki, ejecuta:
```logql
sum by (level) (
  count_over_time({service_name="monitoring-demo"}[5m])
)
```

**Pregunta:** ¿Cuántos logs INFO vs ERROR tienes en los últimos 5 minutos?

### Paso 6: Ver logs de contenedores Docker

```logql
# Logs de todos los contenedores del stack
{container=~".+"}

# Logs específicos de Prometheus
{container="prometheus"}

# Logs de Loki (logs del propio Loki)
{container="loki"}
```

**Observa:** Alloy recolecta automáticamente los logs de todos los contenedores Docker.

### Preguntas de reflexión

1. ¿Por qué Loki NO indexa el contenido de los logs? ¿Qué implicación tiene esto para las consultas?
2. Tienes un bug reportado por un usuario con ID `u-12345`. ¿Cómo diseñarías los logs para poder encontrar la petición que falló? ¿Pondrías el user_id como label de Loki?
3. ¿Qué diferencia hay entre un log de nivel WARN y uno de nivel ERROR? Da un ejemplo de cada uno.
4. Si tu app escribe 10,000 líneas de log por minuto en producción, ¿cuánto cuesta eso en almacenamiento? ¿Qué estrategia usarías para reducirlo?

---

← Anterior: [02 — Trazas](./02-trazas.md) | → Siguiente: [04 — Alertas](./04-alertas.md)
