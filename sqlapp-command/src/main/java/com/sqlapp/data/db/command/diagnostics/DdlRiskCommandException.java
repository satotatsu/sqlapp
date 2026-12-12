/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.schemas.diagnostics.DdlRiskResult;
import com.sqlapp.exceptions.CommandException;

/**
 * Failure of {@link DiagnoseDdlRiskCommand}. {@link FailureKind#POLICY_FAILED}
 * means that the diagnostics completed and the reports were written; the result
 * is available. Every other kind is an execution failure.
 */
public class DdlRiskCommandException extends CommandException {
	private static final long serialVersionUID = 1L;

	private final FailureKind failureKind;
	private final transient DdlRiskResult result;

	public DdlRiskCommandException(final FailureKind failureKind, final String message, final DdlRiskResult result,
			final Throwable cause) {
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
	public DdlRiskResult getResult() {
		return result;
	}
}
