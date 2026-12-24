package be.myrmacta.infrastructure.document;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Registre §190 — un champ MONEY arrive aux gabarits sous la forme {@code {amount, currency}} : écrit tel quel, le lecteur
 * verrait {@code {amount=250.00, currency=EUR}}. Chaque montant du modèle devient une table identique (les propriétés
 * {@code .amount} et {@code .currency} restent lisibles) dont le texte est « 250,00 EUR » dans la langue du gabarit.
 */
public final class TemplateMoney {

    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    /** Au-delà, ce n'est pas un montant : l'écrire en clair ({@code 1E+999999999}) coûterait une mémoire sans borne. */
    private static final int MAX_DIGITS = 40;

    private TemplateMoney() {}

    public static Map<String, Object> localize(Map<String, Object> model, Locale locale) {
        Map<String, Object> out = new LinkedHashMap<>();
        model.forEach((name, value) -> out.put(name, convert(value, locale)));
        return out;
    }

    private static Object convert(Object value, Locale locale) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> copy.put(k, convert(v, locale)));
            String text = format(map, locale);
            return text == null ? copy : new Amount(copy, text);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            list.forEach(item -> copy.add(convert(item, locale)));
            return copy;
        }
        return value;
    }

    private static String format(Map<?, ?> map, Locale locale) {
        if (map.size() != 2 || !(map.get("currency") instanceof String currency) || !CURRENCY.matcher(currency).matches()) {
            return null;
        }
        Object raw = map.get("amount");
        if (!(raw instanceof String || raw instanceof Number) || raw.toString().length() > MAX_DIGITS) {
            return null;
        }
        BigDecimal amount;
        try {
            amount = new BigDecimal(raw.toString());
        } catch (NumberFormatException ex) {
            return null;
        }
        if (Math.abs(amount.scale()) > MAX_DIGITS) {
            return null;
        }
        DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(locale);
        // L'espace fine insécable du français manque à des polices PDF : l'espace insécable ordinaire la remplace.
        if (symbols.getGroupingSeparator() == '\u202f') {
            symbols.setGroupingSeparator('\u00a0');
        }
        DecimalFormat format = new DecimalFormat("#,##0.##", symbols);
        // Jamais d'arrondi : au moins deux décimales, et toutes celles saisies.
        int decimals = Math.max(2, amount.scale());
        format.setMinimumFractionDigits(decimals);
        format.setMaximumFractionDigits(decimals);
        return format.format(amount) + '\u00a0' + currency;
    }

    private static final class Amount extends LinkedHashMap<Object, Object> {
        private static final long serialVersionUID = 1L;
        private final String text;

        private Amount(Map<Object, Object> values, String text) {
            super(values);
            this.text = text;
        }

        @Override
        public String toString() {
            return text;
        }
    }
}
