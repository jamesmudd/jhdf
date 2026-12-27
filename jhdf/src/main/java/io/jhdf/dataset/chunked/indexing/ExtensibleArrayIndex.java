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
import io.jhdf.exceptions.UnsupportedHdfException;
import io.jhdf.storage.HdfBackingStorage;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.List;

import static io.jhdf.Constants.UNDEFINED_ADDRESS;
import static io.jhdf.Utils.readBytesAsUnsignedLong;
import static java.nio.charset.StandardCharsets.US_ASCII;

/**
 * Extensible Array Chunk Index
 * <p>
 * This was added to allow for more efficient indexing of chunks for datasets with only one unlimited dimension.
 * <p>
 * More info on how extensible arrays work can be found at https://bitbucket.hdfgroup.org/projects/HDFFV/repos/hdf5doc/browse/projects/1_10_alpha/ReviseChunks/skip_lists
 * </p>
 * https://support.hdfgroup.org/HDF5/doc/H5.format.html#ExtensibleArray
 *
 * @author James Mudd
 */
public class ExtensibleArrayIndex implements ChunkIndex {

	private static final byte[] EXTENSIBLE_ARRAY_HEADER_SIGNATURE = "EAHD".getBytes(US_ASCII);
	private static final byte[] EXTENSIBLE_ARRAY_INDEX_BLOCK_SIGNATURE = "EAIB".getBytes(US_ASCII);
	private static final byte[] EXTENSIBLE_ARRAY_DATA_BLOCK_SIGNATURE = "EADB".getBytes(US_ASCII);
	private static final byte[] EXTENSIBLE_ARRAY_SECONDARY_BLOCK_SIGNATURE = "EASB".getBytes(US_ASCII);

	private final long headerAddress;
	private final int clientId;
	private final boolean filtered; // If the chunks have filters applied
	private final int numberOfElementsInIndexBlock;
	private final int maxIndexSet; // All chunks from this index on have not been written
	private final int numberOfSecondaryBlockAddresses;
	private final int blockOffsetSize;
	private final int dataBlockSize;
	private final int secondaryBlockSize;

	private final List<Chunk> chunks;
	private final int unfilteredChunkSize;
	private final ArrayIndexLayout indexLayout;

	private final int minNumberOfElementsInDataBlock;
	private final ExtensibleArrayCounter dataBlockElementCounter;
	private final int minNumberOfDataBlockPointers;
	private final ExtensibleArraySecondaryBlockPointerCounter secondaryBlockPointerCounter;
	private final int maxNumberOfElementsInDataBlockPageBits;
	private final int extensibleArrayElementSize;

	private long elementCounter = 0;

	public ExtensibleArrayIndex(HdfBackingStorage hdfBackingStorage, long address, DatasetInfo datasetInfo) {
		this.headerAddress = address;
		this.unfilteredChunkSize = datasetInfo.getChunkSizeInBytes();
		this.indexLayout = new ArrayIndexLayout(datasetInfo);

		final int headerSize = 16 + hdfBackingStorage.getSizeOfOffsets() + 6 * hdfBackingStorage.getSizeOfLengths();
		final ByteBuffer bb = hdfBackingStorage.readBufferFromAddress(address, headerSize);

		verifySignature(bb, EXTENSIBLE_ARRAY_HEADER_SIGNATURE);

		// Version Number
		final byte version = bb.get();
		if (version != 0) {
			throw new HdfException("Unsupported extensible array index version detected. Version: " + version);
		}

		clientId = bb.get();
		if (clientId == 0) {
			filtered = false;
		} else if (clientId == 1) {
			filtered = true;
		} else {
			throw new UnsupportedHdfException("Extensible array unsupported client ID: " + clientId);
		}

		extensibleArrayElementSize = bb.get();

		final int maxNumberOfElementsBits = bb.get();
		blockOffsetSize = maxNumberOfElementsBits / 8; // TODO round up?
		numberOfElementsInIndexBlock = bb.get();
		minNumberOfElementsInDataBlock = bb.get();
		dataBlockElementCounter = new ExtensibleArrayCounter(minNumberOfElementsInDataBlock);
		minNumberOfDataBlockPointers = bb.get();
		secondaryBlockPointerCounter = new ExtensibleArraySecondaryBlockPointerCounter(minNumberOfDataBlockPointers);
		maxNumberOfElementsInDataBlockPageBits = bb.get();

		// The first secondary blocks are not stored, their data block addresses are directly in the index block
		numberOfSecondaryBlockAddresses = 1 + maxNumberOfElementsBits - log2(minNumberOfElementsInDataBlock)
			- 2 * log2(minNumberOfDataBlockPointers);

		final int numberOfSecondaryBlocks = Utils.readBytesAsUnsignedInt(bb, hdfBackingStorage.getSizeOfLengths());
		secondaryBlockSize = Utils.readBytesAsUnsignedInt(bb, hdfBackingStorage.getSizeOfLengths());
		final int numberOfDataBlocks = Utils.readBytesAsUnsignedInt(bb, hdfBackingStorage.getSizeOfLengths());
		dataBlockSize = Utils.readBytesAsUnsignedInt(bb, hdfBackingStorage.getSizeOfLengths());

		maxIndexSet = Utils.readBytesAsUnsignedInt(bb, hdfBackingStorage.getSizeOfLengths());
		chunks = new ArrayList<>();

		final int numberOfElements = Utils.readBytesAsUnsignedInt(bb, hdfBackingStorage.getSizeOfLengths());

		final long indexBlockAddress = Utils.readBytesAsUnsignedLong(bb, hdfBackingStorage.getSizeOfOffsets());

		// There is no index block if no chunk has been added to the index
		if (indexBlockAddress != UNDEFINED_ADDRESS) {
			new ExtensibleArrayIndexBlock(hdfBackingStorage, indexBlockAddress);
		}

		// Checksum
		bb.rewind();
		ChecksumUtils.validateChecksum(bb);
	}

