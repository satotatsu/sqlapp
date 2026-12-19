/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.ContainerLaunchException;
import org.testcontainers.db2.Db2Container;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;

class SqlappJdbcDb2Test extends SqlappJdbcServerTest {

	private static final String IMAGE = "icr.io/db2_community/db2:11.5.8.0";

	@BeforeAll
	void startContainer() throws Exception {
		start(new SqlReadyDb2Container(IMAGE, ReusableTestcontainers.isReuseEnabled()));
	}

	/** Rancher Desktop can miss the image's one-shot setup-complete log line. */
	private static final class SqlReadyDb2Container extends Db2Container {
		private SqlReadyDb2Container(final String image, final boolean reuse) {
			super(image);
			acceptLicense();
			withReuse(reuse);
		}

		@Override
		protected void waitUntilContainerStarted() {
			DriverManager.setLoginTimeout(2);
			final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(10);
			SQLException lastException = null;
			while (System.nanoTime() < deadline) {
				try (Connection connection = DriverManager.getConnection(getJdbcUrl(), getUsername(), getPassword());
						Statement statement = connection.createStatement();
						ResultSet resultSet = statement.executeQuery("SELECT 1 FROM SYSIBM.SYSDUMMY1")) {
					if (resultSet.next()) {
						return;
					}
				} catch (final SQLException e) {
					lastException = e;
				}
				try {
					Thread.sleep(1000L);
				} catch (final InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new ContainerLaunchException("Interrupted while waiting for Db2 readiness.", e);
				}
			}
			throw new ContainerLaunchException("Db2 did not accept JDBC connections within 10 minutes.", lastException);
		}
	}
}
