package be.myrmacta.infrastructure.web.promotion;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class UiAppManifestTest {

    @Test
    void readsTheDeclaredTypesAndRoleGroups() {
        UiAppManifest m = UiAppManifest.parse("""
                ui-format: 0.1.0
                id: demo
                dossier-types: [ARRIVEE, "DEPART_1"]
                roles:
                  rh: { label: roles.rh, maps-to: RH }
                  multi: { label: roles.multi, maps-to: [RH, IT_OPS] }
                theme: theme.yaml
                """);
        assertThat(m.dossierTypes()).containsExactlyInAnyOrder("ARRIVEE", "DEPART_1");
        assertThat(m.roles()).containsOnlyKeys("rh", "multi");
        assertThat(m.roles().get("rh")).containsExactly("RH");
        assertThat(m.roles().get("multi")).containsExactlyInAnyOrder("RH", "IT_OPS");
    }

    @Test
    void readsABlockList() {
        UiAppManifest m = UiAppManifest.parse("dossier-types:\n  - A\n  - B\n");
        assertThat(m.dossierTypes()).containsExactlyInAnyOrder("A", "B");
    }

    @Test
    void anythingMalformedDeclaresNothing() {
        for (String bad : new String[] {null, "", "just text", "- a\n- b\n", "dossier-types: A", "dossier-types: {a: 1}", "a: [unclosed",
                "dossier-types: [A]\ndossier-types: [B]", "x: &a [1]\ny: *a", "!!java.lang.Object {}"}) {
            UiAppManifest m = UiAppManifest.parse(bad);
            assertThat(m.dossierTypes()).as(String.valueOf(bad)).isEmpty();
            assertThat(m.roles()).as(String.valueOf(bad)).isEmpty();
        }
    }

    @Test
    void ignoresMalformedEntriesButKeepsTheValidOnes() {
        UiAppManifest m = UiAppManifest.parse("dossier-types: [A, \"bad code\", 12, \"\", \"../x\", B]\nroles:\n  Bad: { maps-to: RH }\n  ok: { maps-to: [rh, RH, 3] }\n  none: x\n");
        assertThat(m.dossierTypes()).containsExactlyInAnyOrder("A", "B");
        assertThat(m.roles()).containsOnlyKeys("ok");
        assertThat(m.roles().get("ok")).containsExactly("RH");
    }

    @Test
    void theSizeAndEntryBoundsAreExact() {
        String filler = "#" + "x".repeat(UiAppManifest.MAX_BYTES - 40) + "\n";
        String ok = "dossier-types: [A]\n" + filler;
        assertThat(ok.length()).isLessThanOrEqualTo(UiAppManifest.MAX_BYTES);
        assertThat(UiAppManifest.parse(ok).dossierTypes()).containsExactly("A");
        String tooBig = "dossier-types: [A]\n#" + "x".repeat(UiAppManifest.MAX_BYTES) + "\n";
        assertThat(UiAppManifest.parse(tooBig).dossierTypes()).isEmpty();

        assertThat(UiAppManifest.parse("dossier-types: [" + codes(UiAppManifest.MAX_ENTRIES) + "]").dossierTypes()).hasSize(UiAppManifest.MAX_ENTRIES);
        assertThat(UiAppManifest.parse("dossier-types: [" + codes(UiAppManifest.MAX_ENTRIES + 1) + "]").dossierTypes()).isEmpty();
    }

    private static String codes(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(i == 0 ? "" : ",").append("T").append(i);
        }
        return sb.toString();
    }

    @Test
    void emptyIsEmpty() {
        assertThat(UiAppManifest.EMPTY.dossierTypes()).isEqualTo(Set.of());
    }

    @Test
    void aDocumentOfExactlyTheMaximumSizeIsReadAndOneMoreIsNot() {
        String head = "dossier-types: [A]\n#";
        String exact = head + "x".repeat(UiAppManifest.MAX_BYTES - head.length());
        assertThat(exact.length()).isEqualTo(UiAppManifest.MAX_BYTES);
        assertThat(UiAppManifest.parse(exact).dossierTypes()).containsExactly("A");
        assertThat(UiAppManifest.parse(exact + "x").dossierTypes()).isEmpty();
    }

    @Test
    void roleAndGroupCountsAreBoundedAtTheMaximum() {
        StringBuilder roles = new StringBuilder("roles:\n");
        for (int i = 0; i < UiAppManifest.MAX_ENTRIES; i++) {
            roles.append("  r").append(i).append(": { maps-to: RH }\n");
        }
        // "r0" n'est pas un identifiant valide ? il l'est : une lettre puis des chiffres
        assertThat(UiAppManifest.parse(roles.toString()).roles()).hasSize(UiAppManifest.MAX_ENTRIES);
        roles.append("  rx: { maps-to: RH }\n");
        assertThat(UiAppManifest.parse(roles.toString()).roles()).isEmpty();

        StringBuilder groups = new StringBuilder();
        for (int i = 0; i < UiAppManifest.MAX_ENTRIES; i++) {
            groups.append(i == 0 ? "" : ",").append("G").append(i < 10 ? "0" : "").append(i);
        }
        assertThat(UiAppManifest.parse("roles:\n  a: { maps-to: [" + groups + "] }\n").roles().get("a")).hasSize(UiAppManifest.MAX_ENTRIES);
        assertThat(UiAppManifest.parse("roles:\n  a: { maps-to: [" + groups + ",GXX] }\n").roles().get("a")).isEmpty();
    }

    @Test
    void aliasesAndDeepNestingMakeTheWholeDocumentUnreadable() {
        assertThat(UiAppManifest.parse("dossier-types: [A]\nx: &t [1]\ny: *t\n").dossierTypes()).isEmpty();
        String deep = "dossier-types: [A]\nx: " + "[".repeat(20) + "]".repeat(20) + "\n";
        assertThat(UiAppManifest.parse(deep).dossierTypes()).isEmpty();
        String shallow = "dossier-types: [A]\nx: " + "[".repeat(10) + "]".repeat(10) + "\n";
        assertThat(UiAppManifest.parse(shallow).dossierTypes()).containsExactly("A");
    }
}
