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

import java.util.function.Supplier;

import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.blocks.PrimitiveBlockWriter;
import net.imglib2.blocks.PrimitiveBlocks.OnFallback;
import net.imglib2.blocks.TempArray;
import net.imglib2.type.NativeType;
import net.imglib2.util.CloseableThreadLocal;
import net.imglib2.util.Intervals;
import net.imglib2.util.Util;

/**
 * Default {@link CopyToTarget} implementation: {@link BlockSupplier#copy} into
 * a {@link TempArray}, then {@link PrimitiveBlockWriter#write}.
 *
 * @param <T>
 * 		pixel type
 */
class DefaultCopyToTarget< T extends NativeType< T > > implements CopyToTarget< T >
{
	private final T targetType;

	private final int targetNumDimensions;

	private final PrimitiveBlockWriter< T > writer;

	private final TempArray< ? > tempArray;

	private Supplier< CopyToTarget< T > > threadSafeSupplier;

	DefaultCopyToTarget(
			final RandomAccessibleInterval< T > target,
			final OnFallback onFallback )
	{
		targetType = target.getType();
		targetNumDimensions = target.numDimensions();
		writer = PrimitiveBlockWriter.of( target, onFallback );
		tempArray = TempArray.forPrimitiveType( writer.getType().getNativeTypeFactory().getPrimitiveType() );
	}

	// creates an independent copy of {@code other}
	private DefaultCopyToTarget( final DefaultCopyToTarget< T > other )
	{
		targetType = other.targetType;
		targetNumDimensions = other.targetNumDimensions;
		writer = other.writer.independentCopy();
		tempArray = other.tempArray.newInstance();
	}

	@Override
	public void copy( final BlockSupplier< T > blocks, final Interval interval )
	{
		final int blocksDimensions = blocks.numDimensions();
		if ( blocksDimensions != targetNumDimensions )
			throw new IllegalArgumentException( "Cannot copy " + blocksDimensions + "D blocks into a " + targetNumDimensions + "D target" );
		final int intervalDimensions = interval.numDimensions();
		if ( intervalDimensions != targetNumDimensions )
			throw new IllegalArgumentException( "Cannot copy " + intervalDimensions + "D interval into a " + targetNumDimensions + "D target" );
		final T blocksType = blocks.getType();
		if ( blocksType.getClass() != targetType.getClass() )
			throw new IllegalArgumentException( "Cannot copy " + blocksType.getClass() + " blocks into a " + targetType.getClass() + " target" );

		final Object block = tempArray.get( Util.safeInt( Intervals.numElements( interval ) ) );
		blocks.copy( interval, block );
		writer.write( interval, block );
	}

	@Override
	public CopyToTarget< T > independentCopy()
	{
		return new DefaultCopyToTarget<>( this );
	}

	@Override
	public CopyToTarget< T > threadSafe()
	{
		if ( threadSafeSupplier == null )
			threadSafeSupplier = CloseableThreadLocal.withInitial( this::independentCopy )::get;
		return new CopyToTarget<>()
		{
			@Override
			public void copy( final BlockSupplier< T > blocks, final Interval interval )
			{
				threadSafeSupplier.get().copy( blocks, interval );
			}

			@Override
			public CopyToTarget< T > independentCopy()
			{
				return DefaultCopyToTarget.this.independentCopy().threadSafe();
			}

			@Override
			public CopyToTarget< T > threadSafe()
			{
				return this;
			}

			@Override
			public int numDimensions()
			{
				return targetNumDimensions;
			}

			@Override
			public T getType()
			{
				return targetType;
			}
		};
	}

	@Override
	public int numDimensions()
	{
		return targetNumDimensions;
	}

	@Override
	public T getType()
	{
		return targetType;
	}

	/**
	 * Choose a tile size for an image of the given {@code dimensions}, such
	 * that a tile has at most {@code maxTileElements} pixels, and there are at
	 * least {@code minNumTiles} tiles (as far as possible, i.e., unless the
	 * image has fewer pixels than that).
	 * <p>
	 * Starting from the whole image, the largest tile dimension is halved
	 * (rounding up; on ties, the outermost of the largest dimensions) until
	 * both conditions hold. Halving the largest dimension keeps tiles close to
	 * cubic, which minimizes the overhead of sources that pad the requested
	 * interval (e.g., convolution), while ties keep dimension 0 (and thereby
	 * contiguous runs in the target) longest.
	 *
	 * @param dimensions
	 * 		image dimensions (all positive)
	 * @param minNumTiles
	 * 		minimum number of tiles
	 * @param maxTileElements
	 * 		maximum number of pixels per tile (positive). This is an {@code
	 * 		int}, because a tile must fit into a primitive array.
	 *
	 * @return tile size
	 */
	static int[] defaultTileSize( final long[] dimensions, final long minNumTiles, final int maxTileElements )
	{
		final int n = dimensions.length;
		final int[] tile = new int[ n ];
		for ( int d = 0; d < n; ++d )
			tile[ d ] = ( int ) Math.min( dimensions[ d ], Integer.MAX_VALUE );
		while ( Intervals.numElements( tile ) > maxTileElements || numTiles( dimensions, tile ) < minNumTiles )
		{
			int dmax = n - 1;
			for ( int d = n - 2; d >= 0; --d )
				if ( tile[ d ] > tile[ dmax ] )
					dmax = d;
			if ( tile[ dmax ] == 1 )
				break; // cannot split any further

			// NB: (tile + 1)/2 would overflow for tile==Integer.MAX_VALUE
			tile[ dmax ] = tile[ dmax ] - tile[ dmax ] / 2;
		}
		return tile;
	}

	private static long numTiles( final long[] dimensions, final int[] tile )
	{
		long numTiles = 1;
		for ( int d = 0; d < dimensions.length; ++d )
			numTiles *= ( dimensions[ d ] + tile[ d ] - 1 ) / tile[ d ];
		return numTiles;
	}
}
