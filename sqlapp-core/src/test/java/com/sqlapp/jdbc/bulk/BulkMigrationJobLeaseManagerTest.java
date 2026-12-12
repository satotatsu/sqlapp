/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

class BulkMigrationJobLeaseManagerTest {
	private static final Instant NOW = Instant.parse("2026-08-31T12:00:00Z");

	@Test
	void storeOwnerFencesAcquireRenewAndRelease() throws Exception {
		final var store = new InMemoryBulkMigrationJobLeaseStore();
		final var first = new BulkMigrationJobLease("job", "plan", "owner-1", NOW.plusSeconds(30));
		final var second = new BulkMigrationJobLease("job", "plan", "owner-2", NOW.plusSeconds(40));
		assertTrue(store.tryAcquire(first, NOW));
		assertFalse(store.tryAcquire(second, NOW));
		assertFalse(store.renew(second, NOW));

		store.release("job", "owner-2");
		assertEquals("owner-1", store.load("job").orElseThrow().ownerId());
		assertTrue(store.renew(
				new BulkMigrationJobLease("job", "plan", "owner-1", first.acquisitionId(), NOW.plusSeconds(60)), NOW));
		store.release("job", "owner-1");
		assertTrue(store.load("job").isEmpty());
	}

	@Test
	void expiredLeaseCanBeTakenButCannotBeRenewedByOldOwner() throws Exception {
		final var store = new InMemoryBulkMigrationJobLeaseStore();
		assertTrue(store.tryAcquire(new BulkMigrationJobLease("job", "plan", "old", NOW), NOW.minusSeconds(1)));
		assertTrue(store.tryAcquire(new BulkMigrationJobLease("job", "plan", "new", NOW.plusSeconds(30)), NOW));
		assertFalse(store.renew(new BulkMigrationJobLease("job", "plan", "old", NOW.plusSeconds(60)), NOW));
		assertEquals("new", store.load("job").orElseThrow().ownerId());
	}

	@Test
	void acquisitionTokenFencesAStaleProcessReusingTheSameOwnerId() throws Exception {
		final var store = new InMemoryBulkMigrationJobLeaseStore();
		final var stale = new BulkMigrationJobLease("job", "plan", "shared-owner", "old-token", NOW);
		final var replacement = new BulkMigrationJobLease("job", "plan", "shared-owner", "new-token",
				NOW.plusSeconds(30));
		assertTrue(store.tryAcquire(stale, NOW.minusSeconds(1)));
		assertTrue(store.tryAcquire(replacement, NOW));

		assertFalse(store.renew(
				new BulkMigrationJobLease("job", "plan", "shared-owner", "old-token", NOW.plusSeconds(60)), NOW));
		store.release(stale);
		assertEquals("new-token", store.load("job").orElseThrow().acquisitionId());
	}

	@Test
	void legacyCustomStoreFailsClosedWhenAtomicReleaseIsMissing() throws Exception {
		final var delegate = new InMemoryBulkMigrationJobLeaseStore();
		final BulkMigrationJobLeaseStore legacy = new BulkMigrationJobLeaseStore() {
			@Override
			public Optional<BulkMigrationJobLease> load(String jobId) {
				return delegate.load(jobId);
			}

			@Override
			public boolean tryAcquire(BulkMigrationJobLease lease, Instant now) {
				return delegate.tryAcquire(lease, now);
			}

			@Override
			public boolean renew(BulkMigrationJobLease lease, Instant now) {
				return delegate.renew(lease, now);
			}

			@Override
			public void release(String jobId, String ownerId) {
				delegate.release(jobId, ownerId);
			}
		};
		final var manager = new BulkMigrationJobLeaseManager(legacy, "owner", Duration.ofSeconds(30),
				Clock.fixed(NOW, ZoneOffset.UTC));
		final var handle = manager.acquire("job", "plan");
		assertThrows(java.sql.SQLFeatureNotSupportedException.class, handle::close);
		delegate.release("job", "owner");
	}

	@Test
	void managerRejectsConcurrentOwnerAndReleasesIdempotently() throws Exception {
		final var store = new InMemoryBulkMigrationJobLeaseStore();
		final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
		final var first = new BulkMigrationJobLeaseManager(store, "owner-1", Duration.ofSeconds(30), clock);
		final var second = new BulkMigrationJobLeaseManager(store, "owner-2", Duration.ofSeconds(30), clock);
		final var handle = first.acquire("job", "plan");
		assertEquals(NOW.plusSeconds(30), handle.getLease().expiresAt());
		assertThrows(BulkMigrationJobLeaseUnavailableException.class, () -> second.acquire("job", "changed-plan"));
		handle.renew();
		handle.close();
		handle.close();
		assertTrue(store.load("job").isEmpty());
		assertThrows(IllegalStateException.class, handle::renew);
	}

