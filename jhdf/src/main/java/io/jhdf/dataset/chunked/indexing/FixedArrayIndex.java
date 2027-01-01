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
import io.jhdf.checksum.ChecksumUtils;
import io.jhdf.dataset.chunked.Chunk;
import io.jhdf.dataset.chunked.DatasetInfo;
import io.jhdf.exceptions.HdfException;
import io.jhdf.storage.HdfBackingStorage;
import org.apache.commons.lang3.concurrent.ConcurrentException;
import org.apache.commons.lang3.concurrent.LazyInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static io.jhdf.Constants.UNDEFINED_ADDRESS;

public class FixedArrayIndex implements ChunkIndex {

	private static final byte[] FIXED_ARRAY_HEADER_SIGNATURE = "FAHD".getBytes(StandardCharsets.US_ASCII);
	private static final byte[] FIXED_ARRAY_DATA_BLOCK_SIGNATURE = "FADB".getBytes(StandardCharsets.US_ASCII);

	private static final Logger logger = LoggerFactory.getLogger(FixedArrayIndex.class);

	private final long address;
	private final int unfilteredChunkSize;

	private final ArrayIndexLayout indexLayout;

	private final int clientId;
	private final int entrySize;
	private final int pageBits;
	private final int maxNumberOfEntries;
	private final long dataBlockAddress;
	private final int pages;
	private final int pageSize;

	private final FixedArrayDataBlockInitializer dataBlockInitializer;

	public FixedArrayIndex(HdfBackingStorage hdfBackingStorage, long address, DatasetInfo datasetInfo) {
		this.address = address;
		this.unfilteredChunkSize = datasetInfo.getChunkSizeInBytes();
		this.indexLayout = new ArrayIndexLayout(datasetInfo);

		final int headerSize = 12 + hdfBackingStorage.getSizeOfOffsets() + hdfBackingStorage.getSizeOfLengths();
		final ByteBuffer bb = hdfBackingStorage.readBufferFromAddress(address, headerSize);
		bb.mark();

		byte[] formatSignatureBytes = new byte[4];
		bb.get(formatSignatureBytes, 0, formatSignatureBytes.length);

		// Verify signature
		if (!Arrays.equals(FIXED_ARRAY_HEADER_SIGNATURE, formatSignatureBytes)) {
			throw new HdfException("Fixed array header signature 'FAHD' not matched, at address " + address);
		}

		// Version Number
		final byte version = bb.get();
		if (version != 0) {
			throw new HdfException("Unsupported fixed array index version detected. Version: " + version);
		}

		clientId = bb.get();
		entrySize = bb.get();
		pageBits = bb.get();

		maxNumberOfEntries = Utils.readBytesAsUnsignedInt(bb, hdfBackingStorage.getSizeOfLengths());
		pageSize = 1 << pageBits;
		pages = maxNumberOfEntries / pageSize + (maxNumberOfEntries % pageSize == 0 ? 0 : 1);

		dataBlockAddress = Utils.readBytesAsUnsignedLong(bb, hdfBackingStorage.getSizeOfOffsets());

		// Checksum
		ChecksumUtils.validateChecksumFromMark(bb);

		dataBlockInitializer = new FixedArrayDataBlockInitializer(hdfBackingStorage);
		logger.info("Read fixed array index header. pages=[{}], maxEntries=[{}]", pages, maxNumberOfEntries);
	}

	private class FixedArrayDataBlockInitializer extends LazyInitializer<FixedArrayDataBlock> {

		private final HdfBackingStorage hdfBackingStorage;

		public FixedArrayDataBlockInitializer(HdfBackingStorage hdfBackingStorage) {
			this.hdfBackingStorage = hdfBackingStorage;
		}

		@Override
		protected FixedArrayDataBlock initialize() {
			logger.info("Initializing data block");
			return new FixedArrayDataBlock(hdfBackingStorage, FixedArrayIndex.this.dataBlockAddress);
		}

	}

	private class FixedArrayDataBlock {

		private final List<Chunk> chunks = new ArrayList<>(maxNumberOfEntries);

