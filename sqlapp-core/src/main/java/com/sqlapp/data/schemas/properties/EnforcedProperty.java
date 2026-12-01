package com.sqlapp.data.schemas.properties;

/** Whether the database enforces a constraint; null means unknown. */
public interface EnforcedProperty<T> {

	Boolean getEnforced();

	T setEnforced(Boolean enforced);
}
