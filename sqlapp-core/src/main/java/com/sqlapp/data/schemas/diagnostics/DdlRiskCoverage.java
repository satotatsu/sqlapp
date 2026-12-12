/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;

import com.sqlapp.data.diagnostics.VerificationStatus;
import com.sqlapp.data.schemas.ColumnRenameDetection;

/**
 * What the diagnostics did not check. Everything listed here is outside the
 * result, whatever the outcomes say.
 *
 * @param sqlFilesNotAnalyzed   hand-written SQL files that were listed but not
 *                              analyzed
 * @param handwrittenSqlStatus  NOT_CHECKED_NONE_LISTED or NOT_ANALYZED
 * @param uncheckedCategories   risk categories no rule of this release checks
 * @param inputNotes            caller statements and fixed caveats about input
 *                              completeness
 * @param liveDataVerification  combined live-data verification of the checked
 *                              findings; NOT_PERFORMED without a connection
 * @param columnRenameDetection whether the schema diff inferred column renames
 */
public record DdlRiskCoverage(List<String> sqlFilesNotAnalyzed, String handwrittenSqlStatus,
		List<String> uncheckedCategories, List<String> inputNotes, VerificationStatus liveDataVerification,
		ColumnRenameDetection columnRenameDetection) {
	/** Product-specific risks that the generic rules do not check. */
	public static final List<String> UNCHECKED_CATEGORIES = List.of("LOCKING", "TABLE_REWRITE", "ONLINE_DDL",
			"IMPLICIT_COMMIT", "CHECK_CONSTRAINT_ADDITION", "FOREIGN_KEY_ADDITION", "LIVE_DATA");
	/** Fixed caveat about Schema XML inputs. */
	public static final String COMPLETENESS_NOTE = "A Schema XML file does not prove that the whole database was "
			+ "extracted; an object missing from the after input is diagnosed as dropped.";

	/** Unchecked categories when the live-data checks ran. */
	public static final List<String> UNCHECKED_CATEGORIES_WITH_LIVE_DATA = UNCHECKED_CATEGORIES.stream()
			.filter(category -> !"LIVE_DATA".equals(category)).toList();

	public DdlRiskCoverage {
		sqlFilesNotAnalyzed = List.copyOf(sqlFilesNotAnalyzed);
		uncheckedCategories = List.copyOf(uncheckedCategories);
		inputNotes = List.copyOf(inputNotes);
	}
}
