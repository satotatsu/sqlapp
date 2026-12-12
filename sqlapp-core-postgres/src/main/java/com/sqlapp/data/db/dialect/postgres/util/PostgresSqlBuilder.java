/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.postgres.util;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.resolver.PostgresDialectResolver.PostgresVersionResolver;
import com.sqlapp.data.schemas.AbstractColumn;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.FunctionReturning;
import com.sqlapp.data.schemas.NamedArgument;
import com.sqlapp.data.schemas.Routine;
import com.sqlapp.data.schemas.Function;
import com.sqlapp.jdbc.sql.ParameterDirection;
import com.sqlapp.data.schemas.properties.DataTypeSetProperties;
import com.sqlapp.data.schemas.IdentityGenerationType;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * Postgres用のSQLビルダー
 * 
 * @author tatsuo satoh
 * 
 */
public class PostgresSqlBuilder extends AbstractSqlBuilder<PostgresSqlBuilder> {

	public PostgresSqlBuilder(Dialect dialect) {
		super(dialect);
	}

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 1L;

	private PostgresVersionResolver postgresVersionResolver = new PostgresVersionResolver();

	private Dialect postgres92 = postgresVersionResolver.getDialect(9, 2, 0);

	@Override
	public PostgresSqlBuilder specificName(Routine<?> routine, boolean withSchemaName) {
		if (!(routine instanceof Function function))
			return super.specificName(routine, withSchemaName);
		String specificName = function.getSpecificName();
		if (function.getArguments().isEmpty() && specificName != null
				&& specificName.startsWith(function.getName() + "(") && specificName.endsWith(")")) {
			return name(routine, withSchemaName)._add(specificName.substring(function.getName().length()));
		}
		name(routine, withSchemaName)._add("(");
		boolean first = true;
		for (NamedArgument argument : function.getArguments()) {
			if (argument.getDirection() == ParameterDirection.Output)
				continue;
			if (!first)
				_add(", ");
			first = false;
			typeDefinition(argument);
		}
		return _add(")");
	}

	@Override
	public PostgresSqlBuilder argument(NamedArgument argument) {
		if (Boolean.parseBoolean(argument.getSpecifics().get("VARIADIC")))
			_add("VARIADIC").space();
		else
			argumentDirection(argument);
		if (argument.getName() != null && !Boolean.parseBoolean(argument.getSpecifics().get("UNNAMED_ARGUMENT"))) {
			String name = argument.getName();
			_add(isQuateObjectName() && getDialect().needQuote(name) ? getDialect().quote(name) : name).space();
		}
		typeDefinition(argument);
		if (argument.getDirection() != ParameterDirection.Output && argument.getDefaultValue() != null)
			space()._add("DEFAULT").space()._add(argument.getDefaultValue());
		return this;
	}

	@Override
	protected PostgresSqlBuilder typeDefinition(FunctionReturning returning) {
		if (returning.getTable() != null) {
			_add("TABLE(");
			boolean first = true;
			for (Column column : returning.getTable().getColumns()) {
				if (!first)
					_add(", ");
				first = false;
				name(column.getName()).space();
				typeDefinition(column);
			}
			return _add(")");
		}
		return typeDefinition((DataTypeSetProperties<?>) returning);
	}

	@Override
	protected PostgresSqlBuilder typeDefinition(AbstractColumn<?> column) {
		return typeDefinition((DataTypeSetProperties<?>) column);
	}

	@Override
	protected PostgresSqlBuilder typeDefinition(DataTypeSetProperties<?> value) {
		Column column = new Column().setDataType(value.getDataType()).setDataTypeName(value.getDataTypeName())
				.setLength(value.getLength()).setScale(value.getScale()).setArrayDimension(value.getArrayDimension());
		return typeDefinition(column);
	}

