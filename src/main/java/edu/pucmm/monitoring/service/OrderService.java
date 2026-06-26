package edu.pucmm.monitoring.service;

import io.micrometer.core.annotation.Timed;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Servicio de demostración que ilustra los tres enfoques para registrar métricas
 * de negocio con Micrometer:
 *
 *   1. @Timed                — anotación declarativa, mide duración del método.
 *   2. Counter               — cuenta ocurrencias (ej: pedidos creados, errores).
 *   3. Timer / recordCallable — mide duración con control programático.
 *
 * Las métricas de negocio van MÁS ALLÁ de las métricas de infraestructura.
 * Permiten responder preguntas como:
 *   - ¿Cuántos pedidos se procesaron en los últimos 5 minutos?
 *   - ¿Cuánto tarda en promedio procesar un pedido? (P50, P95, P99)
 *   - ¿Cuántos pedidos fallaron por estado inválido?
 */
@Slf4j
@Service
public class OrderService {

    // Contadores registrados en el constructor (patrón recomendado para evitar re-creación).
    private final Counter ordersCreatedCounter;
    private final Counter ordersFailedCounter;
    private final Timer orderProcessingTimer;

    public OrderService(MeterRegistry registry) {
        this.ordersCreatedCounter = Counter.builder("demo_orders_created_total")
                .description("Número total de pedidos creados exitosamente")
                .tag("type", "standard")
                .register(registry);

        this.ordersFailedCounter = Counter.builder("demo_orders_failed_total")
                .description("Número total de pedidos que fallaron")
                .register(registry);

        // Timer con histograma habilitado en application.yml (percentiles-histogram).
        // Permite calcular P50, P95, P99 con histogram_quantile() en Prometheus.
        this.orderProcessingTimer = Timer.builder("demo_order_processing_seconds")
                .description("Tiempo de procesamiento de un pedido (simulado)")
                .register(registry);
    }

    /**
     * Simula la creación de un pedido.
     * @Timed instrumenta automáticamente la duración del método.
     * El nombre de la métrica resultante será: demo_order_create_seconds
     */
    @Timed(value = "demo_order_create_seconds", description = "Tiempo total del endpoint de creación de pedido")
    public String createOrder(String productId) {
        log.info("Iniciando creación de pedido para producto: {}", productId);

        try {
            String orderId = processOrder(productId);
            ordersCreatedCounter.increment();
            log.info("Pedido {} creado exitosamente para producto {}", orderId, productId);
            return orderId;
        } catch (Exception e) {
            ordersFailedCounter.increment();
            log.error("Error al crear pedido para producto {}: {}", productId, e.getMessage());
            throw e;
        }
    }

    /**
     * Simula el procesamiento interno con latencia variable.
     * Usa Timer.record() para medir con precisión el bloque de negocio.
     */
    private String processOrder(String productId) {
        return orderProcessingTimer.record(() -> {
            // Simula latencia de negocio: entre 50ms y 500ms
            long latencyMs = ThreadLocalRandom.current().nextLong(50, 500);
            try {
                Thread.sleep(latencyMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "ORD-" + System.currentTimeMillis();
        });
    }

    /**
     * Simula una operación lenta (para demostrar alertas de latencia).
     * Latencia entre 1 y 3 segundos.
     */
    @Timed(value = "demo_slow_operation_seconds", description = "Operación lenta de demostración")
    public String slowOperation() {
        log.warn("Iniciando operación lenta (simulación de cuello de botella)");
        long latencyMs = ThreadLocalRandom.current().nextLong(1000, 3000);
        try {
            Thread.sleep(latencyMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        log.warn("Operación lenta completada en {}ms", latencyMs);
        return "Operación completada en " + latencyMs + "ms";
    }

    /**
     * Simula un fallo controlado (para demostrar alertas de error rate).
     * Lanza excepción con 100% de probabilidad — útil para pruebas didácticas.
     */
    public void failingOperation() {
        ordersFailedCounter.increment();
        log.error("Operación fallida (simulación didáctica de error)");
        throw new RuntimeException("Error simulado para demostración de alertas y trazas de error");
    }

    /**
     * Registra una métrica de negocio con duración conocida.
     * Útil para instrumentar código legado donde no se puede usar @Timed.
     */
    public void recordBusinessEvent(String eventType, Duration duration) {
        log.info("Evento de negocio registrado: tipo={}, duración={}ms", eventType, duration.toMillis());
        Timer.builder("demo_business_event_seconds")
                .description("Duración de eventos de negocio personalizados")
                .tag("event_type", eventType)
                .register(io.micrometer.core.instrument.Metrics.globalRegistry)
                .record(duration);
    }
}
