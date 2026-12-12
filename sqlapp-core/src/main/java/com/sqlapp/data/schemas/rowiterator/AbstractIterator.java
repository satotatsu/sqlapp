/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.schemas.rowiterator;

import java.util.Iterator;
import java.util.Map;

import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.function.RowValueConverter;
import com.sqlapp.util.CommonUtils;

public abstract class AbstractIterator implements Iterator<Row>, AutoCloseable {
	private final RowValueConverter rowValueConverter;

	protected AbstractIterator() {
		this.rowValueConverter = (r, c, v) -> v;
	}

	protected AbstractIterator(final RowValueConverter rowValueConverter) {
		this.rowValueConverter = rowValueConverter;
	}

	/**
	 * Release partially initialized resources without replacing the read failure.
	 */
	protected void closeOnFailure(final Throwable failure) {
		try {
			close();
		} catch (final Exception closeFailure) {
			if (closeFailure != failure) {
				failure.addSuppressed(closeFailure);
			}
		}
	}

	protected Column searchColumn(final Table table, final String columnName) {
		if (columnName == null) {
			return null;
		}

		Column column = columnNameCache.get(columnName);
		if (column != null) {
			return column;
		}
		column = table.getColumns().get(columnName);
		if (column != null) {
			columnNameCache.put(columnName, column);
			return column;
		}
		column = table.getColumns().get(columnName.toLowerCase());
		if (column != null) {
			columnNameCache.put(columnName, column);
			return column;
		}
		column = table.getColumns().get(columnName.toUpperCase());
		if (column != null) {
			columnNameCache.put(columnName, column);
			return column;
		}
		final String replaceName = columnName.replace("_", "");
		for (final Column cols : table.getColumns()) {
			if (CommonUtils.eqIgnoreCase(replaceName, cols.getName().replace("_", ""))) {
				columnNameCache.put(columnName, cols);
				return cols;
			}
		}
		return null;
	}

	private final Map<String, Column> columnNameCache = CommonUtils.map();

	/**
	 * @return the valueConverter
	 */
	protected RowValueConverter getRowValueConverter() {
		return rowValueConverter;
	}

}
