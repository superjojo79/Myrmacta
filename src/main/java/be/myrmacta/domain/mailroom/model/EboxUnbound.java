package be.myrmacta.domain.mailroom.model;

/**
 * TODO §165 (D-EBOX-DOSSIER) — un dossier sans lien vers un message eBox. Le journal d'avant ce lien ne garde pas le
 * dossier, et les champs {@code eboxRegistre} / {@code eboxMessageId} sont modifiables : aucun rattrapage n'est tenté.
 * Le message tient dans les 300 caractères d'un incident (D-INCIDENT-MESSAGE).
 */
public final class EboxUnbound {

    public static final String CODE = "EBOX_UNBOUND";

    public static final String MESSAGE = CODE
            + " : ce dossier n'a pas de message eBox lié. Un courrier pris en charge avant l'enregistrement de ce lien"
            + " ne peut plus être confirmé ni classé par ces briques ; terminez l'étape autrement.";

    private EboxUnbound() {}
}
