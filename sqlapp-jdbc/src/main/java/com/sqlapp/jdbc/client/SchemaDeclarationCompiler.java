/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.schemas.AbstractDbObject;
import com.sqlapp.data.schemas.AbstractDbObjectCollection;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ColumnRenameDeclaration;
import com.sqlapp.data.schemas.ColumnRenameDeclarationException;
import com.sqlapp.data.schemas.ColumnRenameDeclarations;
import com.sqlapp.data.schemas.Constraint;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaCollection;
import com.sqlapp.data.schemas.SchemaProperties;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.UniqueConstraint;
import com.sqlapp.data.schemas.properties.ISchemaProperty;
import com.sqlapp.jdbc.client.EntityBinding.Candidate;
import com.sqlapp.jdbc.client.EntityBinding.TableName;
import com.sqlapp.jdbc.client.ManagedScope.ManagedTable;
import com.sqlapp.jdbc.client.SchemaDeclaration.NameCase;
import com.sqlapp.jdbc.client.SchemaDeclarationResult.Code;
import com.sqlapp.jdbc.client.SchemaDeclarationResult.DeclaredTable;
import com.sqlapp.jdbc.client.SchemaDeclarationResult.Note;

/**
 * Overlays one {@link SchemaDeclaration} on a copy of the baseline. Problems
 * are collected, so that one run reports as many of them as possible.
 */
final class SchemaDeclarationCompiler {

	/** Identity, position and audit values that a supplement never states. */
	private static final Set<ISchemaProperty> IGNORED = Set.of(SchemaProperties.NAME, SchemaProperties.ID,
			SchemaProperties.CATALOG_NAME, SchemaProperties.SCHEMA_NAME, SchemaProperties.TABLE_NAME,
			SchemaProperties.CREATED_AT, SchemaProperties.LAST_ALTERED_AT, SchemaProperties.IDENTITY_LAST_VALUE);

	private static final Set<DataType> NEEDS_LENGTH = Set.of(DataType.CHAR, DataType.VARCHAR, DataType.NCHAR,
			DataType.NVARCHAR, DataType.BINARY, DataType.VARBINARY, DataType.DECIMAL, DataType.NUMERIC);

	private static final Set<DataType> NEEDS_SCALE = Set.of(DataType.DECIMAL, DataType.NUMERIC);

	/**
	 * Time types whose default precision differs between databases. The Schema
	 * model keeps their fractional seconds digits in the length.
	 */
	private static final Set<DataType> FRACTIONAL_SECONDS = Set.of(DataType.TIME, DataType.TIMESTAMP,
			DataType.TIME_WITH_TIMEZONE, DataType.TIMESTAMP_WITH_TIMEZONE);

	/** Java types with only one reasonable column type. */
	private static final Map<Class<?>, DataType> TYPES = Map.ofEntries(Map.entry(Byte.class, DataType.TINYINT),
			Map.entry(Short.class, DataType.SMALLINT), Map.entry(Integer.class, DataType.INT),
			Map.entry(Long.class, DataType.BIGINT), Map.entry(Float.class, DataType.REAL),
			Map.entry(Double.class, DataType.DOUBLE), Map.entry(Boolean.class, DataType.BOOLEAN),
			Map.entry(String.class, DataType.VARCHAR), Map.entry(java.math.BigDecimal.class, DataType.DECIMAL),
			Map.entry(java.time.LocalDate.class, DataType.DATE), Map.entry(java.sql.Date.class, DataType.DATE),
			Map.entry(java.time.LocalTime.class, DataType.TIME), Map.entry(java.sql.Time.class, DataType.TIME),
			Map.entry(java.time.LocalDateTime.class, DataType.TIMESTAMP),
			Map.entry(java.sql.Timestamp.class, DataType.TIMESTAMP),
			Map.entry(java.time.OffsetTime.class, DataType.TIME_WITH_TIMEZONE),
			Map.entry(java.time.OffsetDateTime.class, DataType.TIMESTAMP_WITH_TIMEZONE),
			Map.entry(java.util.UUID.class, DataType.UUID));

	/** A column as stated by Java and the supplement. */
	private static final class ColumnSpec {
		String name;
		/** Java property, or null for a column of the supplement only. */
		String property;
		Class<?> javaType;
		/** Holds only the values listed in {@link #stated}. */
		final Column values = new Column();
		final Set<ISchemaProperty> stated = new LinkedHashSet<>();
		DataType inferred;
		boolean generated;
		boolean notNullByDefault;

		void state(final ISchemaProperty property, final Object value) {
			property.setValue(values, value);
			stated.add(property);
		}
	}

	/** A table as stated by Java and the supplement. */
	private static final class TableSpec {
		/** The Java mapping, or null for a table of the supplement only. */
		EntityMapping<?> mapping;
		String label;
		Table table;
		boolean created;
		final List<ColumnSpec> columns = new ArrayList<>();
		final Map<String, ColumnSpec> byProperty = new LinkedHashMap<>();
		final List<ColumnSpec> keys = new ArrayList<>();
		Table supplement;
		final Set<String> constraintNames = new LinkedHashSet<>();
		final Set<String> indexNames = new LinkedHashSet<>();

		List<String> columnNames() {
			return columns.stream().map(c -> c.name).toList();
		}
	}

	private final SchemaDeclaration declaration;
	private final DbCommonObject<?> baseline;
	private final ManagedScope previous;
	private final List<String> errors = new ArrayList<>();
	private final List<Note> notes = new ArrayList<>();
	private final List<TableSpec> specs = new ArrayList<>();
	private final Map<Class<?>, TableSpec> byType = new LinkedHashMap<>();
	private DbCommonObject<?> candidate;
	/** The database of the declaration, when the baseline names none. */
	private Dialect declaredDialect;

	SchemaDeclarationCompiler(final SchemaDeclaration declaration, final DbCommonObject<?> baseline,
			final ManagedScope previous) {
		this.declaration = declaration;
		this.baseline = baseline;
		this.previous = previous;
	}

	SchemaDeclarationResult compile() {
		candidate = copy(baseline);
		applyDatabase();
		failOnErrors();
		for (final EntityMapping<?> mapping : declaration.mappings) {
			collect(() -> declareTable(mapping));
		}
		for (final Schema schema : supplementSchemas()) {
			for (final Table table : schema.getTables()) {
				collect(() -> supplementTable(schema, table));
			}
		}
		failOnErrors();
		for (final TableSpec spec : specs) {
			overlayTableOptions(spec);
			for (final ColumnSpec declared : spec.columns) {
				collect(() -> overlayColumn(spec, declared));
			}
		}
		failOnErrors();
		for (final TableSpec spec : specs) {
			collect(() -> overlayKeys(spec));
		}
		for (final Schema schema : supplementSchemas()) {
			collect(() -> supplementObjects(schema));
		}
		failOnErrors();
		for (final TableSpec spec : specs) {
			overlayForeignKeys(spec);
		}
		failOnErrors();
		applyDrops();
		failOnErrors();
		final ManagedScope scope = scope();
		checkRenames();
		checkBindings();
		failOnErrors();
		return new SchemaDeclarationResult(candidate, scope, declaredTables(), notes);
	}