	@Test
	void planBasedAcquisitionBindsTheHandleToTheExactPlan() throws Exception {
		final var store = new InMemoryBulkMigrationJobLeaseStore();
		final var manager = new BulkMigrationJobLeaseManager(store, "owner", Duration.ofSeconds(30),
				Clock.fixed(NOW, ZoneOffset.UTC));
		final var plan = BulkMigrationJobPlanner.plan("shared-job", java.util.List.of());
		final var changed = BulkMigrationJobPlanner.plan("shared-job", java.util.List.of(),
				new BulkMigrationJobLifecycle() {
					@Override
					public String getConfigurationFingerprint() {
						return "changed";
					}
				});

		try (var handle = manager.acquire(plan)) {
			assertEquals(handle, handle.validateAgainst(plan));
			assertEquals(handle.getLease(), handle.getLease().validateAgainst(plan));
			assertThrows(IllegalArgumentException.class, () -> handle.validateAgainst(changed));
		}
		assertTrue(store.load(plan.getJobId()).isEmpty());
	}

	@Test
	void closedHandleCannotBePresentedAsAValidPlanLease() throws Exception {
		final var manager = new BulkMigrationJobLeaseManager(new InMemoryBulkMigrationJobLeaseStore(), "owner",
				Duration.ofSeconds(30), Clock.fixed(NOW, ZoneOffset.UTC));
		final var plan = BulkMigrationJobPlanner.plan(java.util.List.of());
		final var handle = manager.acquire(plan);

		handle.close();

		assertThrows(IllegalStateException.class, () -> handle.validateAgainst(plan));
	}

	@Test
	void chunkListenerRenewsBeforeAndAfterEachChunk() throws Exception {
		final var delegate = new InMemoryBulkMigrationJobLeaseStore();
		final var renewals = new AtomicInteger();
		final BulkMigrationJobLeaseStore store = new BulkMigrationJobLeaseStore() {
			@Override
			public Optional<BulkMigrationJobLease> load(String planFingerprint) {
				return delegate.load(planFingerprint);
			}

			@Override
			public boolean tryAcquire(BulkMigrationJobLease lease, Instant now) {
				return delegate.tryAcquire(lease, now);
			}

			@Override
			public boolean renew(BulkMigrationJobLease lease, Instant now) {
				renewals.incrementAndGet();
				return delegate.renew(lease, now);
			}

			@Override
			public void release(String planFingerprint, String ownerId) {
				delegate.release(planFingerprint, ownerId);
			}

			@Override
			public void release(BulkMigrationJobLease lease) {
				delegate.release(lease);
			}
		};
		final var manager = new BulkMigrationJobLeaseManager(store, "owner", Duration.ofSeconds(30),
				Clock.fixed(NOW, ZoneOffset.UTC));
		try (var handle = manager.acquire("job", "plan")) {
			final var listener = new BulkMigrationJobLeaseChunkListener(handle);
			final var progress = new ChunkedBulkMigrationProgress("migration", 0, 10, 0, 10);
			listener.onChunkStarted(progress);
			listener.onChunkCompleted(progress);
		}
		assertEquals(2, renewals.get());
	}

	@Test
	void heartbeatRenewsAndExposesBackgroundFailure() throws Exception {
		final var delegate = new InMemoryBulkMigrationJobLeaseStore();
		final var renewal = new CountDownLatch(1);
		final BulkMigrationJobLeaseStore store = new BulkMigrationJobLeaseStore() {
			@Override
			public Optional<BulkMigrationJobLease> load(String planFingerprint) {
				return delegate.load(planFingerprint);
			}

			@Override
			public boolean tryAcquire(BulkMigrationJobLease lease, Instant now) {
				return delegate.tryAcquire(lease, now);
			}

			@Override
			public boolean renew(BulkMigrationJobLease lease, Instant now) {
				renewal.countDown();
				return false;
			}

			@Override
			public void release(String planFingerprint, String ownerId) {
				delegate.release(planFingerprint, ownerId);
			}

			@Override
			public void release(BulkMigrationJobLease lease) {
				delegate.release(lease);
			}
		};
		final var manager = new BulkMigrationJobLeaseManager(store, "owner", Duration.ofSeconds(30),
				Clock.fixed(NOW, ZoneOffset.UTC));
		try (var handle = manager.acquire("job", "plan"); var heartbeat = handle.startHeartbeat(Duration.ofMillis(1))) {
			assertTrue(renewal.await(1, TimeUnit.SECONDS));
			assertThrows(BulkMigrationJobLeaseLostException.class, heartbeat::check);
			final var completed = new AtomicBoolean();
			final var failed = new AtomicBoolean();
			final var listener = new BulkMigrationJobLeaseJobListener(heartbeat, new BulkMigrationJobListener() {
				@Override
				public void onJobCompleted(BulkMigrationJobResult result) {
					completed.set(true);
				}

				@Override
				public void onJobFailed(String planFingerprint, Throwable cause) {
					failed.set(true);
				}
			});
			assertThrows(BulkMigrationJobLeaseLostException.class,
					() -> listener.onJobCompleted(new BulkMigrationJobResult("plan", java.util.List.of())));
			assertFalse(completed.get());
			listener.onJobFailed("plan", new SQLException("job failure"));
			assertTrue(failed.get());
		}
	}

