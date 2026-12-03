package ch.hl7.vacd.api.business.impl;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Immunization;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.projecthusky.fhir.vacd.ch.common.resource.r4.ChVacdImmunization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.param.ReferenceParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import ca.uhn.fhir.rest.server.exceptions.ResourceGoneException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import ch.hl7.vacd.api.client.EhrbaseClient;
import ch.hl7.vacd.api.client.OpenFhirClient;
import ch.hl7.vacd.api.domain.CompositionVersion;
import ch.hl7.vacd.api.domain.FlatComposition;
import ch.hl7.vacd.api.entity.ArtefactEntity;
import ch.hl7.vacd.api.entity.ArtefactEntityType;
import ch.hl7.vacd.api.entity.ResourceEntity;
import ch.hl7.vacd.api.entity.ResourceIdentifierEntity;
import ch.hl7.vacd.api.entity.ResourceReferenceEntity;
import ch.hl7.vacd.api.exceptions.CompositionDeletedException;
import ch.hl7.vacd.api.openehr.ChVacdOpenEhrConstants;
import ch.hl7.vacd.api.repo.ArtefactRepository;
import ch.hl7.vacd.api.repo.ResourceRepository;

/**
 * Read and correction of a stored Immunization. The EHR and openFHIR are faked:
 * the EHR holds one Composition in FLAT, and openFHIR maps lotNumber and
 * occurrenceDateTime between FHIR and FLAT.
 */
@ExtendWith(MockitoExtension.class)
class ImmunizationBusinessServiceImplTest {

	private static final String IMMUNIZATION_ID = "aaaaaaaa-0000-4000-8000-000000000001";
	private static final String PATIENT_ID = "11111111-2222-3333-4444-555555555555";
	private static final String EHR_ID = "eeeeeeee-0000-4000-8000-000000000001";
	private static final String COMPOSITION_UID = "cccccccc-0000-4000-8000-000000000001";

	private static final String ACTION = "ch_vacd_immunization_administration/medication_management:0/";
	private static final String LOT_KEY = ACTION + "medication_details/lot_number/text_value";
	private static final String TIME_KEY = ACTION + "time";
	/** A key the EHR holds but openFHIR does not return when mapping from FHIR. */
	private static final String ONLY_IN_EHR_KEY = ACTION + "_other_participation:0|function";
	private static final String FEEDER_AUDIT_KEY = "ch_vacd_immunization_administration/_feeder_audit/original_content";

	private static final ObjectMapper MAPPER = new ObjectMapper();

	@Mock
	private ResourceRepository store;

	@Mock
	private ArtefactRepository artefactRepository;

	@Mock
	private EhrbaseClient ehrbaseClient;

	@Mock
	private OpenFhirClient openFhirClient;

	private FhirContext fhirContext;
	private ImmunizationBusinessServiceImpl service;

	/** The Composition the faked EHR holds. */
	private FlatComposition inEhr;
	/** Whether the faked EHR has deleted the Composition. */
	private boolean deleted;
	private Date committed = new Date(1794000000000L);
	private ResourceEntity entity;

	@BeforeEach
	void setUp() throws Exception {
		fhirContext = FhirContext.forR4();
		service = new ImmunizationBusinessServiceImpl(fhirContext, store, artefactRepository, openFhirClient,
				ehrbaseClient);

		entity = storedImmunization();
		ehrHolds(1, "LOT-V1", "2021-01-01T00:00:00+00:00");

		lenient().when(store.findByResourceTypeAndResourceId("Immunization", IMMUNIZATION_ID))
				.thenReturn(List.of(entity));
		lenient().when(store.findByResourceTypeAndResourceId("Patient", PATIENT_ID))
				.thenReturn(List.of(storedPatient("2020-05-10")));

		lenient().when(ehrbaseClient.getLatestCompositionFlat(EHR_ID, COMPOSITION_UID)).thenAnswer(inv -> {
			if (deleted) {
				throw new CompositionDeletedException(COMPOSITION_UID);
			}
			return inEhr;
		});
		lenient().when(ehrbaseClient.getCompositionVersion(EHR_ID, COMPOSITION_UID))
				.thenAnswer(inv -> new CompositionVersion(inEhr.versionUid(), committed));
		lenient().when(ehrbaseClient.updateCompositionFlat(eq(EHR_ID), anyString(), anyString(), anyString()))
				.thenAnswer(inv -> {
					int next = Integer.parseInt(CompositionVersion.versionNumber(inEhr.versionUid())) + 1;
					inEhr = new FlatComposition(versionUid(next), inv.getArgument(2));
					return inEhr.versionUid();
				});
		lenient().doAnswer(inv -> {
			if (deleted || !inEhr.versionUid().equals(inv.getArgument(1))) {
				throw new PreconditionFailedException("not the latest version anymore");
			}
			deleted = true;
			return null;
		}).when(ehrbaseClient).deleteComposition(eq(EHR_ID), anyString());

		lenient().when(openFhirClient.toFhir(anyString())).thenAnswer(inv -> toFhir(inv.getArgument(0)));
		lenient().when(openFhirClient.toOpenEhr(anyString())).thenAnswer(inv -> toOpenEhr(inv.getArgument(0)));
	}

