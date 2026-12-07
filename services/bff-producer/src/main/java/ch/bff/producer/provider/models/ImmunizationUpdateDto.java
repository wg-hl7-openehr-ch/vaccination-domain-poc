package ch.bff.producer.provider.models;

import java.time.LocalDate;


public record ImmunizationUpdateDto(
        String version,
        String reason,
        String marketingAuthorizationHolder,
        String lotNumber,
        LocalDate vaccinationDate,
        RouteOfAdministration routeOfAdministration,
        AdministeredDose administeredDose,
        VaccinationReason vaccinationReason,
        Integer doseNumber
) {
    private static final int MAX_REASON_LENGTH = 500;

    public ImmunizationUpdateDto {
        if (version == null || version.isBlank()) throw new IllegalArgumentException("version is required");
        if (!version.matches("\\d+")) throw new IllegalArgumentException("version must be a number");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason is required");
        if (reason.length() > MAX_REASON_LENGTH) throw new IllegalArgumentException("reason must be at most " + MAX_REASON_LENGTH + " characters");
        if (lotNumber != null && lotNumber.isBlank()) throw new IllegalArgumentException("lotNumber must not be blank");
        if (doseNumber != null && doseNumber < 1) throw new IllegalArgumentException("doseNumber must be at least 1");
    }
}
