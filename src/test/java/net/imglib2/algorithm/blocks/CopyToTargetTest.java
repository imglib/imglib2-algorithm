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

import static net.imglib2.blocks.PrimitiveBlocks.OnFallback.ACCEPT;
import static net.imglib2.blocks.PrimitiveBlocks.OnFallback.FAIL;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.function.Supplier;

import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.Point;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.converter.Converters;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.basictypeaccess.nio.IntBufferAccess;
import net.imglib2.img.cell.CellImgFactory;
import net.imglib2.img.list.ListImgFactory;
import net.imglib2.img.planar.PlanarImgs;
import net.imglib2.parallel.TaskExecutor;
import net.imglib2.parallel.TaskExecutors;
import net.imglib2.type.numeric.integer.IntType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Fraction;
import net.imglib2.util.Intervals;
import net.imglib2.util.Util;
import net.imglib2.view.Views;
import org.junit.Test;

public class CopyToTargetTest
{
	private static final long[] DIMS = { 23, 17, 11 };

	private static final int SENTINEL = -1;

	/**
	 * The source: an {@code IntType} image where each pixel's value encodes its
	 * position, defined everywhere (so translated targets can be filled, too).
	 */
	private static int value( final long x, final long y, final long z )
	{
		return ( int ) ( 1 + x + 1000 * y + 1_000_000 * z ) & 0x7fffffff;
	}

	private static BlockSupplier< IntType > sourceBlocks()
	{
		final long[] min = { -100, -100, -100 };
		final long[] size = { 300, 300, 300 };
		final Img< IntType > img = ArrayImgs.ints( size );
		final Cursor< IntType > c = img.localizingCursor();
		while ( c.hasNext() )
		{
			c.fwd();
			c.get().set( value( c.getLongPosition( 0 ) + min[ 0 ], c.getLongPosition( 1 ) + min[ 1 ], c.getLongPosition( 2 ) + min[ 2 ] ) );
		}
		return BlockSupplier.of( Views.translate( img, min ), FAIL );
	}

	private static void fill( final RandomAccessibleInterval< IntType > img, final int v )
	{
		Views.flatIterable( img ).forEach( t -> t.set( v ) );
	}

