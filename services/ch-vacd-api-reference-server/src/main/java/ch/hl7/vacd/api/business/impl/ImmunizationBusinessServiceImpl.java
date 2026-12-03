package ch.hl7.vacd.api.business.impl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Immunization;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.projecthusky.fhir.vacd.ch.common.resource.r4.ChVacdImmunization;
import org.projecthusky.fhir.vacd.ch.common.resource.r4.ChVacdImmunizationAdministrationDocument;
import org.projecthusky.fhir.vacd.ch.common.resource.r4.ChVacdMedicationForImmunization;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import ca.uhn.fhir.rest.param.ReferenceParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import ca.uhn.fhir.rest.server.exceptions.ResourceGoneException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import ch.hl7.vacd.api.business.ImmunizationBusinessService;
import ch.hl7.vacd.api.client.EhrbaseClient;
import ch.hl7.vacd.api.client.OpenFhirClient;
import ch.hl7.vacd.api.domain.CompositionVersion;
import ch.hl7.vacd.api.domain.FlatComposition;
import ch.hl7.vacd.api.entity.ArtefactEntity;
import ch.hl7.vacd.api.entity.ArtefactEntityType;
import ch.hl7.vacd.api.entity.ResourceEntity;
import ch.hl7.vacd.api.entity.ResourceReferenceEntity;
import ch.hl7.vacd.api.exceptions.CompositionDeletedException;
import ch.hl7.vacd.api.openehr.ChVacdOpenEhrConstants;
import ch.hl7.vacd.api.repo.ArtefactRepository;
import ch.hl7.vacd.api.repo.ResourceRepository;
import ch.hl7.vacd.api.utils.FlatDiff;
import ch.hl7.vacd.api.utils.RessourceUtil;
import jakarta.transaction.Transactional;

@Service
public class ImmunizationBusinessServiceImpl extends AbstractBusinessService implements ImmunizationBusinessService {

	private static final Logger log = LoggerFactory.getLogger(ImmunizationBusinessServiceImpl.class);

	public ImmunizationBusinessServiceImpl(FhirContext fhirContext, ResourceRepository store,
			ArtefactRepository artefactRepository, OpenFhirClient openFhirClient, EhrbaseClient ehrbaseClient) {
		super(fhirContext, store, artefactRepository, openFhirClient, ehrbaseClient);
	}

	@Override
	public Immunization createImmunization(ChVacdImmunization immunization) {

		validateImmunization(immunization);
		// a stored status other than completed would read as marked
		RessourceUtil.validateStatus(immunization);

		// Get ehr id
		String patientId = immunization.getPatient().getReferenceElement().getIdPart();

		ResourceEntity parResEnt = store.findByResourceTypeAndResourceId("Patient", patientId).stream().findFirst()
				.orElseThrow(() -> new IllegalArgumentException("Patient not found in local store: " + patientId));

		Patient patient = new Patient();
		patient.setId(patientId);
		if (parResEnt != null) {
			patient = fhirContext.newJsonParser().parseResource(patient.getClass(), parResEnt.getJson());
		}

		RessourceUtil.validateOccurrenceDate(immunization, patient);

		String ehrId = ehrbaseClient.findEhrByPatient(patientId);
		log.info("EHR ID for patient {}: {}", patientId, ehrId);

		// Create the immunization resource in the Open FHIR server
		immunization.addIdentifier(new Identifier()//
				.setSystem("urn:che:epr:ch-vacd:ehr-id")//
				.setValue("urn:uuid:" + ehrId)//
				.setUse(Identifier.IdentifierUse.SECONDARY));

		ChVacdMedicationForImmunization medication = immunization.getMedication();
		if(medication != null) {
			medication.addIdentifier(new Identifier()//
					.setSystem("urn:che:epr:ch-vacd:ehr-id")//
					.setValue("urn:uuid:" + ehrId)//
					.setUse(Identifier.IdentifierUse.SECONDARY));
		}

		// Convert FHIR resource to openEHR FLAT format via openFHIR.
		ChVacdImmunizationAdministrationDocument immAdmin = RessourceUtil.createImmunizationAdministrationDocument();
		immAdmin.addImmunization(immunization);
		immAdmin.setPatient(patient);

		String sessionId = UUID.randomUUID().toString();
		logArtefact(sessionId, patientId, ArtefactEntityType.INBUNDLE,
				fhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(immAdmin));

		/* Bundle retBundle = */processImmunizationAdmnistration(immAdmin, new HashMap<Resource, String>(),
				new ArrayList<>(), Arrays.asList(immunization), Arrays.asList(medication), ehrId, patientId, sessionId);

		return immunization;

	}

