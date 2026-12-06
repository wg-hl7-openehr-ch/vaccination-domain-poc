package ch.bff.producer.services.impl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Calendar;
import java.util.Map;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.Immunization;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mapstruct.factory.Mappers;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.param.StringParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ch.bff.producer.client.FhirClient;
import feign.FeignException;
import feign.Request;
import feign.Response;
import ch.bff.producer.client.TxClient;
import ch.bff.producer.exception.NotFoundException;
import ch.bff.producer.exception.ValidationException;
import ch.bff.producer.mapstruct.VaccinationsMapper;
import ch.bff.producer.provider.models.AdministeredDose;
import ch.bff.producer.provider.models.ImmunizationCreateDto;
import ch.bff.producer.provider.models.ImmunizationEnteredInErrorDto;
import ch.bff.producer.provider.models.ImmunizationUpdateDto;
import ch.bff.producer.provider.models.RouteOfAdministration;
import ch.bff.producer.provider.models.VaccinationReason;
import ch.bff.producer.services.ImmunizationAdministrationService;

class ImmunizationAdministrationServiceImplTest {

	private static final FhirContext FHIR_CTX = FhirContext.forR4();
	private static final ObjectMapper MAPPER = new ObjectMapper();

	private FhirClientStub fhirClient;
	private ImmunizationAdministrationService service;
	private TxClientStub txClient;

	@BeforeEach
	void setUp() {
		fhirClient = new FhirClientStub();
		fhirClient.patientToReturn = createMockPatient();
		txClient = new TxClientStub();
		service = new ImmunizationAdministrationServiceImpl(fhirClient, txClient,
				Mappers.getMapper(VaccinationsMapper.class));
	}

