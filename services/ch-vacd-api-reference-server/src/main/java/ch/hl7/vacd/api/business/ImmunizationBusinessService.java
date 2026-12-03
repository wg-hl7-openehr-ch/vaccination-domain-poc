package ch.hl7.vacd.api.business;

import java.util.List;

import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Immunization;
import org.projecthusky.fhir.vacd.ch.common.resource.r4.ChVacdImmunization;

import ca.uhn.fhir.rest.param.ReferenceParam;
import ca.uhn.fhir.rest.param.TokenParam;

public interface ImmunizationBusinessService {

	Immunization createImmunization(ChVacdImmunization immunization);

	Immunization readImmunization(IdType id);

	/**
	 * Corrects the content of a stored Immunization, or marks it as
	 * entered-in-error if the resource has that status. Marking requires the
	 * version part of the id and a reason in statusReason.text; a marked
	 * Immunization cannot be changed anymore.
	 *
	 * @param id         the id of the stored Immunization; its version part, if
	 *                   present, is the version the change is based on
	 * @param resource   the corrected Immunization, or the Immunization with status
	 *                   entered-in-error
	 * @param provenance a Provenance resource (JSON) describing the change, or
	 *                   null
	 */
	Immunization updateImmunization(IdType id, ChVacdImmunization resource, String provenance);

	/**
	 * The Immunizations of a patient, including those marked as entered-in-error.
	 *
	 * @param patient the patient
	 * @param status  the status to search for, or null for all
	 */
	List<Immunization> searchImmunizations(ReferenceParam patient, TokenParam status);

}