	private void validateImmunization(ChVacdImmunization immunization) {

		if (immunization.getId() == null || immunization.getId().isEmpty()) {
			immunization.setId(UUID.randomUUID().toString());
		} else {
			immunization.setId(RessourceUtil.removeUrn(immunization.getId()));
		}

		immunization.getMeta().getProfile().stream()
				.filter(profile -> !profile.getValue()
						.equals("http://fhir.ch/ig/ch-vacd/StructureDefinition/ch-vacd-immunization"))
				.findFirst().ifPresent(profile -> {
					throw new IllegalArgumentException(
							"Invalid profile for Immunization resource: " + profile.getValue());
				});

		if (immunization.getPatient() == null || immunization.getPatient().isEmpty()) {
			throw new IllegalArgumentException("Immunization resource must have a patient reference.");
		}
		if (immunization.getPerformerFirstRep() != null && (immunization.getPerformerFirstRep().getActor() == null
				|| immunization.getPerformerFirstRep().getActor().isEmpty())) {
			throw new IllegalArgumentException("Immunization resource must have a performer actor reference.");
		}
		IIdType patRefEle = immunization.getPatient().getReferenceElement();
		checkForReference(patRefEle.getResourceType(), patRefEle.getIdPart());

		IIdType perfRefEle = immunization.getPerformerFirstRep().getActor().getReferenceElement();
		checkForReference(perfRefEle.getResourceType(), perfRefEle.getIdPart());

		if (immunization instanceof ChVacdImmunization) {
			ChVacdImmunization imm = (ChVacdImmunization) immunization;
			if (imm.getRecorder() != null && imm.getRecorder().getReferenceElement() != null) {
				IIdType recRefEle = imm.getRecorder().getReferenceElement();
				checkForReference(recRefEle.getResourceType(), recRefEle.getIdPart());
			}
		}
	}

	@Override
	@Transactional
	public Immunization readImmunization(IdType id) {

		List<ResourceEntity> found = store.findByResourceTypeAndResourceId("Immunization", id.getIdPart());
		if (found != null && !found.isEmpty()) {
			Optional<Immunization> marked = markedSnapshot(found.get(0));
			if (marked.isPresent()) {
				return marked.get();
			}
			return loadCurrent(found.get(0)).immunization();

//			try {
//				log.info(entity.getJson());
//				return (Immunization) fhirContext.newJsonParser().parseResource(entity.getJson());
//			} catch (Exception ex) {
//				// Try to get the FHIR json from the endpoint
//				String fhirJson = openFhirClient.toFhir(entity.getJson());
//				log.info("Parsed FHIR JSON from openFHIR: " + fhirJson);
//				try {
//					return (Immunization) fhirContext.newJsonParser().parseResource(fhirJson);
//				} catch (Exception ex2) {
//					log.error("Failed to parse FHIR JSON for Immunization id={}: {}", id.getIdPart(), ex2.getMessage());
//				}
//			}
		}
		return new Immunization();
	}

	/**
	 * The current state of a stored Immunization: the latest version of its
	 * Composition in the EHR and the Immunization read from it.
	 */
	private record Current(String ehrId, String versionUid, String flat, Immunization immunization) {
	}

