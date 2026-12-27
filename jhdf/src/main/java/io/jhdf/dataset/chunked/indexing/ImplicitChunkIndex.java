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

import io.jhdf.ArithmeticUtils;
import io.jhdf.Utils;
import io.jhdf.dataset.chunked.Chunk;
import io.jhdf.dataset.chunked.DatasetInfo;

import java.util.AbstractCollection;
import java.util.Collection;
import java.util.Iterator;
import java.util.NoSuchElementException;

public class ImplicitChunkIndex implements ChunkIndex {

	private final int chunkSize;
	private final long[] datasetDimensions;
	private final long[] maxDimensions;
	private final int[] chunkDimensions;
	private final long baseAddress;

	public ImplicitChunkIndex(long baseAddress, DatasetInfo datasetInfo) {
		this.baseAddress = baseAddress;
		this.chunkSize = datasetInfo.getChunkSizeInBytes();
		this.datasetDimensions = datasetInfo.getDatasetDimensions();
		this.maxDimensions = datasetInfo.getMaxDimensions();
		this.chunkDimensions = datasetInfo.getChunkDimensions();
	}

	@Override
	public Collection<Chunk> getAllChunks() {
		final long totalChunks = Utils.totalChunks(datasetDimensions, chunkDimensions);
		return new AbstractCollection<Chunk>() {
			@Override
			public Iterator<Chunk> iterator() {
				return new Iterator<Chunk>() {
					private long index = 0;

					@Override
					public boolean hasNext() {
						return index < totalChunks;
					}

					@Override
					public Chunk next() {
						if (!hasNext()) {
							throw new NoSuchElementException();
						}
						long chunkIndex = index++;
						long[] chunkOffset = Utils.chunkIndexToChunkOffset(chunkIndex, chunkDimensions, datasetDimensions);
						long chunkAddress = ArithmeticUtils.addExact(baseAddress,
							ArithmeticUtils.multiplyExact(getStorageIndex(chunkOffset), (long) chunkSize));
						return new ChunkImpl(chunkAddress, chunkSize, chunkOffset);
					}
				};
			}

			@Override
			public int size() {
				return totalChunks > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) totalChunks;
			}

			@Override
			public boolean isEmpty() {
				return totalChunks == 0;
			}
		};
	}

	/**
	 * Storage is allocated for all the chunks of the maximum dimensions, in row-major order.
	 */
	private long getStorageIndex(long[] chunkOffset) {
		long storageIndex = 0;
		for (int i = 0; i < chunkOffset.length; i++) {
			final long maxChunksInDim = Utils.totalChunks(new long[]{maxDimensions[i]}, new int[]{chunkDimensions[i]});
			storageIndex = ArithmeticUtils.addExact(ArithmeticUtils.multiplyExact(storageIndex, maxChunksInDim),
				chunkOffset[i] / chunkDimensions[i]);
		}
		return storageIndex;
	}

}
