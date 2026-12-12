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

package com.sqlapp.util.file;

import java.io.Serializable;
import java.nio.charset.Charset;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import com.sqlapp.data.converter.ConvertObject;
import com.sqlapp.data.converter.Converter;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ColumnCollection;
import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.PaddingType;

import lombok.Data;

/**
 * バイト長固定ファイルの定義クラス
 * 
 * @author satot
 *
 */
public class FixedByteLengthFileSetting implements Serializable, Cloneable {

	/** serialVersionUID */
	private static final long serialVersionUID = -8457129568589208110L;
	private static final FixedByteLengthFieldSetting[] ENPTY_FIELDS = new FixedByteLengthFieldSetting[0];
	private PaddingType paddingType;
	private String padding = " ";
	private String lineBreak = "\n";
	private byte[] paddingBytes;
	private byte[] lineBreakBytes;
	private final String separator = "";
	private byte[] separatorBytes;
	private Charset charset;
	private int bufferSize = 0;
	private Map<String, FixedByteLengthFieldSetting> fixedByteLengthFieldMap = CommonUtils.caseInsensitiveLinkedMap();
	private FixedByteLengthFieldSetting[] fixedByteLengthFields = ENPTY_FIELDS;
	private Table table;

	@Override
	public FixedByteLengthFileSetting clone() {
		FixedByteLengthFileSetting clone;
		try {
			clone = (FixedByteLengthFileSetting) super.clone();
		} catch (final CloneNotSupportedException e) {
			throw new RuntimeException(e);
		}
		clone.fixedByteLengthFieldMap = CommonUtils.caseInsensitiveLinkedMap();
		clone.fixedByteLengthFields = new FixedByteLengthFieldSetting[this.fixedByteLengthFields.length];
		for (int i = 0; i < clone.fixedByteLengthFields.length; i++) {
			clone.fixedByteLengthFields[i] = this.fixedByteLengthFields[i].clone();
			clone.fixedByteLengthFieldMap.put(clone.fixedByteLengthFields[i].getName(), clone.fixedByteLengthFields[i]);
		}
		return clone;
	}

	public void addField(final String fieldName, final Consumer<FixedByteLengthFieldSetting> cons) {
		final FixedByteLengthFieldSetting field = new FixedByteLengthFieldSetting();
		field.setName(fieldName);
		cons.accept(field);
		fixedByteLengthFieldMap.put(fieldName, field);
		final List<FixedByteLengthFieldSetting> list = fixedByteLengthFieldMap.entrySet().stream()
				.map(e -> e.getValue()).collect(Collectors.toList());
		fixedByteLengthFields = list.toArray(new FixedByteLengthFieldSetting[0]);
	}

	public void addField(final Column column, final Consumer<FixedByteLengthFieldSetting> cons) {
		addField(column.getName(), field -> {
			if (table == null) {
				table = column.getTable();
			}
			if (table != null && table != column.getTable()) {
				throw new IllegalArgumentException("Multiple table does not support.");
			}
			field.setColumn(column);
			if (column.getLength() != null) {
				field.setLength(column.getLength().intValue());
			}
			if (column.getDataType() != null && column.getDataType().isCharacter()) {
				field.setPaddingType(PaddingType.RIGHT);
				field.setPadding(" ");
			} else if (column.getDataType() == DataType.UUID) {
				field.setPaddingType(PaddingType.RIGHT);
				field.setLength(36);
			} else if (column.getDataType() != null && column.getDataType().isDateTime()) {
				field.setPaddingType(PaddingType.RIGHT);
				if (column.getDataType() == DataType.DATE) {
					field.setLength(10);
				} else if (column.getDataType() == DataType.DATETIME) {
					field.setLength(19);
				}
			} else if (column.getDataType() != null && column.getDataType().isNumeric()) {
				if (column.getDataType() == DataType.UBIGINT) {
					field.setLength(20);
				} else if (column.getDataType() == DataType.BIGINT || column.getDataType() == DataType.BIGSERIAL) {
					field.setLength(19);
				} else if (column.getDataType() == DataType.INT || column.getDataType() == DataType.UINT
						|| column.getDataType() == DataType.SERIAL) {
					field.setLength(10);
				} else if (column.getDataType() == DataType.MEDIUMINT || column.getDataType() == DataType.UMEDIUMINT) {
					field.setLength(8);
				} else if (column.getDataType() == DataType.USMALLINT) {
					field.setLength(6);
				} else if (column.getDataType() == DataType.SMALLINT) {
					field.setLength(5);
				} else if (column.getDataType() == DataType.TINYINT) {
					field.setLength(3);
				} else if (column.getDataType() == DataType.BOOLEAN) {
					field.setLength(1);
				}
				field.setPaddingType(PaddingType.LEFT);
				field.setPadding(" ");
			}
			field.setConverter(column.getConverter());
			cons.accept(field);
		});
	}