	// -------------------------------------------------------------------------
	// Fakes
	// -------------------------------------------------------------------------

	private static String versionUid(int version) {
		return COMPOSITION_UID + "::local.ehrbase.org::" + version;
	}

	private void ehrHolds(int version, String lotNumber, String time) {
		ObjectNode flat = MAPPER.createObjectNode();
		flat.put("ch_vacd_immunization_administration/_uid", versionUid(version));
		flat.put(LOT_KEY, lotNumber);
		flat.put(TIME_KEY, time);
		flat.put(ONLY_IN_EHR_KEY, "performer");
		flat.put(FEEDER_AUDIT_KEY, "{\"the\":\"original Bundle\"}");
		inEhr = new FlatComposition(versionUid(version), flat.toString());
	}

	/** openFHIR, FLAT to FHIR: a Bundle with the Immunization of the Composition. */
	private String toFhir(String flatJson) throws Exception {
		JsonNode flat = MAPPER.readTree(flatJson);
		Immunization immunization = new Immunization();
		immunization.setStatus(Immunization.ImmunizationStatus.COMPLETED);
		immunization.addIdentifier().setSystem("urn:ietf:rfc:3986").setValue("urn:uuid:" + IMMUNIZATION_ID);
		immunization.setVaccineCode(new CodeableConcept().addCoding(
				new Coding("http://fhir.ch/ig/ch-vacd/CodeSystem/ch-vacd-swissmedic-cs", "637", "Boostrix")));
		immunization.setLotNumber(flat.path(LOT_KEY).asText());
		immunization.setOccurrence(new DateTimeType(flat.path(TIME_KEY).asText()));
		immunization.addProtocolApplied().addTargetDisease(
				new CodeableConcept().addCoding(new Coding("http://snomed.info/sct", "397430003", "Diphtheria")));
		Bundle bundle = new Bundle();
		bundle.addEntry().setResource(immunization);
		return fhirContext.newJsonParser().encodeResourceToString(bundle);
	}

	/**
	 * openFHIR, FHIR to FLAT: the mapped fields of the Immunization in the Bundle.
	 * Like the real one it returns less than the EHR holds, and a context that
	 * differs from call to call.
	 */
	private String toOpenEhr(String bundleJson) {
		Bundle bundle = fhirContext.newJsonParser().parseResource(Bundle.class, bundleJson);
		Immunization immunization = bundle.getEntry().stream().map(Bundle.BundleEntryComponent::getResource)
				.filter(Immunization.class::isInstance).map(Immunization.class::cast).findFirst().orElseThrow();
		ObjectNode flat = MAPPER.createObjectNode();
		flat.put("ctx/time", "call-" + System.nanoTime());
		flat.put(LOT_KEY, immunization.getLotNumber());
		flat.put(TIME_KEY, immunization.getOccurrenceDateTimeType().getValueAsString());
		return flat.toString();
	}

	/** Stored Immunization as the create path leaves it: composition-uid of version 1. */
	private static ResourceEntity storedImmunization() {
		ResourceEntity entity = new ResourceEntity();
		entity.setResourceType("Immunization");
		entity.setResourceId(IMMUNIZATION_ID);
		entity.setJson("{\"resourceType\":\"Immunization\",\"lotNumber\":\"LOT-V1\"}");
		entity.addIdentifier(new ResourceIdentifierEntity().setIdSystem("urn:che:epr:ch-vacd:composition-uid")
				.setIdValue(versionUid(1)).setResourceEntity(entity));
		entity.addIdentifier(new ResourceIdentifierEntity().setIdSystem("urn:che:epr:ch-vacd:ehr-id")
				.setIdValue("urn:uuid:" + EHR_ID).setResourceEntity(entity));
		entity.addReference(new ResourceReferenceEntity().setSourceField("Immunization.patient")
				.setTargetType("Patient").setTargetId(PATIENT_ID).setSourceEntity(entity));
		return entity;
	}

	private ResourceEntity storedPatient(String birthDate) {
		Patient patient = new Patient();
		patient.setId("Patient/" + PATIENT_ID);
		patient.addName().setFamily("Muster").addGiven("Max");
		patient.setBirthDateElement(new DateType(birthDate));
		ResourceEntity entity = new ResourceEntity();
		entity.setResourceType("Patient");
		entity.setResourceId(PATIENT_ID);
		entity.setJson(fhirContext.newJsonParser().encodeResourceToString(patient));
		return entity;
	}

