/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

/**
 * What an engine knows about the transaction of a model run before it is
 * committed, so that an operator can look up the outcome when the commit
 * acknowledgement is lost. It carries no row values.
 *
 * @param product           database product
 * @param serverVersion     server version
 * @param transactionId     top-level transaction ID, never a subtransaction ID;
 *                          null when the engine cannot expose an authoritative
 *                          ID
 * @param transactionIdType SQL type of the ID, such as {@code xid8}, or null
 *                          when no authoritative ID is available
 * @param statusQuery       query that reports the outcome on a new connection
 *                          to the same primary and database, or null when the
 *                          server offers none
 * @param replacement       resolved operation used to refill existing tables,
 *                          never AUTO for PostgreSQL-family executors
 * @param lockTimeoutMillis effective lock timeout in milliseconds
 */
public record MigrationModelTransactionEvidence(String product, String serverVersion, String transactionId,
		String transactionIdType, String statusQuery, MigrationModelExecutionSettings.Replacement replacement,
		long lockTimeoutMillis) {
}
