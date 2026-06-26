package edu.pucmm.monitoring.controller;

import edu.pucmm.monitoring.service.OrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.Map;

/**
 * Controlador de demostración para la clase de Monitoreo y Observabilidad.
 *
 * Cada endpoint está diseñado para generar señales observables:
 *   - Métricas HTTP (automáticas): http_server_requests_seconds_*
 *   - Métricas de negocio (custom): demo_orders_*, demo_order_processing_*
 *   - Trazas distribuidas (automáticas via OpenTelemetry): visible en Tempo
 *   - Logs estructurados (via SLF4J + OTLP bridge): visible en Loki
 *
 * Cómo probar desde la terminal:
 *   # Crear pedido
 *   curl -X POST "http://localhost:8080/api/orders?productId=PROD-001"
 *
 *   # Operación lenta (genera alerta de latencia)
 *   curl http://localhost:8080/api/orders/slow
 *
 *   # Generar error (genera alerta de error rate)
 *   curl http://localhost:8080/api/orders/error
 *
 *   # Ver métricas crudas de Prometheus
 *   curl http://localhost:8080/actuator/prometheus | grep demo_
 */
@Slf4j
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;

    /**
     * Crea un pedido simulado.
     * Genera: métricas HTTP + métrica demo_orders_created_total + traza + log.
     */
    @PostMapping
    public ResponseEntity<Map<String, String>> createOrder(
            @RequestParam(defaultValue = "PROD-001") String productId) {

        log.info("Solicitud de creación de pedido recibida para productId={}", productId);
        String orderId = orderService.createOrder(productId);

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Map.of(
                        "orderId", orderId,
                        "productId", productId,
                        "status", "CREATED"
                ));
    }

    /**
     * Simula una operación lenta (1-3 segundos).
     * Útil para observar alertas de latencia P95 en Grafana.
     */
    @GetMapping("/slow")
    public ResponseEntity<Map<String, String>> slowEndpoint() {
        log.info("Iniciando endpoint lento de demostración");
        String result = orderService.slowOperation();
        return ResponseEntity.ok(Map.of("result", result));
    }

    /**
     * Genera un error 500 controlado.
     * Útil para observar alertas de error rate y trazas de error en Tempo.
     */
    @GetMapping("/error")
    public ResponseEntity<Void> errorEndpoint() {
        log.warn("Invocando endpoint de error (simulación didáctica)");
        orderService.failingOperation();
        return ResponseEntity.ok().build();
    }

    /**
     * Registra un evento de negocio con duración custom.
     * Demuestra el uso de Timer.record() con duración conocida.
     */
    @PostMapping("/events")
    public ResponseEntity<Map<String, String>> recordEvent(
            @RequestParam String type,
            @RequestParam(defaultValue = "100") long durationMs) {

        orderService.recordBusinessEvent(type, Duration.ofMillis(durationMs));
        return ResponseEntity.ok(Map.of(
                "eventType", type,
                "durationMs", String.valueOf(durationMs),
                "recorded", "true"
        ));
    }

    /**
     * Health check simple.
     * Incluye información del ambiente para verificar configuración.
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.ok(Map.of(
                "status", "UP",
                "service", "monitoring-demo",
                "message", "Observabilidad activa: métricas → Prometheus, trazas → Tempo, logs → Loki"
        ));
    }
}