	@Test
	void createImmunizationAdministration_returnsCorrectBundleJson() throws Exception {
		var dto = createDefaultDto();

		service.createImmunizationAdministration("test-patient", dto);

		var bundle = fhirClient.postedBundle;
		assertNotNull(bundle);
		var json = FHIR_CTX.newJsonParser().encodeResourceToString(bundle);
		
		LoggerFactory.getLogger(ImmunizationAdministrationServiceImplTest.class).info("Generated Bundle JSON:\n{}", json);
		
		var root = MAPPER.readTree(json);

		// ---- Bundle-level ----
		assertEquals("Bundle", root.get("resourceType").asText());
		assertEquals("document", root.get("type").asText());
		assertEquals("http://fhir.ch/ig/ch-vacd/StructureDefinition/ch-vacd-document-immunization-administration",
				root.get("meta").get("profile").get(0).asText());
		assertEquals("urn:ietf:rfc:3986", root.get("identifier").get("system").asText());
		assertNotNull(root.get("timestamp"));
		assertNotNull(root.get("id"));

		assertEquals(8, root.get("entry").size());

		// ---- Entry[0] Composition ----
		var comp = root.get("entry").get(0).get("resource");
		assertEquals("Composition", comp.get("resourceType").asText());
		assertEquals("http://fhir.ch/ig/ch-vacd/StructureDefinition/ch-vacd-composition-immunization-administration",
				comp.get("meta").get("profile").get(0).asText());
		assertEquals("final", comp.get("status").asText());
		assertEquals("Immunization Administration", comp.get("title").asText());
		assertEquals("urn:ietf:rfc:3986", comp.get("identifier").get("system").asText());
		assertEquals("41000179103", comp.get("type").get("coding").get(0).get("code").asText());
		assertEquals("urn:che:epr:ch-vacd:immunization-administration:2022",
				comp.get("category").get(0).get("coding").get(0).get("code").asText());
		assertNotNull(comp.get("date"));
		assertTrue(comp.get("subject").get("reference").asText().startsWith("urn:uuid:"));
		assertEquals(1, comp.get("author").size());
		assertTrue(comp.get("author").get(0).get("reference").asText().startsWith("urn:uuid:"));

		// Composition section
		assertEquals(1, comp.get("section").size());
		assertEquals("List Immunization Administration", comp.get("section").get(0).get("title").asText());
		assertEquals("11369-6", comp.get("section").get(0).get("code").get("coding").get(0).get("code").asText());
		assertEquals(1, comp.get("section").get(0).get("entry").size());
		assertTrue(comp.get("section").get(0).get("entry").get(0).get("reference").asText().startsWith("urn:uuid:"));

		// ---- Entry[1] Patient (copied from stub) ----
		var patientJson = root.get("entry").get(1).get("resource");
		assertEquals("Patient", patientJson.get("resourceType").asText());
		assertEquals("Test", patientJson.get("name").get(0).get("family").asText());
		assertEquals("Patient", patientJson.get("name").get(0).get("given").get(0).asText());
		assertEquals("male", patientJson.get("gender").asText());
		assertEquals("1990-01-15", patientJson.get("birthDate").asText());
		assertTrue(root.get("entry").get(1).get("fullUrl").asText().startsWith("urn:uuid:"));

		// ---- Entry[5] Immunization ----
		var imm = root.get("entry").get(5).get("resource");
		assertEquals("Immunization", imm.get("resourceType").asText());
		assertEquals("http://fhir.ch/ig/ch-vacd/StructureDefinition/ch-vacd-immunization",
				imm.get("meta").get("profile").get(0).asText());
		assertEquals("completed", imm.get("status").asText());
//		assertEquals("Testivac", imm.get("vaccineCode").get("text").asText());
		assertEquals("Boostrix Polio", imm.get("vaccineCode").get("coding").get(0).get("display").asText());
		assertTrue(imm.get("occurrenceDateTime").asText().startsWith("2025-06-15"));
		assertEquals("LOT12345", imm.get("lotNumber").asText());
		assertTrue(imm.get("patient").get("reference").asText().startsWith("urn:uuid:"));

		// Route
		assertEquals("IM", imm.get("route").get("coding").get(0).get("code").asText());
		assertEquals("Intramuscular", imm.get("route").get("coding").get(0).get("display").asText());
		assertEquals("http://terminology.hl7.org/CodeSystem/v3-RouteOfAdministration",
				imm.get("route").get("coding").get(0).get("system").asText());

		// Dose quantity
		assertEquals(0.5, imm.get("doseQuantity").get("value").asDouble(), 0.001);
		assertEquals("ml", imm.get("doseQuantity").get("unit").asText());

		// Site
		assertEquals("Left upper arm", imm.get("site").get("text").asText());

		// Manufacturer
		assertEquals("TestPharma AG", imm.get("manufacturer").get("display").asText());

		// Reason code
		assertEquals(1, imm.get("reasonCode").size());
		assertEquals("840539006", imm.get("reasonCode").get(0).get("coding").get(0).get("code").asText());
		assertEquals("http://snomed.info/sct",
				imm.get("reasonCode").get(0).get("coding").get(0).get("system").asText());
		assertEquals("COVID-19", imm.get("reasonCode").get(0).get("text").asText());

		// Protocol applied
		assertEquals(1, imm.get("protocolApplied").size());
		assertEquals(3, imm.get("protocolApplied").get(0).get("doseNumberPositiveInt").asInt());
		assertEquals(3, imm.get("protocolApplied").get(0).get("seriesDosesPositiveInt").asInt());

		// Performer
		assertEquals(1, imm.get("performer").size());
		assertEquals("Dr. med. Sarah Müller", imm.get("performer").get(0).get("actor").get("display").asText());

		// ---- Entry[4] Practitioner ----
		var pract = root.get("entry").get(2).get("resource");
		assertEquals("Practitioner", pract.get("resourceType").asText());
		assertEquals(1, pract.get("identifier").size());
		assertEquals("urn:oid:2.51.1.3", pract.get("identifier").get(0).get("system").asText());
		assertEquals("7601000123456", pract.get("identifier").get(0).get("value").asText());
		assertEquals("Müller", pract.get("name").get(0).get("family").asText());
		assertEquals("Sarah", pract.get("name").get(0).get("given").get(0).asText());

		// ---- Entry[3] Organization ----
		var org = root.get("entry").get(3).get("resource");
		assertEquals("Organization", org.get("resourceType").asText());
		assertEquals("Praxis am Bahnhof", org.get("name").asText());

		// ---- Entry[5] PractitionerRole ----
		var role = root.get("entry").get(4).get("resource");
		assertEquals("PractitionerRole", role.get("resourceType").asText());
		var rolePractRef = role.get("practitioner").get("reference").asText();
		var roleOrgRef = role.get("organization").get("reference").asText();
		assertTrue(rolePractRef.startsWith("urn:uuid:"));
		assertTrue(roleOrgRef.startsWith("urn:uuid:"));

		// PractitionerRole references match Practitioner and Organization fullUrls
		assertEquals(root.get("entry").get(2).get("fullUrl").asText(), rolePractRef);
		assertEquals(root.get("entry").get(3).get("fullUrl").asText(), roleOrgRef);
	}

