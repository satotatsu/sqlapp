/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package com.sqlapp.data.db.command.migration.transfer;

import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.dialect.CharacterLengths;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.CharacterSemantics;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/**
 * Keeps character-counted lengths, such as Oracle {@code VARCHAR2(10 CHAR)},
 * when the planned target tables are created on another product: SQL Server
 * gets {@code NVARCHAR(10)}, Db2 {@code VARCHAR(10 CODEUNITS32)}, and a
 * PostgreSQL {@code varchar(10)} becomes {@code VARCHAR2(10 CHAR)} on Oracle.
 * Targets whose lengths count bytes keep the type and are reported.
 *
 * @see CharacterLengths
 */
final class TransferCharacterLengths {

	private TransferCharacterLengths() {
	}

	/**
	 * Converts the columns of the planned target tables in place.
	 *
	 * @param sourceDialect product that read the source, or {@code null} when
	 *                      unknown (only units recorded in the Schema are used)
	 * @param targetDialect target product
	 * @param tasks         selected tasks, for the source tables
	 * @param targets       planned target tables by source table name
	 * @param policy        compatibility policy for the findings
	 * @param warnings      receives the findings
	 */
	static void apply(final Dialect sourceDialect, final Dialect targetDialect,
			final List<TransferSchemaPreparation.Selection> tasks, final Map<String, Table> targets,
			final TransferJobConfiguration.CompatibilityPolicy policy, final List<String> warnings) {
		if (sourceDialect != null && sourceDialect.getProductName() != null
				&& sourceDialect.getProductName().equals(targetDialect.getProductName())) {
			return;
		}
		for (final var task : tasks) {
			final Table table = targets.get(task.getEffectiveSourceTable().getName());
			if (table == null) {
				continue;
			}
			for (final Column column : table.getColumns()) {
				if (!CharacterLengths.applies(column.getDataType())) {
					continue;
				}
				// The planned table is a copy: units inherited from the source schema or
				// catalog are read from the source tables.
				final CharacterSemantics unit = unit(sourceDialect, column, task.originalSourceTable(),
						task.getEffectiveSourceTable());
				if (unit != null && column.getCharacterSemantics() == null) {
					column.setCharacterSemantics(unit);
				}
				final var result = CharacterLengths.convert(column, sourceDialect, targetDialect);
				if (result.reported()) {
					TransferSchemaPreparation.compatibility(policy, warnings,
							TransferSchemaChangeChecks.CHARACTER_LENGTH + " Table " + table.getName() + ", column "
									+ column.getName() + ": " + result.message());
				}
			}
		}
	}

	private static CharacterSemantics unit(final Dialect sourceDialect, final Column column, final Table... sources) {
		for (final Table source : sources) {
			final Column original = source == null ? null : source.getColumns().get(column.getName());
			if (original != null && original.getDataType() == column.getDataType()) {
				final var unit = CharacterLengths.semantics(original, sourceDialect);
				if (unit != null) {
					return unit;
				}
			}
		}
		return CharacterLengths.semantics(column, sourceDialect);
	}
}
