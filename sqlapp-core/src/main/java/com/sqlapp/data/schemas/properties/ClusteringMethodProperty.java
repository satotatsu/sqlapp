/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.properties;

import com.sqlapp.data.schemas.ClusteringMethod;

public interface ClusteringMethodProperty<T> {
	ClusteringMethod getClusteringMethod();

	T setClusteringMethod(ClusteringMethod value);
}