	public void addField(final Table table, final Consumer<FixedByteLengthFieldSetting> cons) {
		this.table = table;
		for (final Column column : table.getColumns()) {
			addField(column, cons);
		}
	}

	public void addField(final ColumnCollection columns, final Consumer<FixedByteLengthFieldSetting> cons) {
		for (final Column column : columns) {
			addField(column, cons);
		}
	}

	protected void initialize(final Charset charset) {
		int len = 0;
		this.charset = charset;
		this.paddingBytes = this.padding.getBytes(charset);
		this.separatorBytes = this.separator.getBytes(charset);
		this.lineBreakBytes = this.lineBreak.getBytes(charset);
		boolean first = true;
		for (final FixedByteLengthFieldSetting fieldSetting : fixedByteLengthFields) {
			if (fieldSetting.getLength() <= 0) {
				throw new IllegalArgumentException(
						"Field '" + fieldSetting.getName() + "' requires an explicit positive byte length.");
			}
			if (fieldSetting.paddingType == null) {
				fieldSetting.paddingType = paddingType == null ? PaddingType.RIGHT : paddingType;
			}
			if (!first) {
				len = len + this.separatorBytes.length;
			}
			if (fieldSetting.padding != null) {
				fieldSetting.paddingBytes = fieldSetting.padding.getBytes(charset);
			} else {
				fieldSetting.paddingBytes = this.paddingBytes;
			}
			if (fieldSetting.paddingBytes.length == 0 && !fieldSetting.paddingType.isNoPadding()) {
				throw new IllegalArgumentException(
						"Field '" + fieldSetting.getName() + "' requires non-empty padding.");
			}
			len = len + fieldSetting.length;
			first = false;
		}
		if (!CommonUtils.isEmpty(lineBreak)) {
			len = len + this.lineBreakBytes.length;
		}
		bufferSize = len;
	}

	@Data
	public static class FixedByteLengthFieldSetting implements Serializable, Cloneable {
		/** serialVersionUID */
		private static final long serialVersionUID = -4720756606761967798L;
		private String name;
		private int length;
		private PaddingType paddingType;
		private String padding;
		private byte[] paddingBytes;
		private ConvertObject<?> converter;
		private Column column;

		@Override
		public FixedByteLengthFieldSetting clone() {
			try {
				return (FixedByteLengthFieldSetting) super.clone();
			} catch (final CloneNotSupportedException e) {
				throw new RuntimeException(e);
			}
		}
	}

	public byte[] createBuffer() {
		return new byte[this.bufferSize];
	}

	protected Row toRow(final byte[] buffer) {
		int position = 0;
		final Row row = this.table.newRow();
		boolean first = true;
		for (int i = 0; i < fixedByteLengthFields.length; i++) {
			final FixedByteLengthFieldSetting fieldSetting = fixedByteLengthFields[i];
			if (fieldSetting.getLength() == 0) {
				continue;
			}
			if (!first) {
				position = position + this.separatorBytes.length;
			}
			final String text = fieldSetting.paddingType.toString(buffer, position, fieldSetting.length,
					fieldSetting.paddingBytes, this.charset);
			final Object obj = fieldSetting.getConverter().convertObject(text);
			row.put(fieldSetting.column, obj);
			position = position + fieldSetting.length;
			first = false;
		}
		return row;
	}

