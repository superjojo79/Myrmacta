package be.myrmacta.domain.overlay.model;

/**
 * TODO §163 (D-OVERLAY-HOST-API) — une pièce déposée par un overlay pendant un appel. Elle reste en zone de transit :
 * rien n'en sort tant que l'appelant n'a pas accepté le résultat (tout ou rien).
 */
public record OverlayDeposit(String name, byte[] content) {

    public OverlayDeposit {
        if (!OverlayNames.isSafeDepositName(name)) {
            throw new IllegalArgumentException("unsafe deposit name");
        }
        content = content.clone();
    }

    @Override
    public byte[] content() {
        return content.clone();
    }

    public int size() {
        return content.length;
    }
}