	@Test
	void createImmunizationAdministration_withoutSeriesDoses_omitsField() throws Exception {
		var dto = new ImmunizationCreateDto("http://fhir.ch/ig/ch-vacd/CodeSystem/ch-vacd-swissmedic-cs|637|Boostrix",
				"TESTCODE", "TestPharma AG", "LOT12345", LocalDate.of(2026, 1, 1), LocalDate.of(2025, 6, 15),
				RouteOfAdministration.IM, new AdministeredDose(0.5, "ml"), "Left upper arm",
				new VaccinationReason("840539006", "COVID-19", null), 3, null, false);

		service.createImmunizationAdministration("test-patient", dto);

		var json = FHIR_CTX.newJsonParser().encodeResourceToString(fhirClient.postedBundle);
		var root = MAPPER.readTree(json);
		var imm = root.get("entry").get(5).get("resource");

		assertEquals(3, imm.get("protocolApplied").get(0).get("doseNumberPositiveInt").asInt());
		assertNull(imm.get("protocolApplied").get(0).get("seriesDosesPositiveInt"));
	}

	@ParameterizedTest
	@EnumSource(RouteOfAdministration.class)
	void allRoutes_mapCorrectly(RouteOfAdministration route) throws Exception {
		var dto = new ImmunizationCreateDto("http://fhir.ch/ig/ch-vacd/CodeSystem/ch-vacd-swissmedic-cs|637|Boostrix",
				"TESTCODE", "TestPharma AG", "LOT12345", LocalDate.of(2026, 1, 1), LocalDate.of(2025, 6, 15), route,
				new AdministeredDose(0.5, "ml"), "Left upper arm", new VaccinationReason("840539006", "COVID-19", null),
				3, 3, false);

		service.createImmunizationAdministration("test-patient", dto);

		var json = FHIR_CTX.newJsonParser().encodeResourceToString(fhirClient.postedBundle);
		var root = MAPPER.readTree(json);
		var imm = root.get("entry").get(5).get("resource");

		var routeCode = imm.get("route").get("coding").get(0).get("code").asText();
		assertEquals(route.name(), routeCode);

		var display = imm.get("route").get("coding").get(0).get("display").asText();
		assertNotNull(display);
		assertFalse(display.isBlank());

		assertEquals("http://terminology.hl7.org/CodeSystem/v3-RouteOfAdministration",
				imm.get("route").get("coding").get(0).get("system").asText());
	}

	@Test
	void createImmunizationAdministration_returnsVaccinationDto() {
		var dto = createDefaultDto();

		var result = service.createImmunizationAdministration("test-patient", dto);

		assertNotNull(result);
		assertNotNull(result.id());
		assertEquals("http://fhir.ch/ig/ch-vacd/CodeSystem/ch-vacd-swissmedic-cs|681|Boostrix Polio",
				result.vaccineName());
		assertEquals("3/3", result.doseSequence());
		assertEquals(LocalDate.of(2025, 6, 15), result.vaccinationDate());
		assertEquals("TestPharma AG", result.manufacturer());
		assertEquals("LOT12345", result.lotNumber());
		assertEquals("im", result.administrationRoute());
		assertEquals("Left upper arm", result.siteOfAdministration());
		assertEquals("840539006", result.vaccinationReason().code());
		assertEquals("COVID-19", result.vaccinationReason().display());
		assertNotNull(result.practitioner());
		assertEquals("Dr. med. Sarah Müller", result.practitioner().doctorName());
		assertEquals("7601000123456", result.practitioner().gln());
	}

	@Test
	void createImmunizationAdministration_callsFhirClientWithCorrectPatientId() {
		var dto = createDefaultDto();

		service.createImmunizationAdministration("test-patient", dto);

		assertEquals("test-patient", fhirClient.capturedPatientId);
	}

	// ---- vaccination date validation ----
	@Test
	void createImmunizationAdministration_vaccinationBeforeBirth_throwsAndPostsNothing() {
		var dto = createDto(LocalDate.of(1990, 1, 14));

		var ex = assertThrows(ValidationException.class,
				() -> service.createImmunizationAdministration("test-patient", dto));

		assertEquals("Impfdatum darf nicht vor dem Geburtsdatum liegen", ex.getMessage());
		assertNull(fhirClient.postedBundle);
	}

	@Test
	void createImmunizationAdministration_vaccinationOnBirthDate_isAccepted() {
		var dto = createDto(LocalDate.of(1990, 1, 15));

		service.createImmunizationAdministration("test-patient", dto);

		assertNotNull(fhirClient.postedBundle);
	}

	@Test
	void createImmunizationAdministration_vaccinationInFuture_throwsAndPostsNothing() {
		var dto = createDto(LocalDate.now(ZoneId.of("Europe/Zurich")).plusDays(2));

		var ex = assertThrows(ValidationException.class,
				() -> service.createImmunizationAdministration("test-patient", dto));

		assertEquals("Impfdatum darf nicht in der Zukunft liegen", ex.getMessage());
		assertNull(fhirClient.postedBundle);
	}

