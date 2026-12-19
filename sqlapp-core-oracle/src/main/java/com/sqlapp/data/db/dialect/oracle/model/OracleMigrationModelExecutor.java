/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.model;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.stream.Collectors;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.oracle.Oracle;
import com.sqlapp.data.db.sql.SqlFactory;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.jdbc.bulk.*;
import com.sqlapp.jdbc.sql.SqlParser;

/** Oracle 12.2+; DDL commits independently, rows and lineage publish per model. */
public final class OracleMigrationModelExecutor extends AbstractMigrationModelExecutor {
	static final String STATE = "SQLAPP_TRANSFORM_STATE",
			OWNER = "OWNER_ID",
			FINGERPRINT = "FINGERPRINT";
	private static final Set<DataType> TYPES =
			EnumSet.of(
					DataType.BOOLEAN,
					DataType.BIT,
					DataType.TINYINT,
					DataType.SMALLINT,
					DataType.INT,
					DataType.BIGINT,
					DataType.DECIMAL,
					DataType.NUMERIC,
					DataType.FLOAT,
					DataType.REAL,
					DataType.DOUBLE,
					DataType.CHAR,
					DataType.VARCHAR,
					DataType.NCHAR,
					DataType.NVARCHAR,
					DataType.BINARY,
					DataType.VARBINARY,
					DataType.UUID,
					DataType.DATE,
					DataType.DATETIME,
					DataType.TIMESTAMP,
					DataType.TIMESTAMP_WITH_TIMEZONE);
	private String schema;
	private Map<String, OracleModelCatalog.Output> outputs = Map.of();
	private final Map<String, String> fingerprints = new HashMap<>();
	private int lockSeconds = 3;

	private record Marker(String kind, String identity, String owner, String contract) {
		String text() {
			return "sqlapp-oracle-transform:1:"
					+ kind
					+ ":"
					+ encode(identity)
					+ ":"
					+ owner
					+ ":"
					+ contract;
		}

		static Marker parse(String text) {
			try {
				var p = text.split(":", -1);
				if (p.length != 6 || !p[0].equals("sqlapp-oracle-transform") || !p[1].equals("1"))
					return null;
				UUID.fromString(p[4]);
				return new Marker(p[2], decode(p[3]), p[4], p[5]);
			} catch (RuntimeException invalid) {
				return null;
			}
		}
	}

	public OracleMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String relation(MigrationModel model) {
		return qualified(model.schemaName() == null ? schema : model.schemaName(), model.name());
	}

	@Override
	public String predicateNotTrue(String expression) {
		return "CASE WHEN (" + expression + ") THEN 0 ELSE 1 END=1";
	}

	@Override
	public String dataTestLiteral(Object value) {
		return literal(value);
	}

	@Override
	protected String literal(Object value) {
		if (value instanceof Boolean flag)
			return dialect instanceof com.sqlapp.data.db.dialect.oracle.Oracle23ai
					? (flag ? "TRUE" : "FALSE")
					: (flag ? "1" : "0");
		if (value instanceof CharSequence || value instanceof Character)
			return "N'" + value.toString().replace("'", "''") + "'";
		return super.literal(value);
	}