	private static int log2(int value) {
		return 31 - Integer.numberOfLeadingZeros(value);
	}

	private class ExtensibleArrayIndexBlock {

		private ExtensibleArrayIndexBlock(HdfBackingStorage hdfBackingStorage, long address) {

			final int numberOfDataBlockAddresses = 2 * (minNumberOfDataBlockPointers - 1);

			// Figure out the size of the index block
			final long headerSize = 6L + hdfBackingStorage.getSizeOfOffsets()
				+ (long) extensibleArrayElementSize * numberOfElementsInIndexBlock // direct chunk pointers
				+ (long) numberOfDataBlockAddresses * hdfBackingStorage.getSizeOfOffsets() // Data block addresses
				+ (long) numberOfSecondaryBlockAddresses * hdfBackingStorage.getSizeOfOffsets() // Secondary block addresses.
				+ 4; // checksum


			final ByteBuffer bb = hdfBackingStorage.readBufferFromAddress(address, ArithmeticUtils.toIntExact(headerSize));

			verifySignature(bb, EXTENSIBLE_ARRAY_INDEX_BLOCK_SIGNATURE);

			// Version Number
			final byte version = bb.get();
			if (version != 0) {
				throw new HdfException("Unsupported fixed array data block version detected. Version: " + version);
			}

			final int clientId = bb.get();
			if (clientId != ExtensibleArrayIndex.this.clientId) {
				throw new HdfException("Extensible array client ID mismatch. Possible file corruption detected");
			}

			final long headerAddress = readBytesAsUnsignedLong(bb, hdfBackingStorage.getSizeOfOffsets());
			if (headerAddress != ExtensibleArrayIndex.this.headerAddress) {
				throw new HdfException("Extensible array data block header address mismatch");
			}

			// Elements in Index block
			for (int i = 0; i < numberOfElementsInIndexBlock; i++) {
				readElement(bb, hdfBackingStorage);
			}

			// Data blocks with addresses directly in the index block
			for (int i = 0; i < numberOfDataBlockAddresses && elementCounter < maxIndexSet; i++) {
				readDataBlock(bb, hdfBackingStorage);
			}

			// Now read secondary blocks
			bb.position(bb.limit() - 4 - numberOfSecondaryBlockAddresses * hdfBackingStorage.getSizeOfOffsets());
			for (int i = 0; i < numberOfSecondaryBlockAddresses && elementCounter < maxIndexSet; i++) {
				final long secondaryBlockAddress = readBytesAsUnsignedLong(bb, hdfBackingStorage.getSizeOfOffsets());
				final int numberOfPointers = secondaryBlockPointerCounter.getNextNumberOfPointers();
				if (secondaryBlockAddress == UNDEFINED_ADDRESS) {
					// None of the chunks in this secondary block have been written
					for (int j = 0; j < numberOfPointers; j++) {
						elementCounter += dataBlockElementCounter.getNextNumberOfChunks();
					}
				} else {
					new ExtensibleArraySecondaryBlock(hdfBackingStorage, secondaryBlockAddress, numberOfPointers);
				}
			}

			// Checksum
			bb.rewind();
			ChecksumUtils.validateChecksum(bb);
		}

