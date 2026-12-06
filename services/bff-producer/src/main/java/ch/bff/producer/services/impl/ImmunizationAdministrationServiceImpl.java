package ch.bff.producer.services.impl;

import java.io.InputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Identifier.IdentifierUse;
import org.hl7.fhir.r4.model.Immunization;
import org.hl7.fhir.r4.model.Medication;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.PositiveIntType;
import org.hl7.fhir.r4.model.Practitioner;
import org.hl7.fhir.r4.model.PractitionerRole;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.SimpleQuantity;
import org.hl7.fhir.r4.model.UriType;
import org.projecthusky.fhir.core.ch.resource.r4.ChCoreOrganization;
import org.projecthusky.fhir.core.ch.resource.r4.ChCoreOrganizationEpr;
import org.projecthusky.fhir.core.ch.resource.r4.ChCorePractitioner;
import org.projecthusky.fhir.vacd.ch.common.narrative.ChVacdThymeleafNarrativeGenerator;
import org.projecthusky.fhir.vacd.ch.common.resource.r4.ChVacdImmunization;
import org.projecthusky.fhir.vacd.ch.common.resource.r4.ChVacdImmunizationAdministrationDocument;
import org.projecthusky.fhir.vacd.ch.common.resource.r4.ChVacdMedicationForImmunization;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import ca.uhn.fhir.parser.IParser;
import ch.bff.producer.client.FhirClient;
import ch.bff.producer.client.TxClient;
import ch.bff.producer.exception.FhirErrorMessages;
import ch.bff.producer.exception.NotFoundException;
import ch.bff.producer.exception.ValidationException;
import feign.FeignException;
import ch.bff.producer.mapstruct.VaccinationsMapper;
import ch.bff.producer.provider.models.AdministeredDose;
import ch.bff.producer.provider.models.CodingDto;
import ch.bff.producer.provider.models.ImmunizationCreateDto;
import ch.bff.producer.provider.models.ImmunizationEnteredInErrorDto;
import ch.bff.producer.provider.models.ImmunizationUpdateDto;
import ch.bff.producer.provider.models.PractitionerDto;
import ch.bff.producer.provider.models.RouteOfAdministration;
import ch.bff.producer.provider.models.VaccinationDto;
import ch.bff.producer.provider.models.VaccinationReason;
import ch.bff.producer.services.ImmunizationAdministrationService;

