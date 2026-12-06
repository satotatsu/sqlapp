/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.SQLException;
import java.util.Objects;

/** Renews a migration job lease before and after every durable chunk. */
public final class BulkMigrationJobLeaseChunkListener
		implements ChunkedBulkMigrationListener {
	private final BulkMigrationJobLeaseManager.LeaseHandle handle;
	private final BulkMigrationJobLeaseHeartbeat heartbeat;

	public BulkMigrationJobLeaseChunkListener(
			final BulkMigrationJobLeaseManager.LeaseHandle handle) {
		this(handle, null);
	}

	public BulkMigrationJobLeaseChunkListener(
			final BulkMigrationJobLeaseManager.LeaseHandle handle,
			final BulkMigrationJobLeaseHeartbeat heartbeat) {
		this.handle = Objects.requireNonNull(handle, "handle");
		this.heartbeat = heartbeat;
	}

	@Override
	public void onChunkStarted(final ChunkedBulkMigrationProgress progress) {
		renew();
	}

	@Override
	public void onChunkCompleted(final ChunkedBulkMigrationProgress progress) {
		renew();
	}

	@Override
	public void beforeCheckpointCommit(final String migrationId) throws SQLException {
		if (heartbeat != null) {
			heartbeat.renewAndCheck();
		} else {
			handle.renew();
		}
	}

	@Override
	public void beforeCheckpointCommit(final String migrationId,
			final java.sql.Connection transaction) throws SQLException {
		if (heartbeat != null) {
			heartbeat.fenceWithin(transaction);
		} else if (!handle.fenceWithin(transaction)) {
			handle.renew();
		}
	}

	private void renew() {
		if (heartbeat != null) {
			heartbeat.check();
		}
		try {
			handle.renew();
		} catch (SQLException e) {
			throw new BulkMigrationJobLeaseLostException(e);
		}
	}
}