	@Test
	void validateVaccinationDate_today_isAccepted() {
		var today = LocalDate.of(2026, 10, 12);

		assertDoesNotThrow(() -> ImmunizationAdministrationServiceImpl.validateVaccinationDate(today,
				createMockPatient(), today));
	}

	@Test
	void validateVaccinationDate_tomorrow_throws() {
		var today = LocalDate.of(2026, 10, 12);

		assertThrows(ValidationException.class, () -> ImmunizationAdministrationServiceImpl
				.validateVaccinationDate(today.plusDays(1), createMockPatient(), today));
	}

	@Test
	void validateVaccinationDate_noBirthDate_skipsBirthCheck() {
		var patient = createMockPatient();
		patient.setBirthDate(null);

		assertDoesNotThrow(() -> ImmunizationAdministrationServiceImpl
				.validateVaccinationDate(LocalDate.of(1900, 1, 1), patient, LocalDate.of(2026, 10, 12)));
	}

	@Test
	void validateVaccinationDate_noPatient_skipsBirthCheck() {
		assertDoesNotThrow(() -> ImmunizationAdministrationServiceImpl
				.validateVaccinationDate(LocalDate.of(1900, 1, 1), null, LocalDate.of(2026, 10, 12)));
	}

	@Test
	void validateVaccinationDate_yearOnlyBirthDate_usesEarliestDay() {
		var patient = createMockPatient();
		patient.setBirthDateElement(new DateType("1990"));
		var today = LocalDate.of(2026, 10, 12);

		assertDoesNotThrow(() -> ImmunizationAdministrationServiceImpl
				.validateVaccinationDate(LocalDate.of(1990, 1, 1), patient, today));
		assertThrows(ValidationException.class, () -> ImmunizationAdministrationServiceImpl
				.validateVaccinationDate(LocalDate.of(1989, 12, 31), patient, today));
	}

	@Test
	void validateVaccinationDate_yearMonthBirthDate_usesEarliestDay() {
		var patient = createMockPatient();
		patient.setBirthDateElement(new DateType("1990-03"));
		var today = LocalDate.of(2026, 10, 12);

		assertDoesNotThrow(() -> ImmunizationAdministrationServiceImpl
				.validateVaccinationDate(LocalDate.of(1990, 3, 1), patient, today));
		assertThrows(ValidationException.class, () -> ImmunizationAdministrationServiceImpl
				.validateVaccinationDate(LocalDate.of(1990, 2, 28), patient, today));
	}

	// ---- correction ----

	@Test
	void updateImmunization_changesOnlyTheGivenFields() throws Exception {
		fhirClient.immunizationToReturn = storedImmunization();

		service.updateImmunization(STORED_PATIENT_ID, STORED_IMMUNIZATION_ID,
				update("LOT-NEU", LocalDate.of(2026, 5, 20)));

		assertEquals(STORED_IMMUNIZATION_ID, fhirClient.putId);
		var put = MAPPER.readTree(FHIR_CTX.newJsonParser().encodeResourceToString(fhirClient.putImmunization));
		assertEquals("LOT-NEU", put.get("lotNumber").asText());
		assertTrue(put.get("occurrenceDateTime").asText().startsWith("2026-05-20"));

		var expected = (com.fasterxml.jackson.databind.node.ObjectNode) MAPPER
				.readTree(FHIR_CTX.newJsonParser().encodeResourceToString(storedImmunization()));
		expected.set("lotNumber", put.get("lotNumber"));
		expected.set("occurrenceDateTime", put.get("occurrenceDateTime"));
		assertEquals(expected, put);
	}

	@Test
	void updateImmunization_withoutChangedFields_putsTheImmunizationAsRead() throws Exception {
		fhirClient.immunizationToReturn = storedImmunization();

		service.updateImmunization(STORED_PATIENT_ID, STORED_IMMUNIZATION_ID, update(null, null));

		assertEquals(FHIR_CTX.newJsonParser().encodeResourceToString(storedImmunization()),
				FHIR_CTX.newJsonParser().encodeResourceToString(fhirClient.putImmunization));
	}

