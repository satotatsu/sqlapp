package com.sqlapp.data.schemas.properties;

/** Optional table storage metadata. Null means unspecified. */
public interface StorageManagementProperty<T> {
	String getStorageManagement();

	T setStorageManagement(String value);
}