	/**
	 * Encodes a row without truncating fields.
	 * 
	 * @throws IllegalArgumentException if an encoded value exceeds its configured
	 *                                  byte length
	 */
	protected void setByteRow(final Row row, final byte[] buffer) {
		int position = 0;
		boolean first = true;
		for (int i = 0; i < fixedByteLengthFields.length; i++) {
			final FixedByteLengthFieldSetting fieldSetting = fixedByteLengthFields[i];
			if (fieldSetting.getLength() == 0) {
				continue;
			}
			if (!first) {
				arraycopy(this.separatorBytes, 0, buffer, position, this.separatorBytes.length);
				position = position + this.separatorBytes.length;
			}
			if (fieldSetting.getLength() == 0) {
				continue;
			}
			final Object value = row.get(fieldSetting.getColumn());
			if (value == null) {
				throw new IllegalArgumentException("Field '" + fieldSetting.getName()
						+ "' is NULL; provide an explicit non-null value for fixed-length output.");
			}
			@SuppressWarnings({ "unchecked", "rawtypes" })
			final String text = ((Converter) fieldSetting.getConverter()).format(value);
			if (text == null) {
				throw new IllegalArgumentException("Field '" + fieldSetting.getName() + "' formatted to NULL.");
			}
			final byte[] bytes = text.getBytes(charset);
			if (bytes.length > fieldSetting.length) {
				throw new IllegalArgumentException("Field '" + fieldSetting.getName() + "' requires " + bytes.length
						+ " bytes but its configured length is " + fieldSetting.length + ".");
			}
			final int remaining = fieldSetting.length - bytes.length;
			if (fieldSetting.paddingType.isNoPadding()) {
				if (remaining != 0) {
					throw new IllegalArgumentException("Field '" + fieldSetting.getName()
							+ "' must exactly fill its byte length when NO_PADDING is used.");
				}
				System.arraycopy(bytes, 0, buffer, position, bytes.length);
			} else {
				if (remaining % fieldSetting.paddingBytes.length != 0) {
					throw new IllegalArgumentException("Field '" + fieldSetting.getName() + "' has " + remaining
							+ " padding bytes to fill, which is not a multiple of " + fieldSetting.paddingBytes.length
							+ ".");
				}
				fieldSetting.paddingType.setBytes(bytes, fieldSetting.paddingBytes, position, fieldSetting.length,
						buffer);
			}
			position = position + fieldSetting.length;
			first = false;
		}
		arraycopy(this.lineBreakBytes, 0, buffer, position, this.lineBreakBytes.length);
	}

	private void arraycopy(final byte[] src, final int srcPos, final byte[] dest, final int destPos, final int length) {
		PaddingType.arraycopy(src, srcPos, dest, destPos, length);
	}

	protected boolean isLineBreak(final byte[] bytes, final int size) {
		if (this.lineBreakBytes.length == 0) {
			return false;
		}
		if (size != this.lineBreakBytes.length) {
			return false;
		}
		for (int i = 0; i < lineBreakBytes.length; i++) {
			if (bytes[i] != lineBreakBytes[i]) {
				return false;
			}
		}
		return true;
	}

	public String getLineBreak() {
		return lineBreak;
	}

	public void setLineBreak(final String lineBreak) {
		this.lineBreak = lineBreak;
	}

	public PaddingType getPaddingType() {
		return paddingType;
	}

	public void setPaddingType(final PaddingType paddingType) {
		this.paddingType = paddingType;
	}

	public String getPadding() {
		return padding;
	}

	public void setPadding(final String padding) {
		this.padding = padding;
	}

	protected Map<String, FixedByteLengthFieldSetting> getFixedByteLengthFieldMap() {
		return fixedByteLengthFieldMap;
	}

	protected FixedByteLengthFieldSetting[] getFixedByteLengthFields() {
		return fixedByteLengthFields;
	}

}