	/**
	 * Loads the latest version of the Composition of a stored Immunization from the
	 * EHR and converts it to FHIR. The stored composition-uid may carry the version
	 * the Immunization was created with; only its versioned object uid is used.
	 *
	 * @throws ResourceGoneException if the Composition is deleted in the EHR
	 */
	private Current loadCurrent(ResourceEntity entity) {
		String compositionuid = entity.getIdentifiers().stream()
				.filter(idt -> "urn:che:epr:ch-vacd:composition-uid".equals(idt.getIdSystem())).findFirst()
				.orElseThrow(() -> new IllegalArgumentException(
						"Stored Immunization resource does not have composition-uid identifier"))
				.getIdValue();

		String ehrId = RessourceUtil.removeUrn(entity.getIdentifiers().stream()
				.filter(idt -> "urn:che:epr:ch-vacd:ehr-id".equals(idt.getIdSystem())).findFirst()
				.orElseThrow(() -> new IllegalArgumentException(
						"Stored Immunization resource does not have ehr-id identifier"))
				.getIdValue());

		String versionedObjectUid = CompositionVersion.versionedObjectUid(compositionuid);
		FlatComposition composition;
		try {
			composition = ehrbaseClient.getLatestCompositionFlat(ehrId, versionedObjectUid);
		} catch (CompositionDeletedException e) {
			// a marking whose local changes were lost after the deletion
			log.error("Composition {} of Immunization id={} is deleted, but the Immunization is not marked as "
					+ "entered-in-error", versionedObjectUid, entity.getResourceId());
			throw new ResourceGoneException("Immunization/" + entity.getResourceId() + " is not available anymore");
		}
		String flatImmJson = composition.flat();
		log.info("Retrieved flat JSON for compositionUid={} ehrId={}:\n{}", composition.versionUid(), ehrId,
				flatImmJson);

		List<ResourceReferenceEntity> references = entity.getReferences();
		log.info("References for Immunization id={}: {}", entity.getResourceId(), references);
		Optional<ResourceReferenceEntity> patientReference = references.stream()
				.filter(ref -> "Immunization.patient".equals(ref.getSourceField())).findFirst();

		String fhirString = openFhirClient.toFhir(flatImmJson);
		log.info("toFhir:\n{}", fhirString);
		Bundle fromEhr = fhirContext.newJsonParser().parseResource(Bundle.class, fhirString);

		Optional<Immunization> immOpt = fromEhr.getEntry().stream()
				.filter(entry -> entry.getResource() instanceof Immunization).findFirst()
				.map(entry -> (Immunization) entry.getResource());

		if (immOpt.isPresent()) {
			Immunization imm = immOpt.get();
			imm.setId(entity.getResourceId());

			// HAPI builds the ETag and Last-Modified headers from these.
			CompositionVersion version = ehrbaseClient.getCompositionVersion(ehrId, versionedObjectUid);
			imm.getMeta().setVersionId(CompositionVersion.versionNumber(composition.versionUid()));
			if (version != null && composition.versionUid().equals(version.versionUid())) {
				imm.getMeta().setLastUpdated(version.timeCommitted());
			}

			if (patientReference.isPresent()) {
				imm.setPatient(new Reference().setReference(
						patientReference.get().getTargetType() + "/" + patientReference.get().getTargetId()));
			}

			RessourceUtil.fixProtocolApplied(imm);

			log.info("Immunization:\n{}", fhirContext.newJsonParser().encodeResourceToString(imm));
			return new Current(ehrId, composition.versionUid(), flatImmJson, imm);
		} else {
			throw new IllegalStateException(
					"No Immunization resource found in Composition with uid=" + composition.versionUid());
		}
	}

	/**
	 * The snapshot of an Immunization marked as entered-in-error. Its Composition
	 * is deleted in the EHR, so the snapshot in the local store is all there is.
	 *
	 * @return the snapshot, or empty if the Immunization is not marked
	 */
	private Optional<Immunization> markedSnapshot(ResourceEntity entity) {
		Immunization stored;
		try {
			stored = fhirContext.newJsonParser().parseResource(Immunization.class, entity.getJson());
		} catch (DataFormatException e) {
			log.warn("Stored JSON of Immunization id={} is not an Immunization: {}", entity.getResourceId(),
					e.getMessage());
			return Optional.empty();
		}
		if (stored.getStatus() != Immunization.ImmunizationStatus.ENTEREDINERROR) {
			return Optional.empty();
		}
		stored.setId(entity.getResourceId());
		return Optional.of(stored);
	}

