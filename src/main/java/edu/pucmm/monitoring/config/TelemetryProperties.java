package edu.pucmm.monitoring.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * Propiedades de telemetría leídas desde application.yml (prefijo "monitoring.telemetry").
 *
 * Patrón @ConfigurationProperties: permite leer configuración tipada desde el YAML
 * sin depender de @Value. Más seguro, validable y testeable.
 *
 * Estas propiedades se usan en TelemetryConfig para añadir tags globales
 * a todas las métricas de Micrometer.
 */
@ConfigurationProperties(prefix = "monitoring.telemetry")
public record TelemetryProperties(String application, String environment) {

    public TelemetryProperties {
        application = StringUtils.hasText(application) ? application.trim() : "monitoring-demo";
        environment = StringUtils.hasText(environment) ? environment.trim() : "local";
    }
}
