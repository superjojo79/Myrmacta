package be.myrmacta.infrastructure.overlay;

import be.myrmacta.domain.overlay.model.OverlayManifest;

/** TODO §163 — paquet dont la signature, l'empreinte et les plafonds ont été vérifiés ; seul type que le runtime accepte de charger. */
public record VerifiedOverlay(OverlayManifest manifest, byte[] wasm) {}