	/**
	 * Corrects the content of a stored Immunization by writing a new version of its
	 * Composition. Only the keys that differ between the current and the corrected
	 * Immunization are written, see {@link FlatDiff}. With status entered-in-error
	 * the Immunization is marked instead, see {@link #markEnteredInError}.
	 */
	@Override
	@Transactional
	public Immunization updateImmunization(IdType id, ChVacdImmunization resource, String provenance) {

		List<ResourceEntity> found = store.findByResourceTypeAndResourceId("Immunization", id.getIdPart());
		if (found == null || found.isEmpty()) {
			throw new ResourceNotFoundException(id);
		}
		ResourceEntity entity = found.get(0);

		Optional<Immunization> marked = markedSnapshot(entity);
		if (marked.isPresent()) {
			String markedVersion = marked.get().getMeta().getVersionId();
			if (id.hasVersionIdPart() && !id.getVersionIdPart().equals(markedVersion)) {
				throw new PreconditionFailedException("Immunization/" + id.getIdPart() + " is at version "
						+ markedVersion + ", not at version " + id.getVersionIdPart());
			}
			throw new UnprocessableEntityException(
					"Immunization/" + id.getIdPart() + " is marked as entered-in-error and cannot be changed");
		}

		if (resource.getStatus() == Immunization.ImmunizationStatus.ENTEREDINERROR) {
			return markEnteredInError(id, entity, resource, provenance);
		}

		Provenance provenanceResource = parseProvenance(provenance);

		Current current = loadCurrent(entity);
		String currentVersion = CompositionVersion.versionNumber(current.versionUid());
		if (id.hasVersionIdPart() && !id.getVersionIdPart().equals(currentVersion)) {
			throw new PreconditionFailedException("Immunization/" + id.getIdPart() + " is at version "
					+ currentVersion + ", not at version " + id.getVersionIdPart());
		}

		String patientId = current.immunization().getPatient().getReferenceElement().getIdPart();
		Patient patient = getResourceEntry("Patient", patientId);
		if (patient == null) {
			throw new IllegalStateException("Patient not found in local store: " + patientId);
		}
		validateCorrection(current.immunization(), resource, patient);

		Mapping correctedMapping = toFlat(resource, patient);
		FlatDiff.Diff diff = FlatDiff.between(toFlat(current.immunization(), patient).flat(),
				correctedMapping.flat());
		if (diff.isEmpty()) {
			log.info("Immunization id={} is unchanged, no new version", id.getIdPart());
			return current.immunization();
		}
		log.info("Correcting Immunization id={}: changed={} removed={}", id.getIdPart(), diff.changed().keySet(),
				diff.removed());

		String correctedFlat = FlatDiff.apply(current.flat(), diff);

		// only a correction that writes a new version is logged
		String sessionId = UUID.randomUUID().toString();
		logArtefact(sessionId, patientId, ArtefactEntityType.INBUNDLE, correctedMapping.inBundle());
		logArtefact(sessionId, patientId, ArtefactEntityType.PROCBUNDLE, correctedMapping.procBundle());
		logArtefact(sessionId, patientId, ArtefactEntityType.FLAT, correctedMapping.flat());
		logArtefact(sessionId, patientId, ArtefactEntityType.SPLIT, correctedFlat);

		String versionUid = ehrbaseClient.updateCompositionFlat(current.ehrId(), current.versionUid(),
				correctedFlat, ChVacdOpenEhrConstants.ADMIN_TEMPLATE);
		log.info("Stored Composition uid={} for Immunization id={}", versionUid, id.getIdPart());

		// identifiers and references of the entity stay as they are
		entity.setJson(fhirContext.newJsonParser().encodeResourceToString(resource));
		store.save(entity);
		if (provenanceResource != null) {
			storeProvenance(provenanceResource, id.getIdPart(), CompositionVersion.versionNumber(versionUid));
		}

		return loadCurrent(entity).immunization();
	}

