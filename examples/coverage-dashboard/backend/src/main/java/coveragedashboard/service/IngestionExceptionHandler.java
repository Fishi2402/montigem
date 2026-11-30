package coveragedashboard.service;

import de.se_rwth.commons.logging.Log;
import jsweet.lang.Erased;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.net.URI;

/**
 * Translates ingestion failures into RFC 9457 {@link ProblemDetail} HTTP responses.
 */
@RestControllerAdvice(assignableTypes = IngestionEndpoint.class)
@Erased
public class IngestionExceptionHandler {

  private static final URI TYPE_INVALID_ARTIFACT = URI.create("urn:montigem:coverage:invalid-artifact");
  private static final URI TYPE_DUPLICATE_RUN = URI.create("urn:montigem:coverage:duplicate-run");
  private static final URI TYPE_MISSING_PART = URI.create("urn:montigem:coverage:missing-artifact-part");
  private static final URI TYPE_PAYLOAD_TOO_LARGE = URI.create("urn:montigem:coverage:payload-too-large");

  @ExceptionHandler(InvalidIngestionRequestException.class)
  public ProblemDetail handleInvalidRequest(InvalidIngestionRequestException ex) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    problem.setType(TYPE_INVALID_ARTIFACT);
    problem.setTitle("Invalid Coverage Artifact");
    return problem;
  }

  @ExceptionHandler(DuplicateRunException.class)
  public ProblemDetail handleDuplicateRun(DuplicateRunException ex) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    problem.setType(TYPE_DUPLICATE_RUN);
    problem.setTitle("Duplicate Commit Run");
    problem.setProperty("commitHash", ex.getCommitHash());
    problem.setProperty("existingRunId", ex.getExistingRunId());
    return problem;
  }

  @ExceptionHandler(MissingServletRequestPartException.class)
  public ProblemDetail handleMissingPart(MissingServletRequestPartException ex) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    problem.setType(TYPE_MISSING_PART);
    problem.setTitle("Missing Required Multipart Field");
    return problem;
  }

  @ExceptionHandler(MaxUploadSizeExceededException.class)
  public ProblemDetail handleMaxUploadSize(MaxUploadSizeExceededException ex) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(
        HttpStatus.PAYLOAD_TOO_LARGE,
        "Uploaded artifact exceeds the configured maximum upload size."
    );
    problem.setType(TYPE_PAYLOAD_TOO_LARGE);
    problem.setTitle("Payload Too Large");
    return problem;
  }

  @ExceptionHandler(Exception.class)
  public ProblemDetail handleUnexpected(Exception ex) {
    LoggerFactory.getLogger(IngestionExceptionHandler.class).error("Unexpected error during coverage artifact ingestion", ex);
    Log.error("Unexpected error during coverage artifact ingestion", ex);
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "An unexpected error occurred while ingesting the coverage artifact."
    );
    problem.setTitle("Internal Server Error");
    return problem;
  }
}
