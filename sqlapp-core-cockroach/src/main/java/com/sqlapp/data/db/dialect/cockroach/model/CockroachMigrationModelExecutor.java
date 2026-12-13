/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.cockroach.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings;
import com.sqlapp.jdbc.bulk.MigrationModelTransactionEvidence;

/**
 * CockroachDB 24.3+; serializable conflicts abort the run, never retry model
 * SQL.
 */
public final class CockroachMigrationModelExecutor extends PostgresMigrationModelExecutor {
	private static final String VIEW_STATE = "_sqlapp_transform_views";
	private static final String STATE_MARKER = "sqlapp-cockroach-transform-views:1";
	private String stage;
	private String viewState;
	private boolean hasViewState;

	public CockroachMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String managementMarkerPrefix() {
		return "sqlapp-cockroach-transform:1";
	}

	@Override
	protected boolean useModelSavepoints() {
		return false;
	}

	@Override
	protected MigrationModelExecutionSettings.Replacement defaultReplacement() {
		return MigrationModelExecutionSettings.Replacement.DELETE;
	}

	@Override
	protected String stageRelation() {
		return qualified(currentSchema(), stage);
	}

	@Override
	protected String createStageSql(String selectSql) {
		stage = "sqlapp_model_" + java.util.UUID.randomUUID().toString().replace("-", "");
		return "CREATE TABLE " + stageRelation() + " AS\n" + selectSql;
	}

	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		validateStorage(models);
		for (var model : models)
			if (VIEW_STATE.equals(dialect.unQuote(model.name())))
				throw new IllegalArgumentException("Reserved CockroachDB Transform relation: " + VIEW_STATE);
		readViewState(connection);
		super.validateModels(connection, models);
	}

	private void readViewState(Connection connection) throws SQLException {
		try (var sql = connection.createStatement(); var rows = sql.executeQuery("SELECT current_schema()")) {
			if (!rows.next() || rows.getString(1) == null)
				throw new IllegalArgumentException(
						"CockroachDB Transform requires an existing current schema for staging and VIEW ownership");
			viewState = qualified(rows.getString(1), VIEW_STATE);
		}
		try (var sql = connection.createStatement(); var rows = sql.executeQuery("""
				SELECT c.relkind::text, obj_description(c.oid,'pg_class'),
				 ARRAY(SELECT a.attname || ':' || format_type(a.atttypid,a.atttypmod) || ':' || a.attnotnull::text
				 FROM pg_attribute a WHERE a.attrelid=c.oid AND a.attnum>0 AND NOT a.attisdropped ORDER BY a.attnum),
				 c.relrowsecurity OR c.relhastriggers OR c.relispartition
				 FROM pg_class c WHERE c.oid=to_regclass('%s')
				""".formatted(viewState.replace("'", "''")))) {
			hasViewState = rows.next();
			if (hasViewState && (!"r".equals(rows.getString(1)) || !STATE_MARKER.equals(rows.getString(2))
					|| !List.of("relation_id:bigint:true", "marker:text:true")
							.equals(List.of((String[]) rows.getArray(3).getArray()))
					|| rows.getBoolean(4)))
				throw new IllegalArgumentException(
						"Existing CockroachDB VIEW ownership store has an unexpected marker or structure: "
								+ viewState);
		}
	}

	@Override
	protected String outputCommentSql() {
		return hasViewState
				? "CASE WHEN c.relkind='v' THEN (SELECT marker FROM " + viewState
						+ " WHERE relation_id=c.oid::bigint) ELSE " + super.outputCommentSql() + " END"
				: super.outputCommentSql();
	}

	@Override
	protected void writeMarker(Connection connection, MigrationModel model, String kind, String lineage)
			throws SQLException {
		if (!"VIEW".equals(kind)) {
			super.writeMarker(connection, model, kind, lineage);
			return;
		}
		if (!hasViewState) {
			var state = new com.sqlapp.data.schemas.Table(VIEW_STATE).setSchemaName(currentSchema());
			state.getColumns().add(new com.sqlapp.data.schemas.Column("relation_id")
					.setDataType(com.sqlapp.data.db.datatype.DataType.BIGINT).setNullable(false));
			state.getColumns()
					.add(new com.sqlapp.data.schemas.Column("marker")
							.setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR).setDataTypeName("text")
							.setNullable(false));
			state.getConstraints().addPrimaryKeyConstraint("sqlapp_transform_views_pk", "relation_id");
			var registry = dialect.createSqlFactoryRegistry();
			registry.getOptions().setCreateIfNotExists(false);
			registry.getOptions().setSetSearchPathToSchema(false);
			for (var operation : registry.createSql(state, com.sqlapp.data.db.sql.SqlType.CREATE))
				execute(connection, operation.getSqlText(), Map.of());
			execute(connection, "COMMENT ON TABLE " + viewState + " IS '" + STATE_MARKER + "'", Map.of());
			hasViewState = true;
		}
		execute(connection,
				"INSERT INTO " + viewState + " (relation_id,marker) VALUES ('" + relation(model).replace("'", "''")
						+ "'::regclass::oid::bigint,'" + markerText(model, lineage).replace("'", "''")
						+ "') ON CONFLICT (relation_id) DO UPDATE SET marker=excluded.marker",
				Map.of());
	}

	@Override
	protected void lockOutput(Connection connection, int key) {
		// No advisory-lock emulation: SERIALIZABLE detects conflicting publications at
		// commit.
	}

	@Override
	protected void validateExecutionConnection(Connection connection) throws SQLException {
		if (connection.isReadOnly())
			throw new IllegalArgumentException("CockroachDB Transform requires a writable connection");
		try (var sql = connection.createStatement();
				var rows = sql.executeQuery(
						"SELECT current_setting('transaction_isolation'), current_setting('transaction_read_only'), current_setting('autocommit_before_ddl')")) {
			if (!rows.next() || !"serializable".equalsIgnoreCase(rows.getString(1)) || !"off".equals(rows.getString(2)))
				throw new IllegalArgumentException(
						"CockroachDB Transform requires a read-write SERIALIZABLE transaction");
			if (currentSchema() != null && !connection.getAutoCommit() && !"off".equals(rows.getString(3)))
				throw new IllegalArgumentException(
						"CockroachDB Transform requires autocommit_before_ddl=off throughout the run");
		}
	}

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		if (connection.getAutoCommit())
			throw new IllegalArgumentException("CockroachDB Transform requires a Runner-owned transaction");
		if (settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE)
			throw new IllegalArgumentException(
					"CockroachDB Transform preserves table identity with replacement=DELETE; TRUNCATE is unsupported");
		try (var sql = connection.createStatement()) {
			sql.execute("SET LOCAL autocommit_before_ddl=off");
			sql.execute("SET LOCAL default_int_size=4");
		}
		super.beginRun(connection, models, settings);
	}

	@Override
	protected String visibleOutputAttributePredicate() {
		return " AND NOT EXISTS (SELECT 1 FROM information_schema.columns ic WHERE ic.table_schema=n.nspname"
				+ " AND ic.table_name=c.relname AND ic.column_name=a.attname AND ic.is_hidden='YES')";
	}

	@Override
	protected String stageColumnsSql() {
		return "SELECT attname, pg_catalog.format_type(atttypid,atttypmod) FROM pg_catalog.pg_attribute "
				+ "WHERE attrelid='" + stageRelation().replace("'", "''")
				+ "'::regclass AND attnum>0 AND NOT attisdropped "
				+ "AND attname IN (SELECT column_name FROM information_schema.columns " + "WHERE table_schema='"
				+ currentSchema().replace("'", "''") + "' AND table_name='" + stage
				+ "' AND is_hidden='NO') ORDER BY attnum";
	}

	@Override
	public MigrationModelTransactionEvidence transactionEvidence(Connection connection) throws SQLException {
		return new MigrationModelTransactionEvidence(dialect.getProductName(),
				connection.getMetaData().getDatabaseProductVersion(), null, null, null,
				executionSettings().replacement(), lockTimeoutMillis());
	}
}
