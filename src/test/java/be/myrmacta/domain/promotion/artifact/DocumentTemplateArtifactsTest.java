package be.myrmacta.domain.promotion.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.document.model.DocumentTemplate;
import be.myrmacta.domain.document.model.InvalidTemplateSyntaxException;
import be.myrmacta.domain.document.model.TemplateStatus;
import be.myrmacta.domain.document.port.in.CreateDocumentTemplateUseCase;
import be.myrmacta.domain.document.port.out.DocumentTemplateRepository;
import be.myrmacta.domain.document.port.out.TemplateSyntaxChecker;
import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.DocumentTemplateDoc;
import be.myrmacta.infrastructure.promotion.JsonArtifactCodec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/** TODO §117 (D-PROMO-TEMPLATE) — export de la version active, plan et brouillon, nom de fichier. */
class DocumentTemplateArtifactsTest {

    private static final String TENANT = "tenant_dev";
    private static final JsonArtifactCodec CODEC = new JsonArtifactCodec();
    private static final int MAX_HTML = 1000;

    private final List<DocumentTemplate> rows = new ArrayList<>();
    private DocumentTemplateRepository repository;
    private CreateDocumentTemplateUseCase create;
    private TemplateSyntaxChecker syntax;
    private DocumentTemplateArtifacts artifacts;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(DocumentTemplateRepository.class);
        when(repository.listByTenantId(any(), any())).thenAnswer(inv -> {
            String key = inv.getArgument(1);
            return rows.stream().filter(t -> key == null || t.templateKey().equals(key)).toList();
        });
        when(repository.findActiveByTemplateKeysIn(any(), any())).thenAnswer(inv -> {
            List<?> keys = inv.getArgument(1);
            return rows.stream()
                    .filter(t -> t.status() == TemplateStatus.ACTIVE && keys.contains(t.templateKey()))
                    .toList();
        });
        create = Mockito.mock(CreateDocumentTemplateUseCase.class);
        when(create.create(any())).thenAnswer(inv -> {
            CreateDocumentTemplateUseCase.CreateCommand command = inv.getArgument(0);
            return template(command.templateKey(), command.variantKey(), command.locale(), command.label(),
                    command.htmlContent(), 7, TemplateStatus.DRAFT);
        });
        syntax = Mockito.mock(TemplateSyntaxChecker.class);
        artifacts = new DocumentTemplateArtifacts(TENANT, CODEC, repository, create, syntax, MAX_HTML);
    }

    @Test
    void exportKeepsOnlyActiveVersions_sortedByFileName() {
        rows.add(template("relance", null, null, "Relance", "<p>R</p>", 2, TemplateStatus.DRAFT));
        rows.add(template("accuse", null, "fr", "Accusé", "<p>A</p>", 1, TemplateStatus.ACTIVE));
        rows.add(template("ancien", null, null, "Ancien", "<p>X</p>", 1, TemplateStatus.ARCHIVED));

        List<BundleEntry> exported = artifacts.export();

        assertThat(exported).extracting(BundleEntry::key).containsExactly("accuse._.fr");
        assertThat(CODEC.decode(exported.getFirst().content(), DocumentTemplateDoc.class).htmlContent()).isEqualTo("<p>A</p>");
    }

    @Test
    void aBlankAnOversizedOrARefusedTemplateIsBlockedAndNeverCreated() {
        var blank = artifacts.plan(entry(new DocumentTemplateDoc("vide", null, null, "V", "   ")));
        var exact = artifacts.plan(entry(new DocumentTemplateDoc("pile", null, null, "P", "x".repeat(MAX_HTML))));
        var tooBig = artifacts.plan(entry(new DocumentTemplateDoc("gros", null, null, "G", "x".repeat(MAX_HTML + 1))));
        Mockito.doThrow(new InvalidTemplateSyntaxException("unclosed tag")).when(syntax).check("<p>");
        var refused = artifacts.plan(entry(new DocumentTemplateDoc("faux", null, null, "F", "<p>")));

        assertThat(blank.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(blank.reason()).contains("no content");
        assertThat(exact.action()).isEqualTo(PlanAction.CREATE);
        assertThat(tooBig.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(tooBig.reason()).contains(String.valueOf(MAX_HTML));
        assertThat(refused.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(refused.reason()).contains("syntax").contains("unclosed tag");
        verify(create, never()).create(any());
    }

    @Test
    void anotherVariantIsNotTheActiveVersion_andADraftIsNotTreatedAsActive() {
        rows.add(template("accuse", "court", "fr", "Accusé", "<p>court</p>", 1, TemplateStatus.ACTIVE));
        rows.add(template("relance", null, null, "Relance", "<p>brouillon</p>", 4, TemplateStatus.DRAFT));

        var otherVariant = artifacts.plan(entry(new DocumentTemplateDoc("accuse", null, "fr", "Accusé", "<p>court</p>")));
        var staged = artifacts.plan(entry(new DocumentTemplateDoc("relance", null, null, "Relance", "<p>brouillon</p>")));

        assertThat(otherVariant.action()).isEqualTo(PlanAction.CREATE);
        assertThat(staged.action()).isEqualTo(PlanAction.UNCHANGED);
        assertThat(staged.reason()).contains("draft version 4");
    }

    @Test
    void theHighestIdenticalDraftIsTheOneNamed_andApplyReportsThatDraftVersion() {
        rows.add(template("relance", null, null, "Relance", "<p>meme</p>", 2, TemplateStatus.DRAFT));
        rows.add(template("relance", null, null, "Relance", "<p>meme</p>", 9, TemplateStatus.DRAFT));

        var plan = artifacts.plan(entry(new DocumentTemplateDoc("relance", null, null, "Relance", "<p>meme</p>")));
        assertThat(plan.reason()).contains("draft version 9");

        String message = artifacts.apply(entry(new DocumentTemplateDoc("accuse", null, "fr", "Accusé", "<p>A</p>")), "alice");

        assertThat(message).isEqualTo("draft version 7 saved: activate it in 'Templates'");
        ArgumentCaptor<CreateDocumentTemplateUseCase.CreateCommand> command =
                ArgumentCaptor.forClass(CreateDocumentTemplateUseCase.CreateCommand.class);
        verify(create).create(command.capture());
        assertThat(command.getValue().templateKey()).isEqualTo("accuse");
        assertThat(command.getValue().locale()).isEqualTo("fr");
        assertThat(command.getValue().htmlContent()).isEqualTo("<p>A</p>");
        assertThat(command.getValue().updatedBy()).isEqualTo("alice");
    }

    @Test
    void theFileNameMustAgreeWithItsContent_andStaysASinglePathSegment() {
        BundleEntry forged = new BundleEntry(ArtifactType.DOCUMENT_TEMPLATE, "autre._._",
                CODEC.encode(new DocumentTemplateDoc("accuse", null, null, "A", "<p>A</p>")));
        assertThatThrownBy(() -> artifacts.plan(forged)).isInstanceOf(InvalidBundleException.class).hasMessageContaining("agree");

        String traversal = DocumentTemplateArtifacts.entryKey(new DocumentTemplateDoc("../etc/passwd", "a/b", "fr", "L", "<p>x</p>"));
        assertThat(traversal).doesNotContain("..").doesNotContain("/").startsWith("t");

        // Borne `length > 36` mutée en `>=` : équivalente, substring(0, 36) d'une chaîne de 36 caractères est elle-même.
        String exact = "a".repeat(36);
        assertThat(DocumentTemplateArtifacts.entryKey(new DocumentTemplateDoc(exact, null, "fr", "L", "<p>x</p>")))
                .isEqualTo(exact + "._.fr");
        String hashed = DocumentTemplateArtifacts.entryKey(new DocumentTemplateDoc("k", "_", "fr", "L", "<p>x</p>"));
        String suffix = BundleEntry.sha256("k\u0000_\u0000fr".getBytes(StandardCharsets.UTF_8)).substring(0, 10);
        assertThat(hashed).isEqualTo("k._.fr-" + suffix);
    }

    @Test
    void templateKeysComeFromTheBundle_andActiveKeysIgnoreAnEmptyRequest() {
        var bundle = new ConfigurationBundle(2, Instant.parse("2026-10-01T09:00:00Z"), "recette", "t", List.of(
                entry(new DocumentTemplateDoc("accuse", null, "fr", "A", "<p>A</p>")),
                entry(new DocumentTemplateDoc("relance", "court", null, "R", "<p>R</p>"))));

        assertThat(artifacts.templateKeysIn(bundle)).containsExactlyInAnyOrder("accuse", "relance");
        assertThat(artifacts.templateKeyOf(entry(new DocumentTemplateDoc("accuse", "court", "fr", "A", "<p>A</p>")))).isEqualTo("accuse");
        assertThat(artifacts.activeKeys(List.of())).isEmpty();
        verify(repository, never()).findActiveByTemplateKeysIn(any(), any());

        rows.add(template("accuse", null, "fr", "A", "<p>A</p>", 1, TemplateStatus.ACTIVE));
        assertThat(artifacts.activeKeys(List.of("accuse", "absent"))).containsExactly("accuse");
    }

    private static BundleEntry entry(DocumentTemplateDoc doc) {
        return new BundleEntry(ArtifactType.DOCUMENT_TEMPLATE, DocumentTemplateArtifacts.entryKey(doc), CODEC.encode(doc));
    }

    private static DocumentTemplate template(
            String key, String variant, String locale, String label, String html, int version, TemplateStatus status) {
        Instant now = Instant.parse("2026-11-01T10:00:00Z");
        return new DocumentTemplate(UUID.randomUUID(), key, variant, locale, label, version, status, html, TENANT, now, now, "u");
    }
}
