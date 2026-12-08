package be.myrmacta.infrastructure.persistence.mailroom;

import be.myrmacta.domain.mailroom.model.EboxDossierBinding;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/** TODO §164 (D-EBOX-DOSSIER) — lien dossier → message eBox (changeset 057). */
@Entity
@Table(name = "ebox_dossier_binding")
class EboxDossierBindingJpaEntity {

    @Id
    @Column(name = "dossier_id", nullable = false)
    private UUID dossierId;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "enterprise_number", nullable = false, length = 10)
    private String enterpriseNumber;

    @Column(name = "registry_id", nullable = false, length = 50)
    private String registryId;

    @Column(name = "message_id", nullable = false, length = 200)
    private String messageId;

    protected EboxDossierBindingJpaEntity() {}

    EboxDossierBinding toDomain() {
        return new EboxDossierBinding(tenantId, dossierId, enterpriseNumber, registryId, messageId);
    }
}
