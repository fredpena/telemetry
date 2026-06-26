# 00 — Observabilidad: el concepto

## ¿Qué es la observabilidad?

En teoría de control, un sistema es **observable** si es posible determinar el estado interno del sistema a partir de sus salidas externas.

En ingeniería de software: un sistema es observable si puedes responder **cualquier pregunta** sobre su comportamiento en producción **sin necesidad de modificar el código**.

> "Monitoring tells you whether the system works. Observability lets you ask why it doesn't."
> — Charity Majors (Honeycomb)

### Monitoreo vs. Observabilidad

| | Monitoreo | Observabilidad |
|---|-----------|----------------|
| **Pregunta** | ¿Está fallando? | ¿Por qué está fallando? |
| **Enfoque** | Known unknowns | Unknown unknowns |
| **Herramienta** | Dashboards predefinidos | Exploración ad hoc |
| **Reacción** | Alertas configuradas | Consultas libres |
| **Ejemplo** | "CPU > 90% → alerta" | "¿Por qué este usuario tuvo latencia alta?" |

El monitoreo es un subconjunto de la observabilidad. Puedes tener monitoreo sin observabilidad, pero no al revés.

---

## Los tres pilares

```
        ┌─────────────────────────────────────────────┐
        │                                             │
        │   OBSERVABILIDAD                            │
        │                                             │
        │  ┌──────────┐ ┌──────────┐ ┌──────────┐   │
        │  │ MÉTRICAS │ │  TRAZAS  │ │   LOGS   │   │
        │  │          │ │          │ │          │   │
        │  │ ¿Qué tan │ │ ¿Dónde   │ │ ¿Qué     │   │
        │  │ bien?    │ │ ocurrió? │ │ pasó?    │   │
        │  └──────────┘ └──────────┘ └──────────┘   │
        │                                             │
        └─────────────────────────────────────────────┘
```

| Pilar | Responde | Herramienta | Modelo |
|-------|----------|-------------|--------|
| **Métricas** | ¿Cuánto? ¿Qué tan rápido? ¿Cuántos errores? | Prometheus | Pull |
| **Trazas** | ¿Qué camino siguió esta petición? ¿Dónde tardó? | Tempo | Push |
| **Logs** | ¿Qué ocurrió exactamente? ¿Cuál fue el mensaje de error? | Loki | Push |

Las tres señales se **complementan**. Ninguna sola es suficiente:
- Las métricas dicen que hay un problema, pero no dónde
- Las trazas muestran dónde tardó, pero no el detalle del error
- Los logs tienen el detalle, pero son difíciles de agregar

---

## ¿Por qué importa en producción?

### El problema clásico: "funciona en mi máquina"

Cuando un sistema falla en producción, hay tres preguntas fundamentales:

1. **¿Qué está fallando?** → Alertas y métricas
2. **¿Dónde está fallando?** → Trazas distribuidas
3. **¿Por qué está fallando?** → Logs estructurados

Sin observabilidad, solo tienes una opción: conectarte al servidor y revisar manualmente. En un sistema distribuido con 50 microservicios, eso no es viable.

### El costo de NO tener observabilidad

- MTTD (Mean Time To Detect) alto: tardas horas en saber que hay un problema
- MTTR (Mean Time To Recover) alto: tardas horas en encontrar la causa
- Incidentes repetidos: sin datos, el mismo problema vuelve

### Con observabilidad

```
Alerta dispara (MTTD: segundos)
    ↓
Abres dashboard → ves error rate alto en /api/orders
    ↓
Buscas trazas del período → encuentras trazas lentas
    ↓
Vas a los logs de esa traza → ves "Connection timeout to DB"
    ↓
Corriges en minutos (MTTD + MTTR: < 30 minutos)
```

---

## Modelos de recolección: Pull vs. Push

### Pull (Prometheus)
El servidor de monitoreo **va a buscar** las métricas periódicamente.

```
Prometheus ──cada 15s──→ GET /actuator/prometheus ──→ App
```

**Ventajas:** simple, Prometheus controla el ritmo, fácil de ver si la app está caída  
**Desventajas:** requiere que Prometheus tenga acceso de red a la app

### Push (OpenTelemetry → Alloy)
La aplicación **envía activamente** sus señales al colector.

```
App ──OTLP──→ Alloy ──→ Tempo / Loki
```

**Ventajas:** funciona a través de firewalls, la app controla el momento  
**Desventajas:** si el colector está caído, se pierden datos (buffer ayuda)

### ¿Por qué usar ambos?
- **Métricas** → Pull (Prometheus): eficiente para agregación temporal
- **Trazas y Logs** → Push (OTLP): necesarios para datos evento-por-evento con alta cardinalidad

---

## SLI, SLO, SLA

Conceptos clave para definir qué monitorear:

| Término | Significado | Ejemplo |
|---------|-------------|---------|
| **SLI** (Service Level Indicator) | Métrica que mide el nivel de servicio | Error rate de HTTP = 0.2% |
| **SLO** (Service Level Objective) | Objetivo interno del SLI | Error rate < 1% durante el 99.9% del tiempo |
| **SLA** (Service Level Agreement) | Contrato legal con el cliente | "99.9% uptime, o crédito de servicio" |

Los SLOs **definen qué alertas configurar**. Si tu SLO es "latencia P99 < 500ms", tu alerta debe dispararse cuando P99 > 500ms sostenido.

---

## Los 4 Golden Signals (Google SRE)

Google define cuatro señales que deben monitorearse en cualquier servicio:

```
┌─────────────────────────────────────────────────────────┐
│                   4 GOLDEN SIGNALS                      │
│                                                         │
│  1. LATENCY     ¿Cuánto tarda en responder?             │
│     Medir: P50, P95, P99 — nunca solo el promedio       │
│                                                         │
│  2. TRAFFIC     ¿Cuántas peticiones por segundo?        │
│     Medir: req/s, usuarios activos, transacciones/min   │
│                                                         │
│  3. ERRORS      ¿Cuántas peticiones fallan?             │
│     Medir: % de 5xx, excepciones, timeouts              │
│                                                         │
│  4. SATURATION  ¿Qué tan lleno está el sistema?         │
│     Medir: CPU %, memoria %, pool de conexiones DB      │
└─────────────────────────────────────────────────────────┘
```

En este proyecto, las alertas configuradas en `prometheus/rules/app-alerts.yml` cubren los 4 signals.

---

## Ejercicios de reflexión

**Ej 1.** Una app tiene 200ms de latencia promedio. ¿Es eso bueno o malo? ¿Por qué el promedio es engañoso? ¿Qué métrica usarías en su lugar?

**Ej 2.** Tienes un sistema con 1000 req/s y 10 errores/s. ¿Cuál es la tasa de error? Si tu SLO es 99.9% de disponibilidad, ¿estás cumpliéndolo?

**Ej 3.** Compara: monitorear un sistema monolítico vs. 20 microservicios. ¿Cómo cambia la necesidad de trazas distribuidas?

**Ej 4.** ¿Cuándo usarías Pull (Prometheus) y cuándo Push (OTLP)? Piensa en un escenario donde Pull no funcione.

---

## Navegación del curso

→ Siguiente: [01 — Métricas con Prometheus](./01-metricas.md)
