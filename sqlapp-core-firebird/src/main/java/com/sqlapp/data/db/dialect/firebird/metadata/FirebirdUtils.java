/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-firebird.
 *
 * sqlapp-core-firebird is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-firebird is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-firebird.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.firebird.metadata;

import static com.sqlapp.data.db.datatype.DataType.BIGINT;
import static com.sqlapp.data.db.datatype.DataType.BLOB;
import static com.sqlapp.data.db.datatype.DataType.CHAR;
import static com.sqlapp.data.db.datatype.DataType.CLOB;
import static com.sqlapp.data.db.datatype.DataType.DATE;
import static com.sqlapp.data.db.datatype.DataType.DECIMAL;
import static com.sqlapp.data.db.datatype.DataType.DOUBLE;
import static com.sqlapp.data.db.datatype.DataType.REAL;
import static com.sqlapp.data.db.datatype.DataType.INT;
import static com.sqlapp.data.db.datatype.DataType.NUMERIC;
import static com.sqlapp.data.db.datatype.DataType.SMALLINT;
import static com.sqlapp.data.db.datatype.DataType.TIME;
import static com.sqlapp.data.db.datatype.DataType.TIMESTAMP;
import static com.sqlapp.data.db.datatype.DataType.VARCHAR;
import static com.sqlapp.util.CommonUtils.isEmpty;
import static com.sqlapp.util.CommonUtils.upperMap;
import static com.sqlapp.util.StringUtils.getGroupString;

import java.util.Map;
import java.util.regex.Pattern;

import com.sqlapp.data.schemas.AbstractColumn;

public class FirebirdUtils {
	private FirebirdUtils() {
	}

	private static final Pattern defaultPattern = Pattern.compile("\\s*DEFAULT\\s+(.*?)\\s*",
			Pattern.CASE_INSENSITIVE + Pattern.DOTALL);

	/**
	 * Firebirdのデフォルト制約を一般的な式に変換して設定
	 * 
	 * @param column
	 * @param condition
	 */
	public static void setDefaultConstraint(AbstractColumn<?> column, String condition) {
		if (isEmpty(condition)) {
			return;
		}
		String val = getGroupString(defaultPattern, condition, 1);
		if (val == null) {
			return;
		}
		column.setDefaultValue(val);
	}

	/**
	 * Firebirdのチェック条件を一般的な式に変換します
	 * 
	 * @param checkConstraintSource
	 */
	public static String convertCheckConstraint(String checkConstraintSource) {
		if (isEmpty(checkConstraintSource)) {
			return checkConstraintSource;
		}
		String val = getGroupString(CHECK_PATTERN, checkConstraintSource, 1);
		return val;
	}

	/**
	 * Replaces the domain keyword {@code VALUE} with a column reference. Only the
	 * whole word is replaced, outside string literals and quoted identifiers, so
	 * {@code MAX_VALUE}, {@code 'VALUE'} and {@code "VALUE"} are kept. The
	 * replacement is inserted literally ({@code $} in Firebird names is allowed).
	 *
	 * @param condition domain check condition
	 * @param column    column reference to insert
	 * @return the condition for the column
	 */
	public static String replaceValueKeyword(String condition, String column) {
		if (condition == null) {
			return null;
		}
		final StringBuilder result = new StringBuilder(condition.length() + column.length());
		final int length = condition.length();
		int i = 0;
		while (i < length) {
			final char c = condition.charAt(i);
			if (c == '\'' || c == '"') {
				int end = i + 1;
				while (end < length) {
					if (condition.charAt(end) == c) {
						if (end + 1 < length && condition.charAt(end + 1) == c) {
							end += 2;
							continue;
						}
						break;
					}
					end++;
				}
				end = Math.min(end + 1, length);
				result.append(condition, i, end);
				i = end;
			} else if (isIdentifierPart(c)) {
				int end = i + 1;
				while (end < length && isIdentifierPart(condition.charAt(end)))
					end++;
				final String word = condition.substring(i, end);
				result.append("VALUE".equalsIgnoreCase(word) ? column : word);
				i = end;
			} else {
				result.append(c);
				i++;
			}
		}
		return result.toString();
	}

	private static boolean isIdentifierPart(char c) {
		return Character.isLetterOrDigit(c) || c == '_' || c == '$';
	}

