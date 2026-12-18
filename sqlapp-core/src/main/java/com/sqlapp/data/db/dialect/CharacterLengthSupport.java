/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect;

/**
 * How a dialect keeps a character column length that counts characters
 * ({@link com.sqlapp.data.schemas.CharacterSemantics#Char}), such as Oracle
 * {@code VARCHAR2(10 CHAR)}.
 *
 * @see Dialect#getCharacterLengthSupport(com.sqlapp.data.db.datatype.DataType)
 * @see CharacterLengths
 */
public enum CharacterLengthSupport {
	/**
	 * A length declared without a unit already counts characters, for example
	 * PostgreSQL and MySQL {@code VARCHAR(10)}.
	 */
	CHARACTERS,
	/**
	 * The type declaration carries the length unit, for example Oracle
	 * {@code VARCHAR2(10 CHAR)} and Db2 {@code VARCHAR(10 CODEUNITS32)}.
	 */
	DECLARED_UNIT,
	/**
	 * Lengths of {@code CHAR} and {@code VARCHAR} count bytes, but the national
	 * character types count characters, for example SQL Server
	 * {@code NVARCHAR(10)}.
	 */
	NATIONAL_TYPES,
	/**
	 * Lengths count bytes and no type of the dialect counts characters, for
	 * example Vertica {@code VARCHAR(10)}.
	 */
	BYTES,
	/** The length unit of the dialect is not known. */
	UNKNOWN
}