	/** The Immunization as a client reads it, with {@code change} applied. */
	private ChVacdImmunization corrected(Consumer<ChVacdImmunization> change) {
		Immunization read = service.readImmunization(new IdType("Immunization", IMMUNIZATION_ID));
		ChVacdImmunization corrected = fhirContext.newJsonParser().parseResource(ChVacdImmunization.class,
				fhirContext.newJsonParser().encodeResourceToString(read));
		change.accept(corrected);
		return corrected;
	}

	private static IdType id(String ifMatchVersion) {
		return new IdType("Immunization", IMMUNIZATION_ID, ifMatchVersion);
	}

	private void assertNothingWritten() {
		verify(ehrbaseClient, never()).updateCompositionFlat(anyString(), anyString(), anyString(), anyString());
		verify(ehrbaseClient, never()).postCompositionFlat(anyString(), anyString(), anyString());
		verify(ehrbaseClient, never()).deleteComposition(anyString(), anyString());
		verify(store, never()).save(any());
		verifyNoInteractions(artefactRepository);
	}

	private void assertRejectedWithoutSideEffects(Class<? extends BaseServerResponseException> expected,
			String expectedMessage, IdType id, ChVacdImmunization corrected) {
		var ex = assertThrows(expected, () -> service.updateImmunization(id, corrected, null));
		assertTrue(ex.getMessage().contains(expectedMessage), ex.getMessage());
		assertNothingWritten();
	}

	// -------------------------------------------------------------------------
	// readImmunization / searchImmunizations
	// -------------------------------------------------------------------------

	@Test
	void readImmunization_readsLatestVersion_andReportsItInMeta() {
		ehrHolds(3, "LOT-V3", "2021-01-01T00:00:00+00:00");

		Immunization result = service.readImmunization(new IdType("Immunization", IMMUNIZATION_ID));

		assertEquals("LOT-V3", result.getLotNumber());
		assertEquals(IMMUNIZATION_ID, result.getIdElement().getIdPart());
		assertEquals("3", result.getMeta().getVersionId());
		assertEquals(committed, result.getMeta().getLastUpdated());
		assertEquals("Patient/" + PATIENT_ID, result.getPatient().getReference());
		// the stored composition-uid of version 1 is not read anymore
		verify(ehrbaseClient, never()).getCompositionFlat(anyString(), anyString());
	}

	@Test
	void readImmunization_commitTimeOfAnotherVersion_isNotReported() {
		ehrHolds(3, "LOT-V3", "2021-01-01T00:00:00+00:00");
		// a new version was committed between the two calls
		when(ehrbaseClient.getCompositionVersion(EHR_ID, COMPOSITION_UID))
				.thenReturn(new CompositionVersion(versionUid(4), new Date()));

		Immunization result = service.readImmunization(new IdType("Immunization", IMMUNIZATION_ID));

		assertEquals("3", result.getMeta().getVersionId());
		assertNull(result.getMeta().getLastUpdated());
	}

	@Test
	void searchImmunizations_reportsVersionInMeta() {
		ehrHolds(2, "LOT-V2", "2021-01-01T00:00:00+00:00");
		when(store.findByResourceType("Immunization")).thenReturn(List.of(entity));

		List<Immunization> result = service.searchImmunizations(new ReferenceParam("Patient/" + PATIENT_ID), null);

		assertEquals(1, result.size());
		assertEquals("2", result.get(0).getMeta().getVersionId());
		assertEquals(committed, result.get(0).getMeta().getLastUpdated());
	}

	// -------------------------------------------------------------------------
	// updateImmunization
	// -------------------------------------------------------------------------

