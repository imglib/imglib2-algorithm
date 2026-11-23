/*-
 * #%L
 * ImgLib2: a general-purpose, multidimensional image processing library.
 * %%
 * Copyright (C) 2009 - 2026 Tobias Pietzsch, Stephan Preibisch, Stephan Saalfeld,
 * John Bogovic, Albert Cardona, Barry DeZonia, Christian Dietz, Jan Funke,
 * Aivar Grislis, Jonathan Hale, Grant Harris, Stefan Helfrich, Mark Hiner,
 * Martin Horn, Steffen Jaensch, Lee Kamentsky, Larry Lindsey, Melissa Linkert,
 * Mark Longair, Brian Northan, Nick Perry, Curtis Rueden, Johannes Schindelin,
 * Jean-Yves Tinevez and Michael Zinsmaier.
 * %%
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 * 
 * 1. Redistributions of source code must retain the above copyright notice,
 *    this list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 * 
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDERS OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 * #L%
 */
package net.imglib2.algorithm.blocks;

import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.blocks.PrimitiveBlockWriter;
import net.imglib2.blocks.PrimitiveBlocks.OnFallback;
import net.imglib2.cache.img.CachedCellImg;
import net.imglib2.cache.img.CellLoader;
import net.imglib2.cache.img.ReadOnlyCachedCellImgFactory;
import net.imglib2.cache.img.ReadOnlyCachedCellImgOptions;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgFactory;
import net.imglib2.img.basictypeaccess.array.ArrayDataAccess;
import net.imglib2.parallel.Parallelization;
import net.imglib2.parallel.TaskExecutor;
import net.imglib2.type.NativeType;

/**
 * Utilities for applying block algorithms to images.
 * <p>
 * For example, {@link #cellImg(BlockSupplier, long[], int[]) cellImg(...)}
 * creates a {@code CachedCellImg} which computes cells using a given {@code
 * BlockSupplier}.
 */
public class BlockAlgoUtils
{
	public static < T extends NativeType< T > >
	CellLoader< T > cellLoader( final BlockSupplier< T > blocks )
	{
		final BlockSupplier< T > ts = blocks.threadSafe();
		return cell -> ts.copy( cell, cell.getStorageArray() );
	}

	/**
	 * Creates a {@code CachedCellImg} which copies cells from the specified
	 * {@code blocks}.
	 *
	 * @param blocks
	 * 		copies blocks from source data
	 * @param dimensions
	 * 		dimensions of the {@code CachedCellImg} to create
	 * @param cellDimensions
	 * 		block size of the {@code CachedCellImg} to create
	 * @param <T>
	 * 		target type (type of the returned CachedCellImg)
	 *
	 * @return a {@code CachedCellImg} which copies cells from {@code blocks}.
	 */
	public static < T extends NativeType< T > >
	CachedCellImg< T, ? > cellImg(
			final BlockSupplier< T > blocks,
			final long[] dimensions,
			final int[] cellDimensions )
	{
		return new ReadOnlyCachedCellImgFactory().create(
				dimensions,
				blocks.getType(),
				cellLoader( blocks ),
				ReadOnlyCachedCellImgOptions.options().cellDimensions( cellDimensions ) );
	}

	/**
	 * Create a {@code ArrayImg} from the specified {@code interval} in {@code blocks}.
	 *
	 * @param blocks
	 * 		provides data to be copied
	 * @param interval
	 * 		the interval to be copied
	 * @param <T>
	 * 		target type (type of the returned ArrayImg)
	 *
	 * @return a {@code ArrayImg} copied from {@code interval} in {@code blocks}.
	 */
	public static < T extends NativeType< T > >
	ArrayImg< T, ? > arrayImg(
			final BlockSupplier< T > blocks,
			final Interval interval )
	{
		final ArrayImg< T, ? > img = new ArrayImgFactory<>( blocks.getType() ).create( interval );
		final Object dest = ( ( ArrayDataAccess< ? > ) img.update( null ) ).getCurrentStorageArray();
		blocks.copy( interval, dest );
		return img;
	}


	/**
	 * Fill a {@code target} {@code RandomAccessibleInterval} with data provided
	 * by {@code blocks}, using multiple threads.
	 * <p>
	 * The {@code target} is split into tiles, and each tile is requested from
	 * {@code blocks} and written into {@code target} (see {@link
	 * CopyToTarget}). Tiles are processed in parallel by the current {@link
	 * Parallelization} context's {@link TaskExecutor} (use, e.g., {@link
	 * Parallelization#runSingleThreaded} or {@link
	 * Parallelization#runWithNumThreads} to control this). Each thread works
	 * on its own {@link BlockSupplier#independentCopy() independent copy} of
	 * {@code blocks}, so {@code blocks} need not be thread-safe.
	 * <p>
	 * If {@code tileSize} is not given, a tile size is chosen such that tiles
	 * have at most {@link CopyToTarget#MAX_DEFAULT_TILE_ELEMENTS} pixels and
	 * there are enough tiles to keep all threads busy.
	 * <p>
	 * If the {@code target} can only be written by the fall-back implementation
	 * of {@link PrimitiveBlockWriter}, that fall-back is used silently. If
	 * {@code target} is empty, nothing is done.
	 * <p>
	 * This is the convenient variant. To choose how to handle the fall-back,
	 * or to use a specific {@code TaskExecutor}, use {@link
	 * CopyToTarget#copyToTarget(BlockSupplier, RandomAccessibleInterval,
	 * OnFallback, TaskExecutor, int...) CopyToTarget.copyToTarget}, which also
	 * documents the tiling and threading in detail.
	 *
	 * @param blocks
	 * 		provides data to be copied
	 * @param target
	 * 		the target to be filled
	 * @param tileSize
	 * 		(optional) dimensions of a request to the {@code blocks} supplier.
	 * 		{@code tileSize} is expanded or truncated to the necessary size. For
	 * 		example, if {@code tileSize=={64}} and {@code blocks} is 3D, then
	 * 		{@code tileSize} is expanded to {@code {64, 64, 64}}. Tiles at the
	 * 		max border of {@code target} are truncated.
	 * @param <T>
	 * 		pixel type
	 *
	 * @throws IllegalArgumentException
	 * 		if {@code blocks} and {@code target} differ in dimensionality, or
	 * 		if {@code target} cannot be written at all (see {@link
	 * 		CopyToTarget#create}).
	 */
	public static < T extends NativeType< T > >
	void copyToTarget(
			final BlockSupplier< T > blocks,
			final RandomAccessibleInterval< T > target,
			final int... tileSize )
	{
		CopyToTarget.copyToTarget( blocks, target, OnFallback.ACCEPT, Parallelization.getTaskExecutor(), tileSize );
	}

}