	@Override
	public String fixtureRelation(
			com.sqlapp.data.schemas.migration.MigrationModelUnitTest.Fixture fixture) {
		if (fixture.sql() != null) return "(" + fixture.sql() + ")";
		var rows = new ArrayList<String>();
		for (var row : fixture.rows()) {
			var values = new ArrayList<String>();
			for (int i = 0; i < row.size(); i++)
				values.add(literal(row.get(i)) + " AS " + identifier(fixture.columns().get(i)));
			rows.add("SELECT " + String.join(",", values) + " FROM DUAL");
		}
		if (rows.isEmpty())
			rows.add(
					"SELECT "
							+ fixture.columns().stream()
									.map(n -> "NULL AS " + identifier(n))
									.collect(Collectors.joining(","))
							+ " FROM DUAL WHERE 1=0");
		return "(" + String.join(" UNION ALL ", rows) + ")";
	}

	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof OracleModelPublicationException
				? failure.getMessage()
				: super.describeFailure(failure);
	}

	@Override
	public void validateModels(Connection c, List<MigrationModel> models) throws SQLException {
		validateStorage(models);
		requireAutoCommit(c);
		if (c.getMetaData().getDatabaseMajorVersion() < 12
				|| c.getMetaData().getDatabaseMajorVersion() == 12
						&& c.getMetaData().getDatabaseMinorVersion() < 2)
			throw new IllegalArgumentException(
					"Oracle Transform requires Oracle Database 12.2 or later");
		try (var s = c.createStatement();
				var r =
						s.executeQuery(
								"SELECT SYS_CONTEXT('USERENV','CURRENT_USER'),SYS_CONTEXT('USERENV','CURRENT_SCHEMA') FROM DUAL")) {
			r.next();
			schema = r.getString(1);
			if (!schema.equals(r.getString(2)))
				throw new IllegalArgumentException(
						"Oracle Transform requires CURRENT_SCHEMA to equal the connected owner");
		}
		try (var s = c.createStatement();
				var r =
						s.executeQuery(
								"SELECT parameter,value FROM nls_session_parameters WHERE parameter IN('NLS_COMP','NLS_SORT')")) {
			while (r.next())
				if (!"BINARY".equals(r.getString(2)))
					throw new IllegalArgumentException(
							"Oracle Transform lossless checks require NLS_COMP=BINARY and NLS_SORT=BINARY");
		}
		var names = new ArrayList<String>();
		for (var m : models) {
			if (m.schemaName() != null && !schema.equals(m.schemaName()))
				throw new IllegalArgumentException(
						"Oracle Transform writes only the connected user's schema: " + schema);
			checkName(m.name());
			if (m.name().equalsIgnoreCase(STATE)
					|| m.name().toUpperCase(Locale.ROOT).startsWith("SQLAPP_TMP_"))
				throw new IllegalArgumentException(
						"Reserved Oracle Transform relation: " + m.name());
			if (m.materialization() == MigrationModel.Materialization.VIEW
					&& !m.parameters().isEmpty())
				throw new IllegalArgumentException("Oracle VIEW models require parameter-free SQL");
			for (var col : m.columns())
				validateType(
						new Column(col.name())
								.setDataType(col.dataType())
								.setLength(col.length())
								.setScale(col.scale()));
			names.add(m.name());
		}
		names.add(STATE);
		outputs = OracleModelCatalog.read(c, names);
		fingerprints.clear();
		for (var m : models) validateOutput(m, outputs.get(m.name()));
		if (outputs.containsKey(STATE)) {
			validateState(outputs.get(STATE));
			try (var s = c.createStatement();
					var r =
							s.executeQuery(
									"SELECT "
											+ identifier(OWNER)
											+ ","
											+ identifier(FINGERPRINT)
											+ " FROM "
											+ stateRelation())) {
				while (r.next()) fingerprints.put(r.getString(1), r.getString(2));
			}
		}
	}

	private void validateOutput(MigrationModel m, OracleModelCatalog.Output out) {
		if (out == null) return;
		var marker = Marker.parse(out.marker);
		String kind = m.materialization() == MigrationModel.Materialization.VIEW ? "VIEW" : "TABLE";
		if (!kind.equals(out.kind)
				|| marker == null
				|| !marker.kind().equals(kind)
				|| !marker.identity().equals(identity(m.name())))
			throw new IllegalArgumentException(
					"Existing Oracle output is unmanaged, renamed or has a different kind: "
							+ m.name());
		if (out.unsafe)
			throw new IllegalArgumentException(
					"Oracle output has unsupported columns, defaults, identities, triggers, policies, indexes or foreign keys: "
							+ m.name());
	}

	private void checkSettings(MigrationModelExecutionSettings settings) {
		if (settings.rebuildStructure()
				|| settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE)
			throw new IllegalArgumentException(
					"Oracle Transform supports AUTO/DELETE replacement; structural rebuild and TRUNCATE are not supported");
		if (settings.lockTimeout() != null
				&& (settings.lockTimeout().getNano() != 0
						|| settings.lockTimeout().getSeconds() < 1
						|| settings.lockTimeout().getSeconds() > 1_000_000))
			throw new IllegalArgumentException(
					"Oracle lockTimeout must be whole seconds between 1 and 1000000");
	}

	@Override
	public List<String> reviewModels(
			Connection c, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		checkSettings(settings);
		validateModels(c, models);
		return List.of();
	}

	@Override
	public void beginRun(
			Connection c, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		checkSettings(settings);
		lockSeconds =
				settings.lockTimeout() == null
						? 3
						: Math.toIntExact(settings.lockTimeout().getSeconds());
		validateModels(c, models);
	}

	@Override
	public IncrementalState incrementalState(Connection c, MigrationModel model)
			throws SQLException {
		validateModels(c, List.of(model));
		var out = outputs.get(model.name());
		var marker = out == null ? null : Marker.parse(out.marker);
		return new IncrementalState(
				out != null, marker == null ? null : fingerprints.get(marker.owner()));
	}

	@Override
	public void materialize(Connection c, MigrationModel model, String query) throws SQLException {
		if (model.isIncremental())
			throw new IllegalArgumentException(
					"Use materializeIncremental with lineage for Oracle incremental models");
		validateModels(c, List.of(model));
		if (model.materialization() != MigrationModel.Materialization.VIEW) {
			buildTable(c, model, query, false, null);
			return;
		}
		String selected = MigrationModelQuery.select(dialect, query);
		var out = outputs.get(model.name());
		var marker =
				out == null
						? new Marker(
								"VIEW",
								identity(model.name()),
								UUID.randomUUID().toString(),
								"VIEW")
						: Marker.parse(out.marker);
		var view = new View(model.name());
		view.setSchemaName(schema);
		view.setStatement(selected);
		SqlFactory<View> factory =
				dialect.createSqlFactoryRegistry().getSqlFactory(view, SqlType.CREATE);
		configure(factory);
		boolean published = false;
		try {
			for (var operation : factory.createSql(view)) {
				String sql = operation.getSqlText();
				if (out != null)
					sql = sql.replaceFirst("(?i)^CREATE\\s+VIEW\\b", "CREATE OR REPLACE VIEW");
				ddl(c, sql, relation(model));
				published = true;
			}
			comment(c, relation(model), marker.text());
		} catch (SQLException failure) {
			if (published && !(failure instanceof OracleModelPublicationException))
				throw new OracleModelPublicationException(
						MigrationModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED,
						relation(model),
						failure);
			throw failure;
		}
	}

	@Override
	public void materializeIncremental(
			Connection c,
			MigrationModel model,
			String query,
			boolean incremental,
			String fingerprint)
			throws SQLException {
		if (!model.isIncremental())
			throw new IllegalArgumentException("Expected an Oracle incremental model");
		if (fingerprint == null || fingerprint.isBlank() || fingerprint.length() > 256)
			throw new IllegalArgumentException("Oracle lineage must contain 1 to 256 UTF-16 units");
		validateModels(c, List.of(model));
		if (incremental) {
			var out = outputs.get(model.name());
			if (out == null
					|| !fingerprint.equals(fingerprints.get(Marker.parse(out.marker).owner())))
				throw new IllegalArgumentException(
						"Oracle incremental lineage is missing or changed; use fullRefresh");
		}
		buildTable(c, model, query, incremental, fingerprint);
	}

	private void buildTable(
			Connection c, MigrationModel model, String sql, boolean incremental, String fingerprint)
			throws SQLException {
		var stages = new ArrayList<String>();
		boolean published = false;
		Throwable problem = null;
		try {
			String rawName = stageName(),
					typedName = stageName(),
					raw = qualified(schema, rawName),
					typed = qualified(schema, typedName);
			var params = new ParametersContext();
			params.putAll(model.parameters());
			if (model.isIncremental())
				params.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			Table source;
			try (var evaluated = SqlParser.getInstance().parse(dialect, sql).eval(params)) {
				var types =
						evaluated.getBindParameters().stream()
								.flatMap(h -> h.stream())
								.map(p -> parameterType(p.getValue()))
								.toList();
				String query =
						MigrationModelQuery.select(
								dialect,
								MigrationModelQuery.parameterCasts(evaluated.getSql(), types));
				try (var s = c.prepareStatement(query)) {
					source = describe(s.getMetaData());
				}
				MigrationModelOutputColumns.validate(
						model, source.getColumns().stream().map(Column::getName).toList(), false);
				var rawTable = source.clone().setName(rawName).setSchemaName(schema);
				for (var col : rawTable.getColumns()) col.setNotNull(false).setIdentity(false);
				createTable(c, rawTable, true);
				stages.add(raw);
				try (var s = c.prepareStatement("INSERT INTO " + raw + "\n" + query)) {
					prepareParameters(evaluated);
					evaluated.setBind(s);
					s.executeUpdate();
				}
			} catch (java.io.IOException failure) {
				throw new SQLException("Could not close Oracle stage parameters", failure);
			}
			var desired = new Table(model.name()).setSchemaName(schema);
			if (model.hasDeclaredColumns()) MigrationModelOutputColumns.populate(model, desired);
			else
				for (var col : source.getColumns())
					desired.getColumns().add(col.clone().setIdentity(false));
			for (var col : desired.getColumns()) {
				validateType(col);
				if (col.getDataType() == DataType.CHAR || col.getDataType() == DataType.VARCHAR)
					col.setCharacterSemantics(CharacterSemantics.Char);
			}
			if (!model.primaryKey().isEmpty()) {
				desired.setPrimaryKey(
						model.primaryKey().stream()
								.map(k -> MigrationModelStages.find(desired, k))
								.toArray(Column[]::new));
				desired.getConstraints()
						.getPrimaryKeyConstraint()
						.setName(
								"SQLAPP_PK_"
										+ UUID.randomUUID()
												.toString()
												.replace("-", "")
												.substring(0, 18));
			}
			for (String key : model.primaryKey()) {
				var t = MigrationModelStages.find(desired, key).getDataType();
				if (t == DataType.REAL || t == DataType.DOUBLE || t == DataType.FLOAT)
					throw new IllegalArgumentException(
							"Oracle Transform primary keys require non-floating types");
			}
			String contract = contract(desired);
			var existing = outputs.get(model.name());
			var marker =
					existing == null
							? new Marker(
									"TABLE",
									identity(model.name()),
									UUID.randomUUID().toString(),
									contract)
							: Marker.parse(existing.marker);
			if (!marker.contract().equals(contract))
				throw new IllegalArgumentException(
						"Oracle output columns or keys changed; fullRefresh does not alter schema: "
								+ model.name());
			validateConversions(c, model, source, desired, raw);
			var stage = desired.clone().setName(typedName);
			if (stage.getConstraints().getPrimaryKeyConstraint() != null)
				stage.getConstraints().getPrimaryKeyConstraint().setName("PK_" + typedName);
			createTable(c, stage, true);
			stages.add(typed);
			String columns = names(desired.getColumns().stream().map(Column::getName).toList());
			String casts =
					desired.getColumns().stream()
							.map(
									col ->
											cast(
													col,
													identifier(
															MigrationModelStages.find(
																			source, col.getName())
																	.getName())))
							.collect(Collectors.joining(","));
			execute(
					c,
					"INSERT INTO " + typed + " (" + columns + ") SELECT " + casts + " FROM " + raw,
					Map.of());
			var staged = OracleModelCatalog.read(c, List.of(typedName)).get(typedName);
			if (existing != null
					&& (!Set.copyOf(existing.columns).equals(Set.copyOf(staged.columns))
							|| !existing.keys.equals(staged.keys)))
				throw new IllegalArgumentException(
						"Existing Oracle output structure changed; preserve or move it aside: "
								+ model.name());
			ensureState(c);
			if (existing == null) {
				createTable(c, desired, false);
				comment(c, relation(model), marker.text());
			}
			publish(c, model, typed, columns, marker, staged, incremental, fingerprint);
			published = true;
		} catch (SQLException | RuntimeException failure) {
			problem = failure;
			throw failure;
		} finally {
			boolean uncertain =
					problem instanceof OracleModelPublicationException p
							&& (p.outcome()
											== MigrationModelPublicationException.Outcome
													.COMMIT_UNCERTAIN
									|| p.outcome()
											== MigrationModelPublicationException.Outcome
													.ROLLBACK_UNCONFIRMED);
			try {
				if (!uncertain && c.getAutoCommit())
					for (int i = stages.size() - 1; i >= 0; i--) {
						ddl(c, "TRUNCATE TABLE " + stages.get(i), relation(model));
						ddl(c, "DROP TABLE " + stages.get(i), relation(model));
					}
			} catch (SQLException cleanup) {
				if (problem != null) problem.addSuppressed(cleanup);
				else if (published)
					throw new OracleModelPublicationException(
							MigrationModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED,
							relation(model),
							cleanup);
				else throw cleanup;
			}
		}
	}

	private void publish(
			Connection c,
			MigrationModel model,
			String stage,
			String columns,
			Marker marker,
			OracleModelCatalog.Output staged,
			boolean incremental,
			String fingerprint)
			throws SQLException {
		MigrationModelTransactions.publish(
				c,
				() -> {
					execute(
							c,
							"LOCK TABLE "
									+ relation(model)
									+ " IN EXCLUSIVE MODE WAIT "
									+ lockSeconds,
							Map.of());
					execute(
							c,
							"LOCK TABLE "
									+ stateRelation()
									+ " IN ROW EXCLUSIVE MODE WAIT "
									+ lockSeconds,
							Map.of());
					var current = OracleModelCatalog.read(c, List.of(model.name(), STATE));
					validateOutput(model, current.get(model.name()));
					validateState(current.get(STATE));
					var out = current.get(model.name());
					if (out == null
							|| !marker.text().equals(out.marker)
							|| !Set.copyOf(out.columns).equals(Set.copyOf(staged.columns))
							|| !out.keys.equals(staged.keys))
						throw new IllegalArgumentException(
								"Oracle output changed while building: " + model.name());
					try (var s =
							c.prepareStatement(
									"SELECT "
											+ identifier(FINGERPRINT)
											+ " FROM "
											+ stateRelation()
											+ " WHERE "
											+ identifier(OWNER)
											+ "=? FOR UPDATE WAIT "
											+ lockSeconds)) {
						s.setString(1, marker.owner());
						try (var r = s.executeQuery()) {
							String old = r.next() ? r.getString(1) : null;
							if (incremental && !Objects.equals(old, fingerprint))
								throw new IllegalArgumentException(
										"Oracle lineage changed while staging; rebuild from all rows");
						}
					}
					if (incremental) execute(c, merge(model, stage, columns), Map.of());
					else {
						execute(c, "DELETE FROM " + relation(model), Map.of());
						execute(
								c,
								"INSERT INTO "
										+ relation(model)
										+ " ("
										+ columns
										+ ") SELECT "
										+ columns
										+ " FROM "
										+ stage,
								Map.of());
					}
					try (var s =
							c.prepareStatement(
									"DELETE FROM "
											+ stateRelation()
											+ " WHERE "
											+ identifier(OWNER)
											+ "=?")) {
						s.setString(1, marker.owner());
						s.executeUpdate();
					}
					if (fingerprint != null)
						try (var s =
								c.prepareStatement(
										"INSERT INTO "
												+ stateRelation()
												+ " ("
												+ identifier(OWNER)
												+ ","
												+ identifier(FINGERPRINT)
												+ ") VALUES (?,?)")) {
							s.setString(1, marker.owner());
							s.setNString(2, fingerprint);
							s.executeUpdate();
						}
				},
				(outcome, cause) ->
						new OracleModelPublicationException(
								MigrationModelPublicationException.Outcome.valueOf(outcome.name()),
								relation(model),
								cause));
	}

	private String merge(MigrationModel model, String stage, String columns) {
		String on =
				model.primaryKey().stream()
						.map(
								k ->
										model.columns().stream()
												.filter(col -> col.name().equalsIgnoreCase(k))
												.findFirst()
												.orElseThrow()
												.name())
						.map(k -> "t." + identifier(k) + "=s." + identifier(k))
						.collect(Collectors.joining(" AND "));
		String update =
				model.columns().stream()
						.map(col -> col.name())
						.filter(
								n ->
										model.primaryKey().stream()
												.noneMatch(k -> k.equalsIgnoreCase(n)))
						.map(n -> "t." + identifier(n) + "=s." + identifier(n))
						.collect(Collectors.joining(","));
		String values =
				model.columns().stream()
						.map(col -> "s." + identifier(col.name()))
						.collect(Collectors.joining(","));
		return "MERGE INTO "
				+ relation(model)
				+ " t USING "
				+ stage
				+ " s ON ("
				+ on
				+ ") "
				+ (update.isEmpty() ? "" : "WHEN MATCHED THEN UPDATE SET " + update + " ")
				+ "WHEN NOT MATCHED THEN INSERT ("
				+ columns
				+ ") VALUES ("
				+ values
				+ ")";
	}

	private Table describe(java.sql.ResultSetMetaData metadata) throws SQLException {
		var table = MigrationModelStages.describe(dialect, metadata);
		for (int i = 1; i <= metadata.getColumnCount(); i++) {
			var col = table.getColumns().get(i - 1);
			if ("NUMBER".equalsIgnoreCase(metadata.getColumnTypeName(i))
					&& metadata.getPrecision(i) == 0)
				col.setDataType(DataType.DECIMAL)
						.setDataTypeName("NUMBER")
						.setLength((Long) null)
						.setScale(metadata.getScale(i) == -127 ? null : metadata.getScale(i));
			if (col.getDataType() == DataType.CHAR || col.getDataType() == DataType.VARCHAR)
				col.setCharacterSemantics(CharacterSemantics.Char);
			col.setIdentity(false);
			validateType(col);
		}
		return table;
	}

	private void validateConversions(
			Connection c, MigrationModel model, Table source, Table desired, String raw)
			throws SQLException {
		var crosses = new ArrayList<String>();
		for (var col : desired.getColumns()) {
			var original = MigrationModelStages.find(source, col.getName());
			if (original.getDataType().isBinary() != col.getDataType().isBinary())
				crosses.add(identifier(original.getName()) + " IS NOT NULL");
		}
		if (!crosses.isEmpty())
			try (var s = c.createStatement();
					var r =
							s.executeQuery(
									"SELECT 1 FROM "
											+ raw
											+ " WHERE ("
											+ String.join(" OR ", crosses)
											+ ") AND ROWNUM=1")) {
				if (r.next())
					throw new IllegalArgumentException(
							"Project binary/nonbinary conversions explicitly in the Oracle model SELECT");
			}
		var expressions =
				new MigrationModelStages.SqlExpressions(
						this::cast,
						OracleMigrationModelExecutor::different,
						value -> "UTL_RAW.LENGTH(" + value + ")",
						value ->
								"TO_CHAR("
										+ value
										+ ",'YYYY-MM-DD\"T\"HH24:MI:SS.FF9 TZR TZH:TZM')",
						(col, value) ->
								(col.getDataType().isBinary() ? "UTL_RAW.LENGTH(" : "LENGTH(")
										+ value
										+ ")>"
										+ col.getLength());
		MigrationModelStages.validateConversions(
				c,
				model,
				source,
				desired,
				raw,
				TYPES,
				this::identifier,
				(back, name) ->
						different("TO_NCHAR(" + back + ")", "TO_NCHAR(" + name + ")")
								+ " OR "
								+ different("LENGTH(" + back + ")", "LENGTH(" + name + ")"),
				expressions);
	}

	private static String different(String a, String b) {
		return "("
				+ a
				+ "<>"
				+ b
				+ " OR ("
				+ a
				+ " IS NULL AND "
				+ b
				+ " IS NOT NULL) OR ("
				+ a
				+ " IS NOT NULL AND "
				+ b
				+ " IS NULL))";
	}

	private String type(Column col) {
		return dialect.createSqlBuilder().addTypeDefinition(col).toString();
	}

	private String cast(Column col, String value) {
		return "CAST(" + value + " AS " + type(col) + ")";
	}

	private void validateType(Column col) {
		checkName(col.getName());
		if (!TYPES.contains(col.getDataType()))
			throw new IllegalArgumentException(
					"Unsupported Oracle Transform scalar type: " + col.getDataType());
		Long n = col.getLength();
		if (col.getDataType().isBinary() && n == null)
			throw new IllegalArgumentException(
					"Oracle RAW output needs an explicit length: " + col.getName());
		long max = ((Oracle) dialect).getMaxStringSize().getMaxVarcharLength();
		if (n != null) {
			long bound =
					switch (col.getDataType()) {
						case DECIMAL, NUMERIC -> 38;
						case CHAR, NCHAR -> 2000;
						case VARCHAR -> max;
						case NVARCHAR -> max / 2;
						case BINARY, VARBINARY ->
								((Oracle) dialect).getMaxStringSize().getMaxRawLength();
						case TIMESTAMP, TIMESTAMP_WITH_TIMEZONE -> 9;
						default -> Long.MAX_VALUE;
					};
			if (n < 0 || n > bound)
				throw new IllegalArgumentException(
						"Oracle model length/precision exceeds the supported type range: "
								+ col.getName());
		}
		type(col);
	}

	private String parameterType(Object value) {
		if (value == null) return "VARCHAR2(1)";
		if (value instanceof CharSequence || value instanceof Character) {
			String text = value.toString();
			for (int i = 0; i < text.length(); i++) {
				char ch = text.charAt(i);
				if (Character.isHighSurrogate(ch)) {
					if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(++i)))
						throw new IllegalArgumentException(
								"Oracle text parameter contains an unpaired surrogate");
				} else if (Character.isLowSurrogate(ch))
					throw new IllegalArgumentException(
							"Oracle text parameter contains an unpaired surrogate");
			}
			int n = Math.max(1, text.length());
			if (n > ((Oracle) dialect).getMaxStringSize().getMaxVarcharLength() / 2)
				throw new IllegalArgumentException(
						"Oracle model text parameter exceeds supported NVARCHAR2 length");
			return "NVARCHAR2(" + n + ")";
		}
		if (value instanceof Boolean)
			return dialect instanceof com.sqlapp.data.db.dialect.oracle.Oracle23ai
					? "BOOLEAN"
					: "NUMBER(1,0)";
		if (value instanceof java.math.BigDecimal || value instanceof java.math.BigInteger) {
			var decimal =
					value instanceof java.math.BigDecimal d
							? d
							: new java.math.BigDecimal((java.math.BigInteger) value);
			decimal = decimal.stripTrailingZeros();
			long exponent = (long) decimal.precision() - decimal.scale();
			if (decimal.signum() != 0
					&& (decimal.precision() > 38 || exponent > 126 || exponent < -129))
				throw new IllegalArgumentException(
						"Oracle numeric parameter exceeds NUMBER precision or exponent range");
			return "NUMBER";
		}
		if (value instanceof Byte
				|| value instanceof Short
				|| value instanceof Integer
				|| value instanceof Long) return "NUMBER";
		if (value instanceof Float) return "BINARY_FLOAT";
		if (value instanceof Double) return "BINARY_DOUBLE";
		if (value instanceof byte[] bytes) {
			if (bytes.length > ((Oracle) dialect).getMaxStringSize().getMaxRawLength())
				throw new IllegalArgumentException(
						"Oracle model binary parameter exceeds RAW length");
			return "RAW(" + Math.max(1, bytes.length) + ")";
		}
		if (value instanceof java.time.OffsetDateTime) return "TIMESTAMP(9) WITH TIME ZONE";
		if (value instanceof java.time.LocalDate || value instanceof java.sql.Date) return "DATE";
		if (value instanceof java.time.LocalDateTime || value instanceof java.sql.Timestamp)
			return "TIMESTAMP(9)";
		throw new IllegalArgumentException(
				"Unsupported Oracle model parameter; project/cast explicitly or use a supported scalar: "
						+ value.getClass().getName());
	}

	private Table stateTable() {
		var t = new Table(STATE).setSchemaName(schema);
		t.getColumns()
				.add(
						new Column(OWNER)
								.setDataType(DataType.VARCHAR)
								.setLength(36)
								.setCharacterSemantics(CharacterSemantics.Byte)
								.setNotNull(true));
		t.getColumns()
				.add(
						new Column(FINGERPRINT)
								.setDataType(DataType.NVARCHAR)
								.setLength(256)
								.setNotNull(true));
		t.setPrimaryKey(t.getColumns().get(0));
		return t;
	}

	private String stateMarker() {
		return "sqlapp-oracle-state:1:" + encode(schema);
	}

	private String stateRelation() {
		return qualified(schema, STATE);
	}

	private void validateState(OracleModelCatalog.Output out) {
		if (out == null
				|| !"TABLE".equals(out.kind)
				|| !stateMarker().equals(out.marker)
				|| out.unsafe
				|| out.columns.size() != 2
				|| !out.keys.equals(List.of(OWNER)))
			throw new IllegalArgumentException(
					"Oracle Transform lineage table is unmanaged or changed");
		var owner = out.columns.get(0);
		var fingerprint = out.columns.get(1);
		if (!owner.name().equals(OWNER)
				|| !owner.type().equals("VARCHAR2")
				|| owner.characters() != 36
				|| owner.nullable()
				|| !fingerprint.name().equals(FINGERPRINT)
				|| !fingerprint.type().equals("NVARCHAR2")
				|| fingerprint.characters() != 256
				|| fingerprint.nullable())
			throw new IllegalArgumentException("Oracle Transform lineage column contract changed");
	}

	private void ensureState(Connection c) throws SQLException {
		if (outputs.containsKey(STATE)) return;
		createTable(c, stateTable(), false);
		comment(c, stateRelation(), stateMarker());
	}

	private void createTable(Connection c, Table table, boolean temporary) throws SQLException {
		if (temporary) {
			table.setTableType(Table.TableType.Temporary);
			table.getSpecifics().put("oracle.table.duration", "SYS$SESSION");
		}
		SqlFactory<Table> factory =
				dialect.createSqlFactoryRegistry().getSqlFactory(table, SqlType.CREATE);
		configure(factory);
		for (var operation : factory.createSql(table))
			ddl(c, operation.getSqlText(), qualified(schema, table.getName()));
	}

	private void configure(SqlFactory<?> factory) {
		factory.getOptions().setForceQuoteNames(true);
		factory.getOptions().setCreateIfNotExists(false);
		factory.getOptions().setSetSearchPathToSchema(false);
		factory.getOptions().setDecorateSchemaName(true);
	}

	private void ddl(Connection c, String sql, String target) throws SQLException {
		try (var s = c.createStatement()) {
			s.execute(sql);
		} catch (SQLException failure) {
			if (failure instanceof java.sql.SQLRecoverableException
					|| failure.getSQLState() != null && failure.getSQLState().startsWith("08"))
				throw new OracleModelPublicationException(
						MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN,
						target,
						failure);
			throw failure;
		}
	}

	private void comment(Connection c, String relation, String marker) throws SQLException {
		ddl(
				c,
				"COMMENT ON TABLE " + relation + " IS '" + marker.replace("'", "''") + "'",
				relation);
	}

	private static void requireAutoCommit(Connection c) throws SQLException {
		if (!c.getAutoCommit() || c.isReadOnly())
			throw new IllegalArgumentException(
					"Oracle Transform requires a writable auto-commit connection; DDL is not transactional");
	}

	private String identity(String name) {
		return schema + "\0" + name;
	}

	private static String encode(String s) {
		return Base64.getUrlEncoder()
				.withoutPadding()
				.encodeToString(s.getBytes(StandardCharsets.UTF_8));
	}

	private static String decode(String s) {
		return new String(Base64.getUrlDecoder().decode(s), StandardCharsets.UTF_8);
	}

	private static String stageName() {
		return "SQLAPP_TMP_" + UUID.randomUUID().toString().replace("-", "").substring(0, 18);
	}

	private String names(List<String> names) {
		return names.stream().map(this::identifier).collect(Collectors.joining(","));
	}

	private static void checkName(String name) {
		if (name == null || name.isEmpty() || name.getBytes(StandardCharsets.UTF_8).length > 128)
			throw new IllegalArgumentException(
					"Oracle model identifiers must contain 1 to 128 UTF-8 bytes");
	}

	private static String contract(Table table) {
		String value =
				table.getColumns().stream()
								.sorted(Comparator.comparing(Column::getName))
								.map(
										c ->
												c.getName()
														+ ":"
														+ c.getDataType()
														+ ":"
														+ c.getLength()
														+ ":"
														+ c.getScale()
														+ ":"
														+ c.isNotNull()
														+ ":"
														+ c.getCharacterSemantics())
								.collect(Collectors.joining("|"))
						+ ":"
						+ (table.getConstraints().getPrimaryKeyConstraint() == null
								? List.of()
								: table
										.getConstraints()
										.getPrimaryKeyConstraint()
										.getColumns()
										.stream()
										.map(c -> c.getName())
										.toList());
		try {
			return java.util.HexFormat.of()
					.formatHex(
							java.security.MessageDigest.getInstance("SHA-256")
									.digest(value.getBytes(StandardCharsets.UTF_8)));
		} catch (java.security.NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}
}