	private List<DeclaredTable> declaredTables() {
		return byType.entrySet().stream().map(entry -> {
			final Map<String, String> columns = new LinkedHashMap<>();
			entry.getValue().byProperty.forEach((property, column) -> columns.put(property, column.name));
			final Table table = entry.getValue().table;
			return new DeclaredTable(entry.getKey(), table.getCatalogName(), table.getSchemaName(), table.getName(),
					columns);
		}).toList();
	}

	private void failOnErrors() {
		if (!errors.isEmpty()) {
			throw new SchemaDeclarationException(errors);
		}
	}

	private void collect(final Runnable step) {
		try {
			step.run();
		} catch (final MappingException e) {
			errors.add(e.getMessage());
		}
	}

	private static MappingException invalid(final String message) {
		return new MappingException(message);
	}

	private void note(final Code code, final String object, final String message) {
		notes.add(new Note(code, object, message));
	}

	// ---- schemas and tables
	// ------------------------------------------------------

	private static DbCommonObject<?> copy(final DbCommonObject<?> baseline) {
		// Separate returns on purpose: one switch expression makes javac compute the
		// common supertype of these types, which does not finish.
		if (baseline == null) {
			return new Catalog();
		}
		if (baseline instanceof final Catalog catalog) {
			return catalog.clone();
		}
		if (baseline instanceof final Schema schema) {
			return schema.clone();
		}
		if (baseline instanceof final SchemaCollection schemas) {
			return (SchemaCollection) schemas.clone();
		}
		throw new SchemaDeclarationException(List.of("The baseline must be a Catalog, a Schema or a"
				+ " SchemaCollection, not " + baseline.getClass().getSimpleName()));
	}

	private List<Schema> schemas() {
		return switch (candidate) {
		case final Catalog catalog -> new ArrayList<>(catalog.getSchemas());
		case final Schema schema -> List.of(schema);
		default -> new ArrayList<>((SchemaCollection) candidate);
		};
	}

	private List<Table> tables() {
		return schemas().stream().flatMap(s -> s.getTables().stream()).toList();
	}

	private List<Schema> supplementSchemas() {
		return declaration.supplements.stream()
				.flatMap(s -> s instanceof final Catalog catalog ? catalog.getSchemas().stream()
						: java.util.stream.Stream.of((Schema) s))
				.toList();
	}

	/** The database named by the candidate, or null. */
	private Dialect dialect() {
		if (candidate instanceof final Catalog catalog && catalog.getProductName() != null) {
			return catalog.getDialect();
		}
		return schemas().stream().filter(s -> s.getProductName() != null).map(Schema::getDialect)
				.filter(Objects::nonNull).findFirst().orElse(declaredDialect);
	}

	private void applyDatabase() {
		if (declaration.productName == null) {
			return;
		}
		final Dialect dialect = DialectResolver.getInstance().getDialect(declaration.productName,
				declaration.productMajorVersion, declaration.productMinorVersion);
		if (dialect == null || dialect.getClass() == Dialect.class) {
			errors.add("No dialect for database " + declaration.productName + " " + declaration.productMajorVersion
					+ "; add its dialect module to the class path");
			return;
		}
		final Dialect current = dialect();
		if (current != null) {
			if (!current.getClass().equals(dialect.getClass())) {
				errors.add("The baseline is a " + current + " schema but the declaration names " + dialect
						+ "; remove the database setting or use the matching baseline");
			}
			return;
		}
		declaredDialect = dialect;
		if (candidate instanceof final Catalog catalog) {
			catalog.setProductName(declaration.productName).setProductMajorVersion(declaration.productMajorVersion)
					.setProductMinorVersion(declaration.productMinorVersion).setDialect(dialect);
		} else {
			schemas().forEach(this::setDatabase);
		}
	}

	private void setDatabase(final Schema schema) {
		schema.setProductName(declaration.productName).setProductMajorVersion(declaration.productMajorVersion)
				.setProductMinorVersion(declaration.productMinorVersion).setDialect(declaredDialect);
	}

	private String convention(final String name) {
		final String snake = EntityBinding.snakeCase(name);
		return declaration.nameCase == NameCase.UPPER ? snake.toUpperCase(Locale.ROOT) : snake;
	}

	private void declareTable(final EntityMapping<?> mapping) {
		final TableName stated = TableName.of(mapping);
		final String simpleName = mapping.type().getSimpleName();
		final TableSpec spec = resolveTable(
				stated.name() != null ? List.of(stated.name())
						: List.of(EntityBinding.snakeCase(simpleName), simpleName),
				stated.name() != null ? stated.name() : convention(simpleName), stated.schema(), stated.catalog(),
				mapping.type().getName());
		spec.mapping = mapping;
		byType.put(mapping.type(), spec);
		declareColumns(spec);
	}

	private TableSpec resolveTable(final List<String> names, final String newName, final String schemaName,
			final String catalogName, final String label) {
		final String schema = schemaName != null ? schemaName : declaration.defaultSchema;
		final TableSpec spec = new TableSpec();
		spec.label = label;
		for (final String name : names) {
			spec.table = EntityBinding.findTable(tables(), name, schema, catalogName, label);
			if (spec.table != null) {
				break;
			}
		}
		if (spec.table == null) {
			spec.table = new Table(newName);
			targetSchema(schema, catalogName, label).getTables().add(spec.table);
			spec.created = true;
		}
		final TableSpec other = spec(spec.table);
		if (other != null) {
			throw invalid(label + " and " + other.label + " declare the same table " + name(spec.table));
		}
		specs.add(spec);
		if (!spec.created) {
			applyRenames(spec.table);
		}
		return spec;
	}

	private Schema targetSchema(final String name, final String catalogName, final String label) {
		final List<Schema> schemas = schemas();
		if (catalogName != null && candidate instanceof final Catalog catalog) {
			if (catalog.getName() != null && !catalogName.equalsIgnoreCase(catalog.getName())) {
				throw invalid(
						label + " names catalog " + catalogName + " but the schema is of catalog " + catalog.getName());
			}
			if (catalog.getName() == null) {
				catalog.setName(catalogName);
			}
		}
		if (name == null) {
			if (schemas.size() == 1) {
				return schemas.get(0);
			}
			if (schemas.size() > 1) {
				throw invalid(label + " is new and there are several schemas "
						+ schemas.stream().map(Schema::getName).toList()
						+ "; name one with @DbTable(schema = ...) or the default schema");
			}
		} else {
			for (final Predicate<String> match : List.<Predicate<String>>of(name::equals, name::equalsIgnoreCase)) {
				final List<Schema> found = schemas.stream().filter(s -> match.test(s.getName())).toList();
				if (found.size() == 1) {
					return found.get(0);
				}
				if (found.size() > 1) {
					throw invalid(label + " names schema " + name + ", which is ambiguous: "
							+ found.stream().map(Schema::getName).toList());
				}
			}
		}
		final Schema created = name == null ? new Schema() : new Schema(name);
		if (candidate instanceof final Catalog catalog) {
			if (catalogName != null && catalog.getName() == null) {
				catalog.setName(catalogName);
			}
			catalog.getSchemas().add(created);
		} else if (candidate instanceof final SchemaCollection collection) {
			if (declaredDialect != null) {
				setDatabase(created);
			}
			collection.add(created);
		} else {
			throw invalid(label + " names schema " + name + " but the baseline is the single schema "
					+ ((Schema) candidate).getName());
		}
		return created;
	}

