/*
 * This file is part of jHDF. A pure Java library for accessing HDF5 files.
 *
 * https://jhdf.io
 *
 * Copyright (c) 2026 James Mudd
 *
 * MIT License see 'LICENSE' file
 */
package io.jhdf.dataset.chunked.indexing;

import io.jhdf.Utils;
import io.jhdf.dataset.chunked.DatasetInfo;

/**
 * Converts between positions in the array based chunk indexes (fixed array, extensible array and implicit) and chunk
 * offsets in the dataset.
 * <p>
 * Chunks are numbered in row-major order over the <b>maximum</b> dimensions of the dataset, so the numbers don't change
 * when the dataset is resized. If there is an unlimited dimension it is treated as the slowest one, the order of the
 * other dimensions is unchanged.
 */
/* package */ class ArrayIndexLayout {

	private static final long UNLIMITED = -1L;

	private final int slowestDimension;
	private final long[] orderedMaxDimensions; // Slowest dimension first
	private final int[] orderedChunkDimensions; // Slowest dimension first

	/* package */ ArrayIndexLayout(DatasetInfo datasetInfo) {
		final long[] maxDimensions = datasetInfo.getMaxDimensions();
		final int[] chunkDimensions = datasetInfo.getChunkDimensions();

		int unlimitedDimension = 0;
		for (int i = 0; i < maxDimensions.length; i++) {
			if (maxDimensions[i] == UNLIMITED) {
				unlimitedDimension = i;
				break;
			}
		}
		slowestDimension = unlimitedDimension;

		// Move the slowest dimension to the front
		orderedMaxDimensions = maxDimensions.clone();
		System.arraycopy(maxDimensions, 0, orderedMaxDimensions, 1, slowestDimension);
		orderedMaxDimensions[0] = maxDimensions[slowestDimension];
		orderedChunkDimensions = chunkDimensions.clone();
		System.arraycopy(chunkDimensions, 0, orderedChunkDimensions, 1, slowestDimension);
		orderedChunkDimensions[0] = chunkDimensions[slowestDimension];
	}

	/**
	 * Gets the offset in the dataset of the chunk at an index in the array
	 *
	 * @param arrayIndex index of the chunk in the array
	 * @return the offset of the chunk in the dataset
	 */
	/* package */ long[] getChunkOffset(long arrayIndex) {
		final long[] orderedOffset = Utils.chunkIndexToChunkOffset(arrayIndex, orderedChunkDimensions, orderedMaxDimensions);
		final long[] chunkOffset = orderedOffset.clone();
		System.arraycopy(orderedOffset, 1, chunkOffset, 0, slowestDimension);
		chunkOffset[slowestDimension] = orderedOffset[0];
		return chunkOffset;
	}
}
