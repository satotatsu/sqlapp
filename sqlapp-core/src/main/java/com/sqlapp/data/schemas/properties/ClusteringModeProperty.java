/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.properties;

import com.sqlapp.data.schemas.ClusteringMode;

public interface ClusteringModeProperty<T> {
	ClusteringMode getClusteringMode();

	T setClusteringMode(ClusteringMode value);
}