@Service
public class ImmunizationAdministrationServiceImpl extends AbstractReadService
		implements ImmunizationAdministrationService {

	private static final Logger log = LoggerFactory.getLogger(ImmunizationAdministrationServiceImpl.class);
	private static final ZoneId CH_ZONE = ZoneId.of("Europe/Zurich");

	private final TxClient txClient;
	private final VaccinationsMapper vaccinationsMapper;
	private final FhirContext fhirContext;

	public ImmunizationAdministrationServiceImpl(FhirClient fhirClient, TxClient txClient,
			VaccinationsMapper vaccinationsMapper) {
		super(fhirClient);
		this.txClient = txClient;
		this.vaccinationsMapper = vaccinationsMapper;
		this.fhirContext = FhirContext.forR4();
		this.fhirContext.setNarrativeGenerator(new ChVacdThymeleafNarrativeGenerator());
	}

	@Override
	public void importVaccinations(String personId, String contentType, InputStream inputStream) {
		log.debug("Importing Immunization Administration for patient IAM ID: {}, {}", personId, contentType);

		var fhirPatient = fhirClient.getPatientById(personId);
		if (fhirPatient == null) {
			log.error("Patient not found for IAM ID: {}", personId);
			throw new IllegalArgumentException("Patient not found for IAM ID: " + personId);
		}
		try {
			IParser iparser = null;
			if ("application/json".equalsIgnoreCase(contentType)) {
				iparser = fhirContext.newJsonParser();
			} else if ("application/xml".equalsIgnoreCase(contentType) || "text/xml".equalsIgnoreCase(contentType)) {
				iparser = fhirContext.newXmlParser();
			} else {
				log.error("Unsupported content type: {}", contentType);
				throw new IllegalArgumentException("Unsupported content type: " + contentType);
			}
			Bundle bundle = iparser.parseResource(org.hl7.fhir.r4.model.Bundle.class, inputStream);
			var response = fhirClient.postImmunizationAdministrationBundle(bundle);
			log.debug("Posted Bundle, response ID: {}", response.getIdElement().getIdPart());
		} catch (FeignException.UnprocessableEntity e) {
			log.warn("Bundle rejected by FHIR server: {}", e.getMessage());
			throw new ValidationException(FhirErrorMessages.diagnostics(e));
		} catch (Exception e) {
			log.error("Error parsing bundle: {}", e.getMessage(), e);
			throw new IllegalArgumentException("Error parsing bundle: " + e.getMessage());
		}
	}

	@Override
	public VaccinationDto createImmunizationAdministration(String patientIamId, ImmunizationCreateDto createDto) {

		log.info("Creating Immunization Administration for patient IAM ID: {}\n{}", patientIamId, createDto);

		// 1. Assemble Immunization Administration Bundle
		ChVacdImmunizationAdministrationDocument bundle = new ChVacdImmunizationAdministrationDocument();
		// 2. Real patient from FHIR
		var fhirPatient = fhirClient.getPatientById(patientIamId);
		validateVaccinationDate(createDto.vaccinationDate(), fhirPatient, LocalDate.now(CH_ZONE));
		bundle.setPatient(fhirPatient);

		// 3. Build PractitionerRole, Practitioner and Organization resources for author
		// and performer
		var practitionerRole = bundle.addPractitionerRole();
		buildPractitioner((ChCorePractitioner) practitionerRole.getPractitioner().getResource());
		buildOrganization((ChCoreOrganization) practitionerRole.getOrganization().getResource());
		bundle.addAuthor(practitionerRole, new Date());

		// 4. Build Immunization resource
		var immunization = buildImmunization(bundle, createDto, fhirPatient, practitionerRole);
		var immunizationId = immunization.getIdElement().getIdPart();
		var immunizationUuid = UUID.fromString(immunizationId.substring("urn:uuid:".length()));
//        var immunization = buildImmunization(createDto, immunizationUuid, patientUuid, practitionerUuid);

		log.info("Assembled Immunization Administration Bundle:\n{}",
				fhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(bundle));

		// 5. Post to FHIR server
		var response = fhirClient.postImmunizationAdministrationBundle(bundle);
		log.info("Posted Immunization Administration Bundle, response ID: {}", response.getIdElement().getIdPart());

		// 6. Build VaccinationDto
		return buildVaccinationDto(createDto, immunizationUuid,
				(immunization.getProtocolAppliedFirstRep() != null
						&& immunization.getProtocolAppliedFirstRep().getTargetDisease() != null)
								? immunization.getProtocolAppliedFirstRep().getTargetDiseaseFirstRep().getCoding()
								: List.of());
	}

	/**
	 * Corrects a stored Immunization: reads it at its latest version, applies the
	 * fields set in the DTO and writes it back. The FHIR server stores the result
	 * as a new version and rejects it (412) if the entry was changed since
	 * {@code updateDto.version()}.
	 */
	@Override
	public VaccinationDto updateImmunization(String patientIamId, String immunizationId,
			ImmunizationUpdateDto updateDto) {

		log.info("Correcting Immunization {} for patient IAM ID: {}\n{}", immunizationId, patientIamId, updateDto);

		var immunization = fhirClient.getImmunizationById(immunizationId);
		if (immunization == null
				|| !patientIamId.equals(immunization.getPatient().getReferenceElement().getIdPart())) {
			throw new NotFoundException("Impfeintrag nicht gefunden");
		}

		if (updateDto.vaccinationDate() != null) {
			validateVaccinationDate(updateDto.vaccinationDate(), fhirClient.getPatientById(patientIamId),
					LocalDate.now(CH_ZONE));
			immunization.setOccurrence(toOccurrence(updateDto.vaccinationDate()));
		}
		if (updateDto.lotNumber() != null) {
			immunization.setLotNumber(updateDto.lotNumber());
		}
		if (updateDto.routeOfAdministration() != null) {
			immunization.setRoute(routeToConcept(updateDto.routeOfAdministration()));
		}
		if (updateDto.administeredDose() != null) {
			immunization.setDoseQuantity(doseToQuantity(updateDto.administeredDose()));
		}
		if (updateDto.vaccinationReason() != null) {
			immunization.setReasonCode(new ArrayList<>(List.of(reasonToConcept(updateDto.vaccinationReason()))));
		}
		if (updateDto.doseNumber() != null) {
			immunization.getProtocolAppliedFirstRep().setDoseNumber(new PositiveIntType(updateDto.doseNumber()));
		}
		if (updateDto.marketingAuthorizationHolder() != null) {
			immunization.setManufacturer(StringUtils.hasText(updateDto.marketingAuthorizationHolder())
					? new Reference().setDisplay(updateDto.marketingAuthorizationHolder())
					: null);
		}

		var corrected = fhirClient.putImmunization(immunizationId, immunization,
				"W/\"" + updateDto.version() + "\"", toProvenanceHeader(updateDto.reason()));
		log.info("Corrected Immunization {}, now at version {}", immunizationId, corrected.getMeta().getVersionId());

		return vaccinationsMapper.toVaccinationDto(corrected);
	}

	/**
	 * Marks a stored Immunization as entered in error: reads it at its latest
	 * version and writes it back with status entered-in-error and the reason. The
	 * FHIR server keeps the entry as it is otherwise, marking is final. It rejects
	 * the marking (412) if the entry was changed since
	 * {@code enteredInErrorDto.version()}.
	 */
	@Override
	public VaccinationDto markImmunizationEnteredInError(String patientIamId, String immunizationId,
			ImmunizationEnteredInErrorDto enteredInErrorDto) {

		log.info("Marking Immunization {} of patient IAM ID {} as entered in error at version {}", immunizationId,
				patientIamId, enteredInErrorDto.version());

		var immunization = fhirClient.getImmunizationById(immunizationId);
		if (immunization == null
				|| !patientIamId.equals(immunization.getPatient().getReferenceElement().getIdPart())) {
			throw new NotFoundException("Impfeintrag nicht gefunden");
		}

		immunization.setStatus(Immunization.ImmunizationStatus.ENTEREDINERROR);
		immunization.setStatusReason(new CodeableConcept().setText(enteredInErrorDto.reason()));

		var marked = fhirClient.putImmunization(immunizationId, immunization,
				"W/\"" + enteredInErrorDto.version() + "\"", toProvenanceHeader(enteredInErrorDto.reason()));
		log.info("Marked Immunization {} as entered in error at version {}", immunizationId,
				marked.getMeta().getVersionId());

		return vaccinationsMapper.toVaccinationDto(marked);
	}

	/**
	 * The reason of a correction or marking as the Provenance the FHIR server expects in the
	 * X-Provenance header. Non-ASCII characters are written as JSON escapes,
	 * header values are not safe beyond ASCII.
	 */
	private static String toProvenanceHeader(String reason) {
		var provenance = new Provenance();
		provenance.addReason().setText(reason);
		String json = FhirContext.forR4Cached().newJsonParser().encodeResourceToString(provenance);

		var header = new StringBuilder();
		for (char c : json.toCharArray()) {
			if (c > 126) {
				header.append(String.format("\\u%04x", (int) c));
			} else {
				header.append(c);
			}
		}
		return header.toString();
	}

	// ---- Validation ----

	/**
	 * Rejects vaccination dates before the patient's birth date or after today.
	 * Compares calendar days only; the birth date is read from its FHIR
	 * year/month/day fields to avoid timezone shifts. Partial birth dates
	 * (YYYY, YYYY-MM) are treated as their earliest possible day so that valid
	 * records are never rejected. Without a birth date only the future check
	 * applies.
	 */
	static void validateVaccinationDate(LocalDate vaccinationDate, Patient patient, LocalDate today) {
		if (patient != null && patient.getBirthDateElement().getValue() != null) {
			DateType bd = patient.getBirthDateElement();
			int precision = bd.getPrecision().ordinal();
			int month = precision >= TemporalPrecisionEnum.MONTH.ordinal() ? bd.getMonth() + 1 : 1;
			int day = precision >= TemporalPrecisionEnum.DAY.ordinal() ? bd.getDay() : 1;
			LocalDate birthDate = LocalDate.of(bd.getYear(), month, day);
			if (vaccinationDate.isBefore(birthDate)) {
				throw new ValidationException("Impfdatum darf nicht vor dem Geburtsdatum liegen");
			}
		}
		if (vaccinationDate.isAfter(today)) {
			throw new ValidationException("Impfdatum darf nicht in der Zukunft liegen");
		}
	}

	// ---- Resource builders ----

//	private Patient copyPatient(Patient source, UUID patientUuid) {
//		var json = fhirContext.newJsonParser().encodeResourceToString(source);
//		var copy = fhirContext.newJsonParser().parseResource(Patient.class, json);
//		copy.setId("urn:uuid:" + patientUuid);
//		return copy;
//	}

	private Immunization buildImmunization(ChVacdImmunizationAdministrationDocument bundle, ImmunizationCreateDto dto,
			Patient fhirPatient, PractitionerRole practitionerRole) {
		var imm = bundle.addImmunization();
//		imm.setId("urn:uuid:" + immunizationUuid);
		imm.setStatus(Immunization.ImmunizationStatus.COMPLETED);
//		imm.getMeta().addProfile("http://fhir.ch/ig/ch-vacd/StructureDefinition/ch-vacd-immunization-administration");

		imm.setVerificationStatus(new Coding().setSystem("http://snomed.info/sct").setCode("59156000").setDisplay("Confirmed by"));
		
		imm.addIdentifier()//
				.setSystem("urn:ietf:rfc:3986")//
				.setValue("urn:uuid:" + java.util.UUID.randomUUID())//
				.setUse(IdentifierUse.USUAL);

		imm.setPatient(new Reference(fhirPatient));
		var vaccineCode = toCoding(dto.vaccineName());
		imm.setVaccineCode(new CodeableConcept().addCoding(vaccineCode));

		ChCoreOrganizationEpr manufacturer = null;
		if (StringUtils.hasText(dto.marketingAuthorizationHolder())) {
			manufacturer = bundle.addOrganization();
			manufacturer.setName(dto.marketingAuthorizationHolder());
			imm.setManufacturer(new Reference(manufacturer).setDisplay(dto.marketingAuthorizationHolder()));
		}

		if (StringUtils.hasText(dto.vaccineCode())) {
			ChVacdMedicationForImmunization medication = bundle.addMedication();
			medication.addIdentifier()//
					.setSystem("urn:ietf:rfc:3986")//
					.setValue("urn:uuid:" + java.util.UUID.randomUUID())//
					.setUse(IdentifierUse.USUAL);
			medication.setCode(new CodeableConcept()
					.addCoding(new Coding().setSystem("urn:oid:2.51.1.1").setCode(dto.vaccineCode()))
					.setText(dto.vaccineName()));
			medication.setStatus(Medication.MedicationStatus.ACTIVE);
			if (manufacturer != null) {
				Reference ref = new Reference(manufacturer);
				ref.setDisplay(manufacturer.getName());
				medication.setManufacturer(ref);
			}
			imm.setMedication(medication);
		}

		imm.setOccurrence(toOccurrence(dto.vaccinationDate()));

		imm.setLotNumber(dto.lotNumber());

		imm.setRoute(routeToConcept(dto.routeOfAdministration()));

		var site = new CodeableConcept();
		site.setText(dto.siteOfAdministration());
		imm.setSite(site);

		imm.setDoseQuantity(doseToQuantity(dto.administeredDose()));

//		imm.getPatient().setReference("urn:uuid:" + patientUuid);

		var performer = imm.addPerformer();
		performer.getActor().setResource(practitionerRole);
		performer.getActor().setDisplay("Dr. med. Sarah Müller");

		imm.setRecorder(new Reference(practitionerRole).setDisplay("Dr. med. Sarah Müller"));

		var pa = imm.addProtocolApplied();
		pa.setDoseNumber(new PositiveIntType(dto.doseNumber()));
		if (dto.seriesDoses() != null) {
			pa.setSeriesDoses(new PositiveIntType(dto.seriesDoses()));
		}

		if (dto.vaccinationReason() != null) {
			imm.addReasonCode(reasonToConcept(dto.vaccinationReason()));
		}

		List<CodeableConcept> targetDieseases = lookupTargetDiseasesForVaccine(imm, vaccineCode);
		imm.setTargetDiseases(targetDieseases);

		return imm;
	}

	private List<CodeableConcept> lookupTargetDiseasesForVaccine(ChVacdImmunization imm, Coding vaccineCode) {
		Parameters diseaseParameters = new Parameters();
		diseaseParameters.addParameter().setName("url")
				.setValue(new UriType("http://fhir.ch/ig/ch-vacd/ConceptMap/ch-vacd-vaccines-targetdiseases-cm"));
		diseaseParameters.addParameter().setName("sourceCode").setValue(new CodeType(vaccineCode.getCode()));
		diseaseParameters.addParameter().setName("system").setValue(new UriType(vaccineCode.getSystem()));
		
		log.info("Sending parameters to TX server: {}", fhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(diseaseParameters));
		Parameters targetDiseaseParameters = txClient.translate(diseaseParameters);
		
		log.info("Received target disease parameters: {}", fhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(targetDiseaseParameters));
		List<CodeableConcept> targetDieseases = List.of(toCodeableConcept(targetDiseaseParameters));
		return targetDieseases;
	}

	private CodeableConcept toCodeableConcept(Parameters targetDiseaseParameters) {
		CodeableConcept cc = new CodeableConcept();
		if (targetDiseaseParameters.hasParameter("result") && targetDiseaseParameters.getParameterBool("result")) {
			targetDiseaseParameters.getParameters("match").forEach(matchParam -> {
				matchParam.getPart().forEach(part -> {
					if ("concept".equals(part.getName()) && part.getValue() instanceof Coding coding) {
						Parameters lookupParam = new Parameters();
						lookupParam.addParameter().setName("coding").setValue(coding);
						Parameters lookup = txClient.lookupCode(lookupParam);
						if (lookup.hasParameter("display")) {
							String display = lookup.getParameterValue("display").primitiveValue();
							coding.setDisplay(display);
						}
						cc.addCoding(coding);
					}
				});
			});
		}
		return cc;
	}

	private Coding toCoding(String vaccineSystemCodeDisplay) {
		String[] splits = vaccineSystemCodeDisplay.split("\\|");
		return new Coding().setSystem(splits[0]).setCode(splits[1]).setDisplay(splits[2]);
	}

	private Practitioner buildPractitioner(ChCorePractitioner p) {
//		var p = new ChCorePractitionerEpr();
//		p.setId("urn:uuid:" + practitionerUuid);
		p.addIdentifier().setSystem("urn:oid:2.51.1.3").setValue("7601000123456").setUse(IdentifierUse.OFFICIAL);
		p.addName().setFamily("Müller").addGiven("Sarah");
		return p;
	}

	private Organization buildOrganization(ChCoreOrganization org) {
//		var org = new ChCoreOrganizationEpr();
		// org.setId("urn:uuid:" + organizationUuid);
		org.addIdentifier().setSystem("urn:oid:2.51.1.3").setValue("7601000999999").setUse(IdentifierUse.OFFICIAL);
		org.setName("Praxis am Bahnhof");
		return org;
	}

//	private PractitionerRole buildPractitionerRole(Practitioner practitioner, Organization organization) {
//		var pr = new ChCorePractitionerRoleEpr();
////		pr.setId("urn:uuid:" + roleUuid);
//		pr.getPractitioner().setResource(practitioner); // .setReference("urn:uuid:" + practitioner);
//		pr.getOrganization().setResource(organization);// .setReference("urn:uuid:" + organization);
//		return pr;
//	}

//	private Composition buildComposition(UUID compositionUuid, UUID patientUuid, UUID practitionerRoleUuid,
//			UUID immunizationUuid) {
//		var comp = new Composition();
//		comp.setId("urn:uuid:" + compositionUuid);
//		comp.getMeta().addProfile(
//				"http://fhir.ch/ig/ch-vacd/StructureDefinition/ch-vacd-composition-immunization-administration");
//
//		comp.setIdentifier(new Identifier().setSystem("urn:ietf:rfc:3986").setValue("urn:uuid:" + compositionUuid));
//
//		comp.setStatus(Composition.CompositionStatus.FINAL);
//
//		var type = new CodeableConcept();
//		type.addCoding(new Coding("http://snomed.info/sct", "41000179103", "Immunization record"));
//		comp.setType(type);
//
//		var category = new CodeableConcept();
//		category.addCoding(new Coding("urn:oid:2.16.756.5.30.1.127.3.10.10",
//				"urn:che:epr:ch-vacd:immunization-administration:2022", "CH VACD Immunization Administration"));
//		comp.addCategory(category);
//
//		comp.setTitle("Immunization Administration");
//		comp.setDate(new Date());
//
//		comp.getSubject().setReference("urn:uuid:" + patientUuid);
//		comp.addAuthor().setReference("urn:uuid:" + practitionerRoleUuid);
//
//		var section = comp.addSection();
//		section.setTitle("Immunization Administration");
//		section.getCode().addCoding(new Coding("http://loinc.org", "11369-6", "Immunization Administration"));
//		section.addEntry().setReference("urn:uuid:" + immunizationUuid);
//
//		return comp;
//	}

	// ---- helpers ----

	private VaccinationDto buildVaccinationDto(ImmunizationCreateDto dto, UUID immunizationUuid,
			List<Coding> targetDiseases) {
		return new VaccinationDto(immunizationUuid.toString(), dto.vaccineName(), dto.vaccineCode(),
				dto.doseNumber() + "/" + (dto.seriesDoses() != null ? dto.seriesDoses() : "-"), dto.vaccinationDate(),
				dto.marketingAuthorizationHolder(), dto.lotNumber(),
				dto.routeOfAdministration().toString().toLowerCase(), dto.siteOfAdministration(),
				new PractitionerDto("Dr. med. Sarah Müller", "7601000123456"), dto.vaccinationReason(),
				toCodingDtos(targetDiseases), null, dto.administeredDose(), dto.doseNumber(), dto.seriesDoses(), null,
				null, false, false, null);
	}

	private List<CodingDto> toCodingDtos(List<Coding> targetDiseases) {
		List<CodingDto> list = targetDiseases.stream()
				.map(c -> new CodingDto(c.getSystem() + "|" + c.getCode() + "|" + c.getDisplay(), //
						c.getSystem(), //
						c.getCode(), //
						c.getDisplay()))
				.toList();
		return list;
	}

	// The field mappings below are shared by create and correction.

	private static DateTimeType toOccurrence(LocalDate vaccinationDate) {
		return new DateTimeType(Date.from(vaccinationDate.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant()));
	}

	private static SimpleQuantity doseToQuantity(AdministeredDose dose) {
		var doseQty = new SimpleQuantity();
		doseQty.setValue(dose.value());
		doseQty.setUnit(dose.unit());
		return doseQty;
	}

	private static CodeableConcept reasonToConcept(VaccinationReason vaccinationReason) {
		var reason = new CodeableConcept();
		reason.addCoding(new Coding().setSystem("http://snomed.info/sct").setCode(vaccinationReason.code()));
		reason.setText(vaccinationReason.display());
		return reason;
	}

	private static CodeableConcept routeToConcept(RouteOfAdministration route) {
		var cc = new CodeableConcept();
		switch (route) {
		case IM -> cc.addCoding(
				new Coding("http://terminology.hl7.org/CodeSystem/v3-RouteOfAdministration", "IM", "Intramuscular"));
		case SC -> cc.addCoding(
				new Coding("http://terminology.hl7.org/CodeSystem/v3-RouteOfAdministration", "SC", "Subcutaneous"));
		case ID -> cc.addCoding(
				new Coding("http://terminology.hl7.org/CodeSystem/v3-RouteOfAdministration", "ID", "Intradermal"));
		case ORAL ->
			cc.addCoding(new Coding("http://terminology.hl7.org/CodeSystem/v3-RouteOfAdministration", "ORAL", "Oral"));
		case NASAL -> cc.addCoding(
				new Coding("http://terminology.hl7.org/CodeSystem/v3-RouteOfAdministration", "NASAL", "Nasal"));
		}
		cc.setText(route.name());
		return cc;
	}

}