	@Test
	void updateImmunization_mapsEveryCorrectableField() throws Exception {
		fhirClient.immunizationToReturn = storedImmunization();
		var dto = new ImmunizationUpdateDto("8", "Alles falsch erfasst", "Pfizer AG", "LOT-NEU",
				LocalDate.of(2026, 5, 20), RouteOfAdministration.SC, new AdministeredDose(0.25, "ml"),
				new VaccinationReason("281657000", "Travel vaccinations", null), 3);

		service.updateImmunization(STORED_PATIENT_ID, STORED_IMMUNIZATION_ID, dto);

		var put = MAPPER.readTree(FHIR_CTX.newJsonParser().encodeResourceToString(fhirClient.putImmunization));
		assertEquals("Pfizer AG", put.get("manufacturer").get("display").asText());
		assertEquals("LOT-NEU", put.get("lotNumber").asText());
		assertTrue(put.get("occurrenceDateTime").asText().startsWith("2026-05-20"));
		assertEquals("SC", put.get("route").get("coding").get(0).get("code").asText());
		assertEquals(0.25, put.get("doseQuantity").get("value").asDouble(), 0.001);
		assertEquals("ml", put.get("doseQuantity").get("unit").asText());
		assertEquals(1, put.get("reasonCode").size());
		assertEquals("281657000", put.get("reasonCode").get(0).get("coding").get(0).get("code").asText());
		assertEquals("Travel vaccinations", put.get("reasonCode").get(0).get("text").asText());
		assertEquals(3, put.get("protocolApplied").get(0).get("doseNumberPositiveInt").asInt());

		// vaccine, target diseases, identifiers and patient are not part of a correction
		var stored = MAPPER.readTree(FHIR_CTX.newJsonParser().encodeResourceToString(storedImmunization()));
		assertEquals(stored.get("vaccineCode"), put.get("vaccineCode"));
		assertEquals(stored.get("protocolApplied").get(0).get("targetDisease"),
				put.get("protocolApplied").get(0).get("targetDisease"));
		assertEquals(stored.get("identifier"), put.get("identifier"));
		assertEquals(stored.get("patient"), put.get("patient"));
		assertEquals("completed", put.get("status").asText());
	}

	@Test
	void updateImmunization_blankManufacturer_removesIt() throws Exception {
		fhirClient.immunizationToReturn = storedImmunization();
		var dto = new ImmunizationUpdateDto("8", "Hersteller falsch erfasst", "", null, null, null, null, null, null);

		service.updateImmunization(STORED_PATIENT_ID, STORED_IMMUNIZATION_ID, dto);

		assertFalse(fhirClient.putImmunization.hasManufacturer());
	}

	@Test
	void updateImmunization_sendsVersionAsIfMatchAndReasonAsProvenance() {
		fhirClient.immunizationToReturn = storedImmunization();
		var reason = "Lot falsch erfasst, {Rückfrage} bei Dr. Müller – «geprüft»\nzweite Zeile";
		var dto = new ImmunizationUpdateDto("8", reason, null, "LOT-NEU", null, null, null, null, null);

		service.updateImmunization(STORED_PATIENT_ID, STORED_IMMUNIZATION_ID, dto);

		assertEquals("W/\"8\"", fhirClient.putIfMatch);
		// a header value has to be one line of ASCII
		assertTrue(fhirClient.putProvenance.chars().allMatch(c -> c >= 32 && c <= 126), fhirClient.putProvenance);
		var provenance = FHIR_CTX.newJsonParser().parseResource(Provenance.class, fhirClient.putProvenance);
		assertEquals(reason, provenance.getReasonFirstRep().getText());
	}

	@Test
	void updateImmunization_returnsTheCorrectedVersion() {
		fhirClient.immunizationToReturn = storedImmunization();

		var result = service.updateImmunization(STORED_PATIENT_ID, STORED_IMMUNIZATION_ID, update("LOT-NEU", null));

		assertEquals(STORED_IMMUNIZATION_ID, result.id());
		assertEquals("9", result.version());
		assertTrue(result.corrected());
		assertEquals("LOT-NEU", result.lotNumber());
	}

	@Test
	void updateImmunization_ofAnotherPatient_throwsNotFoundAndPutsNothing() {
		fhirClient.immunizationToReturn = storedImmunization();

		var ex = assertThrows(NotFoundException.class,
				() -> service.updateImmunization("another-patient", STORED_IMMUNIZATION_ID, update("LOT-NEU", null)));

		assertEquals("Impfeintrag nicht gefunden", ex.getMessage());
		assertNull(fhirClient.putImmunization);
	}

	@Test
	void updateImmunization_unknownId_throwsNotFoundAndPutsNothing() {
		// the FHIR server answers an unknown ID with an empty Immunization
		fhirClient.immunizationToReturn = new Immunization();

		assertThrows(NotFoundException.class,
				() -> service.updateImmunization(STORED_PATIENT_ID, "unknown", update("LOT-NEU", null)));

		assertNull(fhirClient.putImmunization);
	}