	private static String name(final Table table) {
		return (table.getCatalogName() == null ? "" : table.getCatalogName() + ".")
				+ (table.getSchemaName() == null ? "" : table.getSchemaName() + ".") + table.getName();
	}

	/** Renames in place, so that the column keeps its attributes and position. */
	private void applyRenames(final Table table) {
		for (final ColumnRenameDeclaration rename : declaration.renames.forTable(table)) {
			final Column from = table.getColumns().get(rename.from());
			if (from != null && table.getColumns().get(rename.to()) == null) {
				from.setName(rename.to());
			}
		}
	}

	// ---- Java columns
	// --------------------------------------------------------------

	private void declareColumns(final TableSpec spec) {
		final EntityMapping<?> mapping = spec.mapping;
		final Map<ColumnSpec, Integer> keyOrder = new LinkedHashMap<>();
		for (final Candidate property : EntityBinding.candidates(mapping.type())) {
			if (property.isExcluded(mapping) || property.isChildren(mapping)) {
				continue;
			}
			collect(() -> {
				final ColumnSpec column = declareColumn(spec, property);
				if (contains(spec.columnNames(), column.name)) {
					throw invalid("Column " + column.name + " is declared by more than one property of " + spec.label);
				}
				spec.columns.add(column);
				spec.byProperty.put(property.name(), column);
				if (property.isId(mapping)) {
					if (column.stated.contains(SchemaProperties.NOT_NULL) && !column.values.isNotNull()) {
						throw invalid(spec.label + "." + property.name() + " is a primary-key property and cannot be"
								+ " nullable");
					}
					column.notNullByDefault = true;
					final DbId id = property.element().getAnnotation(DbId.class);
					// Like the other settings, the order of id(...) overrides the annotations.
					final int position = List.copyOf(mapping.ids()).indexOf(property.name());
					keyOrder.put(column,
							position >= 0 ? position : mapping.ids().size() + (id == null ? 0 : id.order()));
				}
			});
		}
		keyOrder.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(e -> spec.keys.add(e.getKey()));
	}

	private ColumnSpec declareColumn(final TableSpec spec, final Candidate property) {
		final String label = spec.label + "." + property.name();
		final String stated = property.statedColumn(spec.mapping);
		Column existing = null;
		for (final String name : stated != null ? List.of(stated)
				: List.of(property.name(), EntityBinding.snakeCase(property.name()))) {
			existing = EntityBinding.findColumn(spec.table, name, label);
			if (existing != null) {
				break;
			}
		}
		final ColumnSpec column = new ColumnSpec();
		column.name = existing != null ? existing.getName() : stated != null ? stated : convention(property.name());
		column.property = property.name();
		column.javaType = EntityBinding.boxed(property.type());
		column.inferred = TYPES.get(column.javaType);
		column.generated = property.isGenerated(spec.mapping);
		column.notNullByDefault = property.type().isPrimitive();
		final DbColumn ddl = property.element().getAnnotation(DbColumn.class);
		if (ddl != null) {
			stateDetails(column, ddl, label);
			if (property.type().isPrimitive() && ddl.nullable() == DbNullability.NULLABLE) {
				throw invalid(label + " is primitive and cannot read a NULL; use " + column.javaType.getSimpleName()
						+ " for a nullable column");
			}
		}
		final DbGenerated generated = property.element().getAnnotation(DbGenerated.class);
		if (generated != null && generated.identity()) {
			column.state(SchemaProperties.IDENTITY, true);
		}
		return column;
	}

	private void stateDetails(final ColumnSpec column, final DbColumn ddl, final String label) {
		if (!ddl.typeName().isEmpty()) {
			stateTypeName(column, ddl, label);
		} else if (ddl.type() != DataType.OTHER) {
			column.state(SchemaProperties.DATA_TYPE, ddl.type());
		}
		if (ddl.length() >= 0) {
			column.state(SchemaProperties.LENGTH, ddl.length());
		}
		if (ddl.scale() >= 0) {
			column.state(SchemaProperties.SCALE, ddl.scale());
		}
		if (ddl.nullable() != DbNullability.UNSPECIFIED) {
			column.state(SchemaProperties.NOT_NULL, ddl.nullable() == DbNullability.NOT_NULL);
		}
		if (ddl.noDefault() && !ddl.defaultValue().isEmpty()) {
			throw invalid(label + " states both noDefault and a defaultValue");
		}
		if (ddl.noDefault()) {
			column.state(SchemaProperties.DEFAULT_VALUE, null);
		} else if (!ddl.defaultValue().isEmpty()) {
			column.state(SchemaProperties.DEFAULT_VALUE, ddl.defaultValue());
		}
		if (!ddl.remarks().isEmpty()) {
			column.state(SchemaProperties.REMARKS, ddl.remarks());
		}
	}

	private void stateTypeName(final ColumnSpec column, final DbColumn ddl, final String label) {
		if (ddl.type() != DataType.OTHER) {
			throw invalid(label + " states both type and typeName; use one");
		}
		final Dialect dialect = dialect();
		if (dialect == null) {
			throw invalid(label + " uses typeName " + ddl.typeName()
					+ ", which needs a database: use a baseline that names it, or name the database");
		}
		final Column resolved = new Column();
		if (!dialect.setDbType(ddl.typeName(), ddl.length() < 0 ? null : ddl.length(),
				ddl.scale() < 0 ? null : ddl.scale(), resolved)) {
			throw invalid(label + ": " + dialect + " does not know the type " + ddl.typeName()
					+ "; describe the column in the supplemental Schema");
		}
		if (ddl.typeName().indexOf('(') >= 0) {
			// The numbers inside the type name, for example varchar(50) or timestamp(3).
			final boolean seconds = hasFractionalSeconds(resolved.getDataType());
			if (resolved.getLength() != null && ddl.length() < 0 && !(seconds && ddl.scale() >= 0)) {
				column.state(SchemaProperties.LENGTH, resolved.getLength());
			}
			if (resolved.getScale() != null && ddl.scale() < 0 && !seconds) {
				column.state(SchemaProperties.SCALE, resolved.getScale());
			}
		}
		column.state(SchemaProperties.DATA_TYPE, resolved.getDataType());
		if (resolved.getDataTypeName() != null) {
			column.state(SchemaProperties.DATA_TYPE_NAME, resolved.getDataTypeName());
		}
	}

	// ---- supplement
	// ------------------------------------------------------------------

	private void supplementTable(final Schema schema, final Table supplement) {
		final String label = "Supplement table " + name(supplement);
		final String schemaName = schema.getName();
		final Table known = EntityBinding.findTable(specs.stream().map(s -> s.table).toList(), supplement.getName(),
				schemaName, null, label);
		final TableSpec spec = known != null ? spec(known)
				: resolveTable(List.of(supplement.getName()), supplement.getName(), schemaName, null, label);
		if (spec.supplement != null) {
			throw invalid("More than one supplement describes table " + name(spec.table));
		}
		spec.supplement = supplement;
		for (final Column column : supplement.getColumns()) {
			supplementColumn(spec, column);
		}
	}