		/**
		 * Reads a data block address from the buffer and then the elements in that data block.
		 */
		private void readDataBlock(ByteBuffer bb, HdfBackingStorage hdfBackingStorage) {
			final int numberOfElementsInDataBlock = dataBlockElementCounter.getNextNumberOfChunks();
			if (numberOfElementsInDataBlock > 1 << maxNumberOfElementsInDataBlockPageBits) {
				throw new UnsupportedHdfException("Paged extensible array data blocks are not supported");
			}

			final long dataBlockAddress = readBytesAsUnsignedLong(bb, hdfBackingStorage.getSizeOfOffsets());
			if (dataBlockAddress == UNDEFINED_ADDRESS) {
				// None of the chunks in this data block have been written
				elementCounter += numberOfElementsInDataBlock;
			} else {
				new ExtensibleArrayDataBlock(hdfBackingStorage, dataBlockAddress, numberOfElementsInDataBlock);
			}
		}

		private class ExtensibleArrayDataBlock {

			private ExtensibleArrayDataBlock(HdfBackingStorage hdfBackingStorage, long address, int numberOfElementsInDataBlock) {

				final long headerSize = 6L + hdfBackingStorage.getSizeOfOffsets() + blockOffsetSize
					+ (long) numberOfElementsInDataBlock * extensibleArrayElementSize // elements (chunks)
					+ 4; // checksum

				final ByteBuffer bb = hdfBackingStorage.readBufferFromAddress(address, ArithmeticUtils.toIntExact(headerSize));

				verifySignature(bb, EXTENSIBLE_ARRAY_DATA_BLOCK_SIGNATURE);

				// Version Number
				final byte version = bb.get();
				if (version != 0) {
					throw new HdfException("Unsupported extensible array data block version detected. Version: " + version);
				}

				final int clientId = bb.get();
				if (clientId != ExtensibleArrayIndex.this.clientId) {
					throw new HdfException("Extensible array client ID mismatch. Possible file corruption detected");
				}

				final long headerAddress = readBytesAsUnsignedLong(bb, hdfBackingStorage.getSizeOfOffsets());
				if (headerAddress != ExtensibleArrayIndex.this.headerAddress) {
					throw new HdfException("Extensible array data block header address mismatch");
				}

				long blockOffset = readBytesAsUnsignedLong(bb, blockOffsetSize);

				// Page bitmap

				// Data block addresses
				for (int i = 0; i < numberOfElementsInDataBlock; i++) {
					readElement(bb, hdfBackingStorage);
				}

				// Checksum
				bb.rewind();
				ChecksumUtils.validateChecksum(bb);
			}

		}

		private class ExtensibleArraySecondaryBlock {

			private ExtensibleArraySecondaryBlock(HdfBackingStorage hdfBackingStorage, long address, int numberOfPointers) {

				final long secondaryBlockSize = 6L + hdfBackingStorage.getSizeOfOffsets() +
					blockOffsetSize +
					// Page Bitmap ?
					(long) numberOfPointers * hdfBackingStorage.getSizeOfOffsets() +
					4; // checksum


				final ByteBuffer bb = hdfBackingStorage.readBufferFromAddress(address, ArithmeticUtils.toIntExact(secondaryBlockSize));

				verifySignature(bb, EXTENSIBLE_ARRAY_SECONDARY_BLOCK_SIGNATURE);

				// Version Number
				final byte version = bb.get();
				if (version != 0) {
					throw new HdfException("Unsupported fixed array data block version detected. Version: " + version);
				}

				final int clientId = bb.get();
				if (clientId != ExtensibleArrayIndex.this.clientId) {
					throw new HdfException("Extensible array client ID mismatch. Possible file corruption detected");
				}

				final long headerAddress = readBytesAsUnsignedLong(bb, hdfBackingStorage.getSizeOfOffsets());
				if (headerAddress != ExtensibleArrayIndex.this.headerAddress) {
					throw new HdfException("Extensible array secondary block header address mismatch");
				}

				final long blockOffset = readBytesAsUnsignedLong(bb, blockOffsetSize);

				// TODO page bitmap

				// Data block addresses
				for (int i = 0; i < numberOfPointers; i++) {
					readDataBlock(bb, hdfBackingStorage);
				}

				// Checksum
				bb.rewind();
				ChecksumUtils.validateChecksum(bb);
			}

		}


