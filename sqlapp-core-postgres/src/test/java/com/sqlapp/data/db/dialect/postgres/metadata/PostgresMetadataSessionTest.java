package com.sqlapp.data.db.dialect.postgres.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

class PostgresMetadataSessionTest {

	/**
	 * A connection that keeps settings in a map and answers current_setting and
	 * set_config.
	 */
	private static final class FakeSession {
		final Map<String, String> settings = new HashMap<>();
		final List<String> calls = new ArrayList<>();
		final Set<String> failToSet = new HashSet<>();
		final Map<String, String> setAnswers = new HashMap<>();
		boolean failToRestore;
		int sets;

		Connection connection() {
			return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
					(proxy, method, args) -> {
						if (method.getName().equals("prepareStatement")) {
							return statement((String) args[0]);
						}
						throw new UnsupportedOperationException(method.getName());
					});
		}

		private PreparedStatement statement(String sql) {
			List<String> parameters = new ArrayList<>();
			return (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { PreparedStatement.class }, (proxy, method, args) -> {
						switch (method.getName()) {
						case "setString":
							parameters.add((String) args[1]);
							return null;
						case "close":
							return null;
						case "executeQuery":
							return resultSet(execute(sql, parameters));
						default:
							throw new UnsupportedOperationException(method.getName());
						}
					});
		}

		private String execute(String sql, List<String> parameters) throws SQLException {
			String name = parameters.get(0);
			if (sql.startsWith("SELECT current_setting")) {
				calls.add("get " + name);
				return settings.get(name);
			}
			calls.add("set " + name + "=" + parameters.get(1));
			sets++;
			boolean restoring = !PostgresMetadataSession.EXPRESSION_SETTINGS.get(name).equals(parameters.get(1));
			if (failToSet.contains(name) && !restoring || failToRestore && restoring) {
				throw new SQLException("cannot set " + name);
			}
			settings.put(name, parameters.get(1));
			return setAnswers.getOrDefault(name, parameters.get(1));
		}

		private static ResultSet resultSet(String value) {
			AtomicBoolean read = new AtomicBoolean();
			return (ResultSet) Proxy.newProxyInstance(FakeSession.class.getClassLoader(),
					new Class<?>[] { ResultSet.class }, (proxy, method, args) -> {
						switch (method.getName()) {
						case "next":
							return !read.getAndSet(true);
						case "getString":
							return value;
						case "close":
							return null;
						default:
							throw new UnsupportedOperationException(method.getName());
						}
					});
		}
	}

	private static FakeSession session() {
		FakeSession session = new FakeSession();
		session.settings.put("DateStyle", "SQL, DMY");
		session.settings.put("TimeZone", "Asia/Tokyo");
		return session;
	}

	@Test
	void fixesSettingsWhileReadingAndPutsThemBack() {
		FakeSession session = session();
		String result = PostgresMetadataSession.with(session.connection(), PostgresMetadataSession.EXPRESSION_SETTINGS,
				() -> session.settings.get("DateStyle") + "/" + session.settings.get("TimeZone"));
		assertEquals("ISO, YMD/UTC", result);
		assertEquals("SQL, DMY", session.settings.get("DateStyle"));
		assertEquals("Asia/Tokyo", session.settings.get("TimeZone"));
	}

	@Test
	void doesNotChangeSettingsThatAreAlreadyFixed() {
		FakeSession session = session();
		session.settings.put("DateStyle", "ISO, YMD");
		session.settings.put("TimeZone", "UTC");
		PostgresMetadataSession.with(session.connection(), PostgresMetadataSession.EXPRESSION_SETTINGS, () -> null);
		assertEquals(0, session.sets);
	}

	@Test
	void doesNotReadWhenASettingCannotBeFixed() {
		FakeSession session = session();
		session.failToSet.add("TimeZone");
		AtomicBoolean ran = new AtomicBoolean();
		assertThrows(IllegalStateException.class, () -> PostgresMetadataSession.with(session.connection(),
				PostgresMetadataSession.EXPRESSION_SETTINGS, () -> ran.getAndSet(true)));
		assertFalse(ran.get());
		// DateStyle was changed before the failure and is put back
		assertEquals("SQL, DMY", session.settings.get("DateStyle"));
	}

	@Test
	void doesNotReadWhenTheServerKeepsAnotherValue() {
		FakeSession session = session();
		session.setAnswers.put("DateStyle", "ISO, MDY");
		AtomicBoolean ran = new AtomicBoolean();
		assertThrows(IllegalStateException.class, () -> PostgresMetadataSession.with(session.connection(),
				PostgresMetadataSession.EXPRESSION_SETTINGS, () -> ran.getAndSet(true)));
		assertFalse(ran.get());
		assertEquals("SQL, DMY", session.settings.get("DateStyle"));
	}

	@Test
	void putsSettingsBackWhenTheReadFails() {
		FakeSession session = session();
		IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> PostgresMetadataSession
				.with(session.connection(), PostgresMetadataSession.EXPRESSION_SETTINGS, () -> {
					throw new IllegalArgumentException("read failed");
				}));
		assertEquals("read failed", failure.getMessage());
		assertEquals("SQL, DMY", session.settings.get("DateStyle"));
		assertEquals("Asia/Tokyo", session.settings.get("TimeZone"));
	}

	@Test
	void reportsSettingsThatCannotBePutBack() {
		FakeSession session = session();
		session.failToRestore = true;
		IllegalStateException failure = assertThrows(IllegalStateException.class, () -> PostgresMetadataSession
				.with(session.connection(), PostgresMetadataSession.EXPRESSION_SETTINGS, () -> "ok"));
		assertTrue(failure.getMessage().contains("cannot be put back"), failure.getMessage());
	}
}
