package ch.hl7.vacd.api.provider;

import java.util.List;

import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Immunization;
import org.projecthusky.fhir.vacd.ch.common.resource.r4.ChVacdImmunization;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.annotation.Create;
import ca.uhn.fhir.rest.annotation.IdParam;
import ca.uhn.fhir.rest.annotation.OptionalParam;
import ca.uhn.fhir.rest.annotation.Read;
import ca.uhn.fhir.rest.annotation.ResourceParam;
import ca.uhn.fhir.rest.annotation.Search;
import ca.uhn.fhir.rest.annotation.Update;
import ca.uhn.fhir.rest.api.MethodOutcome;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.param.ReferenceParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ch.hl7.vacd.api.business.ImmunizationBusinessService;

@Component
public class ImmunizationProvider extends AbstractProvider implements IResourceProvider {

	private ImmunizationBusinessService immunizationBusinessService;

	private static final Logger log = LoggerFactory.getLogger(ImmunizationProvider.class);

	public ImmunizationProvider(FhirContext fhirContext, ImmunizationBusinessService immunizationBusinessService) {
		super(fhirContext);
		this.immunizationBusinessService = immunizationBusinessService;
	}

	@Create
	public MethodOutcome create(@ResourceParam ChVacdImmunization immunization) {

		Immunization retImmunization = immunizationBusinessService.createImmunization(immunization);

		MethodOutcome outcome = new MethodOutcome();
		outcome.setId(new IdType("Immunization", retImmunization.getId()));
		outcome.setResource(retImmunization);
		return outcome;
	}

	@Read
	public Immunization read(@IdParam IdType id) {

		return immunizationBusinessService.readImmunization(id);

	}

	@Update
	public MethodOutcome update(@IdParam IdType id, @ResourceParam ChVacdImmunization resource,
			RequestDetails requestDetails) {

		// HAPI puts the version of an If-Match header into the version part of the id
		Immunization retImmunization = immunizationBusinessService.updateImmunization(id, resource,
				requestDetails.getHeader("X-Provenance"));

		MethodOutcome outcome = new MethodOutcome();
		outcome.setId(new IdType(retImmunization.fhirType(), retImmunization.getIdElement().getIdPart(),
				retImmunization.getMeta().getVersionId()));
		outcome.setResource(retImmunization);
		outcome.setCreated(false);
		return outcome;
	}

	@Search
	public List<Immunization> search(@OptionalParam(name = Immunization.SP_PATIENT) ReferenceParam patient,
			@OptionalParam(name = Immunization.SP_STATUS) TokenParam status) {

		return immunizationBusinessService.searchImmunizations(patient, status);

	}

	@Override
	public Class<Immunization> getResourceType() {
		return Immunization.class;
	}
}