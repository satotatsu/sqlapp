/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.schemas.diagnostics.SchemaDriftResult;
import com.sqlapp.exceptions.CommandException;

/**
 * Failure of {@link CheckSchemaDriftCommand}. {@link FailureKind#POLICY_FAILED}
 * means that the check completed and the reports were written; the result is
 * available. Every other kind is an execution failure.
 */
public class SchemaDriftCommandException extends CommandException {
	private static final long serialVersionUID = 1L;

	private final FailureKind failureKind;
	private final transient SchemaDriftResult result;

	public SchemaDriftCommandException(final FailureKind failureKind, final String message,
			final SchemaDriftResult result, final Throwable cause) {
		super(message, cause);
		this.failureKind = failureKind;
		this.result = result;
	}

	public FailureKind getFailureKind() {
		return failureKind;
	}

	/**
	 * @return the result of a completed run, or {@code null} for an execution
	 *         failure
	 */
	public SchemaDriftResult getResult() {
		return result;
	}
}