		private FixedArrayDataBlock(HdfBackingStorage hdfBackingStorage, long address) {

			int pageBitmapBytes = ArithmeticUtils.toIntExact((pages + 7L) / 8);
			long headerSize = 6L + hdfBackingStorage.getSizeOfOffsets()
				+ (long) FixedArrayIndex.this.entrySize * FixedArrayIndex.this.maxNumberOfEntries + 4;
			if(pages > 1) {
				headerSize += pageBitmapBytes + (4L * pages);
			}
			final ByteBuffer bb = hdfBackingStorage.readBufferFromAddress(address, ArithmeticUtils.toIntExact(headerSize));
			bb.mark();

			byte[] formatSignatureBytes = new byte[4];
			bb.get(formatSignatureBytes, 0, formatSignatureBytes.length);

			// Verify signature
			if (!Arrays.equals(FIXED_ARRAY_DATA_BLOCK_SIGNATURE, formatSignatureBytes)) {
				throw new HdfException("Fixed array data block signature 'FADB' not matched, at address " + address);
			}

			// Version Number
			final byte version = bb.get();
			if (version != 0) {
				throw new HdfException("Unsupported fixed array data block version detected. Version: " + version);
			}

			final int dataBlockclientId = bb.get();
			if (dataBlockclientId != FixedArrayIndex.this.clientId) {
				throw new HdfException("Fixed array client ID mismatch. Possible file corruption detected");
			}

			final long headerAddress = Utils.readBytesAsUnsignedLong(bb, hdfBackingStorage.getSizeOfOffsets());
			if (headerAddress != FixedArrayIndex.this.address) {
				throw new HdfException("Fixed array data block header address missmatch");
			}

			if(pages > 1) {
				readPaged(hdfBackingStorage, pageBitmapBytes, bb, dataBlockclientId);
			} else {
				// Unpaged
				logger.info("Reading unpaged");
				if (dataBlockclientId == 0) { // Not filtered
					for (int i = 0; i < FixedArrayIndex.this.maxNumberOfEntries; i++) {
						readUnfiltered(hdfBackingStorage.getSizeOfOffsets(), bb, i);
					}
				} else if (dataBlockclientId == 1) { // Filtered
					for (int i = 0; i < FixedArrayIndex.this.maxNumberOfEntries; i++) {
						readFiltered(hdfBackingStorage, bb, i);
					}
				} else {
					throw new HdfException("Unrecognized client ID  = " + dataBlockclientId);
				}

				ChecksumUtils.validateChecksumFromMark(bb);
			}
		}

		private void readPaged(HdfBackingStorage hdfBackingStorage, int pageBitmapBytes, ByteBuffer bb, int dataBlockclientId) {
			logger.info("Reading paged");
			byte[] pageBitmap = new byte[pageBitmapBytes];
			bb.get(pageBitmap);

			ChecksumUtils.validateChecksumFromMark(bb);

			int chunkIndex = 0;
			for(int page = 0; page < pages; page++) {
				final int currentPageSize = getCurrentPageSize(page);

				if (!isPageInitialized(pageBitmap, page)) {
					// None of the chunks in this page have been written, so its contents are undefined
					bb.position(bb.position() + currentPageSize * FixedArrayIndex.this.entrySize + 4);
					bb.mark();
					chunkIndex += currentPageSize;
					continue;
				}

				if (dataBlockclientId == 0) { // Not filtered
					for (int i = 0; i < currentPageSize; i++) {
						readUnfiltered(hdfBackingStorage.getSizeOfOffsets(), bb, chunkIndex++);
					}
				} else if (dataBlockclientId == 1) { // Filtered
					for (int i = 0; i < currentPageSize; i++) {
						readFiltered(hdfBackingStorage, bb, chunkIndex++);
					}
				} else {
					throw new HdfException("Unrecognized client ID  = " + dataBlockclientId);
				}
				ChecksumUtils.validateChecksumFromMark(bb);
			}
		}

		private boolean isPageInitialized(byte[] pageBitmap, int page) {
			// The first page is the most significant bit
			return (pageBitmap[page / 8] & (0x80 >> (page % 8))) != 0;
		}

		private int getCurrentPageSize(int page) {
			final int currentPageSize;
			if(page == pages -1) {
				// last page so maybe not a full page
				int lastPageSize = FixedArrayIndex.this.maxNumberOfEntries % FixedArrayIndex.this.pageSize;
				if(lastPageSize == 0) {
					currentPageSize = FixedArrayIndex.this.pageSize;
				} else {
					currentPageSize = lastPageSize;
				}
			} else {
				currentPageSize = FixedArrayIndex.this.pageSize;
			}
			return currentPageSize;
		}

		private void readFiltered(HdfBackingStorage hdfBackingStorage, ByteBuffer bb, int i) {
			final long chunkAddress = Utils.readBytesAsUnsignedLong(bb, hdfBackingStorage.getSizeOfOffsets());
			final int chunkSizeInBytes = Utils.readBytesAsUnsignedInt(bb, FixedArrayIndex.this.entrySize - hdfBackingStorage.getSizeOfOffsets() - 4);
			final BitSet filterMask = BitSet.valueOf(new byte[]{bb.get(), bb.get(), bb.get(), bb.get()});

			if (chunkAddress != UNDEFINED_ADDRESS) { // Otherwise this chunk has not been written
				chunks.add(new ChunkImpl(chunkAddress, chunkSizeInBytes, indexLayout.getChunkOffset(i), filterMask));
			}
		}

		private void readUnfiltered(int sizeOfOffsets, ByteBuffer bb, int chunkIndex) {
			final long chunkAddress = Utils.readBytesAsUnsignedLong(bb, sizeOfOffsets);
			if (chunkAddress != UNDEFINED_ADDRESS) { // Otherwise this chunk has not been written
				chunks.add(new ChunkImpl(chunkAddress, FixedArrayIndex.this.unfilteredChunkSize, indexLayout.getChunkOffset(chunkIndex)));
			}
		}
	}

	@Override
	public Collection<Chunk> getAllChunks() {
		if (dataBlockAddress == UNDEFINED_ADDRESS) {
			// There is no data block if no chunk has been added to the index
			return Collections.emptyList();
		}
		try {
			return this.dataBlockInitializer.get().chunks;
		} catch (ConcurrentException e) {
			throw new HdfException("Error initializing data block", e);
		}
	}
}
