# -------------------------------------------------------------------------------
# This file is part of jHDF. A pure Java library for accessing HDF5 files.
#
# https://jhdf.io
#
# Copyright (c) 2026 James Mudd
#
# MIT License see 'LICENSE' file
# -------------------------------------------------------------------------------
import h5py
import numpy as np

'''
Datasets using the array based chunk indexes (fixed array, extensible array and implicit) where the chunks are not
stored one after another. Either because the maximum dimensions are different to the dimensions or because only some of
the chunks have been written. Each element which has been written is its flat index.
'''


def create_dataset(group, name, shape, maxshape, chunks, written=None, early=False, **kwargs):
    dcpl = h5py.h5p.create(h5py.h5p.DATASET_CREATE)
    if early:
        dcpl.set_alloc_time(h5py.h5d.ALLOC_TIME_EARLY)
    dataset = group.create_dataset(name, shape, dtype='i4', maxshape=maxshape, chunks=chunks, dcpl=dcpl, **kwargs)
    data = np.arange(np.prod(shape)).reshape(shape)
    for selection in written or [()]:
        dataset[selection] = data[selection]
    return dataset


with h5py.File('array_index_datasets.hdf5', 'w', libver=('v110', 'v110')) as f:
    for name, filters in (('unfiltered', {}), ('filtered', {'compression': 'gzip'})):
        group = f.create_group(name)

        # Maximum dimensions different to the dimensions
        create_dataset(group, 'fixed_array_max_dims', (5, 7), (9, 20), (2, 3), **filters)
        create_dataset(group, 'extensible_array_max_dims', (5, 7), (None, 20), (2, 3), **filters)
        create_dataset(group, 'extensible_array_unlimited_dim_1', (5, 7), (5, None), (2, 3), **filters)
        create_dataset(group, 'extensible_array_unlimited_dim_2', (3, 5, 7), (4, 9, None), (2, 2, 3), **filters)

        # Only elements 0, 6-7 and 2990-2999 written
        sparse = [np.s_[0:1], np.s_[6:8], np.s_[2990:3000]]
        create_dataset(group, 'fixed_array_sparse', (3000,), (3000,), (5,), sparse, **filters)
        create_dataset(group, 'fixed_array_paged_sparse', (3000,), (3000,), (1,), sparse, **filters)
        create_dataset(group, 'extensible_array_sparse', (3000,), (None,), (1,), sparse, **filters)

        # An index without any chunks, they are removed again before they are written to the file
        for name, maxshape in (('fixed_array_no_chunks', (9,)), ('extensible_array_no_chunks', (None,))):
            dataset = create_dataset(group, name, (6,), maxshape, (2,), **filters)
            dataset.resize((0,))
            dataset.resize((4,))

    # Implicit indexes can't be filtered
    create_dataset(f['unfiltered'], 'implicit_max_dims', (5, 7), (9, 20), (2, 3), early=True)

# Extensible arrays where the size of lengths is 4, the value of an unlimited dimension in the file depends on it
# The HDF5 library can write these datasets but not open them again: "didn't find unlimited dimension"
fcpl = h5py.h5p.create(h5py.h5p.FILE_CREATE)
fcpl.set_sizes(8, 4)
fapl = h5py.h5p.create(h5py.h5p.FILE_ACCESS)
fapl.set_libver_bounds(h5py.h5f.LIBVER_V110, h5py.h5f.LIBVER_V110)
with h5py.File(h5py.h5f.create(b'array_index_size_of_lengths_4.hdf5', h5py.h5f.ACC_TRUNC, fcpl, fapl)) as f:
    create_dataset(f, 'max_dims', (5, 7), (None, 20), (2, 3))
    create_dataset(f, 'unlimited_dim_1', (5, 7), (5, None), (2, 3))
    create_dataset(f, 'unlimited_dim_2', (3, 5, 7), (4, 9, None), (2, 2, 3))
