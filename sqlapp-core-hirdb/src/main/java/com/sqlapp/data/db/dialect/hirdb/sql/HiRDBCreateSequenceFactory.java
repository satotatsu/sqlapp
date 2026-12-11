/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb.sql;

import java.math.BigInteger;
import java.util.List;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.AbstractCreateSequenceFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Sequence;
import com.sqlapp.util.AbstractSqlBuilder;

/** HiRDB sequences use LOG INTERVAL, not a vendor CACHE clause. */
public class HiRDBCreateSequenceFactory extends AbstractCreateSequenceFactory<AbstractSqlBuilder<?>> {
	/** Creates the factory. */
	public HiRDBCreateSequenceFactory() {
	}

	@Override
	public List<SqlOperation> createSql(Sequence sequence) {
		validate(sequence);
		return super.createSql(sequence);
	}

	private void validate(Sequence sequence) {
		if (sequence.getLastValue() != null)
			throw new UnsupportedOperationException(
					"HiRDB sequence current value/restart is not exposed; omit lastValue for definition recreation");
		if (sequence.getCacheSize() != null || sequence.isOrder())
			throw new UnsupportedOperationException(
					"HiRDB sequence CACHE/ORDER options are not supported; use hirdb.LOGINTERVAL");
		DataType type = sequence.getDataType() == null ? DataType.INT : sequence.getDataType();
		int precision = sequence.getPrecision() == null ? 15 : sequence.getPrecision();
		if (type != DataType.INT && type != DataType.SMALLINT && type != DataType.DECIMAL && type != DataType.NUMERIC)
			throw new IllegalArgumentException("HiRDB sequence type must be INTEGER, SMALLINT or DECIMAL(p,0)");
		if (precision < 1 || precision > 38 || sequence.getScale() != null && sequence.getScale() != 0)
			throw new IllegalArgumentException("HiRDB sequence DECIMAL precision must be 1..38 with scale 0");
		BigInteger typeMax = type == DataType.INT ? BigInteger.valueOf(Integer.MAX_VALUE)
				: type == DataType.SMALLINT ? BigInteger.valueOf(Short.MAX_VALUE)
						: BigInteger.TEN.pow(precision).subtract(BigInteger.ONE);
		BigInteger typeMin = type == DataType.INT ? BigInteger.valueOf(Integer.MIN_VALUE)
				: type == DataType.SMALLINT ? BigInteger.valueOf(Short.MIN_VALUE) : typeMax.negate();
		BigInteger min = sequence.getMinValue() == null ? typeMin : sequence.getMinValue();
		BigInteger max = sequence.getMaxValue() == null ? typeMax : sequence.getMaxValue();
		BigInteger increment = sequence.getIncrementBy() == null ? BigInteger.ONE : sequence.getIncrementBy();
		BigInteger start = sequence.getStartValue() == null ? (increment.signum() < 0 ? max : min)
				: sequence.getStartValue();
		if (min.compareTo(typeMin) < 0 || max.compareTo(typeMax) > 0 || min.compareTo(max) >= 0
				|| start.compareTo(min) < 0 || start.compareTo(max) > 0 || increment.signum() == 0
				|| increment.compareTo(typeMin) < 0 || increment.compareTo(typeMax) > 0)
			throw new IllegalArgumentException(
					"Invalid HiRDB sequence bounds, start or increment: " + sequence.getName());
		String logText = sequence.getSpecifics().get("hirdb.LOGINTERVAL");
		if (logText != null) {
			BigInteger log = new BigInteger(logText);
			if (log.signum() <= 0 || log.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) > 0
					|| log.compareTo(max.subtract(min).divide(increment.abs())) > 0)
				throw new IllegalArgumentException("HiRDB LOG INTERVAL exceeds the sequence range or integer bound");
		}
	}

	@Override
	protected void addDataType(Sequence sequence, AbstractSqlBuilder<?> builder) {
		DataType type = sequence.getDataType();
		if (type == DataType.DECIMAL || type == DataType.NUMERIC)
			builder._add(" AS DECIMAL(")
					._add(String.valueOf(sequence.getPrecision() == null ? 15 : sequence.getPrecision()))._add(",0)");
		else if (type == DataType.INT || type == DataType.SMALLINT)
			builder._add(type == DataType.INT ? " AS INTEGER" : " AS SMALLINT");
		else
			throw new IllegalArgumentException("HiRDB sequence requires a modeled type, not only dataTypeName");
	}

	@Override
	protected void addCreateObject(Sequence sequence, AbstractSqlBuilder<?> builder) {
		addIfNotExists(sequence, builder);
		addCreateSequence(sequence, builder);
		builder.name(sequence, getOptions().isDecorateSchemaName());
		String publicUsage = sequence.getSpecifics().get("hirdb.PUBLIC_USAGE");
		if (publicUsage != null && !"Y".equals(publicUsage))
			throw new IllegalArgumentException("hirdb.PUBLIC_USAGE must be Y or absent");
		if ("Y".equals(publicUsage))
			builder._add(" FOR PUBLIC USAGE");
		if (sequence.getDataType() != null || sequence.getDataTypeName() != null)
			addDataType(sequence, builder);
		if (sequence.getStartValue() != null)
			addStartWith(sequence, builder);
		if (sequence.getIncrementBy() != null)
			addIncrementBy(sequence, builder);
		if (sequence.getMinValue() != null)
			addMinValue(sequence, builder);
		if (sequence.getMaxValue() != null)
			addMaxValue(sequence, builder);
		addCycle(sequence, builder);
		addOptions(sequence, builder);
	}

	@Override
	protected void addCycle(Sequence sequence, AbstractSqlBuilder<?> builder) {
		builder._add(sequence.isCycle() ? " CYCLE" : " NO CYCLE");
	}

	@Override
	protected void addOptions(Sequence sequence, AbstractSqlBuilder<?> builder) {
		String log = sequence.getSpecifics().get("hirdb.LOGINTERVAL"),
				area = sequence.getSpecifics().get("hirdb.RDAREA_NAME");
		if (log != null)
			builder._add(" LOG INTERVAL ")._add(new BigInteger(log).toString());
		if (area != null)
			builder._add(" IN ").name(area);
	}

	@Override
	protected void addCreateSequence(Sequence sequence, AbstractSqlBuilder<?> builder) {
		builder._add("CREATE SEQUENCE ");
	}

	@Override
	protected void addIfNotExists(Sequence sequence, AbstractSqlBuilder<?> builder) {
		if (getOptions().isCreateIfNotExists())
			throw new UnsupportedOperationException("HiRDB CREATE SEQUENCE IF NOT EXISTS is not supported");
	}

	@Override
	protected void addOtherDefinitions(Sequence sequence, List<SqlOperation> result) {
	}
}