	@Test
	void updateImmunization_correction_writesNewVersionWithOnlyTheChangedKeys() throws Exception {
		ChVacdImmunization corrected = corrected(imm -> {
			imm.setLotNumber("LOT-KORR");
			imm.setOccurrence(new DateTimeType("2021-02-02T00:00:00+00:00"));
		});

		Immunization result = service.updateImmunization(id("1"), corrected, null);

		ArgumentCaptor<String> flat = ArgumentCaptor.forClass(String.class);
		verify(ehrbaseClient).updateCompositionFlat(eq(EHR_ID), eq(versionUid(1)), flat.capture(),
				eq(ChVacdOpenEhrConstants.ADMIN_TEMPLATE));
		JsonNode written = MAPPER.readTree(flat.getValue());
		assertEquals("LOT-KORR", written.path(LOT_KEY).asText());
		assertEquals("2021-02-02T00:00:00+00:00", written.path(TIME_KEY).asText());
		assertEquals("performer", written.path(ONLY_IN_EHR_KEY).asText(), "Keys only the EHR holds are kept");
		assertEquals("{\"the\":\"original Bundle\"}", written.path(FEEDER_AUDIT_KEY).asText());
		assertFalse(written.has("ctx/time"), "The context of the mapping is not written");
		assertEquals(5, written.size());

		assertEquals("LOT-KORR", result.getLotNumber());
		assertEquals("2", result.getMeta().getVersionId());
		assertEquals(IMMUNIZATION_ID, result.getIdElement().getIdPart());

		// local store: new JSON, identifiers and references untouched
		verify(store).save(entity);
		assertTrue(entity.getJson().contains("LOT-KORR"));
		assertEquals(2, entity.getIdentifiers().size());
		assertEquals(versionUid(1), entity.getIdentifiers().get(0).getIdValue());
		assertEquals(1, entity.getReferences().size());

		// the steps are logged as one session, the written FLAT as SPLIT
		ArgumentCaptor<ArtefactEntity> artefacts = ArgumentCaptor.forClass(ArtefactEntity.class);
		verify(artefactRepository, times(4)).save(artefacts.capture());
		assertEquals(List.of(ArtefactEntityType.INBUNDLE, ArtefactEntityType.PROCBUNDLE, ArtefactEntityType.FLAT,
				ArtefactEntityType.SPLIT),
				artefacts.getAllValues().stream().map(ArtefactEntity::getArtefactType).toList());
		assertEquals(1, artefacts.getAllValues().stream().map(ArtefactEntity::getSessionId).distinct().count());
		assertTrue(artefacts.getAllValues().stream().allMatch(a -> PATIENT_ID.equals(a.getPatientId())));
		assertTrue(artefacts.getAllValues().get(0).getArtefact().contains("LOT-KORR"));
		assertEquals(flat.getValue(), artefacts.getAllValues().get(3).getArtefact());
	}

	@Test
	void updateImmunization_withoutIfMatch_isAccepted() {
		ChVacdImmunization corrected = corrected(imm -> imm.setLotNumber("LOT-KORR"));

		Immunization result = service.updateImmunization(new IdType("Immunization", IMMUNIZATION_ID), corrected,
				null);

		assertEquals("2", result.getMeta().getVersionId());
	}

	@Test
	void updateImmunization_unchanged_writesNothing() {
		ChVacdImmunization unchanged = corrected(imm -> {
		});

		Immunization result = service.updateImmunization(id("1"), unchanged, "{\"resourceType\":\"Provenance\"}");

		assertEquals("1", result.getMeta().getVersionId());
		assertNothingWritten();
	}

	@Test
	void updateImmunization_unknownId_isNotFound_andNotCreated() {
		String unknown = "bbbbbbbb-0000-4000-8000-000000000002";
		ChVacdImmunization corrected = corrected(imm -> imm.setId(unknown));

		assertThrows(ResourceNotFoundException.class,
				() -> service.updateImmunization(new IdType("Immunization", unknown), corrected, null));

		assertNothingWritten();
		verify(openFhirClient, never()).toOpenEhr(anyString());
	}

	@Test
	void updateImmunization_staleIfMatch_isRejected() {
		ehrHolds(2, "LOT-V2", "2021-01-01T00:00:00+00:00");
		ChVacdImmunization corrected = corrected(imm -> imm.setLotNumber("LOT-KORR"));

		assertRejectedWithoutSideEffects(PreconditionFailedException.class, "is at version 2, not at version 1",
				id("1"), corrected);
	}

	@Test
	void updateImmunization_changedPatient_isRejected() {
		ChVacdImmunization corrected = corrected(
				imm -> imm.setPatient(new Reference("Patient/99999999-0000-4000-8000-000000000009")));

		assertRejectedWithoutSideEffects(UnprocessableEntityException.class, "Immunization.patient must not be changed",
				id("1"), corrected);
	}

	@Test
	void updateImmunization_changedStatus_isRejected() {
		ChVacdImmunization corrected = corrected(
				imm -> imm.setStatus(Immunization.ImmunizationStatus.NOTDONE));

		assertRejectedWithoutSideEffects(UnprocessableEntityException.class, "status must stay 'completed'", id("1"),
				corrected);
	}

	@Test
	void updateImmunization_dateBeforeBirth_isRejected() {
		ChVacdImmunization corrected = corrected(imm -> imm.setOccurrence(new DateTimeType("2019-01-01")));

		assertRejectedWithoutSideEffects(UnprocessableEntityException.class, "must not be before Patient.birthDate",
				id("1"), corrected);
	}

	@Test
	void updateImmunization_changedIdentifier_isRejected() {
		ChVacdImmunization corrected = corrected(imm -> imm.getIdentifier().clear());

		assertRejectedWithoutSideEffects(UnprocessableEntityException.class,
				"Immunization.identifier must not be changed", id("1"), corrected);
	}

