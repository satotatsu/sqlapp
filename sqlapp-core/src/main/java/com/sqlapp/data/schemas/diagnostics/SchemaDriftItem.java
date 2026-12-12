/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;
import java.util.Objects;

import com.sqlapp.data.diagnostics.DiagnosticScope;
import com.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * One compared object. In-scope items are evaluated by the rules; out-of-scope
 * items record that an object exists or differs without judging it.
 *
 * @param itemId              item ID, unique within a result
 * @param kind                relation between the sides
 * @param target              structured target, named as in the expected input
 *                            when the object is there
 * @param actualTarget        target in the actual input when it differs from
 *                            {@code target}, otherwise {@code null}
 * @param scope               coverage
 * @param outOfScopeReason    reason, only for out-of-scope items
 * @param differingProperties names of the differing properties
 * @param note                optional explanation
 */
public record SchemaDriftItem(String itemId, SchemaDriftItemKind kind, DiagnosticTarget target,
		DiagnosticTarget actualTarget, DiagnosticScope scope, OutOfScopeReason outOfScopeReason,
		List<String> differingProperties, String note) {

	public SchemaDriftItem {
		Objects.requireNonNull(itemId, "itemId");
		Objects.requireNonNull(kind, "kind");
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(scope, "scope");
		differingProperties = List.copyOf(differingProperties);
		if ((scope == DiagnosticScope.OUT_OF_SCOPE) != (outOfScopeReason != null)) {
			throw new IllegalArgumentException(
					"An out-of-scope item requires a reason, an in-scope item has none: " + itemId);
		}
	}
}
