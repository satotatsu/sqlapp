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

import java.io.File;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.RowCollection;
import com.sqlapp.data.schemas.function.RowValueConverter;
import com.sqlapp.iterable.JsonMapIterable;
import com.sqlapp.util.JsonConverter;

/**
 * CSVの行のIterator
 * 
 * @author tatsuo satoh
 *
 */
public class JsonRowIteratorHandler extends AbstractRowIteratorHandler {

	private final File file;
	private final JsonConverter jsonConverter;

	protected File getFile() {
		return this.file;
	}

	protected JsonConverter getJsonConverter() {
		return this.jsonConverter;
	}

	public JsonRowIteratorHandler(final File file, final JsonConverter jsonConverter,
			final RowValueConverter valueConverter) {
		super(valueConverter);
		this.file = file;
		this.jsonConverter = jsonConverter;
	}

	public JsonRowIteratorHandler(final File file, final JsonConverter jsonConverter) {
		super((r, c, v) -> v);
		this.file = file;
		this.jsonConverter = jsonConverter;
	}

	public JsonRowIteratorHandler(final File file) {
		super((r, c, v) -> v);
		this.file = file;
		this.jsonConverter = new JsonConverter();
	}

	@Override
	public Iterator<Row> iterator(final RowCollection c) {
		return new JsonRowIterator(c, file, jsonConverter, 0L, this.getRowValueConverter());
	}

	public static class JsonRowIterator extends AbstractTextRowListIterator<Map<String, Object>> {
		public JsonRowIterator(final RowCollection c, final File file, final JsonConverter jsonConverter,
				final long index, final RowValueConverter valueConverter) {
			super(c, index, valueConverter);
			this.file = file;
			this.filename = file.getAbsolutePath();
			this.rowSchema = new JsonRowSchema(table);
			this.jsonConverter = jsonConverter;
		}

		private final JsonConverter jsonConverter;

		private final File file;
		private final String filename;
		private List<Map<String, Object>> list;
		private Iterator<Map<String, Object>> iterator;

		private Map<String, Object> current = null;

		private final JsonRowSchema rowSchema;

		protected JsonConverter getJsonConverter() {
			return this.jsonConverter;
		}

		protected File getFile() {
			return file;
		}

		protected void setList(List<Map<String, Object>> list) {
			this.list = list;
		}

		protected void setIterator(Iterator<Map<String, Object>> iterator) {
			this.iterator = iterator;
		}

		@Override
		protected void preInitialize() throws Exception {
			if (java.nio.file.Files.size(file.toPath()) == 0L) {
				list = java.util.Collections.emptyList();
				iterator = list.iterator();
				return;
			}
			// through the converter, so that a custom JSON/YAML converter is honored
			final Object value = jsonConverter.readRows(file, Object.class);
			list = JsonMapIterable.getRows(value, file.getAbsolutePath());
			iterator = list.iterator();
		}

		@Override
		protected void initializeColumn() throws Exception {
		}

		@Override
		protected boolean hasNextInternal() throws Exception {
			return iterator.hasNext();
		}

		@Override
		protected Map<String, Object> read() throws Exception {
			current = iterator.next();
			return current;
		}

		@Override
		protected void set(final Map<String, Object> map, final Row row) throws Exception {
			row.setDataSourceInfo(filename);
			row.setDataSourceRowNumber(count + 1);
			map.forEach((columnName, value) -> {
				final Column column = rowSchema.resolve(columnName, name -> searchColumn(table, name));
				if (column != null) {
					if (value != null) {
						put(row, column, rowSchema.prepare(column, value));
					}
				}
			});
		}

		@Override
		protected void doClose() {
			this.iterator = null;
		}

	}

}