	@Test
	void updateImmunization_ehrRejectsVersion_isPreconditionFailed_withoutLocalChange() {
		ChVacdImmunization corrected = corrected(imm -> imm.setLotNumber("LOT-KORR"));
		// another correction was committed after the current version was read
		when(ehrbaseClient.updateCompositionFlat(eq(EHR_ID), anyString(), anyString(), anyString()))
				.thenThrow(new PreconditionFailedException("not the latest version anymore"));

		assertThrows(PreconditionFailedException.class, () -> service.updateImmunization(id("1"), corrected, null));

		verify(store, never()).save(any());
		assertFalse(entity.getJson().contains("LOT-KORR"));
	}

	@Test
	void updateImmunization_ehrRejectsComposition_isServerError_withoutLocalChange() {
		ChVacdImmunization corrected = corrected(imm -> imm.setLotNumber("LOT-KORR"));
		when(ehrbaseClient.updateCompositionFlat(eq(EHR_ID), anyString(), anyString(), anyString()))
				.thenThrow(new RuntimeException("EHRbase PUT composition 400 BAD_REQUEST: ..."));

		RuntimeException ex = assertThrows(RuntimeException.class,
				() -> service.updateImmunization(id("1"), corrected, null));

		// HAPI answers 500 for anything that is not one of its own exceptions
		assertFalse(ex instanceof BaseServerResponseException);
		verify(store, never()).save(any());
		assertFalse(entity.getJson().contains("LOT-KORR"));
	}

	@Test
	void updateImmunization_withProvenance_storesItForTheNewVersion() {
		ChVacdImmunization corrected = corrected(imm -> imm.setLotNumber("LOT-KORR"));

		service.updateImmunization(id("1"), corrected,
				"{\"resourceType\":\"Provenance\",\"reason\":[{\"text\":\"Falsches Lot erfasst\"}]}");

		ArgumentCaptor<ResourceEntity> saved = ArgumentCaptor.forClass(ResourceEntity.class);
		verify(store, times(2)).save(saved.capture());
		ResourceEntity provenanceEntity = saved.getAllValues().stream()
				.filter(e -> "Provenance".equals(e.getResourceType())).findFirst().orElseThrow();
		Provenance provenance = fhirContext.newJsonParser().parseResource(Provenance.class,
				provenanceEntity.getJson());
		assertEquals("Falsches Lot erfasst", provenance.getReasonFirstRep().getText());
		assertEquals("Immunization/" + IMMUNIZATION_ID + "/_history/2", provenance.getTargetFirstRep().getReference());
		assertTrue(provenance.hasRecorded());
		assertEquals(provenance.getIdElement().getIdPart(), provenanceEntity.getResourceId());
		assertEquals(IMMUNIZATION_ID, provenanceEntity.getReferences().get(0).getTargetId());
	}

	@Test
	void updateImmunization_invalidProvenance_isRejected() {
		ChVacdImmunization corrected = corrected(imm -> imm.setLotNumber("LOT-KORR"));

		assertThrows(InvalidRequestException.class,
				() -> service.updateImmunization(id("1"), corrected, "not a Provenance"));

		assertNothingWritten();
	}

	// -------------------------------------------------------------------------
	// updateImmunization: marking as entered-in-error
	// -------------------------------------------------------------------------

	private static final String REASON = "Falscher Patient gewählt";

	/** The Immunization as a client reads it, marked with {@code reason}. */
	private ChVacdImmunization marking(String reason) {
		return corrected(imm -> {
			imm.setStatus(Immunization.ImmunizationStatus.ENTEREDINERROR);
			if (reason != null) {
				imm.getStatusReason().setText(reason);
			}
		});
	}

	private Immunization stored(ResourceEntity entity) {
		return fhirContext.newJsonParser().parseResource(Immunization.class, entity.getJson());
	}

	@Test
	void markEnteredInError_keepsSnapshotWithReason_atTheVersionOfTheDeletion() {
		ehrHolds(2, "LOT-V2", "2021-01-01T00:00:00+00:00");

		Immunization result = service.updateImmunization(id("2"), marking(REASON), null);

		verify(ehrbaseClient).deleteComposition(EHR_ID, versionUid(2));
		assertEquals(Immunization.ImmunizationStatus.ENTEREDINERROR, result.getStatus());
		assertEquals(REASON, result.getStatusReason().getText());
		assertEquals("3", result.getMeta().getVersionId());
		assertNotNull(result.getMeta().getLastUpdated());
		assertEquals(IMMUNIZATION_ID, result.getIdElement().getIdPart());

		// local store: the snapshot, identifiers and references untouched
		verify(store).save(entity);
		Immunization snapshot = stored(entity);
		assertEquals(Immunization.ImmunizationStatus.ENTEREDINERROR, snapshot.getStatus());
		assertEquals(REASON, snapshot.getStatusReason().getText());
		assertEquals("3", snapshot.getMeta().getVersionId());
		assertEquals("LOT-V2", snapshot.getLotNumber());
		assertEquals("Patient/" + PATIENT_ID, snapshot.getPatient().getReference());
		assertEquals(2, entity.getIdentifiers().size());
		assertEquals(1, entity.getReferences().size());

		// nothing is written to the EHR but the deletion
		verify(ehrbaseClient, never()).updateCompositionFlat(anyString(), anyString(), anyString(), anyString());
		verify(openFhirClient, never()).toOpenEhr(anyString());
	}

