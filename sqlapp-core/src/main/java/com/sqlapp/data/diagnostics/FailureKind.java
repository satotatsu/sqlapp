/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

/** Why a diagnostic run did not succeed. */
public enum FailureKind {
	/** The diagnostics completed and the policy failed. */
	POLICY_FAILED,
	/** The configuration or policy is invalid. */
	CONFIGURATION_ERROR,
	/** An input could not be read or resolved, for example a broken XML file. */
	INPUT_ERROR,
	/**
	 * A live-data check could not run, for example because the connection failed
	 * or a table does not exist in the connected database.
	 */
	DATABASE_ERROR,
	/** A report could not be written. */
	IO_ERROR,
	/** An unexpected internal error. */
	INTERNAL_ERROR
}
