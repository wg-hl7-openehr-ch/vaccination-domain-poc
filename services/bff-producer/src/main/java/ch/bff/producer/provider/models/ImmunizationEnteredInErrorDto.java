package ch.bff.producer.provider.models;

/**
 * Marks an Immunization as entered in error.
 *
 * @param version the version the marking is based on
 * @param reason  why the entry is wrong; mandatory
 */
public record ImmunizationEnteredInErrorDto(
        String version,
        String reason
) {
    private static final int MAX_REASON_LENGTH = 500;

    public ImmunizationEnteredInErrorDto {
        if (version == null || version.isBlank()) throw new IllegalArgumentException("Version ist ein Pflichtfeld");
        if (!version.matches("\\d+")) throw new IllegalArgumentException("Version muss eine Zahl sein");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Grund der Markierung als Fehler ist ein Pflichtfeld");
        if (reason.length() > MAX_REASON_LENGTH) throw new IllegalArgumentException("Grund der Markierung als Fehler darf höchstens " + MAX_REASON_LENGTH + " Zeichen lang sein");
    }
}