	@Test
	void updateImmunization_vaccinationBeforeBirth_throwsAndPutsNothing() {
		fhirClient.immunizationToReturn = storedImmunization();

		var ex = assertThrows(ValidationException.class, () -> service.updateImmunization(STORED_PATIENT_ID,
				STORED_IMMUNIZATION_ID, update(null, LocalDate.of(1990, 1, 14))));

		assertEquals("Impfdatum darf nicht vor dem Geburtsdatum liegen", ex.getMessage());
		assertNull(fhirClient.putImmunization);
	}

	@Test
	void updateImmunization_versionConflict_isPassedOn() {
		fhirClient.immunizationToReturn = storedImmunization();
		fhirClient.putError = fhirError(412, "{\"resourceType\":\"OperationOutcome\"}");

		var ex = assertThrows(FeignException.class,
				() -> service.updateImmunization(STORED_PATIENT_ID, STORED_IMMUNIZATION_ID, update("LOT-NEU", null)));

		assertEquals(412, ex.status());
	}

	@Test
	void immunizationUpdateDto_requiresVersionAndReason() {
		assertThrows(IllegalArgumentException.class,
				() -> new ImmunizationUpdateDto(null, "Grund", null, "LOT", null, null, null, null, null));
		assertThrows(IllegalArgumentException.class,
				() -> new ImmunizationUpdateDto("8\"", "Grund", null, "LOT", null, null, null, null, null));
		assertThrows(IllegalArgumentException.class,
				() -> new ImmunizationUpdateDto("8", " ", null, "LOT", null, null, null, null, null));
		assertThrows(IllegalArgumentException.class,
				() -> new ImmunizationUpdateDto("8", "x".repeat(501), null, "LOT", null, null, null, null, null));
		assertThrows(IllegalArgumentException.class,
				() -> new ImmunizationUpdateDto("8", "Grund", null, " ", null, null, null, null, null));
		assertThrows(IllegalArgumentException.class,
				() -> new ImmunizationUpdateDto("8", "Grund", null, null, null, null, null, null, 0));
	}

	// ---- marking as entered in error ----

	private static final String MARKING_REASON = "Falscher Patient gewählt, «Rückfrage» bei Dr. Müller";

	@Test
	void markImmunizationEnteredInError_putsTheImmunizationAsRead_withStatusAndReason() throws Exception {
		fhirClient.immunizationToReturn = storedImmunization();

		service.markImmunizationEnteredInError(STORED_PATIENT_ID, STORED_IMMUNIZATION_ID,
				new ImmunizationEnteredInErrorDto("8", MARKING_REASON));

		assertEquals(STORED_IMMUNIZATION_ID, fhirClient.putId);
		var put = MAPPER.readTree(FHIR_CTX.newJsonParser().encodeResourceToString(fhirClient.putImmunization));
		assertEquals("entered-in-error", put.get("status").asText());
		assertEquals(MARKING_REASON, put.get("statusReason").get("text").asText());

		var expected = (com.fasterxml.jackson.databind.node.ObjectNode) MAPPER
				.readTree(FHIR_CTX.newJsonParser().encodeResourceToString(storedImmunization()));
		expected.set("status", put.get("status"));
		expected.set("statusReason", put.get("statusReason"));
		assertEquals(expected, put);
	}

	@Test
	void markImmunizationEnteredInError_sendsVersionAsIfMatchAndReasonAsProvenance() {
		fhirClient.immunizationToReturn = storedImmunization();

		service.markImmunizationEnteredInError(STORED_PATIENT_ID, STORED_IMMUNIZATION_ID,
				new ImmunizationEnteredInErrorDto("8", MARKING_REASON));

		assertEquals("W/\"8\"", fhirClient.putIfMatch);
		assertTrue(fhirClient.putProvenance.chars().allMatch(c -> c >= 32 && c <= 126), fhirClient.putProvenance);
		var provenance = FHIR_CTX.newJsonParser().parseResource(Provenance.class, fhirClient.putProvenance);
		assertEquals(MARKING_REASON, provenance.getReasonFirstRep().getText());
	}

	@Test
	void markImmunizationEnteredInError_returnsTheMarkedEntry() {
		fhirClient.immunizationToReturn = storedImmunization();

		var result = service.markImmunizationEnteredInError(STORED_PATIENT_ID, STORED_IMMUNIZATION_ID,
				new ImmunizationEnteredInErrorDto("8", MARKING_REASON));

		assertEquals(STORED_IMMUNIZATION_ID, result.id());
		assertEquals("9", result.version());
		assertTrue(result.enteredInError());
		assertEquals(MARKING_REASON, result.enteredInErrorReason());
		assertFalse(result.corrected());
	}

