package com.sqlapp.data.db.dialect.postgres;

import java.util.function.Supplier;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.properties.DataTypeLengthProperties;
import com.sqlapp.data.schemas.Column;

/** PostgreSQL 19; catalog and SQL support otherwise inherit PostgreSQL 18. */
public class Postgres190 extends Postgres180 {
	private static final long serialVersionUID = 1L;

	protected Postgres190(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	protected void registerDataType() {
		super.registerDataType();
		getDbDataTypes().addUBigInt("oid8", type -> {
			var converter = new PostgresOid8Converter();
			type.setConverter(converter).setFormatter(converter).setLiteral("'", "'::oid8")
					.setJdbcTypeHandler(new PostgresObjectIdentifierJdbcTypeHandler("oid8"));
			enableArray(type);
		});
		var varchar = getDbDataTypes().getDbTypeStrict(DataType.VARCHAR);
		varchar.addColumnTypeMatcher(
				new com.sqlapp.data.db.dialect.postgres.db.datatype.util.PostgresArrayColumnTypeMatcher(
						new com.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher("regdatabase",
								(matcher, information) -> information.setDataTypeName("regdatabase"))));
		varchar.setJdbcTypeHandler(new PostgresRegdatabaseJdbcTypeHandler(varchar.getJdbcTypeHandler()));
	}

	@Override
	public boolean setDbType(String name, Long length, Integer scale, DataTypeLengthProperties<?> column) {
		boolean matched = super.setDbType(name, length, scale, column);
		if (matched && name != null
				&& name.replaceAll("\\s*\\[\\s*[0-9]*\\s*\\]", "").strip().equalsIgnoreCase("regdatabase")) {
			column.setDataTypeName("regdatabase");
			column.setLength((Long) null);
		}
		return matched;
	}

	@Override
	public String getSqlValueDefinition(Column column, Object value) {
		if (value != null && column.getArrayDimension() > 0 && (column.getDataType() == DataType.UBIGINT
				|| "regdatabase".equalsIgnoreCase(column.getDataTypeName()))) {
			String type = column.getDataType() == DataType.UBIGINT ? "oid8" : "regdatabase";
			return arrayLiteral(value, type) + "::" + type + "[]".repeat(column.getArrayDimension());
		}
		if (column.getArrayDimension() == 0 && "regdatabase".equalsIgnoreCase(column.getDataTypeName())
				&& value != null)
			return "'" + value.toString().replace("'", "''") + "'::regdatabase";
		return super.getSqlValueDefinition(column, value);
	}

	private String arrayLiteral(Object value, String type) {
		if (!value.getClass().isArray())
			throw new IllegalArgumentException(type + "[] requires an array value.");
		var elements = new java.util.ArrayList<String>();
		for (int i = 0; i < java.lang.reflect.Array.getLength(value); i++) {
			Object item = java.lang.reflect.Array.get(value, i);
			if (item == null)
				elements.add("NULL");
			else if (item.getClass().isArray())
				elements.add(arrayLiteral(item, type));
			else {
				String text = "oid8".equals(type) ? new PostgresOid8Converter().convertObject(item).toString()
						: item.toString();
				elements.add("'" + text.replace("'", "''") + "'");
			}
		}
		return "ARRAY[" + String.join(", ", elements) + "]";
	}
}