	/**
	 * The rules a correction has to meet. This is the one place for them.
	 *
	 * @param current   the Immunization as it is stored
	 * @param corrected the Immunization as it should be
	 * @param patient   the patient of the stored Immunization
	 */
	private void validateCorrection(Immunization current, Immunization corrected, Patient patient) {
		validateSameImmunization(current, corrected, "a correction");

		if (corrected.getStatus() != Immunization.ImmunizationStatus.COMPLETED) {
			throw new UnprocessableEntityException("Immunization.status must stay 'completed' in a correction");
		}
		RessourceUtil.validateOccurrenceDate(corrected, patient);
	}

	/**
	 * The rules a marking as entered-in-error has to meet. Apart from these, nothing
	 * is taken from the marking.
	 *
	 * @param current the Immunization as it is stored
	 * @param marking the Immunization as the client sent it
	 */
	private void validateMarking(Immunization current, Immunization marking) {
		validateSameImmunization(current, marking, "marking it as entered-in-error");

		if (!marking.getStatusReason().hasText() || marking.getStatusReason().getText().isBlank()) {
			throw new UnprocessableEntityException(
					"Immunization.statusReason.text must give the reason for marking it as entered-in-error");
		}
	}

	private void validateSameImmunization(Immunization current, Immunization changed, String by) {
		String currentPatientId = current.getPatient().getReferenceElement().getIdPart();
		String changedPatientId = RessourceUtil.removeUrn(changed.getPatient().getReferenceElement().getIdPart());
		if (!currentPatientId.equals(changedPatientId)) {
			throw new UnprocessableEntityException("Immunization.patient must not be changed by " + by);
		}

		// the export finds the stored Immunization by these
		if (!identifiers(current).equals(identifiers(changed))) {
			throw new UnprocessableEntityException("Immunization.identifier must not be changed by " + by);
		}
	}

	/**
	 * Marks a stored Immunization as entered-in-error. Its Composition is deleted
	 * in the EHR, which keeps the earlier versions; the local store keeps a
	 * snapshot of the Immunization as it was, with status entered-in-error and the
	 * reason. The snapshot is built from the stored Immunization, not from the
	 * request. Marking is final.
	 * <p>
	 * The local changes are written first and the Composition is deleted last: an
	 * EHR failure rolls the local changes back, a deletion in the EHR cannot be
	 * rolled back by us.
	 */
	private Immunization markEnteredInError(IdType id, ResourceEntity entity, ChVacdImmunization resource,
			String provenance) {
		if (!id.hasVersionIdPart()) {
			throw new PreconditionFailedException(
					"Marking Immunization/" + id.getIdPart() + " as entered-in-error requires If-Match");
		}
		Provenance provenanceResource = parseProvenance(provenance);

		Current current = loadCurrent(entity);
		String currentVersion = CompositionVersion.versionNumber(current.versionUid());
		if (!id.getVersionIdPart().equals(currentVersion)) {
			throw new PreconditionFailedException("Immunization/" + id.getIdPart() + " is at version "
					+ currentVersion + ", not at version " + id.getVersionIdPart());
		}
		validateMarking(current.immunization(), resource);
		String reason = resource.getStatusReason().getText();

		// EHRbase writes the deletion as the version after the deleted one
		String markedVersion = String.valueOf(Integer.parseInt(currentVersion) + 1);
		Immunization snapshot = current.immunization().copy();
		snapshot.setStatus(Immunization.ImmunizationStatus.ENTEREDINERROR);
		snapshot.setStatusReason(new CodeableConcept().setText(reason));
		snapshot.getMeta().setVersionId(markedVersion);
		snapshot.getMeta().setLastUpdated(new Date());
		log.info("Marking Immunization id={} as entered-in-error at version {}", id.getIdPart(), markedVersion);

		String patientId = current.immunization().getPatient().getReferenceElement().getIdPart();
		String sessionId = UUID.randomUUID().toString();
		artefactRepository.save(new ArtefactEntity(sessionId, patientId, ArtefactEntityType.INBUNDLE,
				fhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(resource)));
		artefactRepository.save(new ArtefactEntity(sessionId, patientId, ArtefactEntityType.FROMEHR, current.flat()));

		// identifiers and references of the entity stay as they are
		entity.setJson(fhirContext.newJsonParser().encodeResourceToString(snapshot));
		store.save(entity);
		if (provenanceResource == null) {
			provenanceResource = new Provenance();
			provenanceResource.addReason().setText(reason);
		}
		storeProvenance(provenanceResource, id.getIdPart(), markedVersion);
		store.flush();

		ehrbaseClient.deleteComposition(current.ehrId(), current.versionUid());
		return snapshot;
	}