	private static final Pattern CHECK_PATTERN = Pattern.compile("\\s*CHECK\\s*[(](.*)[)]\\s*",
			Pattern.CASE_INSENSITIVE + Pattern.MULTILINE + Pattern.DOTALL);

	private static final Map<String, String> PRIV_CACHE = upperMap();
	static {
		PRIV_CACHE.put("S", "SELECT");
		PRIV_CACHE.put("I", "INSERT");
		PRIV_CACHE.put("U", "UPDATE");
		PRIV_CACHE.put("X", "EXECUTE");
		PRIV_CACHE.put("D", "DELETE");
		PRIV_CACHE.put("R", "REFERENCES");
		PRIV_CACHE.put("A", "ALL");
		PRIV_CACHE.put("G", "USAGE");
	}

	protected static String getPrivilege(String priv) {
		String privilege = PRIV_CACHE.get(priv);
		if (privilege != null) {
			return privilege;
		}
		return priv;
	}

	/**
	 * CHAR/VARCHAR with CHARACTER SET OCTETS hold bytes, not text: they are
	 * BINARY/VARBINARY (Firebird 4.0 names them so). Call after the character set
	 * and length are set. The character set and collation are dropped because
	 * OCTETS has only its own collation, which the binary type implies.
	 *
	 * @param column column, domain or routine argument
	 */
	public static void setBinaryIfOctets(AbstractColumn<?> column) {
		String characterSet = column.getCharacterSet() == null ? null : column.getCharacterSet().trim();
		if (!"OCTETS".equalsIgnoreCase(characterSet))
			return;
		if (column.getDataType() == CHAR) {
			column.setDataType(com.sqlapp.data.db.datatype.DataType.BINARY).setDataTypeName("BINARY");
		} else if (column.getDataType() == VARCHAR) {
			column.setDataType(com.sqlapp.data.db.datatype.DataType.VARBINARY).setDataTypeName("VARBINARY");
		} else {
			return;
		}
		// A binary type has no character set or collation; the only OCTETS
		// collation is implied. (Changing the data type may already clear them.)
		column.setCharacterSet(null);
		column.setCollation(null);
		column.getSpecifics().remove("firebird.column.collationId");
		column.getSpecifics().remove("firebird.domain.collationId");
	}

