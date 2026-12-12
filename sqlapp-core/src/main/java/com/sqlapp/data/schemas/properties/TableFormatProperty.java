package com.sqlapp.data.schemas.properties;

/** Optional table storage metadata. Null means unspecified. */
public interface TableFormatProperty<T> {
	String getTableFormat();

	T setTableFormat(String value);
}
