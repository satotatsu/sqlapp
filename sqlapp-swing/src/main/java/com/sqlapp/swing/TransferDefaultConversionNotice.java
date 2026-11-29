/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.swing;

import java.util.List;
import com.sqlapp.data.db.command.migration.transfer.TransferSchemaChangeChecks;

/**
 * Recorded DEFAULT conversion guidance; counts coded warnings only.
 */
final class TransferDefaultConversionNotice {
	private TransferDefaultConversionNotice() {
	}

	static void append(StringBuilder text, List<String> warnings) {
		final long open = warnings.stream()
				.filter(warning -> warning.startsWith(TransferSchemaChangeChecks.DEFAULT_UNRESOLVED)).count();
		final long converted = warnings.stream()
				.filter(warning -> warning.startsWith(TransferSchemaChangeChecks.DEFAULT_CONVERTED)).count();
		if (open == 0 && converted == 0)
			return;
		text.append("\nColumn DEFAULT findings: ").append(open).append(" open, ").append(converted)
				.append(" converted with notes.\n");
		if (open > 0)
			text.append("Open DEFAULTs were omitted from the target definition. Copied rows supply these columns; ")
					.append("before cutover, map them in defaultConversion.expressions or functions, set a replacement or removal in defaultConversion.columns, or correct the target. ")
					.append("See Column defaults and Warnings (Target / Column defaults).\n");
		else
			text.append(
					"Translated DEFAULTs may differ in time zone, evaluation point or precision; see Column defaults.\n");
	}
}