	/**
	 * カラムの型の定義を追加します
	 * 
	 * @param column カラム
	 */
	@Override
	protected PostgresSqlBuilder typeDefinition(Column column) {
		if ("regdatabase".equalsIgnoreCase(column.getDataTypeName())) {
			if (getDialect().compareTo(com.sqlapp.data.db.dialect.postgres.DialectHolder.postgreSQL190) < 0)
				throw new IllegalArgumentException("regdatabase requires PostgreSQL 19 or later.");
			return _add("regdatabase" + "[]".repeat(column.getArrayDimension()));
		}
		if (column.getDomain() != null && column.getDomainName() == null) {
			throw new IllegalArgumentException("Column domain reference requires a name: " + column.getName());
		}
		if (column.getDomainName() != null) {
			if (!column.getDomain().getColumns().isEmpty()) {
				throw new IllegalArgumentException(
						"PostgreSQL column domain must be scalar: " + column.getDomainName());
			}
			name(column.getDomain(), true);
			if (column.getArrayDimension() > 0)
				_add("[]".repeat(column.getArrayDimension()));
			return this;
		}
		if (column.getArrayDimension() > 0) {
			typeDefinition(column.clone().setArrayDimension(0));
			_add("[]".repeat(column.getArrayDimension()));
			return this;
		}
		if ((column.getDataType() == DataType.RANGE || column.getDataType() == DataType.MULTIRANGE)
				&& !CommonUtils.isEmpty(column.getDataTypeName())) {
			_add(column.getDataTypeName());
			return this;
		}
		if (column.isIdentity() && column.getIdentityGenerationType() == null && getDialect().supportsIdentity()) {
			if (column.getDataType() == DataType.SMALLINT && this.getDialect().compareTo(postgres92) >= 0) {
				_add("smallserial");
			} else if (column.getDataType() == DataType.INT) {
				_add("serial");
			} else if (column.getDataType() == DataType.BIGINT) {
				_add("bigserial");
			} else if (column.getDataType() == null) {
				return super.typeDefinition(column);
			} else if (column.getDataType().isNumeric()) {
				_add("serial");
			} else {
				return super.typeDefinition(column);
			}
		} else {
			if (column.getDataType() != null && column.getDataType().isInterval()) {
				String typeName = column.getDataType().getTypeName();
				_add(typeName);
				if (column.getLength() != null
						&& (column.getDataType() == DataType.INTERVAL || typeName.endsWith("SECOND"))) {
					if (column.getLength() < 0 || column.getLength() > 6) {
						throw new IllegalArgumentException("PostgreSQL interval fractional precision must be 0..6.");
					}
					_add("(" + column.getLength() + ")");
				}
				return this;
			}
			if (column.getDataType() == DataType.VARBIT && column.getLength() == null) {
				// BIT VARYING without a length is unlimited.
				_add("VARBIT");
				return this;
			}
			if (column.getDataType() == DataType.NUMERIC || column.getDataType() == DataType.DECIMAL) {
				Long precision = column.getLength();
				Integer scale = column.getScale();
				if (precision == null) {
					if (scale != null && scale != 0) {
						throw new IllegalArgumentException("PostgreSQL numeric scale requires an explicit precision.");
					}
					_add(column.getDataType().name());
					return this;
				}
				int resolvedScale = scale == null ? 0 : scale;
				if (precision < 1 || precision > 1000 || resolvedScale < -1000 || resolvedScale > 1000) {
					throw new IllegalArgumentException(
							"PostgreSQL numeric precision must be 1..1000 and scale -1000..1000: " + precision + ","
									+ resolvedScale);
				}
				if ((resolvedScale < 0 || resolvedScale > precision)
						&& getDialect().compareTo(postgresVersionResolver.getDialect(15, 0, 0)) < 0) {
					throw new IllegalArgumentException(
							"Negative numeric scale or scale greater than precision requires PostgreSQL 15 or later.");
				}
				_add(column.getDataType().name() + "(" + precision + "," + resolvedScale + ")");
				return this;
			}
			if (column.getDataType() == DataType.VARCHAR || column.getDataType() == DataType.LONGVARCHAR) {
				if ("text".equalsIgnoreCase(column.getDataTypeName())) {
					return _add("TEXT");
				}
				if (column.getLength() == null) {
					return _add("VARCHAR");
				}
			}
			return super.typeDefinition(column);
		}
		return this;
	}

	@Override
	public PostgresSqlBuilder definition(final Column column, final boolean withRemarks) {
		if (CommonUtils.isEmpty(column.getFormula())) {
			return super.definition(column, withRemarks);
		}
		if (getDialect().compareTo(postgresVersionResolver.getDialect(12, 0, 0)) < 0) {
			throw new IllegalArgumentException("PostgreSQL generated columns require PostgreSQL 12 or later.");
		}
		typeDefinition(column);
		space().generated().always().as().space().brackets(() -> _add(column.getFormula()));
		if (column.isFormulaPersisted()) {
			space()._add("STORED");
		} else if (getDialect().compareTo(postgresVersionResolver.getDialect(18, 0, 0)) >= 0) {
			space()._add("VIRTUAL");
		} else {
			throw new IllegalArgumentException("PostgreSQL before 18 supports only STORED generated columns.");
		}
		return this;
	}