	@Test
	void markEnteredInError_takesNothingButTheReasonFromTheRequest() {
		ChVacdImmunization marking = marking(REASON);
		marking.setLotNumber("LOT-ANDERS");
		marking.setOccurrence(new DateTimeType("2022-02-02T00:00:00+00:00"));

		Immunization result = service.updateImmunization(id("1"), marking, null);

		assertEquals("LOT-V1", result.getLotNumber());
		assertEquals("2021-01-01T00:00:00+00:00", result.getOccurrenceDateTimeType().getValueAsString());
		assertEquals("LOT-V1", stored(entity).getLotNumber());
	}

	@Test
	void markEnteredInError_logsTheRequestAndTheDeletedVersion_asOneSession() {
		String deletedFlat = inEhr.flat();

		service.updateImmunization(id("1"), marking(REASON), null);

		ArgumentCaptor<ArtefactEntity> artefacts = ArgumentCaptor.forClass(ArtefactEntity.class);
		verify(artefactRepository, times(2)).save(artefacts.capture());
		assertEquals(List.of(ArtefactEntityType.INBUNDLE, ArtefactEntityType.FROMEHR),
				artefacts.getAllValues().stream().map(ArtefactEntity::getArtefactType).toList());
		assertEquals(1, artefacts.getAllValues().stream().map(ArtefactEntity::getSessionId).distinct().count());
		assertTrue(artefacts.getAllValues().stream().allMatch(a -> PATIENT_ID.equals(a.getPatientId())));
		assertTrue(artefacts.getAllValues().get(0).getArtefact().contains(REASON));
		assertEquals(deletedFlat, artefacts.getAllValues().get(1).getArtefact());
	}

	@Test
	void markEnteredInError_writesLocally_beforeTheCompositionIsDeleted() {
		service.updateImmunization(id("1"), marking(REASON), null);

		InOrder order = inOrder(artefactRepository, store, ehrbaseClient);
		order.verify(artefactRepository, times(2)).save(any());
		order.verify(store).save(entity);
		order.verify(store).save(argThat((ResourceEntity e) -> "Provenance".equals(e.getResourceType())));
		order.verify(store).flush();
		order.verify(ehrbaseClient).deleteComposition(EHR_ID, versionUid(1));
		order.verifyNoMoreInteractions();
	}

	@Test
	void markEnteredInError_ehrRejectsDeletion_isPreconditionFailed() {
		// another correction was committed after the current version was read
		doThrow(new PreconditionFailedException("not the latest version anymore")).when(ehrbaseClient)
				.deleteComposition(eq(EHR_ID), anyString());

		// the transaction rolls back the local changes
		assertThrows(PreconditionFailedException.class,
				() -> service.updateImmunization(id("1"), marking(REASON), null));
	}

	@Test
	void markEnteredInError_withoutIfMatch_isRejected() {
		assertRejectedWithoutSideEffects(PreconditionFailedException.class, "requires If-Match",
				new IdType("Immunization", IMMUNIZATION_ID), marking(REASON));
	}

	@Test
	void markEnteredInError_staleIfMatch_isRejected() {
		ChVacdImmunization marking = marking(REASON);
		ehrHolds(2, "LOT-V2", "2021-01-01T00:00:00+00:00");

		assertRejectedWithoutSideEffects(PreconditionFailedException.class, "is at version 2, not at version 1",
				id("1"), marking);
	}

	@Test
	void markEnteredInError_withoutReason_isRejected() {
		assertRejectedWithoutSideEffects(UnprocessableEntityException.class, "statusReason.text", id("1"),
				marking(null));
		assertRejectedWithoutSideEffects(UnprocessableEntityException.class, "statusReason.text", id("1"),
				marking("  "));
	}

	@Test
	void markEnteredInError_changedPatient_isRejected() {
		ChVacdImmunization marking = marking(REASON);
		marking.setPatient(new Reference("Patient/99999999-0000-4000-8000-000000000009"));

		assertRejectedWithoutSideEffects(UnprocessableEntityException.class,
				"Immunization.patient must not be changed by marking", id("1"), marking);
	}

