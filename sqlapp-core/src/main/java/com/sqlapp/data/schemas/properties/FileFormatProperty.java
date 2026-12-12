package com.sqlapp.data.schemas.properties;

/** Optional table storage metadata. Null means unspecified. */
public interface FileFormatProperty<T> {
	String getFileFormat();

	T setFileFormat(String value);
}