	@Test
	void heartbeatIntervalMustBeShorterThanLease() throws Exception {
		final var manager = new BulkMigrationJobLeaseManager(new InMemoryBulkMigrationJobLeaseStore(), "owner",
				Duration.ofSeconds(3), Clock.fixed(NOW, ZoneOffset.UTC));
		try (var handle = manager.acquire("job", "plan")) {
			assertThrows(IllegalArgumentException.class, () -> handle.startHeartbeat(Duration.ofSeconds(3)));
			assertThrows(IllegalArgumentException.class, () -> handle.startHeartbeat(Duration.ZERO));
		}
	}

	@Test
	void commitFencePerformsASynchronousRenewal() throws Exception {
		final var delegate = new InMemoryBulkMigrationJobLeaseStore();
		final var renewals = new AtomicInteger();
		final BulkMigrationJobLeaseStore store = new BulkMigrationJobLeaseStore() {
			@Override
			public Optional<BulkMigrationJobLease> load(String jobId) {
				return delegate.load(jobId);
			}

			@Override
			public boolean tryAcquire(BulkMigrationJobLease lease, Instant now) {
				return delegate.tryAcquire(lease, now);
			}

			@Override
			public boolean renew(BulkMigrationJobLease lease, Instant now) {
				renewals.incrementAndGet();
				return delegate.renew(lease, now);
			}

			@Override
			public void release(String jobId, String ownerId) {
				delegate.release(jobId, ownerId);
			}

			@Override
			public void release(BulkMigrationJobLease lease) {
				delegate.release(lease);
			}
		};
		final var manager = new BulkMigrationJobLeaseManager(store, "owner", Duration.ofSeconds(30),
				Clock.fixed(NOW, ZoneOffset.UTC));
		try (var handle = manager.acquire("job", "plan");
				var heartbeat = handle.startHeartbeat(Duration.ofSeconds(10))) {
			new BulkMigrationJobLeaseChunkListener(handle, heartbeat).beforeCheckpointCommit("job");
			assertEquals(1, renewals.get());
		}
	}

	@Test
	void commitFenceRejectsAReplacedAcquisitionAndRetainsFailure() throws Exception {
		final var store = new InMemoryBulkMigrationJobLeaseStore();
		final var manager = new BulkMigrationJobLeaseManager(store, "owner", Duration.ofSeconds(30),
				Clock.fixed(NOW, ZoneOffset.UTC));
		try (var handle = manager.acquire("job", "plan");
				var heartbeat = handle.startHeartbeat(Duration.ofSeconds(10))) {
			store.release(handle.getLease());
			assertTrue(store.tryAcquire(new BulkMigrationJobLease("job", "plan", "owner", NOW.plusSeconds(30)), NOW));
			final var listener = new BulkMigrationJobLeaseChunkListener(handle, heartbeat);
			assertThrows(BulkMigrationJobLeaseUnavailableException.class, () -> listener.beforeCheckpointCommit("job"));
			assertThrows(BulkMigrationJobLeaseLostException.class, heartbeat::check);
		}
	}

	@Test
	void defaultCommitFenceExtendsExpiryAndReportsTheStoredDeadline() throws Exception {
		final var instant = new java.util.concurrent.atomic.AtomicReference<>(NOW);
		final Clock clock = new Clock() {
			@Override
			public java.time.ZoneId getZone() {
				return ZoneOffset.UTC;
			}

			@Override
			public Clock withZone(java.time.ZoneId zone) {
				return Clock.fixed(instant.get(), zone);
			}

			@Override
			public Instant instant() {
				return instant.get();
			}
		};
		final var store = new InMemoryBulkMigrationJobLeaseStore();
		final var manager = new BulkMigrationJobLeaseManager(store, "owner", Duration.ofSeconds(30), clock);
		try (var handle = manager.acquire("job", "plan")) {
			instant.set(NOW.plusSeconds(25));
			new BulkMigrationJobLeaseChunkListener(handle).beforeCheckpointCommit("job");
			assertEquals(NOW.plusSeconds(55), handle.getLease().expiresAt());
			assertEquals(handle.getLease(), store.load("job").orElseThrow());
		}
	}
}