	private void supplementColumn(final TableSpec spec, final Column supplement) {
		final String label = name(spec.table) + "." + supplement.getName();
		ColumnSpec column = spec.columns.stream().filter(c -> c.name.equals(supplement.getName())).findFirst()
				.orElseGet(() -> spec.columns.stream().filter(c -> c.name.equalsIgnoreCase(supplement.getName()))
						.findFirst().orElse(null));
		if (column == null) {
			column = new ColumnSpec();
			final Column existing = EntityBinding.findColumn(spec.table, supplement.getName(), label);
			column.name = existing != null ? existing.getName() : supplement.getName();
			spec.columns.add(column);
		}
		final Column unset = new Column();
		for (final ISchemaProperty property : SchemaUtils.getAllSchemaProperties(Column.class)) {
			if (IGNORED.contains(property) || !property.isSetterInstanceof(unset)) {
				continue;
			}
			final Object value = property.getValue(supplement);
			if (Objects.equals(value, property.getValue(unset))) {
				continue;
			}
			if (!column.stated.contains(property)) {
				column.state(property, property.getCloneValue(supplement));
			} else if (!Objects.equals(value, property.getValue(column.values))) {
				errors.add("Conflict on " + label + ": Java states " + property.getLabel() + " "
						+ property.getValue(column.values) + " but the supplement states " + value);
			}
		}
	}

	private void overlayTableOptions(final TableSpec spec) {
		final DbTable annotation = spec.mapping == null ? null : spec.mapping.type().getAnnotation(DbTable.class);
		final String remarks = annotation == null || annotation.remarks().isEmpty() ? null : annotation.remarks();
		if (remarks != null) {
			spec.table.setRemarks(remarks);
		}
		if (spec.supplement == null) {
			return;
		}
		if (remarks != null && spec.supplement.getRemarks() != null && !remarks.equals(spec.supplement.getRemarks())) {
			errors.add("Conflict on " + name(spec.table) + ": Java and the supplement state different remarks");
		}
		final Table unset = new Table();
		for (final ISchemaProperty property : SchemaUtils.getAllSchemaProperties(Table.class)) {
			if (IGNORED.contains(property) || !property.isSetterInstanceof(unset)) {
				continue;
			}
			final Object value = property.getValue(spec.supplement);
			if (value != spec.supplement.getColumns() && value != spec.supplement.getConstraints()
					&& value != spec.supplement.getIndexes() && value != spec.supplement.getRows()
					&& !Objects.equals(value, property.getValue(unset))) {
				property.setValue(spec.table, property.getCloneValue(spec.supplement));
			}
		}
	}

	/** Adds or replaces whole objects other than tables, such as views. */
	@SuppressWarnings({ "rawtypes", "unchecked" })
	private void supplementObjects(final Schema supplement) {
		for (final ISchemaProperty property : SchemaUtils.getSchemaObjectProperties(Schema.class)) {
			if (!(property.getValue(supplement) instanceof final AbstractDbObjectCollection source) || source.isEmpty()
					|| source == (Object) supplement.getTables()) {
				continue;
			}
			final Schema target = targetSchema(
					supplement.getName() != null ? supplement.getName() : declaration.defaultSchema, null,
					"The supplemental Schema");
			final AbstractDbObjectCollection collection = (AbstractDbObjectCollection) property.getValue(target);
			for (final Object object : source) {
				final AbstractDbObject<?> copy = ((AbstractDbObject<?>) object).clone();
				final Object existing = collection.find((Object) copy);
				if (existing != null) {
					if (existing.equals(copy)) {
						continue;
					}
					collection.remove(existing);
					note(Code.REPLACED_BY_SUPPLEMENT, property.getLabel(), "Replaced by " + copy);
				}
				collection.add(copy);
			}
		}
	}

	// ---- overlay
	// ----------------------------------------------------------------------

	private void overlayColumn(final TableSpec spec, final ColumnSpec declared) {
		final String label = name(spec.table) + "." + declared.name
				+ (declared.property == null ? "" : " (" + spec.label + "." + declared.property + ")");
		Column column = spec.table.getColumns().get(declared.name);
		final boolean created = column == null;
		if (created) {
			column = new Column(declared.name);
			column.setNotNull(declared.notNullByDefault);
			spec.table.getColumns().add(column);
		}
		final DataType before = column.getDataType();
		final boolean typeStated = declared.stated.contains(SchemaProperties.DATA_TYPE);
		final DataType type = typeStated ? declared.values.getDataType() : created ? declared.inferred : before;
		final boolean typeChanged = created || type != before;
		if (typeChanged) {
			column.setLength((Number) null);
			column.setOctetLength((Number) null);
			column.setScale((Number) null);
			SchemaProperties.DATA_TYPE_NAME.setValue(column, null);
			column.setDataType(type);
		}
		if (declared.stated.contains(SchemaProperties.LENGTH)
				&& !Objects.equals(column.getLength(), declared.values.getLength())) {
			// The byte length of the old size does not describe the new one.
			column.setOctetLength((Number) null);
		}
		for (final ISchemaProperty property : declared.stated) {
			property.setValue(column, property.getCloneValue(declared.values));
		}
		if (created && column.isIdentity() && column.getIdentityGenerationType() == null && dialect() != null
				&& "db2".equalsIgnoreCase(dialect().getSimpleName())) {
			column.setIdentityGenerationType(com.sqlapp.data.schemas.IdentityGenerationType.ByDefault);
		}
		if (hasFractionalSeconds(column.getDataType()) && declared.stated.contains(SchemaProperties.SCALE)) {
			final Number digits = declared.values.getScale();
			if (digits != null) {
				if (declared.stated.contains(SchemaProperties.LENGTH) && declared.values.getLength() != null
						&& declared.values.getLength().longValue() != digits.longValue()) {
					throw invalid(label + " states different fractional seconds digits as length "
							+ declared.values.getLength() + " and scale " + digits + "; state only the scale");
				}
				column.setLength(digits.longValue());
			}
			column.setScale((Number) null);
		}
		if (typeChanged) {
			requireCompleteType(label, declared, column);
		} else {
			noteUnstated(label, declared, column, typeStated);
		}
		if (created && declared.generated && !column.isIdentity() && column.getDefaultValue() == null
				&& column.getSequenceName() == null && column.getFormula() == null && !hasTrigger(spec)) {
			throw invalid(label + " is marked as generated but nothing generates it: state"
					+ " @DbGenerated(identity = true), a defaultValue, or a sequence, formula or trigger in the"
					+ " supplemental Schema");
		}
	}

	private static boolean hasFractionalSeconds(final DataType type) {
		return type != null && FRACTIONAL_SECONDS.contains(type);
	}

	private boolean hasTrigger(final TableSpec spec) {
		return supplementSchemas().stream().flatMap(s -> s.getTriggers().stream())
				.anyMatch(t -> spec.table.getName().equalsIgnoreCase(t.getTableName()));
	}

