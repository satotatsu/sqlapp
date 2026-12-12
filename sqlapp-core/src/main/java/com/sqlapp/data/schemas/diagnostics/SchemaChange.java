/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;
import java.util.Objects;

import com.sqlapp.data.diagnostics.DiagnosticScope;
import com.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * One structural change taken from the schema diff, with the full identities of
 * both sides. An out-of-scope change is kept with its reason instead of being
 * dropped.
 *
 * @param changeId          ID unique within a result
 * @param kind              kind of change
 * @param target            identity after the change, or before it for a drop
 * @param previousTarget    identity before the change when it differs,
 *                          otherwise {@code null}
 * @param scope             whether the change was diagnosed
 * @param outOfScopeReason  reason for OUT_OF_SCOPE, otherwise {@code null}
 * @param changedProperties names of the changed properties of a modification
 * @param before            short description before the change, or {@code null}
 * @param after             short description after the change, or {@code null}
 * @param note              additional explanation, or {@code null}
 */
public record SchemaChange(String changeId, SchemaChangeKind kind, DiagnosticTarget target,
		DiagnosticTarget previousTarget, DiagnosticScope scope, OutOfScopeReason outOfScopeReason,
		List<String> changedProperties, String before, String after, String note, RenameSource renameSource) {
	public SchemaChange {
		Objects.requireNonNull(changeId, "changeId");
		Objects.requireNonNull(kind, "kind");
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(scope, "scope");
		changedProperties = List.copyOf(changedProperties);
		if ((scope == DiagnosticScope.OUT_OF_SCOPE) != (outOfScopeReason != null)) {
			throw new IllegalArgumentException(
					"An out-of-scope change requires a reason, an in-scope change has none: " + changeId);
		}
		if ((kind == SchemaChangeKind.RENAME_COLUMN) != (renameSource != null)) {
			throw new IllegalArgumentException("A rename needs its source and no other change has one: " + changeId);
		}
	}
}
