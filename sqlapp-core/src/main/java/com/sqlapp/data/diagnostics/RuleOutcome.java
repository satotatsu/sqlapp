/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

/**
 * Outcome of one rule evaluated against one in-scope change.
 * {@link #NO_RISK_DETECTED} means only that the recorded rule found nothing
 * under the recorded input conditions; it is not a safety guarantee.
 */
public enum RuleOutcome {
	RISK_DETECTED, NO_RISK_DETECTED, INDETERMINATE
}
