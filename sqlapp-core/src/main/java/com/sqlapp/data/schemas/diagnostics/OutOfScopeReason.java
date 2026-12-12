/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

/** Why a change was not diagnosed. An out-of-scope change is not a pass. */
public enum OutOfScopeReason {
	/**
	 * A new table has no existing rows, so the data-dependent rules do not apply.
	 */
	NEW_OBJECT,
	/** No rule of the ruleset applies to this kind of change. */
	NO_APPLICABLE_RULE,
	/**
	 * A data-dependent rule is planned but not implemented, for example CHECK or
	 * FOREIGN KEY.
	 */
	RULE_NOT_IMPLEMENTED,
	/** The object type is not diagnosed, for example a view or a sequence. */
	UNSUPPORTED_OBJECT_TYPE
}
