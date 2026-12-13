package be.myrmacta.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Lectures exposées à l'interface applicative : plafond d'appels par utilisateur et par minute. */
@ConfigurationProperties(prefix = "app.connector.ui-reads")
public record UiReadsProperties(int rateLimitPerMinute) {

    public UiReadsProperties {
        if (rateLimitPerMinute <= 0) {
            rateLimitPerMinute = 60;
        }
    }
}
