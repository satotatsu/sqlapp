/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.sqlserver.util;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sqlserver.resolver.SqlServerDialectResolver;
import com.sqlapp.data.schemas.AbstractColumn;
import com.sqlapp.data.schemas.AbstractNamedObject;
import com.sqlapp.data.schemas.AbstractSchemaObject;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.TemporalPeriodType;
import com.sqlapp.data.schemas.NamedArgument;
import com.sqlapp.data.schemas.NamedArgumentCollection;
import com.sqlapp.data.schemas.Procedure;
import com.sqlapp.util.AbstractSqlBuilder;
import com.sqlapp.util.CommonUtils;

public class SqlServerSqlBuilder extends AbstractSqlBuilder<SqlServerSqlBuilder> {

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -3976029895381266407L;

	public SqlServerSqlBuilder(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public SqlServerSqlBuilder identity() {
		appendElement("IDENTITY");
		return instance();
	}

	public SqlServerSqlBuilder include() {
		appendElement("INCLUDE");
		return instance();
	}

	public SqlServerSqlBuilder identityInsert() {
		appendElement("IDENTITY_INSERT");
		return instance();
	}

	public SqlServerSqlBuilder permissionSet() {
		appendElement("PERMISSION_SET");
		return instance();
	}

	public SqlServerSqlBuilder aggregate() {
		appendElement("AGGREGATE");
		return instance();
	}

	public SqlServerSqlBuilder readonly() {
		appendElement("READONLY");
		return instance();
	}

	public SqlServerSqlBuilder scheme() {
		appendElement("SCHEME");
		return instance();
	}

	public SqlServerSqlBuilder range() {
		appendElement("RANGE");
		return instance();
	}

	@Override
	public SqlServerSqlBuilder enable() {
		appendElement("ENABLE");
		return instance();
	}

	public SqlServerSqlBuilder owner() {
		appendElement("OWNER");
		return instance();
	}

	public SqlServerSqlBuilder caller() {
		appendElement("CALLER");
		return instance();
	}

	public SqlServerSqlBuilder page() {
		appendElement("PAGE");
		return instance();
	}

	public SqlServerSqlBuilder nonclustered() {
		appendElement("NONCLUSTERED");
		return instance();
	}

	public SqlServerSqlBuilder columnstore() {
		appendElement("COLUMNSTORE");
		return instance();
	}

	public SqlServerSqlBuilder columnstoreArchive() {
		appendElement("COLUMNSTORE_ARCHIVE");
		return instance();
	}

	@Override
	public SqlServerSqlBuilder disable() {
		appendElement("DISABLE");
		return instance();
	}

	public SqlServerSqlBuilder changeTracking() {
		appendElement("CHANGE_TRACKING");
		return instance();
	}

	public SqlServerSqlBuilder tablock() {
		appendElement("TABLOCK");
		return instance();
	}

	public SqlServerSqlBuilder holdlock() {
		appendElement("HOLDLOCK");
		return instance();
	}

	public SqlServerSqlBuilder updlock() {
		appendElement("UPDLOCK");
		return instance();
	}

	public SqlServerSqlBuilder filetable() {
		appendElement("FILETABLE");
		return instance();
	}

	public SqlServerSqlBuilder filetableDirectory() {
		appendElement("FILETABLE_DIRECTORY");
		return instance();
	}

	public SqlServerSqlBuilder filetableCollateFilename() {
		appendElement("FILETABLE_COLLATE_FILENAME");
		return instance();
	}

	public SqlServerSqlBuilder filetableStreamidUniqueConstraintName() {
		appendElement("FILETABLE_STREAMID_UNIQUE_CONSTRAINT_NAME");
		return instance();
	}

	public SqlServerSqlBuilder filetableFullpathUniqueConstraintName() {
		appendElement("FILETABLE_FULLPATH_UNIQUE_CONSTRAINT_NAME");
		return instance();
	}

	public SqlServerSqlBuilder masked() {
		appendElement("MASKED");
		return instance();
	}

	public SqlServerSqlBuilder dataCompression() {
		appendElement("DATA_COMPRESSION");
		return instance();
	}

	public SqlServerSqlBuilder persisted() {
		appendElement("PERSISTED");
		return instance();
	}

	public SqlServerSqlBuilder createOrAlter() {
		appendElement("CREATE");
		return instance();
	}

	public SqlServerSqlBuilder newInstance() {
		SqlServerSqlBuilder clone = this.clone();
		clone.clearBuilder();
		return clone;
	}

	/**
	 * IF OBJECT_ID(N'name', N'type') IS NOT NULL DROP ... を追加します
	 * 
	 * @param obj 削除対象(Table/View/Procedure/Function)
	 */
	public SqlServerSqlBuilder dropIfExists(AbstractNamedObject<?> obj) {
		return dropIfExists(obj, this.isWithSchemaName());
	}

	/**
	 * IF OBJECT_ID(N'name', N'type') IS NOT NULL DROP ... を追加します
	 * 
	 * @param obj            削除対象(Table/View/Procedure/Function)
	 * @param withSchemaName スキーマ名を付与するか
	 */
	public SqlServerSqlBuilder dropIfExists(AbstractNamedObject<?> obj, boolean withSchemaName) {
		final SqlServerSqlBuilder nameBuilder = newInstance();
		appendDropIfExistsName(nameBuilder, obj, withSchemaName);
		final String quotedName = nameBuilder.toString().trim().replace("'", "''");
		_add("IF OBJECT_ID(N'")._add(quotedName)._add("'");
		final String objectType = getObjectIdType(obj);
		if (objectType != null) {
			_add(", N'")._add(objectType)._add("'");
		}
		_add(") IS NOT NULL");
		lineBreak();
		indent(() -> {
			drop();
			appendDropIfExistsTarget(obj);
			appendDropIfExistsName(this, obj, withSchemaName);
		});
		return instance();
	}

	private static void appendDropIfExistsName(final SqlServerSqlBuilder builder, final AbstractNamedObject<?> obj,
			final boolean withSchemaName) {
		if (obj instanceof AbstractSchemaObject<?> schemaObject) {
			builder.name(schemaObject, withSchemaName);
		} else {
			builder.name(obj);
		}
	}

	private void appendDropIfExistsTarget(final AbstractNamedObject<?> obj) {
		if (obj instanceof com.sqlapp.data.schemas.Table) {
			table();
		} else if (obj instanceof com.sqlapp.data.schemas.View) {
			view();
		} else if (obj instanceof com.sqlapp.data.schemas.Procedure) {
			procedure();
		} else if (obj instanceof com.sqlapp.data.schemas.Function) {
			function();
		} else {
			throw new IllegalArgumentException(
					"dropIfExists does not support " + (obj == null ? "null" : obj.getClass().getName()));
		}
	}

	private static String getObjectIdType(final AbstractNamedObject<?> obj) {
		if (obj instanceof com.sqlapp.data.schemas.Table) {
			return "U";
		} else if (obj instanceof com.sqlapp.data.schemas.View) {
			return "V";
		} else if (obj instanceof com.sqlapp.data.schemas.Procedure) {
			return "P";
		}
		return null;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.util.AbstractSqlBuilder#appendArgumentBefore(com.sqlapp.data
	 * .schemas.NamedArgument)
	 */
	@Override
	protected void argumentBefore(final NamedArgument obj) {
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.util.AbstractSqlBuilder#appendArgumentAfter(com.sqlapp.data
	 * .schemas.NamedArgument)
	 */
	@Override
	protected void argumentAfter(final NamedArgument obj) {
		argumentDirection(obj);
		if (!CommonUtils.isEmpty(obj.getDefaultValue())) {
			this.space().eq().space()._add(obj.getDefaultValue());
		}
		if (obj.getReadonly() != null && obj.getReadonly().booleanValue()) {
			this.space().readonly();
		}
	}

	@Override
	public SqlServerSqlBuilder arguments(final NamedArgumentCollection<?> arguments) {
		if (arguments.getParent() instanceof Procedure) {
			return arguments("\n\t", arguments, "", "\n\t, ");
		} else {
			return arguments("(", arguments, ")", ", ");
		}
	}

	@Override
	public SqlServerSqlBuilder clone() {
		return (SqlServerSqlBuilder) super.clone();
	}

	private final Dialect sqlserver2005 = SqlServerDialectResolver.getInstance().getDialect(9, 0);
	private final Dialect sqlserver2016 = SqlServerDialectResolver.getInstance().getDialect(13, 0);

	/**
	 * カラム作成時の定義を追加します
	 * 
	 * @param column カラム
	 */
	@Override
	public SqlServerSqlBuilder definition(final Column column, final boolean withRemarks) {
		final boolean sparse = Boolean.TRUE.equals(column.getSpecifics().get("is_sparse", Boolean.class));
		if (sparse && (getDialect().compareTo(com.sqlapp.data.db.dialect.sqlserver.DialectHolder.defaultDialect2008) < 0
				|| column.isNotNull() || column.isIdentity() || !CommonUtils.isEmpty(column.getFormula())
				|| !CommonUtils.isEmpty(column.getDefaultValue())
				|| java.util.Set
						.of(DataType.GEOMETRY, DataType.GEOGRAPHY, DataType.ROWVERSION, DataType.LONGVARCHAR,
								DataType.LONGNVARCHAR, DataType.BLOB, DataType.DOMAIN, DataType.OTHER)
						.contains(column.getDataType()))) {
			throw new IllegalArgumentException("Unsupported SPARSE column: " + column.getName());
		}
		if (column.getTable() != null
				&& (!column.getTable().getTemporalPeriods().isEmpty()
						|| column.getTable().getSystemVersioning() != null)
				&& getDialect().compareTo(sqlserver2016) < 0) {
			throw new IllegalArgumentException("Temporal tables require SQL Server 2016 or later");
		}
		if (!CommonUtils.isEmpty(column.getFormula())) {
			if (column.isFormulaPersisted() && getDialect().compareTo(sqlserver2005) < 0) {
				throw new IllegalArgumentException(
						"PERSISTED computed columns require SQL Server 2005 or later. column=" + column.getName());
			}
			as().space()._add(column.getFormula());
			if (column.isFormulaPersisted()) {
				persisted();
				notNullDefinition(column);
			} else if (column.isNotNull()) {
				throw new IllegalArgumentException("Computed NOT NULL requires PERSISTED: " + column.getName());
			}
			if (!CommonUtils.isEmpty(column.getCheck()))
				checkConstraintDefinition(column);
			return instance();
		}
		if (column.getDataType() == DataType.DOMAIN) {
			this._add(column.getDataTypeName());
		} else {
			typeDefinition(column);
			characterSetDefinition(column);
			collateDefinition(column);
		}
		if (sparse)
			space()._add("SPARSE");
		if (!CommonUtils.isEmpty(column.getMaskingFunction())) {
			if (getDialect().compareTo(sqlserver2016) < 0)
				throw new IllegalArgumentException(
						"Dynamic data masking requires SQL Server 2016 or later: " + column.getName());
			masked().with().space().brackets(() -> {
				function().space().eq().space()._add("'")._add(column.getMaskingFunction().replace("'", "''"))
						._add("'");
			});
		}
		if (column.getTable() != null && getDialect().compareTo(sqlserver2016) >= 0) {
			for (var period : column.getTable().getTemporalPeriods()) {
				if (period.getPeriodType() != TemporalPeriodType.SYSTEM_TIME)
					continue;
				if (column == column.getTable().getColumns().get(period.getStartColumnName())) {
					space()._add("GENERATED ALWAYS AS ROW START");
					if (column.isHidden())
						space()._add("HIDDEN");
				} else if (column == column.getTable().getColumns().get(period.getEndColumnName())) {
					space()._add("GENERATED ALWAYS AS ROW END");
					if (column.isHidden())
						space()._add("HIDDEN");
				}
			}
		}
		if (!column.isIdentity()) {
			if (!CommonUtils.isEmpty(column.getDefaultValue())) {
				String defaultName = column.getSpecifics().get("default_name");
				if (!CommonUtils.isEmpty(defaultName))
					constraint().name(defaultName);
				defaultDefinition(column);
			}
		}
		if (column.isIdentity()) {
			autoIncrement(column);
		}
		notNullDefinition(column);
		if (!CommonUtils.isEmpty(column.getOnUpdate())) {
			onUpdateDefinition(column);
		}
		if (!CommonUtils.isEmpty(column.getCheck())) {
			checkConstraintDefinition(column);
		}
		if (withRemarks) {
			if (!CommonUtils.isEmpty(column.getRemarks())) {
				comment(column);
			}
		}
		return instance();
	}

	@Override
	protected SqlServerSqlBuilder checkConstraintDefinition(final Column column) {
		if (getDialect().compareTo(com.sqlapp.data.db.dialect.sqlserver.DialectHolder.defaultDialect2005) < 0)
			return super.checkConstraintDefinition(column);
		com.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005CreateCheckConstraintFactory.addColumnCheck(column, this);
		return this;
	}

	@Override
	protected SqlServerSqlBuilder autoIncrement(final AbstractColumn<?> column) {
		identity();
		if (column.getIdentityStartValue() != null || column.getIdentityStep() != null) {
			long seed = column.getIdentityStartValue() == null ? 1 : column.getIdentityStartValue();
			long step = column.getIdentityStep() == null ? 1 : column.getIdentityStep();
			if (step == 0)
				throw new IllegalArgumentException("IDENTITY increment must not be zero: " + column.getName());
			_add("(")._add(seed)._add(",")._add(step)._add(")");
		}
		return instance();
	}

	@Override
	protected SqlServerSqlBuilder typeDefinition(final Column column) {
		if (column.getDataType() != DataType.VECTOR)
			return super.typeDefinition(column);
		if (getDialect().compareTo(com.sqlapp.data.db.dialect.sqlserver.DialectHolder.defaultDialect2025) < 0)
			throw new IllegalArgumentException("Native VECTOR requires SQL Server 2025 or later");
		Integer dimension = column.getVectorDimension();
		String baseType = column.getSpecifics().get("vector_base_type");
		int maximum = "FLOAT16".equalsIgnoreCase(baseType) ? 3996 : 1998;
		if (dimension == null || dimension < 1 || dimension > maximum)
			throw new IllegalArgumentException(
					"SQL Server VECTOR requires dimensions between 1 and " + maximum + ": " + column.getName());
		if (baseType != null && !"FLOAT16".equalsIgnoreCase(baseType))
			throw new IllegalArgumentException("Unsupported SQL Server VECTOR base type: " + baseType);
		if (column.getVectorElementDataType() != null && column.getVectorElementDataType() != DataType.REAL)
			throw new IllegalArgumentException(
					"Unsupported SQL Server VECTOR element type: " + column.getVectorElementDataType());
		_add("VECTOR(")._add(dimension);
		if (baseType != null)
			_add(", FLOAT16");
		return _add(")");
	}

	/**
	 * Writes a character column's collation unless it is the database default of
	 * the catalog it was read from. ALTER COLUMN without COLLATE changes the column
	 * to the database default, and CREATE TABLE without it loses a column
	 * collation such as {@code Japanese_CI_AS}; when the database default is not
	 * known, every collation is written.
	 */
	@Override
	protected SqlServerSqlBuilder collateDefinition(final Column column) {
		if (column.getDataType() == null || !column.getDataType().isCharacter()
				|| CommonUtils.isEmpty(column.getCollation())) {
			return instance();
		}
		final var catalog = column.getAncestor(com.sqlapp.data.schemas.Catalog.class);
		if (catalog != null && column.getCollation().equalsIgnoreCase(catalog.getCollation())) {
			return instance();
		}
		collate().space()._add(column.getCollation());
		return instance();
	}

	@Override
	public SqlServerSqlBuilder definitionForAlterColumn(final Column column) {
		Column stored = column.clone().setDefaultValue(null).setIdentity(false).setCheckConstraint(null)
				.setRemarks(null);
		super.definitionForAlterColumn(stored);
		if (!column.isNotNull())
			_add(" NULL");
		return instance();
	}
}
