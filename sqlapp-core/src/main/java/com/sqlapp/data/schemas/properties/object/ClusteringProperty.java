/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.properties.object;

import com.sqlapp.data.schemas.Clustering;

public interface ClusteringProperty<T> {
	Clustering getClustering();

	T setClustering(Clustering value);
}
