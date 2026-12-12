/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.bulk;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import com.sqlapp.jdbc.bulk.BulkMigrationCheckpointMode;
import com.sqlapp.jdbc.bulk.BulkMigrationJobLeaseMode;
import com.sqlapp.jdbc.bulk.BulkMigrationMode;
import com.sqlapp.jdbc.bulk.BulkMigrationIncrementalStrategy;
import com.sqlapp.jdbc.bulk.BulkUpsertDuplicateKeyStrategy;

import lombok.Getter;
import lombok.Setter;

/** Serializable, connection-free definition of a bulk migration job. */
@Getter
@Setter
public class BulkMigrationJobConfiguration {
	private String jobId;
	private String schemaFile;
	/** Optional SHA-256 identity of schemaFile, checked before plan resolution. */
	private String schemaFingerprint;
	private Provenance provenance;
	private List<Task> tasks = new ArrayList<>();
	private Lease lease;
	private Report report;
	private Verification verification;

	/** Optional identities of reviewed artifacts used to generate this job. */
	@Getter
	@Setter
	public static class Provenance {
		private String assessmentReportFingerprint;
		private String ddlVerificationReportFingerprint;
	}

	@Getter
	@Setter
	public static class Task {
		private String id;
		private String table;
		/** Optional qualified write target; columns retain their source names. */
		private String targetTable;
		private Map<String, String> columnMappings = new LinkedHashMap<>();
		/**
		 * Optional MVEL expression by source column name, applied to source values
		 * before copy, verification and repair. Key columns cannot be converted.
		 */
		private Map<String, String> columnConversions = new LinkedHashMap<>();
		/**
		 * Optional copy type by source column name, such as {@code VARCHAR(10)}: the
		 * sqlapp DataType used for converted values, the target model and verification.
		 * Key columns cannot change type.
		 */
		private Map<String, String> columnTypes = new LinkedHashMap<>();
		/**
		 * Optional source computed columns, by source column name, whose target column
		 * is a regular column: their source values are copied and verified instead of
		 * being left to the target to compute.
		 */
		private List<String> writeComputedColumns = new ArrayList<>();
		/** Reject execution when the target already contains rows. */
		private boolean requireEmptyTarget;
		/**
		 * Single-pass INSERT without a key; cannot resume or produce key-based repair.
		 */
		private boolean fullScan;
		private List<String> keysetColumns = new ArrayList<>();
		/**
		 * Optional {@code column >= lowerBound} limit of the rows that are copied and
		 * verified, on the source and on the target; see
		 * {@link com.sqlapp.jdbc.bulk.BulkMigrationRowFilter}.
		 */
		private RowFilter rowFilter;
		private String migrationId;
		private int chunkSize = 10_000;
		private BulkMigrationMode mode = BulkMigrationMode.UPSERT;
		private BulkMigrationIncrementalStrategy incrementalStrategy;
		private boolean resume = true;
		private BulkMigrationCheckpointMode checkpointMode = BulkMigrationCheckpointMode.DATABASE;
		private String checkpointTableName = "SQLAPP_BULK_MIGRATION_CHECKPOINT";
		private String checkpointDirectory;
		private List<String> verificationColumns = new ArrayList<>();
		private String sourceFingerprint;
		private String targetFingerprint;
		private List<String> keyColumns = new ArrayList<>();
		private List<String> updateColumns = new ArrayList<>();
		private boolean updateWhenMatched = true;
		private boolean insertWhenNotMatched = true;
		private boolean useTransaction = true;
		private BulkUpsertDuplicateKeyStrategy duplicateKeyStrategy = BulkUpsertDuplicateKeyStrategy.ERROR;
		private String stagingTableName;
		private Bulk bulk = new Bulk();
		private Retry retry = new Retry();
	}

	/** Rows at or above a lower bound of a NOT NULL source column. */
	@Getter
	@Setter
	public static class RowFilter {
		private String column;
		private String lowerBound;
	}

	/** Vendor-neutral bulk copy controls. */
	@Getter
	@Setter
	public static class Bulk {
		private com.sqlapp.jdbc.bulk.BulkInsertMethod insertMethod = com.sqlapp.jdbc.bulk.BulkInsertMethod.AUTO;
		private Integer batchSize;
		private Integer bulkCopyTimeout;
		private boolean checkConstraints;
		private boolean fireTriggers;
		private boolean keepIdentity;
		private boolean keepNulls;
		private boolean tableLock;
		private boolean useTransaction;
		private boolean allowEncryptedValueModifications;
	}

	/** Per-chunk retry policy. */
	@Getter
	@Setter
	public static class Retry {
		private int maxRetries;
		private long initialBackoffMillis = 1_000;
		private double backoffMultiplier = 2d;
		private long maxBackoffMillis = 30_000;
		private boolean retryTransientExceptions = true;
		private List<String> sqlStates = new ArrayList<>();
		private List<Integer> errorCodes = new ArrayList<>();
	}

	/** Optional cross-process execution lease. */
	@Getter
	@Setter
	public static class Lease {
		private BulkMigrationJobLeaseMode mode;
		private String ownerId;
		private long durationSeconds = BulkMigrationJobLeaseConfiguration.DEFAULT_DURATION.toSeconds();
		private String tableName;
		private String directory;
	}

	/** Optional operational report refreshed at job and task boundaries. */
	@Getter
	@Setter
	public static class Report {
		private String targetFile;
		private BulkMigrationOperationalReportFailurePolicy failurePolicy = BulkMigrationOperationalReportFailurePolicy.FAIL_JOB;
	}

	/** Optional ordered source/target count and chunk-hash verification. */
	@Getter
	@Setter
	public static class Verification {
		private boolean enabled = true;
		private int chunkSize = 10_000;
		private boolean failOnMismatch = true;
		private String targetFile;
		/** Optional review-only repair plan written when verification mismatches. */
		private String repairPlanOnMismatchFile;
		private int maxReportedMismatches = 1_000;
		private BulkMigrationVerificationIsolation isolation = BulkMigrationVerificationIsolation.DEFAULT;
	}
}
