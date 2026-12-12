package com.sqlapp.data.schemas.properties;

/**
 * Derived external target catalog; null means relative or unidentified owner
 * catalog identity.
 */
public interface RelatedTableCatalogNameGetter {
	String getRelatedTableCatalogName();
}
