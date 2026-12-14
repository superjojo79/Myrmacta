package be.myrmacta.infrastructure.security;

import be.myrmacta.domain.connector.port.out.UiReadsAudit;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Journal d'audit de sécurité des lectures exposées (administration). */
@Component
public class SecurityUiReadsAudit implements UiReadsAudit {

    @Override
    public void exposedReadRedefined(UUID instanceId, String operationId, String actorId) {
        SecurityAuditLog.uiReadRedefined(instanceId, operationId, actorId);
    }
}
