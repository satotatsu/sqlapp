/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

/**
 * State of a verification such as a live data check. NOT_PERFORMED is never a
 * pass.
 */
public enum VerificationStatus {
	NOT_PERFORMED, PASSED, FAILED, INDETERMINATE
}
