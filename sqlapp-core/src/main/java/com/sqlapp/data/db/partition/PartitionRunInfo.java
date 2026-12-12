package com.sqlapp.data.db.partition;

import java.time.Instant;

/**
 * A run of {@link PartitionApplier}.
 *
 * @param runId     identifier of the run, unique for each run
 * @param startedAt time the run started
 * @param baseTime  time the policies are planned for
 * @param identity  database the run talks to
 */
public record PartitionRunInfo(String runId, Instant startedAt, Instant baseTime, DatabaseIdentity identity) {
}