	private static void requireCompleteType(final String label, final ColumnSpec declared, final Column column) {
		final DataType type = column.getDataType();
		if (type == null && column.getDomainName() == null) {
			throw invalid(label + " has no column type"
					+ (declared.javaType == null ? ""
							: ": " + declared.javaType.getSimpleName() + " does not determine one")
					+ "; state @DbColumn(type = ...) or the type in the supplemental Schema");
		}
		final List<String> missing = new ArrayList<>();
		if (type != null && NEEDS_LENGTH.contains(type) && column.getLength() == null) {
			missing.add("length");
		}
		if (type != null && NEEDS_SCALE.contains(type) && column.getScale() == null) {
			missing.add("scale");
		}
		if (hasFractionalSeconds(type) && column.getLength() == null) {
			missing.add("scale (fractional seconds digits)");
		}
		if (!missing.isEmpty()) {
			throw invalid(label + " needs " + String.join(" and ", missing) + " for type " + type
					+ "; state it in @DbColumn or in the supplemental Schema");
		}
	}

	/** Reports where Java suggests something else than the preserved column. */
	private void noteUnstated(final String label, final ColumnSpec declared, final Column column,
			final boolean typeStated) {
		if (declared.property == null) {
			return;
		}
		if (!typeStated && declared.inferred != null && declared.inferred != column.getDataType()) {
			note(Code.KEPT_FROM_BASELINE, label, "The column stays " + column.getDataType()
					+ "; the Java type suggests " + declared.inferred + ". State @DbColumn(type = ...) to change it");
		}
		if (!declared.stated.contains(SchemaProperties.NOT_NULL) && declared.notNullByDefault != column.isNotNull()) {
			note(Code.KEPT_FROM_BASELINE, label, "The column stays " + (column.isNotNull() ? "NOT NULL" : "nullable")
					+ ". State @DbColumn(nullable = ...) to change it");
		}
		if (!declared.stated.contains(SchemaProperties.DEFAULT_VALUE) && column.getDefaultValue() != null) {
			note(Code.KEPT_FROM_BASELINE, label, "The column keeps the default " + column.getDefaultValue()
					+ ". State @DbColumn(noDefault = true) to remove it");
		}
	}

	private static List<Column> columns(final TableSpec spec, final String[] properties, final String what) {
		if (properties.length == 0) {
			throw invalid(what + " of " + spec.label + " names no properties");
		}
		if (new LinkedHashSet<>(Arrays.asList(properties)).size() != properties.length) {
			throw invalid(what + " of " + spec.label + " names a property twice: " + Arrays.toString(properties));
		}
		return Arrays.stream(properties).map(property -> {
			final ColumnSpec column = spec.byProperty.get(property);
			if (column == null) {
				throw invalid(what + " of " + spec.label + " names unknown or unmapped property " + property);
			}
			return spec.table.getColumns().get(column.name);
		}).toList();
	}

	private static List<String> names(final Iterable<ReferenceColumn> columns) {
		final List<String> names = new ArrayList<>();
		columns.forEach(c -> names.add(c.getName()));
		return names;
	}

	private static List<String> columnNames(final List<Column> columns) {
		return columns.stream().map(Column::getName).toList();
	}

	private static Constraint constraint(final Table table, final String name) {
		return name == null ? null
				: table.getConstraints().stream().filter(c -> name.equalsIgnoreCase(c.getName())).findFirst()
						.orElse(null);
	}

	private static Index index(final Table table, final String name) {
		return table.getIndexes().stream().filter(i -> name.equalsIgnoreCase(i.getName())).findFirst().orElse(null);
	}

	private void overlayKeys(final TableSpec spec) {
		if (!spec.keys.isEmpty()) {
			overlayPrimaryKey(spec);
		}
		if (spec.mapping != null) {
			for (final DbUnique unique : spec.mapping.type().getAnnotationsByType(DbUnique.class)) {
				collect(() -> overlayUnique(spec, unique));
			}
			for (final DbIndex index : spec.mapping.type().getAnnotationsByType(DbIndex.class)) {
				collect(() -> overlayIndex(spec, index));
			}
		}
		if (spec.supplement != null) {
			for (final Constraint constraint : spec.supplement.getConstraints()) {
				if (!(constraint instanceof ForeignKeyConstraint)) {
					collect(() -> supplementConstraint(spec, constraint));
				}
			}
			for (final Index index : spec.supplement.getIndexes()) {
				collect(() -> supplementIndex(spec, index));
			}
		}
		if (spec.table.getPrimaryKeyConstraint() == null) {
			note(Code.NO_PRIMARY_KEY, name(spec.table),
					"The table has no primary key, so update, delete and merge" + " by object are not available");
		}
	}

	private static void overlayPrimaryKey(final TableSpec spec) {
		final Table table = spec.table;
		final List<String> wanted = spec.keys.stream().map(c -> c.name).toList();
		final DbTable annotation = spec.mapping.type().getAnnotation(DbTable.class);
		final String stated = annotation == null || annotation.primaryKeyName().isEmpty() ? null
				: annotation.primaryKeyName();
		final UniqueConstraint existing = table.getPrimaryKeyConstraint();
		if (existing != null && names(existing.getColumns()).equals(wanted)) {
			if (stated != null && !stated.equalsIgnoreCase(existing.getName())) {
				throw invalid("The primary key of " + name(table) + " is named " + existing.getName() + ", not "
						+ stated + "; use the existing name or rename it with a separate migration");
			}
			if (existing.getName() != null) {
				spec.constraintNames.add(existing.getName());
			}
			return;
		}
		final String name = stated != null ? stated
				: existing != null && existing.getName() != null ? existing.getName() : "PK_" + table.getName();
		if (existing != null) {
			table.getConstraints().remove(existing);
		}
		table.getConstraints().addPrimaryKeyConstraint(name, wanted.toArray(String[]::new));
		spec.constraintNames.add(name);
	}

	private static void overlayUnique(final TableSpec spec, final DbUnique unique) {
		final Table table = spec.table;
		final List<Column> columns = columns(spec, unique.properties(), "@DbUnique " + unique.name());
		requireNew(spec.constraintNames, unique.name(), table);
		final Constraint existing = constraint(table, unique.name());
		if (existing != null && !(existing instanceof final UniqueConstraint key && !key.isPrimaryKey())) {
			throw invalid("Constraint " + unique.name() + " of " + name(table) + " exists and is not a unique"
					+ " constraint");
		}
		if (existing instanceof final UniqueConstraint key && names(key.getColumns()).equals(columnNames(columns))) {
			spec.constraintNames.add(key.getName());
			return;
		}
		table.getConstraints().getUniqueConstraints().stream()
				.filter(c -> c != existing && !c.isPrimaryKey() && names(c.getColumns()).equals(columnNames(columns)))
				.findFirst().ifPresent(c -> {
					throw duplicate("unique constraint", c.getName(), unique.name(), table);
				});
		if (existing != null) {
			table.getConstraints().remove(existing);
		}
		table.getConstraints().addUniqueConstraint(unique.name(), columns.toArray(Column[]::new));
		spec.constraintNames.add(unique.name());
	}

	private static void overlayIndex(final TableSpec spec, final DbIndex declared) {
		final Table table = spec.table;
		final List<Column> columns = columns(spec, declared.properties(), "@DbIndex " + declared.name());
		requireNew(spec.indexNames, declared.name(), table);
		final Index existing = index(table, declared.name());
		if (existing != null && existing.isUnique() == declared.unique()
				&& names(existing.getColumns()).equals(columnNames(columns))) {
			spec.indexNames.add(existing.getName());
			return;
		}
		table.getIndexes().stream().filter(i -> i != existing && i.isUnique() == declared.unique()
				&& i.getWhere() == null && names(i.getColumns()).equals(columnNames(columns))).findFirst()
				.ifPresent(i -> {
					throw duplicate("index", i.getName(), declared.name(), table);
				});
		if (existing != null) {
			table.getIndexes().remove(existing);
		}
		table.getIndexes().add(declared.name(), declared.unique(), columns.toArray(Column[]::new));
		spec.indexNames.add(declared.name());
	}