	@Test
	void markImmunizationEnteredInError_ofAnotherPatient_throwsNotFoundAndPutsNothing() {
		fhirClient.immunizationToReturn = storedImmunization();

		var ex = assertThrows(NotFoundException.class, () -> service.markImmunizationEnteredInError("another-patient",
				STORED_IMMUNIZATION_ID, new ImmunizationEnteredInErrorDto("8", MARKING_REASON)));

		assertEquals("Impfeintrag nicht gefunden", ex.getMessage());
		assertNull(fhirClient.putImmunization);
	}

	@Test
	void markImmunizationEnteredInError_unknownId_throwsNotFoundAndPutsNothing() {
		fhirClient.immunizationToReturn = new Immunization();

		assertThrows(NotFoundException.class, () -> service.markImmunizationEnteredInError(STORED_PATIENT_ID,
				"unknown", new ImmunizationEnteredInErrorDto("8", MARKING_REASON)));

		assertNull(fhirClient.putImmunization);
	}

	@Test
	void markImmunizationEnteredInError_versionConflict_isPassedOn() {
		fhirClient.immunizationToReturn = storedImmunization();
		fhirClient.putError = fhirError(412, "{\"resourceType\":\"OperationOutcome\"}");

		var ex = assertThrows(FeignException.class, () -> service.markImmunizationEnteredInError(STORED_PATIENT_ID,
				STORED_IMMUNIZATION_ID, new ImmunizationEnteredInErrorDto("8", MARKING_REASON)));

		assertEquals(412, ex.status());
	}

	@Test
	void immunizationEnteredInErrorDto_requiresVersionAndReason() {
		assertThrows(IllegalArgumentException.class, () -> new ImmunizationEnteredInErrorDto(null, "Grund"));
		assertThrows(IllegalArgumentException.class, () -> new ImmunizationEnteredInErrorDto("8\"", "Grund"));
		assertThrows(IllegalArgumentException.class, () -> new ImmunizationEnteredInErrorDto("8", null));
		assertThrows(IllegalArgumentException.class, () -> new ImmunizationEnteredInErrorDto("8", " "));
		assertThrows(IllegalArgumentException.class,
				() -> new ImmunizationEnteredInErrorDto("8", "x".repeat(501)));
		assertDoesNotThrow(() -> new ImmunizationEnteredInErrorDto("8", "x".repeat(500)));
	}

	// ---- FHIR server rejections ----

	@Test
	void importVaccinations_fhirServer422_throwsValidationExceptionWithDiagnostics() {
		fhirClient.postError = unprocessable(
				"{\"resourceType\":\"OperationOutcome\",\"issue\":[{\"severity\":\"error\",\"code\":\"processing\","
						+ "\"diagnostics\":\"Immunization.occurrenceDateTime (2020-05-09) must not be before Patient.birthDate (2020-05-10)\"}]}");
		var bundle = new ByteArrayInputStream("{\"resourceType\":\"Bundle\"}".getBytes(StandardCharsets.UTF_8));

		var ex = assertThrows(ValidationException.class,
				() -> service.importVaccinations("test-patient", "application/json", bundle));

		assertEquals("Immunization.occurrenceDateTime (2020-05-09) must not be before Patient.birthDate (2020-05-10)",
				ex.getMessage());
	}

	@Test
	void importVaccinations_fhirServer422WithoutOperationOutcome_fallsBackToFeignMessage() {
		fhirClient.postError = unprocessable("not json");
		var bundle = new ByteArrayInputStream("{\"resourceType\":\"Bundle\"}".getBytes(StandardCharsets.UTF_8));

		var ex = assertThrows(ValidationException.class,
				() -> service.importVaccinations("test-patient", "application/json", bundle));

		assertTrue(ex.getMessage().contains("422"));
	}

	private static FeignException unprocessable(String body) {
		return fhirError(422, body);
	}

	private static FeignException fhirError(int status, String body) {
		var request = Request.create(Request.HttpMethod.POST, "http://fhir/Bundle", Map.of(), null,
				StandardCharsets.UTF_8, null);
		var response = Response.builder().status(status).reason("Error").request(request)
				.headers(Map.of()).body(body, StandardCharsets.UTF_8).build();
		return FeignException.errorStatus("FhirClient#postImmunizationAdministrationBundle", response);
	}

	// ---- helpers ----

