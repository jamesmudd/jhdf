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

import io.jhdf.HdfFile;
import io.jhdf.Utils;
import io.jhdf.api.Dataset;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.function.IntPredicate;
import java.util.stream.IntStream;

import static io.jhdf.TestUtils.loadTestHdfFile;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests array based chunk indexes where the chunks are not stored one after another.
 */
class ArrayIndexTest {

	private static final String HDF5_TEST_FILE_NAME = "array_index_datasets.hdf5";
	private static final String SIZE_OF_LENGTHS_4_TEST_FILE_NAME = "array_index_size_of_lengths_4.hdf5";

	private static HdfFile hdfFile;

	@BeforeAll
	static void setup() {
		hdfFile = loadTestHdfFile(HDF5_TEST_FILE_NAME);
	}

	@AfterAll
	static void tearDown() {
		hdfFile.close();
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"unfiltered/fixed_array_max_dims",
		"unfiltered/extensible_array_max_dims",
		"unfiltered/extensible_array_unlimited_dim_1",
		"unfiltered/extensible_array_unlimited_dim_2",
		"unfiltered/implicit_max_dims",
		"filtered/fixed_array_max_dims",
		"filtered/extensible_array_max_dims",
		"filtered/extensible_array_unlimited_dim_1",
		"filtered/extensible_array_unlimited_dim_2",
	})
	void testMaxDimensionsDifferentToDimensions(String path) {
		verifyDataset(hdfFile.getDatasetByPath(path), i -> true);
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"max_dims",
		"unlimited_dim_1",
		"unlimited_dim_2",
	})
	void testUnlimitedDimensionWithSizeOfLengths4(String path) {
		try (HdfFile sizeOfLengths4File = loadTestHdfFile(SIZE_OF_LENGTHS_4_TEST_FILE_NAME)) {
			Dataset dataset = sizeOfLengths4File.getDatasetByPath(path);

			assertThat(dataset.getMaxSize()).contains(-1L);
			verifyDataset(dataset, i -> true);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"unfiltered/fixed_array_sparse",
		"unfiltered/fixed_array_paged_sparse",
		"unfiltered/extensible_array_sparse",
		"filtered/fixed_array_sparse",
		"filtered/fixed_array_paged_sparse",
		"filtered/extensible_array_sparse",
	})
	void testChunksNotWritten(String path) {
		verifyDataset(hdfFile.getDatasetByPath(path), i -> i == 0 || (i >= 6 && i < 8) || i >= 2990);
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"unfiltered/fixed_array_no_chunks",
		"unfiltered/extensible_array_no_chunks",
		"filtered/fixed_array_no_chunks",
		"filtered/extensible_array_no_chunks",
	})
	void testIndexWithoutChunks(String path) {
		Dataset dataset = hdfFile.getDatasetByPath(path);

		assertThat(dataset.getDimensions()).containsExactly(4);
		assertThat(dataset.isEmpty()).isTrue();
		assertThat(dataset.getData()).isNull();
	}

	/**
	 * Each written element is its flat index, the others are 0
	 */
	private void verifyDataset(Dataset dataset, IntPredicate written) {
		int[] expected = IntStream.range(0, Math.toIntExact(dataset.getSize()))
			.map(i -> written.test(i) ? i : 0)
			.toArray();

		assertThat((int[]) dataset.getDataFlat()).isEqualTo(expected);
		assertThat(Utils.flatten(dataset.getData())).isEqualTo(IntStream.of(expected).boxed().toArray());

		// The last element
		long[] sliceOffset = Arrays.stream(dataset.getDimensionsAsLong()).map(dim -> dim - 1).toArray();
		int[] sliceDimensions = new int[sliceOffset.length];
		Arrays.fill(sliceDimensions, 1);
		assertThat((int[]) dataset.getDataFlat(sliceOffset, sliceDimensions)).containsExactly(expected.length - 1);
	}
}