	private static MappingException duplicate(final String kind, final String existing, final String declared,
			final Table table) {
		return invalid("Table " + name(table) + " already has the " + kind + " " + existing + " on the columns of "
				+ declared + "; declare the existing name instead");
	}

	private static void requireNew(final Set<String> names, final String name, final Table table) {
		if (name.isBlank()) {
			throw invalid("A constraint or index annotation for table " + name(table) + " has an empty name");
		}
		if (contains(names, name)) {
			throw invalid("The name " + name + " is declared more than once for table " + name(table));
		}
	}

	private static void supplementConstraint(final TableSpec spec, final Constraint supplement) {
		final Table table = spec.table;
		final boolean primary = supplement instanceof final UniqueConstraint key && key.isPrimaryKey();
		if (supplement.getName() == null && !primary) {
			throw invalid("A supplemental constraint of " + name(table) + " has no name");
		}
		final Constraint existing = primary ? table.getPrimaryKeyConstraint() : constraint(table, supplement.getName());
		final Constraint copy = supplement.clone();
		if (existing != null) {
			final boolean same = existing instanceof final UniqueConstraint a
					&& copy instanceof final UniqueConstraint b
							? a.isPrimaryKey() == b.isPrimaryKey()
									&& names(a.getColumns()).equals(names(b.getColumns()))
							: existing.equals(copy);
			if (same) {
				if (existing.getName() != null) {
					spec.constraintNames.add(existing.getName());
				}
				return;
			}
			if (primary ? !spec.keys.isEmpty() : contains(spec.constraintNames, supplement.getName())) {
				throw invalid("Conflict on constraint " + existing.getName() + " of " + name(table)
						+ ": Java and the supplement declare it differently");
			}
			table.getConstraints().remove(existing);
		}
		if (copy instanceof final UniqueConstraint key) {
			names(key.getColumns()).forEach(n -> require(table, n, "Supplemental constraint " + copy.getName()));
		}
		table.getConstraints().add(copy);
		if (copy.getName() != null) {
			spec.constraintNames.add(copy.getName());
		}
	}

	private static void supplementIndex(final TableSpec spec, final Index supplement) {
		final Table table = spec.table;
		if (supplement.getName() == null) {
			throw invalid("A supplemental index of " + name(table) + " has no name");
		}
		final Index existing = index(table, supplement.getName());
		final Index copy = supplement.clone();
		if (existing != null) {
			if (existing.equals(copy)) {
				spec.indexNames.add(existing.getName());
				return;
			}
			if (contains(spec.indexNames, supplement.getName())) {
				throw invalid("Conflict on index " + existing.getName() + " of " + name(table)
						+ ": Java and the supplement declare it differently");
			}
			table.getIndexes().remove(existing);
		}
		table.getIndexes().add(copy);
		spec.indexNames.add(copy.getName());
	}

	private void overlayForeignKeys(final TableSpec spec) {
		if (spec.mapping != null) {
			for (final DbForeignKey key : spec.mapping.type().getAnnotationsByType(DbForeignKey.class)) {
				collect(() -> overlayForeignKey(spec, key));
			}
		}
		if (spec.supplement != null) {
			for (final ForeignKeyConstraint key : spec.supplement.getConstraints().getForeignKeyConstraints()) {
				collect(() -> supplementForeignKey(spec, key));
			}
		}
	}

	private void overlayForeignKey(final TableSpec spec, final DbForeignKey declared) {
		final String what = "@DbForeignKey " + declared.name();
		final TableSpec target = byType.get(declared.references());
		if (target == null) {
			throw invalid(what + " of " + spec.label + " references " + declared.references().getName()
					+ ", which is not declared");
		}
		final List<Column> columns = columns(spec, declared.properties(), what);
		final List<Column> related;
		if (declared.referencedProperties().length > 0) {
			related = columns(target, declared.referencedProperties(), what + " (referenced side)");
		} else {
			final UniqueConstraint key = target.table.getPrimaryKeyConstraint();
			if (key == null) {
				throw invalid(what + " of " + spec.label + " needs referencedProperties: " + name(target.table)
						+ " has no primary key");
			}
			related = names(key.getColumns()).stream().map(n -> target.table.getColumns().get(n)).toList();
		}
		if (columns.size() != related.size()) {
			throw invalid(what + " of " + spec.label + " has " + columns.size() + " columns but references "
					+ related.size() + " columns of " + name(target.table));
		}
		final Set<String> relatedNames = Set.copyOf(columnNames(related));
		if (target.table.getConstraints().getUniqueConstraints().stream()
				.noneMatch(u -> Set.copyOf(names(u.getColumns())).equals(relatedNames))) {
			throw invalid(what + " of " + spec.label + " references " + columnNames(related) + ", which is neither the"
					+ " primary key nor a unique constraint of " + name(target.table));
		}
		for (int i = 0; i < columns.size(); i++) {
			if (columns.get(i).getDataType() != related.get(i).getDataType()) {
				throw invalid(what + " of " + spec.label + " links " + columns.get(i).getName() + " ("
						+ columns.get(i).getDataType() + ") to " + name(target.table) + "." + related.get(i).getName()
						+ " (" + related.get(i).getDataType() + ")");
			}
		}
		final ForeignKeyConstraint key = new ForeignKeyConstraint(declared.name(), columns.toArray(Column[]::new),
				related.toArray(Column[]::new));
		key.setDeleteRule(rule(declared.onDelete()));
		key.setUpdateRule(rule(declared.onUpdate()));
		requireNew(spec.constraintNames, key.getName(), spec.table);
		putForeignKey(spec, key, false);
	}

	private void supplementForeignKey(final TableSpec spec, final ForeignKeyConstraint supplement) {
		final String what = "Supplemental foreign key " + supplement.getName() + " of " + name(spec.table);
		if (supplement.getName() == null) {
			throw invalid("A supplemental foreign key of " + name(spec.table) + " has no name");
		}
		final String schema = supplement.getRelatedTableSchemaName() != null ? supplement.getRelatedTableSchemaName()
				: spec.table.getSchemaName();
		final Table target = EntityBinding.findTable(tables(), supplement.getRelatedTableName(), schema, null, what);
		if (target == null) {
			throw invalid(what + " references unknown table " + supplement.getRelatedTableName());
		}
		final List<Column> columns = supplement.getColumns().stream().map(c -> require(spec.table, c.getName(), what))
				.toList();
		final List<Column> related = names(supplement.getRelatedColumns()).stream().map(n -> require(target, n, what))
				.toList();
		final ForeignKeyConstraint copy = (ForeignKeyConstraint) supplement.clone();
		copy.setColumns(columns);
		copy.setRelatedColumns(related.toArray(Column[]::new));
		putForeignKey(spec, copy, contains(spec.constraintNames, supplement.getName()));
	}