	@Test
	void markEnteredInError_changedIdentifier_isRejected() {
		ChVacdImmunization marking = marking(REASON);
		marking.getIdentifier().clear();

		assertRejectedWithoutSideEffects(UnprocessableEntityException.class,
				"Immunization.identifier must not be changed by marking", id("1"), marking);
	}

	@Test
	void markEnteredInError_withProvenance_storesItForTheVersionOfTheDeletion() {
		service.updateImmunization(id("1"), marking(REASON),
				"{\"resourceType\":\"Provenance\",\"reason\":[{\"text\":\"Aus dem Header\"}]}");

		Provenance provenance = storedProvenance();
		assertEquals("Aus dem Header", provenance.getReasonFirstRep().getText());
		assertEquals("Immunization/" + IMMUNIZATION_ID + "/_history/2", provenance.getTargetFirstRep().getReference());
	}

	@Test
	void markEnteredInError_withoutProvenance_storesOneWithTheReason() {
		service.updateImmunization(id("1"), marking(REASON), null);

		Provenance provenance = storedProvenance();
		assertEquals(REASON, provenance.getReasonFirstRep().getText());
		assertEquals("Immunization/" + IMMUNIZATION_ID + "/_history/2", provenance.getTargetFirstRep().getReference());
		assertTrue(provenance.hasRecorded());
	}

	private Provenance storedProvenance() {
		ArgumentCaptor<ResourceEntity> saved = ArgumentCaptor.forClass(ResourceEntity.class);
		verify(store, times(2)).save(saved.capture());
		ResourceEntity provenanceEntity = saved.getAllValues().stream()
				.filter(e -> "Provenance".equals(e.getResourceType())).findFirst().orElseThrow();
		assertEquals(IMMUNIZATION_ID, provenanceEntity.getReferences().get(0).getTargetId());
		return fhirContext.newJsonParser().parseResource(Provenance.class, provenanceEntity.getJson());
	}

	@Test
	void readImmunization_marked_isReadFromTheSnapshot_withoutTheEhr() {
		service.updateImmunization(id("1"), marking(REASON), null);
		clearInvocations(ehrbaseClient, openFhirClient);

		Immunization result = service.readImmunization(new IdType("Immunization", IMMUNIZATION_ID));

		assertEquals(Immunization.ImmunizationStatus.ENTEREDINERROR, result.getStatus());
		assertEquals(REASON, result.getStatusReason().getText());
		assertEquals("2", result.getMeta().getVersionId());
		assertEquals("LOT-V1", result.getLotNumber());
		assertEquals(IMMUNIZATION_ID, result.getIdElement().getIdPart());
		verifyNoInteractions(ehrbaseClient, openFhirClient);
	}

	@Test
	void updateImmunization_marked_cannotBeChangedAnymore() {
		ChVacdImmunization correction = corrected(imm -> imm.setLotNumber("LOT-KORR"));
		service.updateImmunization(id("1"), marking(REASON), null);
		clearInvocations(ehrbaseClient, openFhirClient, store, artefactRepository);

		var current = assertThrows(UnprocessableEntityException.class,
				() -> service.updateImmunization(id("2"), correction, null));
		assertTrue(current.getMessage().contains("is marked as entered-in-error"), current.getMessage());
		assertThrows(UnprocessableEntityException.class,
				() -> service.updateImmunization(new IdType("Immunization", IMMUNIZATION_ID), correction, null));
		assertThrows(UnprocessableEntityException.class,
				() -> service.updateImmunization(id("2"), marking(REASON), null));
		var stale = assertThrows(PreconditionFailedException.class,
				() -> service.updateImmunization(id("1"), correction, null));
		assertTrue(stale.getMessage().contains("is at version 2, not at version 1"), stale.getMessage());

		verifyNoInteractions(ehrbaseClient, openFhirClient, artefactRepository);
		verify(store, never()).save(any());
	}

	// -------------------------------------------------------------------------
	// createImmunization
	// -------------------------------------------------------------------------

	@Test
	void createImmunization_statusOtherThanCompleted_isRejected() {
		String practitionerId = "dddddddd-0000-4000-8000-000000000001";
		ResourceEntity practitioner = new ResourceEntity();
		practitioner.setResourceType("Practitioner");
		practitioner.setResourceId(practitionerId);
		lenient().when(store.findByResourceTypeAndResourceId("Practitioner", practitionerId))
				.thenReturn(List.of(practitioner));

		ChVacdImmunization immunization = new ChVacdImmunization();
		immunization.setStatus(Immunization.ImmunizationStatus.ENTEREDINERROR);
		immunization.setPatient(new Reference("Patient/" + PATIENT_ID));
		immunization.addPerformer().setActor(new Reference("Practitioner/" + practitionerId));

		var ex = assertThrows(UnprocessableEntityException.class, () -> service.createImmunization(immunization));
		assertTrue(ex.getMessage().contains("must be 'completed'"), ex.getMessage());
		verifyNoInteractions(ehrbaseClient, openFhirClient, artefactRepository);
	}

