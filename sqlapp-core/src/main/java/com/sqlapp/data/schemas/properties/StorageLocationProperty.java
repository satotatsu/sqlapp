package com.sqlapp.data.schemas.properties;

/** Optional table storage metadata. Null means unspecified. */
public interface StorageLocationProperty<T> {
	String getStorageLocation();

	T setStorageLocation(String value);
}