	private static Column require(final Table table, final String name, final String what) {
		final Column column = EntityBinding.findColumn(table, name, what);
		if (column == null) {
			throw invalid(what + " names unknown column " + name + " of " + name(table));
		}
		return column;
	}

	private static void putForeignKey(final TableSpec spec, final ForeignKeyConstraint key, final boolean declared) {
		final Table table = spec.table;
		final Constraint existing = constraint(table, key.getName());
		if (existing instanceof final ForeignKeyConstraint current && sameForeignKey(current, key)) {
			spec.constraintNames.add(current.getName());
			return;
		}
		if (existing != null) {
			if (declared || !(existing instanceof ForeignKeyConstraint)) {
				throw invalid("Conflict on constraint " + key.getName() + " of " + name(table)
						+ (declared ? ": Java and the supplement declare it differently"
								: ": the existing constraint is not a foreign key"));
			}
			table.getConstraints().remove(existing);
		} else {
			table.getConstraints().getForeignKeyConstraints().stream().filter(f -> sameForeignKey(f, key)).findFirst()
					.ifPresent(f -> {
						throw duplicate("foreign key", f.getName(), key.getName(), table);
					});
		}
		table.getConstraints().add(key);
		spec.constraintNames.add(key.getName());
	}

	private static boolean sameForeignKey(final ForeignKeyConstraint a, final ForeignKeyConstraint b) {
		return columnNames(a.getColumns()).equals(columnNames(b.getColumns()))
				&& SchemaUtils.isSameTable(a.getRelatedTable(), b.getRelatedTable())
				&& names(a.getRelatedColumns()).equals(names(b.getRelatedColumns()))
				&& rule(a.getDeleteRule()) == rule(b.getDeleteRule())
				&& rule(a.getUpdateRule()) == rule(b.getUpdateRule());
	}

	/** NO ACTION is the absence of a rule. */
	private static CascadeRule rule(final CascadeRule rule) {
		return rule == CascadeRule.None ? null : rule;
	}

	// ---- drops and scope
	// ----------------------------------------------------------------

	private TableSpec spec(final Table table) {
		return specs.stream().filter(s -> s.table == table).findFirst().orElse(null);
	}

	private static boolean contains(final Iterable<String> names, final String name) {
		for (final String value : names) {
			if (value != null && value.equalsIgnoreCase(name)) {
				return true;
			}
		}
		return false;
	}

	private boolean isDeclared(final Table table, final SchemaDrop.Kind kind, final String name) {
		final TableSpec spec = spec(table);
		return spec != null && switch (kind) {
		case TABLE -> true;
		case COLUMN -> contains(spec.columnNames(), name);
		case CONSTRAINT -> contains(spec.constraintNames, name);
		case INDEX -> contains(spec.indexNames, name);
		};
	}

	private void applyDrops() {
		final List<SchemaDrop> drops = new ArrayList<>(declaration.drops);
		if (declaration.completeScope) {
			drops.addAll(undeclared());
		}
		// A table drop covers the foreign keys between dropped tables.
		final List<Table> tables = new ArrayList<>();
		for (final SchemaDrop drop : drops) {
			if (drop.kind() == SchemaDrop.Kind.TABLE) {
				collect(() -> {
					final Table table = dropTarget(drop);
					if (table != null) {
						tables.add(table);
					}
				});
			}
		}
		// Foreign keys first, so that a key and its references can go together.
		drops.stream().filter(d -> d.kind() != SchemaDrop.Kind.TABLE).sorted(Comparator.comparing(this::dropOrder))
				.forEach(drop -> collect(() -> {
					final Table table = dropTarget(drop);
					if (table != null) {
						dropObject(table, drop, tables);
					}
				}));
		for (final Table table : tables) {
			final List<String> references = references(table, null, tables);
			if (!references.isEmpty()) {
				errors.add("Cannot drop table " + name(table) + ": foreign keys reference it: " + references
						+ "; drop those too");
			}
		}
		for (final Table table : tables) {
			final String name = name(table);
			schemas().forEach(schema -> schema.getTables().removeIf(t -> t == table));
			note(Code.DROPPED, "drop table " + name, "Removed from the candidate");
		}
	}

	private int dropOrder(final SchemaDrop drop) {
		if (drop.kind() == SchemaDrop.Kind.COLUMN) {
			return 2;
		}
		return tables().stream().filter(t -> t.getName().equalsIgnoreCase(drop.table()))
				.anyMatch(t -> constraint(t, drop.name()) instanceof ForeignKeyConstraint) ? 0 : 1;
	}

	/** Managed objects that exist but are not declared any more. */
	private List<SchemaDrop> undeclared() {
		final List<SchemaDrop> drops = new ArrayList<>();
		for (final ManagedTable managed : previous.tables()) {
			final Table table = managedTable(managed);
			if (table == null) {
				continue;
			}
			final Function<SchemaDrop.Kind, Function<String, SchemaDrop>> of = kind -> name -> new SchemaDrop(
					managed.catalog(), managed.schema(), managed.name(), kind, name);
			if (spec(table) == null) {
				drops.add(of.apply(SchemaDrop.Kind.TABLE).apply(null));
				continue;
			}
			managed.indexes().stream()
					.filter(n -> index(table, n) != null && !isDeclared(table, SchemaDrop.Kind.INDEX, n))
					.map(of.apply(SchemaDrop.Kind.INDEX)).forEach(drops::add);
			managed.constraints().stream()
					.filter(n -> constraint(table, n) != null && !isDeclared(table, SchemaDrop.Kind.CONSTRAINT, n))
					.map(of.apply(SchemaDrop.Kind.CONSTRAINT)).forEach(drops::add);
			managed.columns().stream()
					.filter(n -> table.getColumns().get(n) != null && !isDeclared(table, SchemaDrop.Kind.COLUMN, n))
					.map(of.apply(SchemaDrop.Kind.COLUMN)).forEach(drops::add);
		}
		// An object named by an explicit drop is not dropped twice.
		drops.removeIf(d -> declaration.drops.stream()
				.anyMatch(e -> e.kind() == d.kind() && e.table().equalsIgnoreCase(d.table())
						&& (e.schema() == null || e.schema().equalsIgnoreCase(d.schema()))
						&& (d.name() == null || d.name().equalsIgnoreCase(e.name()))));
		return drops;
	}

	private Table managedTable(final ManagedTable managed) {
		return tables().stream().filter(managed::isFor).findFirst().orElse(null);
	}

	private Table dropTarget(final SchemaDrop drop) {
		final Table table = EntityBinding.findTable(tables(), drop.table(), drop.schema(), drop.catalog(),
				drop.toString());
		if (table == null) {
			note(Code.DROP_ALREADY_APPLIED, drop.toString(), "The table is not in the baseline; remove the drop");
			return null;
		}
		if (spec(table) == null && previous.find(table).isEmpty()) {
			throw invalid("Cannot " + drop + ": the table is not managed by the Java declarations; drop it with a"
					+ " versioned migration");
		}
		if (isDeclared(table, drop.kind(), drop.name())) {
			throw invalid("Cannot " + drop + ": it is still declared");
		}
		return table;
	}

