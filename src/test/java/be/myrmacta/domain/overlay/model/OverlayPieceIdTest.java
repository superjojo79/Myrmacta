package be.myrmacta.domain.overlay.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** TODO §200 (D-OVERLAY-PIECES) — identifiant déterministe d'une pièce : stable au rejeu, distinct ailleurs. */
class OverlayPieceIdTest {

    private static final UUID DOSSIER = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private static UUID derive(String process, String execution, String activity, String overlay, String deposit) {
        return OverlayPieceId.derive("tenant_dev", DOSSIER, process, execution, activity, overlay, deposit);
    }

    @Test
    void derivesTheSameIdForTheSameCallAndDeposit() {
        assertThat(derive("p1", "e1", "call", "zip-extract", "out/a.txt"))
                .isEqualTo(derive("p1", "e1", "call", "zip-extract", "out/a.txt"));
    }

    @Test
    void differentCallComponentsOrDepositNamesGiveDifferentIds() {
        UUID base = derive("p1", "e1", "call", "zip-extract", "out/a.txt");
        assertThat(base).isNotIn(
                derive("p2", "e1", "call", "zip-extract", "out/a.txt"),
                derive("p1", "e2", "call", "zip-extract", "out/a.txt"),
                derive("p1", "e1", "other", "zip-extract", "out/a.txt"),
                derive("p1", "e1", "call", "other-overlay", "out/a.txt"),
                derive("p1", "e1", "call", "zip-extract", "out/b.txt"),
                OverlayPieceId.derive("tenant_other", DOSSIER, "p1", "e1", "call", "zip-extract", "out/a.txt"),
                OverlayPieceId.derive("tenant_dev", UUID.randomUUID(), "p1", "e1", "call", "zip-extract", "out/a.txt"));
    }

    @Test
    void isAValidRfc4122NameBasedUuid() {
        UUID id = derive("p1", "e1", "call", "zip-extract", "out/a.txt");
        assertThat(id.version()).isEqualTo(5);
        assertThat(id.variant()).isEqualTo(2);
    }

    @Test
    void fieldBoundariesAreUnambiguous() {
        // Décaler le séparateur entre deux champs change le résultat : un nom qui absorbe un séparateur ne collisionne pas.
        assertThat(OverlayPieceId.derive("tenant_dev", DOSSIER, "p1", "e1", "call", "zip-extract", "a/b.txt"))
                .isNotEqualTo(OverlayPieceId.derive("tenant_dev", DOSSIER, "p1", "e1", "call", "zip-extract/a", "b.txt"));
    }
}
