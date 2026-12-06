/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlite;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteConfig;

import com.sqlapp.jdbc.bulk.BulkMigrationJobLeaseChunkListener;
import com.sqlapp.jdbc.bulk.BulkMigrationJobLeaseManager;
import com.sqlapp.jdbc.bulk.BulkMigrationJobLeaseUnavailableException;
import com.sqlapp.jdbc.bulk.JdbcBulkMigrationJobLeaseStore;

/**
 * SQLite admits one writer: the commit fence must not renew through a second
 * connection.
 */
class SqliteBulkMigrationLeaseFenceTest {
	@TempDir
	Path directory;

	private Connection open(final Path file) throws SQLException {
		final SQLiteConfig config = new SQLiteConfig();
		config.setBusyTimeout(50);
		return config.createConnection("jdbc:sqlite:" + file);
	}

	@Test
	void fencesTheCommitInsideTheChunkTransactionWithoutWaitingForTheWriteLock() throws Exception {
		final Path file = directory.resolve("fence.db");
		try (Connection leaseConnection = open(file); Connection target = open(file)) {
			final JdbcBulkMigrationJobLeaseStore store = new JdbcBulkMigrationJobLeaseStore(leaseConnection);
			final var manager = new BulkMigrationJobLeaseManager(store, "worker", Duration.ofMinutes(5));
			try (Statement statement = target.createStatement()) {
				statement.execute("CREATE TABLE ITEMS (ID INTEGER PRIMARY KEY)");
			}
			try (var lease = manager.acquire("job", "plan");
					var heartbeat = lease.startHeartbeat(Duration.ofMinutes(1))) {
				final var listener = new BulkMigrationJobLeaseChunkListener(lease, heartbeat);
				target.setAutoCommit(false);
				try (Statement statement = target.createStatement()) {
					statement.execute("INSERT INTO ITEMS VALUES (1)");
				}
				// Renewing through the lease connection now waits on the chunk's own lock.
				final SQLException busy = assertThrows(SQLException.class, lease::renew);
				assertTrue(lease.isWriterLockConflict(busy));
				listener.beforeCheckpointCommit("job", target);
				target.commit();
				target.setAutoCommit(true);
				// Outside a write transaction the fence falls back to a renewal.
				assertFalse(lease.fenceWithin(target));
				listener.beforeCheckpointCommit("job");
			}
		}
	}

	@Test
	void rejectsTheCommitWhenAnotherAcquisitionOwnsTheJob() throws Exception {
		final Path file = directory.resolve("takeover.db");
		try (Connection leaseConnection = open(file);
				Connection competitor = open(file);
				Connection target = open(file)) {
			final var store = new JdbcBulkMigrationJobLeaseStore(leaseConnection);
			final var manager = new BulkMigrationJobLeaseManager(store, "worker", Duration.ofMillis(200));
			try (var lease = manager.acquire("job", "plan")) {
				Thread.sleep(300);
				final var other = new BulkMigrationJobLeaseManager(new JdbcBulkMigrationJobLeaseStore(competitor),
						"other", Duration.ofMinutes(5));
				try (var taken = other.acquire("job", "plan")) {
					target.setAutoCommit(false);
					try (Statement statement = target.createStatement()) {
						statement.execute("CREATE TABLE ITEMS (ID INTEGER PRIMARY KEY)");
					}
					final var listener = new BulkMigrationJobLeaseChunkListener(lease);
					assertThrows(BulkMigrationJobLeaseUnavailableException.class,
							() -> listener.beforeCheckpointCommit("job", target));
					target.rollback();
					target.setAutoCommit(true);
				}
			}
		}
	}
}