		/**
		 * Reads an element from the buffer and adds it to the chunks list, if the chunk has been written.
		 *
		 * @param bb                buffer to read from
		 * @param hdfBackingStorage the HDF file channel
		 */
		private void readElement(ByteBuffer bb, HdfBackingStorage hdfBackingStorage) {
			final long elementIndex = elementCounter++;
			final long chunkAddress = readBytesAsUnsignedLong(bb, hdfBackingStorage.getSizeOfOffsets());
			if (filtered) { // Filtered
				final int chunkSizeInBytes = Utils.readBytesAsUnsignedInt(bb, extensibleArrayElementSize - hdfBackingStorage.getSizeOfOffsets() - 4);
				final BitSet filterMask = BitSet.valueOf(new byte[]{bb.get(), bb.get(), bb.get(), bb.get()});
				if (chunkAddress != UNDEFINED_ADDRESS) {
					chunks.add(new ChunkImpl(chunkAddress, chunkSizeInBytes, indexLayout.getChunkOffset(elementIndex), filterMask));
				}
			} else if (chunkAddress != UNDEFINED_ADDRESS) { // Not filtered
				chunks.add(new ChunkImpl(chunkAddress, unfilteredChunkSize, indexLayout.getChunkOffset(elementIndex)));
			}
		}

	}

	private void verifySignature(ByteBuffer bb, byte[] expectedSignature) {
		byte[] actualSignature = new byte[expectedSignature.length];
		bb.get(actualSignature, 0, expectedSignature.length);

		// Verify signature
		if (!Arrays.equals(expectedSignature, actualSignature)) {
			String signatureStr = new String(expectedSignature, US_ASCII);
			throw new HdfException("Signature '" + signatureStr + "' not matched, at address ");
		}
	}

	/**
	 * This counts the number of elements (chunks) in a data block. The scheme used to assign blocks is described here
	 * https://doi.org/10.1007/3-540-48447-7_4
	 */
	/* package */ static class ExtensibleArrayCounter {

		private final int minNumberOfElementsInDataBlock;

		private int blockSizeMultiplier = 1;
		private int numberOfBlocks = 1;
		private int blockCounter = 0;
		private boolean increaseNumberOfBlocksNext = false;

		/* package */ ExtensibleArrayCounter(int initialNumberOfElements) {
			this.minNumberOfElementsInDataBlock = initialNumberOfElements;
		}

		public int getNextNumberOfChunks() {
			if (blockCounter < numberOfBlocks) {
				blockCounter++;
			} else if (increaseNumberOfBlocksNext) {
				increaseNumberOfBlocksNext = false;
				numberOfBlocks = ArithmeticUtils.multiplyExact(numberOfBlocks, 2);
				blockCounter = 1;
			} else {
				increaseNumberOfBlocksNext = true;
				blockSizeMultiplier = ArithmeticUtils.multiplyExact(blockSizeMultiplier, 2);
				blockCounter = 1;
			}
			return ArithmeticUtils.multiplyExact(blockSizeMultiplier, minNumberOfElementsInDataBlock);
		}

		@Override
		public String toString() {
			return "ExtensibleArrayCounter{" +
				"minNumberOfElementsInDataBlock=" + minNumberOfElementsInDataBlock +
				", blockSizeMultiplier=" + blockSizeMultiplier +
				", numberOfBlocks=" + numberOfBlocks +
				", blockCounter=" + blockCounter +
				", increaseNumberOfBlocksNext=" + increaseNumberOfBlocksNext +
				'}';
		}
	}

	/* package */ static class ExtensibleArraySecondaryBlockPointerCounter {

		private static final int REPEATS = 2;

		private int numberOfPointers;
		private int counter = 0;

		/* package */ ExtensibleArraySecondaryBlockPointerCounter(int initialNumberOfPointers) {
			this.numberOfPointers = initialNumberOfPointers;
		}

		public int getNextNumberOfPointers() {
			if (counter < REPEATS) {
				counter++;
			} else {
				numberOfPointers = ArithmeticUtils.multiplyExact(numberOfPointers, 2);
				counter = 1;
			}
			return numberOfPointers;
		}

	}

	@Override
	public Collection<Chunk> getAllChunks() {
		return chunks;
	}
}
