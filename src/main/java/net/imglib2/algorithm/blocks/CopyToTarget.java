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

import static net.imglib2.algorithm.blocks.DefaultCopyToTarget.defaultTileSize;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import net.imglib2.EuclideanSpace;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.Typed;
import net.imglib2.blocks.BlockInterval;
import net.imglib2.blocks.PrimitiveBlockWriter;
import net.imglib2.blocks.PrimitiveBlocks.OnFallback;
import net.imglib2.img.cell.CellGrid;
import net.imglib2.parallel.TaskExecutor;
import net.imglib2.type.NativeType;
import net.imglib2.util.Intervals;
import net.imglib2.util.Util;

/**
 * Copies blocks computed by a {@link BlockSupplier} into a {@code target}
 * {@code RandomAccessibleInterval}.
 * <p>
 * {@link #copy(BlockSupplier, Interval) copy(blocks, interval)} asks
 * {@code blocks} for {@code interval} (into a temporary primitive array), and
 * writes the result into the same {@code interval} of the {@code target}, using
 * a {@link PrimitiveBlockWriter}. The {@code interval} must be contained in the
 * {@code target}.
 * <p>
 * Use {@link #create} to construct a {@code CopyToTarget}. Implementations are
 * not thread-safe in general. Use {@link #threadSafe()} to obtain a
 * thread-safe instance, e.g., to copy different blocks from multiple threads.
 *
 * @param <T>
 * 		pixel type
 */
public interface CopyToTarget< T extends NativeType< T > > extends Typed< T >, EuclideanSpace
{
	/**
	 * Copy {@code interval} from the {@code BlockSupplier} into the {@code
	 * target}.
	 *
	 * @param blocks
	 * 		provides the data to copy
	 * @param interval
	 * 		the interval to copy. Must be contained in the {@code target}.
	 *
	 * @throws IllegalArgumentException
	 * 		if {@code blocks} or {@code interval} do not match the {@code
	 * 		target} in dimensionality, or if the pixel type of {@code blocks}
	 * 		is not the same class as that of the {@code target}. (The latter is
	 * 		only possible with raw types.)
	 */
	void copy( BlockSupplier< T > blocks, Interval interval );

	/**
	 * Get a thread-safe version of this {@code CopyToTarget}.
	 * (Implemented as a wrapper that makes {@link ThreadLocal} copies).
	 */
	CopyToTarget< T > threadSafe();

	/**
	 * Returns an instance of this {@code CopyToTarget} that can be used
	 * independently, e.g., in another thread.
	 */
	CopyToTarget< T > independentCopy();

	/**
	 * Create a {@code CopyToTarget} that copies blocks from a {@code
	 * BlockSupplier} into {@code target}.
	 * <p>
	 * The {@code target} is written with a {@link PrimitiveBlockWriter}. If the
	 * {@code target} can only be written by the fall-back implementation of
	 * {@code PrimitiveBlockWriter}, the {@code onFallback} argument specifies
	 * how to handle this case (see {@link
	 * PrimitiveBlockWriter#of(RandomAccessibleInterval, OnFallback)}).
	 *
	 * @param target
	 * 		the target to copy into
	 * @param onFallback
	 * 		how to handle a {@code target} that can only be written by the
	 * 		fall-back {@code PrimitiveBlockWriter}
	 * @param <T>
	 * 		pixel type
	 *
	 * @return a {@code CopyToTarget} into {@code target}
	 *
	 * @throws IllegalArgumentException
	 * 		if {@code target} cannot be written at all (e.g., it involves an
	 * 		out-of-bounds extension or a read-only converter), or if it can
	 * 		only be written by the fall-back and {@code onFallback} is {@code
	 * 		FAIL}.
	 */
	static < T extends NativeType< T > > CopyToTarget< T > create(
			final RandomAccessibleInterval< T > target,
			final OnFallback onFallback )
	{
		return new DefaultCopyToTarget<>( target, onFallback );
	}

	/**
	 * Maximum number of pixels in a tile, when {@link #copyToTarget} chooses
	 * the tile size itself. This bounds the temporary arrays, one per task:
	 * {@code 2^20} pixels are 8 MB of {@code double}.
	 */
	int MAX_DEFAULT_TILE_ELEMENTS = 1 << 20;

