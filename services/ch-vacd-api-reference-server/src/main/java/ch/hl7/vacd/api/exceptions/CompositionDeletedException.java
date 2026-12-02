package ch.hl7.vacd.api.exceptions;

/**
 * The latest version of a Composition is a deletion: EHRbase answers a read of
 * it with 204 and no body. Earlier versions can still be read by their version
 * uid.
 */
public class CompositionDeletedException extends RuntimeException {

	private static final long serialVersionUID = -4170126478260131865L;

	public CompositionDeletedException(String versionedObjectUid) {
		super("Composition " + versionedObjectUid + " is deleted");
	}

}