	/**
	 * Every pixel of {@code target} must hold the source value at its position.
	 */
	private static void assertFilled( final String msg, final RandomAccessibleInterval< IntType > target )
	{
		final Cursor< IntType > c = Views.flatIterable( target ).localizingCursor();
		while ( c.hasNext() )
		{
			c.fwd();
			final int expected = value( c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) );
			if ( c.get().get() != expected )
				fail( msg + ": at " + Util.printCoordinates( c ) + " expected " + expected + " but was " + c.get().get() );
		}
	}

	/**
	 * Every pixel of {@code root} outside {@code target} must still hold the
	 * sentinel.
	 */
	private static void assertUntouchedOutside( final String msg, final RandomAccessibleInterval< IntType > root, final Interval target )
	{
		final Cursor< IntType > c = Views.flatIterable( root ).localizingCursor();
		final long[] pos = new long[ 3 ];
		while ( c.hasNext() )
		{
			c.fwd();
			c.localize( pos );
			if ( !Intervals.contains( target, new Point( pos ) ) && c.get().get() != SENTINEL )
				fail( msg + ": outside the target, at " + Util.printCoordinates( c ) + " was " + c.get().get() );
		}
	}

	private static Img< IntType > bufferImg( final long... dims )
	{
		final ArrayImg< IntType, IntBufferAccess > img = new ArrayImg<>( new IntBufferAccess( ( int ) Intervals.numElements( dims ) ), dims, new Fraction() );
		img.setLinkedType( new IntType( img ) );
		return img;
	}

	private static class Case
	{
		final String name;

		final Supplier< Img< IntType > > root;

		final Function< Img< IntType >, RandomAccessibleInterval< IntType > > view;

		Case( final String name, final Supplier< Img< IntType > > root, final Function< Img< IntType >, RandomAccessibleInterval< IntType > > view )
		{
			this.name = name;
			this.root = root;
			this.view = view;
		}
	}

	private static List< Case > cases()
	{
		final long[] big = { DIMS[ 0 ] + 6, DIMS[ 1 ] + 4, DIMS[ 2 ] + 2 };
		final Interval sub = FinalInterval.createMinSize( 3, 2, 1, DIMS[ 0 ], DIMS[ 1 ], DIMS[ 2 ] );
		final List< Case > cases = new ArrayList<>();
		cases.add( new Case( "ArrayImg", () -> ArrayImgs.ints( DIMS ), img -> img ) );
		cases.add( new Case( "CellImg", () -> new CellImgFactory<>( new IntType(), 5, 4, 3 ).create( DIMS ), img -> img ) );
		cases.add( new Case( "PlanarImg", () -> PlanarImgs.ints( DIMS ), img -> img ) );
		cases.add( new Case( "buffer ArrayImg", () -> bufferImg( DIMS ), img -> img ) );
		cases.add( new Case( "ListImg (fall-back)", () -> new ListImgFactory<>( new IntType() ).create( DIMS ), img -> img ) );
		cases.add( new Case( "translate(ArrayImg)", () -> ArrayImgs.ints( DIMS ), img -> Views.translate( img, 5, -3, 7 ) ) );
		cases.add( new Case( "interval(ArrayImg)", () -> ArrayImgs.ints( big ), img -> Views.interval( img, sub ) ) );
		cases.add( new Case( "interval(CellImg)", () -> new CellImgFactory<>( new IntType(), 5, 4, 3 ).create( big ), img -> Views.interval( img, sub ) ) );
		cases.add( new Case( "rotate(CellImg)", () -> new CellImgFactory<>( new IntType(), 5, 4, 3 ).create( DIMS[ 2 ], DIMS[ 1 ], DIMS[ 0 ] ), img -> Views.rotate( img, 0, 2 ) ) );
		return cases;
	}

	@Test
	public void copyToTarget()
	{
		final BlockSupplier< IntType > blocks = sourceBlocks();
		// tile sizes that do and do not divide the target, one larger than it,
		// and none (chosen by copyToTarget)
		final int[][] tileSizes = { { 4 }, { 7, 5, 3 }, { 64 }, {} };
		for ( final Case c : cases() )
		{
			for ( final int[] tileSize : tileSizes )
			{
				for ( final TaskExecutor taskExecutor : Arrays.asList( TaskExecutors.singleThreaded(), TaskExecutors.numThreads( 3 ), TaskExecutors.multiThreaded() ) )
				{
					final String msg = c.name + ", tileSize " + Arrays.toString( tileSize ) + ", " + taskExecutor.getParallelism() + " threads";
					final Img< IntType > root = c.root.get();
					fill( root, SENTINEL );
					final RandomAccessibleInterval< IntType > target = c.view.apply( root );
					CopyToTarget.copyToTarget( blocks, target, ACCEPT, taskExecutor, tileSize );
					assertFilled( msg, target );
					if ( c.name.startsWith( "interval" ) )
						assertUntouchedOutside( msg, root, target );
				}
			}
		}
	}

	@Test
	public void copyToTargetMismatchedDimensions()
	{
		final BlockSupplier< IntType > blocks2D = BlockSupplier.of( Views.extendZero( ArrayImgs.ints( 5, 5 ) ) );
		final TaskExecutor taskExecutor = TaskExecutors.singleThreaded();
		assertThrows( IllegalArgumentException.class, () -> CopyToTarget.copyToTarget( blocks2D, ArrayImgs.ints( 5, 5, 5 ), ACCEPT, taskExecutor, 4 ) );
		assertThrows( IllegalArgumentException.class, () -> CopyToTarget.copyToTarget( blocks2D, ArrayImgs.ints( 5, 5, 5 ), ACCEPT, taskExecutor ) );
	}

	@Test
	public void copyToTargetEmpty()
	{
		final Img< IntType > img = ArrayImgs.ints( DIMS );
		fill( img, SENTINEL );
		final RandomAccessibleInterval< IntType > empty = Views.interval( img, new FinalInterval( new long[] { 2, 2, 2 }, new long[] { 1, 5, 5 } ) );
		CopyToTarget.copyToTarget( sourceBlocks(), empty, ACCEPT, TaskExecutors.singleThreaded() );
		CopyToTarget.copyToTarget( sourceBlocks(), empty, ACCEPT, TaskExecutors.singleThreaded(), 4 );
		assertUntouchedOutside( "empty target", img, new FinalInterval( 0, 0, 0 ) );
	}

	@Test
	public void defaultTileSize()
	{
		final long[][] dimensions = {
				{ 1000, 1000, 1000 },
				{ 23, 17, 11 },
				{ 5, 4, 3 },
				{ 1 },
				{ 3_000_000_000L },
				{ 100_000, 3 },
				{ 2, 3_000_000_000L },
				{ 64, 64, 64, 64, 64 } };
		final long[] minNumTiles = { 1, 8, 100, 10_000 };
		final int[] maxTileElements = { 1 << 20, 1000, 1 };
		for ( final long[] dims : dimensions )
		{
			for ( final long minTiles : minNumTiles )
			{
				for ( final int maxElements : maxTileElements )
				{
					final int[] tile = DefaultCopyToTarget.defaultTileSize( dims, minTiles, maxElements );
					final String msg = "dims " + Arrays.toString( dims ) + ", minNumTiles " + minTiles + ", maxTileElements " + maxElements + ": tile " + Arrays.toString( tile );
					long numTiles = 1;
					boolean allOnes = true;
					for ( int d = 0; d < dims.length; ++d )
					{
						if ( tile[ d ] < 1 || tile[ d ] > dims[ d ] )
							fail( msg + ": tile size out of range" );
						numTiles *= ( dims[ d ] + tile[ d ] - 1 ) / tile[ d ];
						allOnes &= tile[ d ] == 1;
					}
					if ( Intervals.numElements( tile ) > maxElements )
						fail( msg + ": tile too large" );
					if ( numTiles < minTiles && !allOnes )
						fail( msg + ": too few tiles (" + numTiles + ")" );
				}
			}
		}

		// tiles are kept close to cubic
		final int[] tile = DefaultCopyToTarget.defaultTileSize( new long[] { 1000, 1000, 1000 }, 8, 1 << 20 );
		assertEquals( Arrays.toString( tile ), 2, Arrays.stream( tile ).max().getAsInt() / Arrays.stream( tile ).min().getAsInt(), 1 );
		// and the whole image is one tile if that is allowed
		assertArrayEquals( new int[] { 23, 17, 11 }, DefaultCopyToTarget.defaultTileSize( new long[] { 23, 17, 11 }, 1, 1 << 20 ) );
	}

	@Test
	public void threadSafe() throws Exception
	{
		final int numThreads = 8;
		// NB: the BlockSupplier is shared between threads, too
		final BlockSupplier< IntType > blocks = sourceBlocks().threadSafe();
		for ( final Case c : cases() )
		{
			final Img< IntType > root = c.root.get();
			fill( root, SENTINEL );
			final RandomAccessibleInterval< IntType > target = c.view.apply( root );
			final CopyToTarget< IntType > copy = CopyToTarget.create( target, ACCEPT ).threadSafe();

			// one block per z-plane of the target, from multiple threads
			final ExecutorService es = Executors.newFixedThreadPool( numThreads );
			try
			{
				final List< Future< ? > > futures = new ArrayList<>();
				for ( long z = target.min( 2 ); z <= target.max( 2 ); ++z )
				{
					final long[] min = target.minAsLongArray();
					final long[] max = target.maxAsLongArray();
					min[ 2 ] = max[ 2 ] = z;
					futures.add( es.submit( () -> copy.copy( blocks, new FinalInterval( min, max ) ) ) );
				}
				for ( final Future< ? > f : futures )
					f.get();
			}
			finally
			{
				es.shutdown();
			}
			assertFilled( c.name + " (threadSafe)", target );
		}
	}

	@Test
	public void onFallback()
	{
		final Img< IntType > list = new ListImgFactory<>( new IntType() ).create( DIMS );
		assertThrows( IllegalArgumentException.class, () -> CopyToTarget.create( list, FAIL ) );
		CopyToTarget.create( list, ACCEPT );
		CopyToTarget.create( ArrayImgs.ints( DIMS ), FAIL );
	}

	@Test
	public void unsupportedTargets()
	{
		final Img< IntType > img = ArrayImgs.ints( DIMS );

		// not writable even by the fall-back: out-of-bounds extension, read-only converter
		assertThrows( IllegalArgumentException.class, () -> CopyToTarget.create( Views.interval( Views.extendBorder( img ), img ), ACCEPT ) );
		final RandomAccessibleInterval< IntType > converted = Converters.convert( ( RandomAccessibleInterval< FloatType > ) ArrayImgs.floats( DIMS ), ( a, b ) -> b.set( ( int ) a.get() ), new IntType() );
		assertThrows( IllegalArgumentException.class, () -> CopyToTarget.create( converted, ACCEPT ) );
	}

	/**
	 * {@code copy} rejects a {@code BlockSupplier} or {@code Interval} that does
	 * not match the target, without writing anything.
	 */
	@Test
	public void mismatchedCopy()
	{
		final BlockSupplier< IntType > blocks = sourceBlocks();
		final Img< IntType > img = ArrayImgs.ints( DIMS );
		fill( img, SENTINEL );
		final CopyToTarget< IntType > copy = CopyToTarget.create( img, ACCEPT );
		final Interval interval = new FinalInterval( 5, 5, 5 );

		// BlockSupplier dimensionality mismatch
		final CopyToTarget< IntType > copy2D = CopyToTarget.create( ArrayImgs.ints( 5, 5 ), ACCEPT );
		assertThrows( IllegalArgumentException.class, () -> copy2D.copy( blocks, new FinalInterval( 5, 5 ) ) );

		// Interval dimensionality mismatch
		assertThrows( IllegalArgumentException.class, () -> copy.copy( blocks, new FinalInterval( 5, 5 ) ) );

		// type mismatch (only possible with raw types)
		@SuppressWarnings( { "rawtypes", "unchecked" } )
		final BlockSupplier< IntType > floatBlocks = ( BlockSupplier ) BlockSupplier.of( Views.extendZero( ArrayImgs.floats( DIMS ) ) );
		assertThrows( IllegalArgumentException.class, () -> copy.copy( floatBlocks, interval ) );

		// different type class, same primitive type (only possible with raw types)
		@SuppressWarnings( { "rawtypes", "unchecked" } )
		final BlockSupplier< IntType > unsignedIntBlocks = ( BlockSupplier ) BlockSupplier.of( Views.extendZero( ArrayImgs.unsignedInts( DIMS ) ) );
		assertThrows( IllegalArgumentException.class, () -> copy.copy( unsignedIntBlocks, interval ) );

		assertUntouchedOutside( "rejected copies", img, new FinalInterval( 0, 0, 0 ) );
	}

	/**
	 * One {@code CopyToTarget} can be used with different {@code
	 * BlockSupplier}s.
	 */
	@Test
	public void differentSuppliers()
	{
		final BlockSupplier< IntType > blocks = sourceBlocks();
		final BlockSupplier< IntType > zeros = BlockSupplier.of( Views.extendZero( ArrayImgs.ints( 1, 1, 1 ) ) );
		final Img< IntType > img = ArrayImgs.ints( DIMS );
		fill( img, SENTINEL );
		final CopyToTarget< IntType > copy = CopyToTarget.create( img, FAIL );

		final Interval first = FinalInterval.createMinSize( 0, 0, 0, DIMS[ 0 ], DIMS[ 1 ], 5 );
		final Interval second = FinalInterval.createMinSize( 0, 0, 5, DIMS[ 0 ], DIMS[ 1 ], DIMS[ 2 ] - 5 );
		copy.copy( blocks, first );
		copy.copy( zeros, second );

		assertFilled( "first supplier", Views.interval( img, first ) );
		Views.interval( img, second ).forEach( t -> assertEquals( 0, t.get() ) );
	}

	@Test
	public void copySingleBlock()
	{
		final BlockSupplier< IntType > blocks = sourceBlocks();
		final Img< IntType > img = ArrayImgs.ints( DIMS );
		fill( img, SENTINEL );
		final Interval block = FinalInterval.createMinSize( 2, 3, 4, 5, 6, 7 );
		CopyToTarget.create( img, FAIL ).copy( blocks, block );
		assertFilled( "block", Views.interval( img, block ) );
		assertUntouchedOutside( "block", img, block );

		final RandomAccess< IntType > ra = img.randomAccess();
		assertEquals( value( 2, 3, 4 ), ra.setPositionAndGet( 2, 3, 4 ).get() );
	}
}