	private void dropObject(final Table table, final SchemaDrop drop, final List<Table> droppedTables) {
		final boolean dropped = switch (drop.kind()) {
		case COLUMN -> {
			final Column column = EntityBinding.findColumn(table, drop.name(), drop.toString());
			if (column != null) {
				final List<String> users = users(table, column.getName(), droppedTables);
				if (!users.isEmpty()) {
					throw invalid("Cannot " + drop + ": the column is used by " + users + "; drop those too");
				}
				table.getColumns().remove(column);
			}
			yield column != null;
		}
		case CONSTRAINT -> {
			final Constraint constraint = constraint(table, drop.name());
			if (constraint != null) {
				if (constraint instanceof final UniqueConstraint key) {
					requireUnreferenced(table, key, drop, droppedTables);
				}
				table.getConstraints().remove(constraint);
			}
			yield constraint != null;
		}
		default -> {
			final Index index = index(table, drop.name());
			if (index != null) {
				table.getIndexes().remove(index);
			}
			yield index != null;
		}
		};
		if (dropped) {
			note(Code.DROPPED, drop.toString(), "Removed from the candidate");
		} else {
			note(Code.DROP_ALREADY_APPLIED, drop.toString(), "The object is not in the baseline; remove the drop");
		}
	}

	/** Constraints and indexes using the column, including foreign keys to it. */
	private List<String> users(final Table table, final String column, final List<Table> droppedTables) {
		final Set<String> users = new LinkedHashSet<>();
		table.getConstraints().getUniqueConstraints().stream().filter(k -> contains(names(k.getColumns()), column))
				.forEach(k -> users.add(k.getName() != null ? k.getName()
						: k.isPrimaryKey() ? "the primary key" : "an unnamed unique constraint"));
		table.getConstraints().getForeignKeyConstraints().stream()
				.filter(k -> contains(columnNames(k.getColumns()), column))
				.forEach(k -> users.add(k.getName() != null ? k.getName() : "an unnamed foreign key"));
		table.getIndexes().stream().filter(i -> contains(names(i.getColumns()), column))
				.forEach(i -> users.add(i.getName() != null ? i.getName() : "an unnamed index"));
		users.addAll(references(table, List.of(column), droppedTables));
		return List.copyOf(users);
	}

	private void requireUnreferenced(final Table table, final UniqueConstraint key, final SchemaDrop drop,
			final List<Table> droppedTables) {
		final Set<String> columns = Set.copyOf(names(key.getColumns()));
		final List<String> references = foreignKeysTo(table, droppedTables)
				.filter(f -> Set.copyOf(names(f.getRelatedColumns())).equals(columns)).map(Constraint::getName)
				.toList();
		if (!references.isEmpty()) {
			throw invalid("Cannot " + drop + ": foreign keys reference it: " + references);
		}
	}

	private java.util.stream.Stream<ForeignKeyConstraint> foreignKeysTo(final Table table,
			final List<Table> droppedTables) {
		return tables().stream().filter(t -> !containsSame(droppedTables, t))
				.flatMap(t -> t.getConstraints().getForeignKeyConstraints().stream())
				.filter(f -> SchemaUtils.isSameTable(f.getRelatedTable(), table));
	}

	private static boolean containsSame(final List<Table> tables, final Table table) {
		return tables.stream().anyMatch(t -> t == table);
	}

	/** Remaining foreign keys to the table, or to any of its named columns. */
	private List<String> references(final Table table, final List<String> columns, final List<Table> droppedTables) {
		return foreignKeysTo(table, droppedTables).filter(
				f -> columns == null || names(f.getRelatedColumns()).stream().anyMatch(n -> contains(columns, n)))
				.map(f -> f.getTableName() + "." + f.getName()).toList();
	}

	private ManagedScope scope() {
		final List<ManagedTable> scope = new ArrayList<>();
		for (final TableSpec spec : specs) {
			final ManagedTable managed = previous.find(spec.table).orElse(null);
			if (managed == null) {
				scope.add(
						new ManagedTable(spec.table.getCatalogName(), spec.table.getSchemaName(), spec.table.getName(),
								spec.columnNames(), List.copyOf(spec.constraintNames), List.copyOf(spec.indexNames)));
			} else {
				scope.add(retain(managed, spec.table, spec.columnNames(), spec.constraintNames, spec.indexNames));
			}
		}
		for (final ManagedTable managed : previous.tables()) {
			final Table table = managedTable(managed);
			if (table != null && spec(table) != null) {
				continue;
			}
			if (table != null) {
				note(Code.NO_LONGER_DECLARED, managed.displayName(),
						"The table is kept and stays managed; drop it" + " explicitly to remove it");
				scope.add(managed);
			} else if (notes.stream().noneMatch(
					n -> n.code() == Code.DROPPED && n.object().equals("drop table " + managed.displayName()))) {
				note(Code.NO_LONGER_EXISTS, managed.displayName(), "The managed table is not in the baseline");
			}
		}
		scope.sort(Comparator.comparing(ManagedTable::displayName));
		return new ManagedScope(scope);
	}

	/** The declared names and the previously managed ones that still exist. */
	private ManagedTable retain(final ManagedTable managed, final Table table, final Iterable<String> columns,
			final Iterable<String> constraints, final Iterable<String> indexes) {
		final Map<String, String> renamed = new LinkedHashMap<>();
		declaration.renames.forTable(table).forEach(r -> renamed.put(r.from(), r.to()));
		final List<String> managedColumns = managed.columns().stream()
				.map(n -> table.getColumns().get(n) == null ? renamed.getOrDefault(n, n) : n).toList();
		return new ManagedTable(managed.catalog(), managed.schema(), managed.name(),
				retain(managed, columns, managedColumns, n -> table.getColumns().get(n) != null),
				retain(managed, constraints, managed.constraints(), n -> constraint(table, n) != null),
				retain(managed, indexes, managed.indexes(), n -> index(table, n) != null));
	}

	private List<String> retain(final ManagedTable managed, final Iterable<String> declared, final List<String> before,
			final Predicate<String> exists) {
		final List<String> names = new ArrayList<>();
		declared.forEach(names::add);
		for (final String name : before) {
			if (!contains(names, name) && exists.test(name)) {
				names.add(name);
				note(Code.NO_LONGER_DECLARED, managed.displayName() + "." + name,
						"The object is kept and stays managed; drop it explicitly to remove it");
			}
		}
		return names;
	}

	// ---- checks of the result
	// --------------------------------------------------------------

	private void checkRenames() {
		if (declaration.renames.isEmpty()) {
			return;
		}
		try {
			final ColumnRenameDeclarations.Check check = declaration.renames
					.check(baseline == null ? copy(null) : baseline, candidate);
			check.warnings().forEach(
					w -> note(Code.RENAME_NOT_APPLIED, w.declaration().toString(), w.code() + ": " + w.message()));
		} catch (final ColumnRenameDeclarationException e) {
			errors.add(e.getMessage());
		}
	}

	/** Compiles the runtime mappings against the candidate with the same rules. */
	private void checkBindings() {
		final SqlappJdbcClient.Builder client = SqlappJdbcClient.builder((ConnectionProvider) () -> {
			throw new IllegalStateException("Compiling a schema declaration never connects");
		}).schema(tables().toArray(Table[]::new));
		declaration.mappings.forEach(client::register);
		collect(client::build);
	}
}
