package be.myrmacta.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Lectures exposées à l'interface applicative : plafond d'appels par utilisateur et par minute, et nombre de lectures
 * simultanées pour toute l'instance du service (chacune tient un thread jusqu'au délai du connecteur).
 */
@ConfigurationProperties(prefix = "app.connector.ui-reads")
public record UiReadsProperties(int rateLimitPerMinute, int maxConcurrent) {

    public UiReadsProperties {
        if (rateLimitPerMinute <= 0) {
            rateLimitPerMinute = 60;
        }
        if (maxConcurrent <= 0) {
            maxConcurrent = 16;
        }
    }
}