	/**
	 * Firebirdのデータ型をTYPEとSUBTYPEから設定する
	 * 
	 * @param column
	 * @param type          Firebirdのデータ型を表す整数
	 * @param subType       Firebirdのデータ型の詳細を表す整数
	 * @param length
	 * @param precision
	 * @param scale
	 * @param segmentLength BLOBでSEGMENT_SIZEを指定した場合の値
	 */
	public static void setDbType(AbstractColumn<?> column, int type, int subType, int length, int precision, int scale,
			int segmentLength) {
		column.setLength(0);
		column.setOctetLength(0);
		column.setScale(0);
		if ((type == 7 || type == 8 || type == 16 || type == 26) && (subType == 1 || subType == 2)) {
			column.setDataType(subType == 1 ? NUMERIC : DECIMAL);
			column.setDataTypeName(subType == 1 ? "NUMERIC" : "DECIMAL");
			column.setLength(precision);
			column.setScale(Math.abs(scale));
			column.setOctetLength(length);
			return;
		}
		switch (type) {
		case 24:// DECFLOAT(16), 4.0+
		case 25:// DECFLOAT(34), 4.0+
			column.setDataType(com.sqlapp.data.db.datatype.DataType.DECIMALFLOAT);
			column.setDataTypeName("DECFLOAT");
			column.setLength(type == 24 ? 16 : 34);
			column.setOctetLength(length);
			break;
		case 26:// INT128, 4.0+
			column.setDataType(DECIMAL);
			column.setDataTypeName("INT128");
			column.setLength(38);
			column.setOctetLength(length);
			break;
		case 28:// TIME WITH TIME ZONE, 4.0+
		case 29:// TIMESTAMP WITH TIME ZONE, 4.0+
			column.setDataType(type == 28 ? com.sqlapp.data.db.datatype.DataType.TIME_WITH_TIMEZONE
					: com.sqlapp.data.db.datatype.DataType.TIMESTAMP_WITH_TIMEZONE);
			column.setDataTypeName(type == 28 ? "TIME WITH TIME ZONE" : "TIMESTAMP WITH TIME ZONE");
			column.setOctetLength(length);
			break;
		case 23:// BOOLEAN (3.0+)
			column.setDataType(com.sqlapp.data.db.datatype.DataType.BOOLEAN);
			column.setDataTypeName("BOOLEAN");
			column.setOctetLength(length);
			break;
		case 45:// legacy UDF BLOB descriptor
			column.setDataType(BLOB).setDataTypeName("BLOB");
			break;
		case 7:// SHORT
			column.setDataTypeName("SMALLINT");
			column.setDataType(SMALLINT);
			column.setOctetLength(2);
			break;
		case 8:// LONG
			column.setDataTypeName("INTEGER");
			column.setDataType(INT);
			column.setOctetLength(4);
			break;
		case 10:// FLOAT
			column.setDataTypeName("FLOAT");
			column.setDataType(REAL);
			column.setOctetLength(4);
			break;
		case 12:// DATE
			column.setDataTypeName("DATE");
			column.setDataType(DATE);
			column.setOctetLength(length);
			break;
		case 13:// TIME
			column.setDataTypeName("TIME");
			column.setDataType(TIME);
			column.setOctetLength(length);
			break;
		case 14:// TEXT
			column.setDataTypeName("CHAR");
			column.setDataType(CHAR);
			column.setLength(length);
			column.setOctetLength(length);
			break;
		case 16:// INT64
			switch (subType) {
			case 1:// NUMERIC
				column.setDataTypeName("NUMERIC");
				column.setDataType(NUMERIC);
				column.setLength(precision);
				column.setScale(scale);
				break;
			case 2:// DECIMAL
				column.setDataTypeName("DECIMAL");
				column.setDataType(DECIMAL);
				column.setLength(precision);
				column.setScale(scale);
				break;
			default:// 0
				column.setDataTypeName("BIGINT");
				column.setDataType(BIGINT);
				column.setOctetLength(length);
				break;
			}
			break;
		case 27:// DOUBLE
			column.setDataTypeName("DOUBLE PRECISION");
			column.setDataType(DOUBLE);
			column.setOctetLength(length);
			break;
		case 35:// TIMESTAMP
			column.setDataTypeName("TIMESTAMP");
			column.setDataType(TIMESTAMP);
			column.setOctetLength(length);
			break;
		case 37:// VARYING
			column.setDataTypeName("VARCHAR");
			column.setDataType(VARCHAR);
			column.setLength(length);
			column.setOctetLength(length);
			break;
		case 261:// BLOB
			if (segmentLength > 0)
				column.getSpecifics().put(com.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder.BLOB_SEGMENT_SIZE,
						Integer.toString(segmentLength));
			switch (subType) {
			// BLOBs have no declared length; the segment size is a buffer hint kept in
			// specifics and must not become a length that truncates on migration.
			case 0:// BLOB
				column.setDataTypeName("BLOB SUB_TYPE BINARY");
				column.setDataType(BLOB);
				column.setLength((Long) null);
				column.setOctetLength((Long) null);
				break;
			case 1:// CLOB
				column.setDataTypeName("BLOB SUB_TYPE TEXT");
				column.setDataType(CLOB);
				column.setLength((Long) null);
				column.setOctetLength((Long) null);
				break;
			default:
				// Other subtypes (BLR, ACL, user-defined filters, ...) hold bytes; the
				// subtype is kept so the column is recreated with it.
				column.setDataTypeName("BLOB SUB_TYPE " + subType);
				column.setDataType(BLOB);
				column.setLength((Long) null);
				column.setOctetLength((Long) null);
				column.getSpecifics().put(com.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder.BLOB_SUB_TYPE,
						Integer.toString(subType));
				break;
			}
			break;
		case 40:// CSTRING (legacy UDF arguments)
			column.setDataTypeName("CSTRING");
			column.setDataType(VARCHAR);
			column.setLength(length);
			column.setOctetLength(length);
			break;
		case 9:// QUAD: reserved, never creatable
			column.setDataTypeName("QUAD");
			column.setDataType(com.sqlapp.data.db.datatype.DataType.OTHER);
			break;
		default:
			// Keep the catalog code visible instead of leaving the type unset.
			column.setDataTypeName("UNKNOWN FIELD_TYPE " + type);
			column.setDataType(com.sqlapp.data.db.datatype.DataType.OTHER);
		}
		// column.setDataType(Dialect.getClassByJdbc(column.getSqlType()));
	}
}
