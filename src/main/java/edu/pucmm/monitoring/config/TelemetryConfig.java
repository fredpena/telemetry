package edu.pucmm.monitoring.config;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.micrometer.metrics.autoconfigure.MeterRegistryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Configuración global de telemetría para Micrometer.
 *
 * MeterRegistryCustomizer aplica tags comunes a TODAS las métricas registradas,
 * sin importar dónde se creen (servicio, repositorio, HTTP, etc.).
 *
 * Esto permite filtrar en Prometheus/Grafana por:
 *   - application: nombre de la app
 *   - environment: entorno de despliegue (local, dev, prod)
 *
 * Ejemplo de query en Prometheus con estos tags:
 *   http_server_requests_seconds_count{application="monitoring-demo", environment="local"}
 */
@Configuration
public class TelemetryConfig {

    @Bean
    MeterRegistryCustomizer<MeterRegistry> commonTags(TelemetryProperties properties) {
        return registry -> registry.config().commonTags(
                "application", properties.application(),
                "environment", properties.environment()
        );
    }
}