	/**
	 * 変更時のカラムのNOT NULL定義を追加します
	 * 
	 * @param column
	 */
	@Override
	protected PostgresSqlBuilder notNullDefinitionForAlter(Column column) {
		if (column.isNotNull()) {
			space().set().not().null_();
		}
		return instance();
	}

	public PostgresSqlBuilder search() {
		appendElement("SEARCH");
		return instance();
	}

	public PostgresSqlBuilder path() {
		appendElement("PATH");
		return instance();
	}

	public PostgresSqlBuilder operator() {
		appendElement("OPERATOR");
		return instance();
	}

	public PostgresSqlBuilder _class() {
		operator().appendElement("CLASS");
		return instance();
	}

	public PostgresSqlBuilder using() {
		appendElement("USING");
		return instance();
	}

	public PostgresSqlBuilder gist() {
		appendElement("GIST");
		return instance();
	}

	public PostgresSqlBuilder exclude() {
		appendElement("EXCLUDE");
		return instance();
	}

	public PostgresSqlBuilder conflict() {
		appendElement("CONFLICT");
		return instance();
	}

	public PostgresSqlBuilder include() {
		appendElement("INCLUDE");
		return instance();
	}

	public PostgresSqlBuilder immutable() {
		appendElement("IMMUTABLE");
		return instance();
	}

	public PostgresSqlBuilder stable() {
		appendElement("STABLE");
		return instance();
	}

	public PostgresSqlBuilder _volatile() {
		appendElement("VOLATILE");
		return instance();
	}

	public PostgresSqlBuilder do_() {
		appendElement("DO");
		return instance();
	}

	public PostgresSqlBuilder comment() {
		appendElement("COMMENT");
		return instance();
	}

	public PostgresSqlBuilder fillfactor() {
		appendElement("FILLFACTOR");
		return instance();
	}

	public PostgresSqlBuilder oids() {
		appendElement("OIDS");
		return instance();
	}

	public PostgresSqlBuilder binding() {
		appendElement("BINDING");
		return instance();
	}

	public PostgresSqlBuilder leftarg() {
		appendElement("LEFTARG");
		return instance();
	}

	public PostgresSqlBuilder rightarg() {
		appendElement("RIGHTARG");
		return instance();
	}

	public PostgresSqlBuilder commutator() {
		appendElement("COMMUTATOR");
		return instance();
	}

	public PostgresSqlBuilder negator() {
		appendElement("NEGATOR");
		return instance();
	}

	public PostgresSqlBuilder restrict() {
		appendElement("RESTRICT");
		return instance();
	}

	public PostgresSqlBuilder hashes() {
		appendElement("HASHES");
		return instance();
	}

	public PostgresSqlBuilder merges() {
		appendElement("MERGES");
		return instance();
	}

	/**
	 * Add UNLOGGED
	 * 
	 * @return this
	 */
	public PostgresSqlBuilder unlogged(boolean condition) {
		if (condition) {
			appendElement("UNLOGGED");
		}
		return instance();
	}

	/**
	 * Add VACCUMN
	 * 
	 * @return this
	 */
	public PostgresSqlBuilder vacuum() {
		appendElement("VACUUM");
		return instance();
	}

	public PostgresSqlBuilder full() {
		return full(true);
	}

	public PostgresSqlBuilder full(boolean condition) {
		if (condition) {
			appendElement("FULL");
		}
		return instance();
	}

	protected PostgresSqlBuilder autoIncrement(AbstractColumn<?> column) {
		if (column.getIdentityGenerationType() != null) {
			generated().space()
					._add(column.getIdentityGenerationType() == IdentityGenerationType.Always ? "ALWAYS" : "BY DEFAULT")
					.space().as().space().identity();
			final var options = new java.util.ArrayList<String>();
			final Long start = column.getIdentityStartValue();
			final Long step = column.getIdentityStep();
			if (start != null && start != 1L) {
				options.add("START WITH " + start);
			}
			if (step != null && step != 1L) {
				if (step == 0L) {
					throw new IllegalArgumentException("Identity increment must not be zero: " + column.getName());
				}
				options.add("INCREMENT BY " + step);
			}
			if (!options.isEmpty()) {
				space()._add("(")._add(String.join(" ", options))._add(")");
			}
		}
		return instance();
	}

	@Override
	public PostgresSqlBuilder clone() {
		return (PostgresSqlBuilder) super.clone();
	}
}