	private static Patient createMockPatient() {
		var patient = new Patient();
		patient.setId("patient-123");
		patient.addName().setFamily("Test").addGiven("Patient");
		patient.setGender(Enumerations.AdministrativeGender.MALE);
		var cal = Calendar.getInstance();
		cal.set(1990, Calendar.JANUARY, 15, 0, 0, 0);
		cal.set(Calendar.MILLISECOND, 0);
		patient.setBirthDate(cal.getTime());
		return patient;
	}

	private static final String STORED_IMMUNIZATION_ID = "0df77a69-3ab1-46de-8d15-3fbe050696ae";
	private static final String STORED_PATIENT_ID = "20200000-0000-4000-8000-000000000020";

	private static Immunization storedImmunization() {
		return FHIR_CTX.newJsonParser().parseResource(Immunization.class,
				ImmunizationAdministrationServiceImplTest.class.getResourceAsStream("/immunization-read.json"));
	}

	private static ImmunizationUpdateDto update(String lotNumber, LocalDate vaccinationDate) {
		return new ImmunizationUpdateDto("8", "Falsch erfasst", null, lotNumber, vaccinationDate, null, null, null,
				null);
	}

	private static ImmunizationCreateDto createDefaultDto() {
		return createDto(LocalDate.of(2025, 6, 15));
	}

	private static ImmunizationCreateDto createDto(LocalDate vaccinationDate) {
		return new ImmunizationCreateDto(//
				"http://fhir.ch/ig/ch-vacd/CodeSystem/ch-vacd-swissmedic-cs|681|Boostrix Polio", //
				"TestPharma AG", //
				"LOT12345", //
				"12345678987654", //

				LocalDate.of(2026, 1, 1), vaccinationDate, RouteOfAdministration.IM,
				new AdministeredDose(0.5, "ml"), "Left upper arm", new VaccinationReason("840539006", "COVID-19", null),
				3, 3, false);
	}

	// ---- manual stub ----

	private static class FhirClientStub implements FhirClient {

		Patient patientToReturn;
		Bundle postedBundle;
		String capturedPatientId;
		RuntimeException postError;
		Immunization immunizationToReturn;
		String putId;
		Immunization putImmunization;
		String putIfMatch;
		String putProvenance;
		RuntimeException putError;

		@Override
		public Bundle getPatient() {
			return null;
		}

		@Override
		public Patient getPatientById(String id) {
			capturedPatientId = id;
			return patientToReturn;
		}

		@Override
		public Bundle postImmunizationAdministrationBundle(Bundle bundle) {
			if (postError != null)
				throw postError;
			postedBundle = bundle;
			var response = new Bundle();
			response.setId("response-123");
			return response;
		}

		@Override
		public Bundle getVaccinationRecord(String id, Parameters parameters) {
			// TODO Auto-generated method stub
			return null;
		}

		@Override
		public Patient createPatient(Patient patient) {
			// TODO Auto-generated method stub
			return null;
		}

		@Override
		public Bundle getPatientLogEntries(String personId) {
			// TODO Auto-generated method stub
			return null;
		}

		@Override
		public Bundle searchImmunizations(String patient, String status) {
			return null;
		}

		@Override
		public Immunization getImmunizationById(String id) {
			return immunizationToReturn;
		}

		@Override
		public Immunization putImmunization(String id, Immunization immunization, String ifMatch,
				String provenance) {
			if (putError != null)
				throw putError;
			putId = id;
			putImmunization = immunization;
			putIfMatch = ifMatch;
			putProvenance = provenance;
			var response = immunization.copy();
			response.getMeta().setVersionId(String.valueOf(Integer.parseInt(ifMatch.replaceAll("\\D", "")) + 1));
			return response;
		}
	}

	private static class TxClientStub implements TxClient {

		@Override
		public ValueSet getExpandedValueSet(Parameters parameters) {
			return null;
		}

		@Override
		public Parameters translate(Parameters parameters) {
			InputStream is = this.getClass().getResourceAsStream("/parameters_translate_targetdisease.json");
			Parameters retVal = FhirContext.forR4().newJsonParser().parseResource(Parameters.class, is);
			return retVal;
		}

		@Override
		public Parameters lookupCode(Parameters parameters) {
			Parameters retVal = new Parameters();
			retVal.addParameter().setName("display").setValue(new StringType("Acute poliomyelitis"));
			return retVal;
		}

		@Override
		public Parameters lookupCode(String coding, String displayLanguage, String version) {
			// TODO Auto-generated method stub
			return null;
		}

		@Override
		public Parameters validateCode(Parameters parameters) {
			// TODO Auto-generated method stub
			return null;
		}

	}
}