	private static Set<String> identifiers(Immunization immunization) {
		return immunization.getIdentifier().stream().map(idt -> idt.getSystem() + "|" + idt.getValue())
				.collect(Collectors.toSet());
	}

	/**
	 * The steps of mapping an Immunization to a FLAT Composition, named after the
	 * artefacts they are logged as.
	 */
	private record Mapping(String inBundle, String procBundle, String flat) {
	}

	private Mapping toFlat(Immunization immunization, Patient patient) {
		// work on a copy: the document resolves the patient from the reference
		ChVacdImmunization imm = fhirContext.newJsonParser().parseResource(ChVacdImmunization.class,
				fhirContext.newJsonParser().encodeResourceToString(immunization));
		imm.setPatient(new Reference(patient));

		ChVacdImmunizationAdministrationDocument immAdmin = RessourceUtil.createImmunizationAdministrationDocument();
		immAdmin.addImmunization(imm);
		immAdmin.setPatient(patient);

		String inBundle = fhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(immAdmin);

		ChVacdImmunizationAdministrationDocument chvacdToEHR = RessourceUtil
				.createOpenFhirImmunizationAdministrationDocument(immAdmin, fhirContext);
		String procBundle = fhirContext.newJsonParser().encodeResourceToString(chvacdToEHR);
		String flatJson = openFhirClient.toOpenEhr(procBundle);

		List<String> splitDocuments = RessourceUtil.splitByMedicationManagement(flatJson);
		if (splitDocuments.size() != 1) {
			throw new IllegalStateException(
					"Expected one Composition for one Immunization, got " + splitDocuments.size());
		}
		return new Mapping(inBundle, procBundle, splitDocuments.get(0));
	}

	private Provenance parseProvenance(String provenance) {
		if (provenance == null || provenance.isBlank()) {
			return null;
		}
		try {
			return fhirContext.newJsonParser().parseResource(Provenance.class, provenance);
		} catch (DataFormatException e) {
			throw new InvalidRequestException("X-Provenance must be a Provenance resource in JSON: " + e.getMessage());
		}
	}

	private void storeProvenance(Provenance provenance, String immunizationId, String version) {
		provenance.setId(UUID.randomUUID().toString());
		provenance.setTarget(List.of(new Reference("Immunization/" + immunizationId + "/_history/" + version)));
		if (!provenance.hasRecorded()) {
			provenance.setRecorded(new Date());
		}

		ResourceEntity entity = new ResourceEntity();
		entity.setResourceType(provenance.fhirType());
		entity.setResourceId(provenance.getIdElement().getIdPart());
		// keep the version in the target reference; the parser strips it by default
		entity.setJson(fhirContext.newJsonParser().setStripVersionsFromReferences(false)
				.encodeResourceToString(provenance));
		entity.addReference(new ResourceReferenceEntity()
				.setTargetType("Immunization")
				.setTargetId(immunizationId)
				.setSourceEntity(entity)
				.setSourceField("Provenance.target"));
		store.save(entity);
	}

