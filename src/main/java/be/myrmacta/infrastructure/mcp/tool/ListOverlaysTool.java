package be.myrmacta.infrastructure.mcp.tool;

import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.port.in.ManageOverlaysUseCase;
import java.util.List;
import java.util.Objects;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.stereotype.Component;

/**
 * TODO §163 (D-OVERLAY-ADMIN) — les overlays installés, pour qu'un agent de conception sache ce que ses {@code call-overlay} et
 * son {@code requiredOverlays} peuvent référencer. Lecture seule : l'installation, le retrait et la révocation restent à
 * l'administration. Ne rend ni signataire, ni empreinte, ni chemin.
 */
@Component
public class ListOverlaysTool {

    private final ManageOverlaysUseCase useCase;

    public ListOverlaysTool(ManageOverlaysUseCase useCase) {
        this.useCase = Objects.requireNonNull(useCase, "useCase");
    }

    @McpTool(
            name = "list_overlays",
            description = "List the signed overlays installed on this instance (id, version, description, per-call limits). "
                    + "An overlay called by a call-overlay BPMN block must be declared in requiredOverlays of "
                    + "import_configuration with a version range. Read-only: overlays are installed by an administrator.")
    public Overlays listOverlays() {
        ManageOverlaysUseCase.Overview overview = useCase.overview();
        return new Overlays(overview.enabled(), overview.installed().stream().map(OverlayView::from).toList());
    }

    public record Overlays(boolean enabled, List<OverlayView> overlays) {}

    public record OverlayView(String id, String version, String description, Limits limits) {

        static OverlayView from(OverlayManifest m) {
            var l = m.limits();
            return new OverlayView(m.id(), m.version(), m.description(),
                    new Limits(l.timeoutMillis(), l.maxInputBytes(), l.maxResultBytes()));
        }
    }

    public record Limits(long timeoutMillis, int maxInputBytes, int maxResultBytes) {}
}