	/**
	 * Fill {@code target} with data provided by {@code blocks}, processing
	 * tiles in parallel with the given {@code taskExecutor}.
	 * <p>
	 * This variant exposes all the knobs ({@code onFallback}, {@code
	 * taskExecutor}, {@code tileSize}). Typically, you would just use {@link
	 * BlockAlgoUtils#copyToTarget(BlockSupplier, RandomAccessibleInterval,
	 * int...) BlockAlgoUtils.copyToTarget}, which uses the current {@code
	 * Parallelization} context and silently accepts the fall-back.
	 * <p>
	 * The {@code target} interval is split into a grid of tiles, starting at
	 * {@code target}'s min; tiles at the max border are truncated. Each tile is
	 * requested from {@code blocks} and written into the same interval of
	 * {@code target}, as by {@link #copy(BlockSupplier, Interval)}.
	 * <p>
	 * <em>Tile size.</em> If {@code tileSize} is given, it is expanded or
	 * truncated to the dimensionality of {@code target}; for example, {@code
	 * {64}} becomes {@code {64, 64, 64}} for a 3D {@code target}. If it is not
	 * given, a tile size is chosen such that a tile has at most {@link
	 * #MAX_DEFAULT_TILE_ELEMENTS} pixels, and there are at least {@code
	 * taskExecutor.suggestNumberOfTasks()} tiles (as far as {@code target} can
	 * be split). Starting from the whole {@code target}, the largest tile
	 * dimension is repeatedly halved, which keeps tiles close to cubic: that
	 * minimizes the overhead of {@code blocks} that read a padded source
	 * interval (e.g., convolution).
	 * <p>
	 * <em>Threading.</em> At most {@code taskExecutor.getParallelism()} tasks
	 * (and no more than there are tiles) are run, each taking the next
	 * unprocessed tile until all tiles are done. Each task works on its own
	 * {@link BlockSupplier#independentCopy() independent copy} of {@code
	 * blocks} (so {@code blocks} itself need not be thread-safe) and has its
	 * own temporary array, holding one tile. Use {@link
	 * net.imglib2.parallel.TaskExecutors#singleThreaded()} to copy on the
	 * calling thread.
	 * <p>
	 * If {@code target} is empty, nothing is done (and nothing is checked).
	 *
	 * @param blocks
	 * 		provides the data to copy. It must be able to provide every
	 * 		interval of {@code target}.
	 * @param target
	 * 		the target to fill
	 * @param onFallback
	 * 		how to handle a {@code target} that can only be written by the
	 * 		fall-back implementation of {@link PrimitiveBlockWriter} (see {@link
	 * 		#create(RandomAccessibleInterval, OnFallback) create})
	 * @param taskExecutor
	 * 		runs the tasks, e.g., {@link
	 * 		net.imglib2.parallel.Parallelization#getTaskExecutor()} for the
	 * 		current {@code Parallelization} context
	 * @param tileSize
	 * 		(optional) dimensions of a tile, i.e., of each request to {@code
	 * 		blocks}
	 * @param <T>
	 * 		pixel type
	 *
	 * @throws IllegalArgumentException
	 * 		if {@code blocks} and {@code target} differ in dimensionality, if
	 * 		{@code target} cannot be written at all (e.g., it involves an
	 * 		out-of-bounds extension or a read-only converter), or if it can
	 * 		only be written by the fall-back and {@code onFallback} is {@code
	 * 		FAIL}.
	 */
	static < T extends NativeType< T > > void copyToTarget(
			final BlockSupplier< T > blocks,
			final RandomAccessibleInterval< T > target,
			final OnFallback onFallback,
			final TaskExecutor taskExecutor,
			final int... tileSize )
	{
		if ( Intervals.isEmpty( target ) )
			return;

		final int numDimensions = blocks.numDimensions();
		if ( target.numDimensions() != numDimensions )
			throw new IllegalArgumentException( "Cannot copy " + numDimensions + "D blocks into a " + target.numDimensions() + "D target" );

		final CopyToTarget< T > copy = CopyToTarget.create( target, onFallback );

		final int[] cellSize = tileSize.length == 0
				? defaultTileSize( target.dimensionsAsLongArray(), taskExecutor.suggestNumberOfTasks(), MAX_DEFAULT_TILE_ELEMENTS )
				: Util.expandArray( tileSize, numDimensions );
		final CellGrid grid = new CellGrid( target.dimensionsAsLongArray(), cellSize );
		final long numCells = Intervals.numElements( grid.getGridDimensions() );

		final int numTasks = ( int ) Math.min( taskExecutor.getParallelism(), numCells );
		final List< Runnable > tasks = new ArrayList<>( numTasks );
		final AtomicLong index = new AtomicLong( 0 );
		for ( int t = 0; t < numTasks; t++ )
		{
			tasks.add( () -> {
				final BlockSupplier< T > taskBlocks = blocks.independentCopy();
				final CopyToTarget< T > taskCopy = copy.independentCopy();
				final BlockInterval interval = new BlockInterval( numDimensions );
				long i;
				while ( ( i = index.getAndIncrement() ) < numCells )
				{
					grid.getCellDimensions( i, interval.min(), interval.size() );
					for ( int d = 0; d < numDimensions; ++d )
						interval.min()[ d ] += target.min( d );
					taskCopy.copy( taskBlocks, interval );
				}
			} );
		}

		taskExecutor.runAll( tasks );
	}
}