	/**
	 * The Immunizations of a patient. The status is known from the local store, so
	 * Immunizations of another status are left out before the EHR is asked. An
	 * Immunization whose Composition is deleted but which is not marked is left
	 * out, it is never shown as valid.
	 *
	 * @param status the status to search for, or null for all
	 */
	@Override
	@Transactional
	public List<Immunization> searchImmunizations(ReferenceParam patient, TokenParam status) {
		List<ResourceEntity> stored = store.findByResourceType("Immunization");
		List<Immunization> out = new ArrayList<>();
		for (ResourceEntity e : stored) {

			if (!e.getReferences().stream()
					.filter(ref -> ("Immunization.patient".equals(ref.getSourceField())
							&& "Patient".equals(ref.getTargetType()) && ref.getTargetId().equals(patient.getIdPart())))
					.findFirst().isPresent()) {
				continue;
			}
			Optional<Immunization> marked = markedSnapshot(e);
			Immunization.ImmunizationStatus storedStatus = marked.isPresent()
					? Immunization.ImmunizationStatus.ENTEREDINERROR
					: Immunization.ImmunizationStatus.COMPLETED;
			if (!matches(status, storedStatus)) {
				continue;
			}
			if (marked.isPresent()) {
				out.add(marked.get());
				continue;
			}
			try {
				out.add(loadCurrent(e).immunization());
			} catch (ResourceGoneException ex) {
				// logged by loadCurrent
			}

//			var imm = ((Immunization) fhirContext.newJsonParser().parseResource(e.getJson()));
//			imm.setId(e.getResourceId());
//			if (patient == null) {
//				out.add(imm);
//				continue;
//			}
//			if (imm.getPatient() == null || imm.getPatient().getReference() == null
//					|| !imm.getPatient().getReference().equals("urn:uuid:" + patient.getValue())) {
//				log.info("Skipping Immunization id={} due to patient reference mismatch: expected {}, actual {}",
//						imm.getId(), "urn:uuid:" + patient.getValue(),
//						imm.getPatient() != null ? imm.getPatient().getReference() : "null");
//				continue;
//			}
//
//			String patientRef = imm.getPatient().getReference().substring("urn:uuid:".length());
//			Patient p = store.findByResourceTypeAndResourceId("Patient", patientRef).stream().map(pe -> {
//				try {
//					return (Patient) fhirContext.newJsonParser().parseResource(pe.getJson());
//				} catch (Exception ex) {
//					log.error("Failed to parse Patient JSON for reference {}: {}", patientRef, ex.getMessage());
//					return null;
//				}
//			}).filter(parsed -> parsed != null).findFirst().orElse(null);
//
//			String practitionerRef = imm.getPerformer().isEmpty() ? null
//					: imm.getPerformer().get(0).getActor().getReference().substring("urn:uuid:".length());
//			Practitioner practitioner = store.findByResourceTypeAndResourceId("Practitioner", practitionerRef).stream()
//					.map(pe -> {
//						try {
//							return (Practitioner) fhirContext.newJsonParser().parseResource(pe.getJson());
//						} catch (Exception ex) {
//							log.error("Failed to parse Practitioner JSON for reference {}: {}", practitionerRef,
//									ex.getMessage());
//							return null;
//						}
//					}).filter(parsed -> parsed != null).findFirst().orElse(null);
//
//			log.info("Immunization id={} references patient with id={} and practitioner with id={}", imm.getId(),
//					patientRef, practitionerRef);
//			log.info("Patient resource: {}",
//					p != null ? fhirContext.newJsonParser().encodeResourceToString(p) : "null");
//			log.info("Practitioner resource: {}",
//					practitioner != null ? fhirContext.newJsonParser().encodeResourceToString(practitioner) : "null");
//
//			out.add(imm);
		}
		return out;
	}

	/**
	 * Whether a status matches the status search parameter. Only completed
	 * Immunizations are stored, and marked ones as entered-in-error.
	 */
	private static boolean matches(TokenParam param, Immunization.ImmunizationStatus status) {
		if (param == null || param.getValue() == null) {
			return true;
		}
		if (param.getSystem() != null && !param.getSystem().isEmpty() && !status.getSystem().equals(param.getSystem())) {
			return false;
		}
		return status.toCode().equals(param.getValue());
	}

}
