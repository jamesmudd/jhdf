/*
 * This file is part of jHDF. A pure Java library for accessing HDF5 files.
 *
 * https://jhdf.io
 *
 * Copyright (c) 2026 James Mudd
 *
 * MIT License see 'LICENSE' file
 */
package io.jhdf.dataset.chunked;

import org.apache.commons.lang3.ArrayUtils;

/**
 * Data class for passing dataset information
 *
 * @author James Mudd
 */
public class DatasetInfo {

	private final int chunkSizeInBytes;
	private final long[] datasetDimensions;
	private final long[] maxDimensions;
	private final int[] chunkDimensions;

	/**
	 * Creates info for a dataset which can't be resized i.e. its maximum dimensions are its current dimensions.
	 */
	public DatasetInfo(int chunkSizeInBytes, long[] datasetDimensions, int[] chunkDimensions) {
		this(chunkSizeInBytes, datasetDimensions, datasetDimensions, chunkDimensions);
	}

	public DatasetInfo(int chunkSizeInBytes, long[] datasetDimensions, long[] maxDimensions, int[] chunkDimensions) {
		this.chunkSizeInBytes = chunkSizeInBytes;
		this.datasetDimensions = ArrayUtils.clone(datasetDimensions);
		this.maxDimensions = ArrayUtils.clone(maxDimensions);
		this.chunkDimensions = ArrayUtils.clone(chunkDimensions);
	}

	public int getChunkSizeInBytes() {
		return chunkSizeInBytes;
	}

	public long[] getDatasetDimensions() {
		return ArrayUtils.clone(datasetDimensions);
	}

	/**
	 * Gets the maximum dimensions of the dataset. Unlimited dimensions are -1.
	 *
	 * @return the maximum dimensions
	 */
	public long[] getMaxDimensions() {
		return ArrayUtils.clone(maxDimensions);
	}

	public int[] getChunkDimensions() {
		return ArrayUtils.clone(chunkDimensions);
	}
}