	// -------------------------------------------------------------------------
	// searchImmunizations by status, deleted Compositions
	// -------------------------------------------------------------------------

	private static final String MARKED_ID = "aaaaaaaa-0000-4000-8000-000000000002";
	private static final String MARKED_COMPOSITION_UID = "cccccccc-0000-4000-8000-000000000002";

	/** A second Immunization of the patient, marked as entered-in-error. */
	private ResourceEntity markedImmunization() {
		Immunization snapshot = new Immunization();
		snapshot.setId(MARKED_ID);
		snapshot.setStatus(Immunization.ImmunizationStatus.ENTEREDINERROR);
		snapshot.getStatusReason().setText(REASON);
		snapshot.getMeta().setVersionId("2");
		snapshot.setPatient(new Reference("Patient/" + PATIENT_ID));
		ResourceEntity marked = new ResourceEntity();
		marked.setResourceType("Immunization");
		marked.setResourceId(MARKED_ID);
		marked.setJson(fhirContext.newJsonParser().encodeResourceToString(snapshot));
		marked.addIdentifier(new ResourceIdentifierEntity().setIdSystem("urn:che:epr:ch-vacd:composition-uid")
				.setIdValue(MARKED_COMPOSITION_UID + "::local.ehrbase.org::1").setResourceEntity(marked));
		marked.addIdentifier(new ResourceIdentifierEntity().setIdSystem("urn:che:epr:ch-vacd:ehr-id")
				.setIdValue("urn:uuid:" + EHR_ID).setResourceEntity(marked));
		marked.addReference(new ResourceReferenceEntity().setSourceField("Immunization.patient")
				.setTargetType("Patient").setTargetId(PATIENT_ID).setSourceEntity(marked));
		return marked;
	}

	private List<String> search(TokenParam status) {
		return service.searchImmunizations(new ReferenceParam("Patient/" + PATIENT_ID), status).stream()
				.map(imm -> imm.getIdElement().getIdPart()).toList();
	}

	@Test
	void searchImmunizations_withoutStatus_findsMarkedAndLive() {
		when(store.findByResourceType("Immunization")).thenReturn(List.of(entity, markedImmunization()));

		assertEquals(List.of(IMMUNIZATION_ID, MARKED_ID), search(null));
	}

	@Test
	void searchImmunizations_completed_leavesMarkedOut_withoutAskingTheEhr() {
		when(store.findByResourceType("Immunization")).thenReturn(List.of(entity, markedImmunization()));

		assertEquals(List.of(IMMUNIZATION_ID), search(new TokenParam("completed")));
		verify(ehrbaseClient, never()).getLatestCompositionFlat(anyString(), eq(MARKED_COMPOSITION_UID));
	}

	@Test
	void searchImmunizations_enteredInError_findsMarkedFromTheSnapshot_withoutAskingTheEhr() {
		when(store.findByResourceType("Immunization")).thenReturn(List.of(entity, markedImmunization()));

		List<Immunization> result = service.searchImmunizations(new ReferenceParam("Patient/" + PATIENT_ID),
				new TokenParam("http://hl7.org/fhir/event-status", "entered-in-error"));

		assertEquals(1, result.size());
		assertEquals(MARKED_ID, result.get(0).getIdElement().getIdPart());
		assertEquals(REASON, result.get(0).getStatusReason().getText());
		assertEquals("2", result.get(0).getMeta().getVersionId());
		verifyNoInteractions(ehrbaseClient, openFhirClient);
	}

	@Test
	void searchImmunizations_statusOfAnotherSystem_findsNothing() {
		when(store.findByResourceType("Immunization")).thenReturn(List.of(entity, markedImmunization()));

		assertEquals(List.of(), search(new TokenParam("http://example.org/other", "completed")));
		verifyNoInteractions(ehrbaseClient, openFhirClient);
	}

	@Test
	void searchImmunizations_deletedButNotMarked_isLeftOut() {
		when(store.findByResourceType("Immunization")).thenReturn(List.of(entity, markedImmunization()));
		// the Composition was deleted, the local marking was lost
		deleted = true;

		assertEquals(List.of(MARKED_ID), search(null));
		assertEquals(List.of(), search(new TokenParam("completed")));
	}

	@Test
	void readImmunization_deletedButNotMarked_isGone() {
		deleted = true;

		assertThrows(ResourceGoneException.class,
				() -> service.readImmunization(new IdType("Immunization", IMMUNIZATION_ID)));
	}
}
