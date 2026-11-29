package coveragedashboard.service;

import jsweet.lang.Erased;

/**
 * Thrown when an ingestion request attempts to upload a coverage run for a commit hash that
 * already exists in the dashboard.
 */
@Erased
public class DuplicateRunException extends RuntimeException {

  private final String commitHash;
  private final long existingRunId;

  public DuplicateRunException(String commitHash, long existingRunId) {
    super("A coverage run for commit '" + commitHash + "' already exists (runId=" + existingRunId + ").");
    this.commitHash = commitHash;
    this.existingRunId = existingRunId;
  }

  public String getCommitHash() {
    return commitHash;
  }

  public long getExistingRunId() {
    return existingRunId;
  }
}
