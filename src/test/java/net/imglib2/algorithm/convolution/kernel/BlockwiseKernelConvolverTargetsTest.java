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
package net.imglib2.algorithm.convolution.kernel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.RandomAccessible;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.gauss3.Gauss3;
import net.imglib2.converter.Converters;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.basictypeaccess.nio.FloatBufferAccess;
import net.imglib2.img.cell.CellImgFactory;
import net.imglib2.img.list.ListImgFactory;
import net.imglib2.img.planar.PlanarImgs;
import net.imglib2.loops.LoopBuilder;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.DoubleType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Fraction;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;
import org.junit.Test;

/**
 * {@link BlockwiseKernelConvolver} writes its results with a {@code
 * PrimitiveBlockWriter} (through {@code CopyToTarget}), which handles each
 * kind of target differently. Here, 3D {@code Gauss3} into each kind of target
 * is compared to the per-line path, which is forced by a {@code ListImg}
 * source ({@code BlockwiseKernelConvolver} is only used if the source can be
 * copied with {@code PrimitiveBlocks}).
 * <p>
 * {@link BlockwiseKernelConvolverTest} covers the convolution itself, for
 * {@code ArrayImg} targets.
 */
public class BlockwiseKernelConvolverTargetsTest
{
	// 3D, more than BlockwiseKernelConvolver.MAX_BLOCK_SIZE pixels, so blocks are split
	private static final long[] DIMS = { 41, 37, 53 };

	private static final double SIGMA = 2.0;

	private static final float SENTINEL = -12345;

	private static Img< FloatType > source()
	{
		final Img< FloatType > img = ArrayImgs.floats( DIMS );
		long i = 0;
		for ( final FloatType t : img )
		{
			t.set( ( i * i * 31 + i * 7 ) % 251 );
			++i;
		}
		return img;
	}

	private static < T extends RealType< T > > Img< T > toListImg( final Img< T > img )
	{
		final Img< T > list = new ListImgFactory<>( img.firstElement().createVariable() ).create( img );
		LoopBuilder.setImages( img, list ).forEachPixel( ( a, b ) -> b.set( a ) );
		return list;
	}

	private static < T extends RealType< T > > void fill( final RandomAccessibleInterval< T > img, final double v )
	{
		Views.flatIterable( img ).forEach( t -> t.setReal( v ) );
	}

	private static void assertClose( final String msg, final RandomAccessibleInterval< ? extends RealType< ? > > expected, final RandomAccessibleInterval< ? extends RealType< ? > > actual, final double tolerance )
	{
		final Cursor< ? extends RealType< ? > > e = Views.flatIterable( expected ).cursor();
		final Cursor< ? extends RealType< ? > > a = Views.flatIterable( actual ).cursor();
		long i = 0;
		while ( e.hasNext() )
		{
			final double ev = e.next().getRealDouble();
			final double av = a.next().getRealDouble();
			if ( Math.abs( ev - av ) > tolerance )
				fail( msg + ": pixel " + i + " expected " + ev + " but was " + av );
			++i;
		}
	}

	private static Img< FloatType > bufferImg( final long... dims )
	{
		final ArrayImg< FloatType, FloatBufferAccess > img = new ArrayImg<>( new FloatBufferAccess( ( int ) Intervals.numElements( dims ) ), dims, new Fraction() );
		img.setLinkedType( new FloatType( img ) );
		return img;
	}

	private static class Case
	{
		final String name;

		final Supplier< Img< FloatType > > root;

		final Function< Img< FloatType >, RandomAccessibleInterval< FloatType > > view;

		Case( final String name, final Supplier< Img< FloatType > > root, final Function< Img< FloatType >, RandomAccessibleInterval< FloatType > > view )
		{
			this.name = name;
			this.root = root;
			this.view = view;
		}
	}

	@Test
	public void floatTargets() throws Exception
	{
		final long[] big = { DIMS[ 0 ] + 6, DIMS[ 1 ] + 4, DIMS[ 2 ] + 2 };
		final FinalInterval sub = FinalInterval.createMinSize( 3, 2, 1, DIMS[ 0 ], DIMS[ 1 ], DIMS[ 2 ] );
		final List< Case > cases = new ArrayList<>();
		cases.add( new Case( "ArrayImg", () -> ArrayImgs.floats( DIMS ), img -> img ) );
		cases.add( new Case( "CellImg", () -> new CellImgFactory<>( new FloatType(), 16, 10, 7 ).create( DIMS ), img -> img ) );
		cases.add( new Case( "PlanarImg", () -> PlanarImgs.floats( DIMS ), img -> img ) );
		// written from multiple threads: buffers have shared position state
		cases.add( new Case( "buffer ArrayImg", () -> bufferImg( DIMS ), img -> img ) );
		// written by the fall-back PrimitiveBlockWriter
		cases.add( new Case( "ListImg", () -> new ListImgFactory<>( new FloatType() ).create( DIMS ), img -> img ) );
		cases.add( new Case( "translate(ArrayImg)", () -> ArrayImgs.floats( DIMS ), img -> Views.translate( img, 5, -3, 7 ) ) );
		// sub-interval: pixels outside must keep the sentinel
		cases.add( new Case( "interval(ArrayImg)", () -> ArrayImgs.floats( big ), img -> Views.interval( img, sub ) ) );
		cases.add( new Case( "interval(CellImg)", () -> new CellImgFactory<>( new FloatType(), 16, 10, 7 ).create( big ), img -> Views.interval( img, sub ) ) );
		cases.add( new Case( "rotate(ArrayImg)", () -> ArrayImgs.floats( DIMS[ 2 ], DIMS[ 1 ], DIMS[ 0 ] ), img -> Views.zeroMin( Views.rotate( img, 0, 2 ) ) ) );
		cases.add( new Case( "invertAxis(CellImg)", () -> new CellImgFactory<>( new FloatType(), 16, 10, 7 ).create( DIMS ), img -> Views.zeroMin( Views.invertAxis( img, 1 ) ) ) );

		final Img< FloatType > source = source();
		final RandomAccessible< FloatType > extended = Views.extendBorder( source );
		final RandomAccessible< FloatType > extendedList = Views.extendBorder( toListImg( source ) );
		final Kernel1D kernel = Kernel1D.symmetric( new double[] { 2, 1, 0.5 } );
		for ( final Case c : cases )
		{
			final Img< FloatType > root = c.root.get();
			final Img< FloatType > refRoot = c.root.get();
			fill( root, SENTINEL );
			fill( refRoot, SENTINEL );
			final RandomAccessibleInterval< FloatType > target = c.view.apply( root );
			final RandomAccessibleInterval< FloatType > refTarget = c.view.apply( refRoot );
			final RandomAccessible< FloatType > translated = Views.translate( extended, target.minAsLongArray() );

			// the target must take the blockwise path, and the reference must not
			assertNotNull( c.name, BlockwiseKernelConvolver.create( kernel, translated, target, 0 ) );
			assertNull( c.name, BlockwiseKernelConvolver.create( kernel, Views.translate( extendedList, target.minAsLongArray() ), refTarget, 0 ) );

			Gauss3.gauss( SIGMA, translated, target );
			Gauss3.gauss( SIGMA, Views.translate( extendedList, target.minAsLongArray() ), refTarget );
			// compare the whole root, so writes outside the target are caught, too
			assertClose( c.name, refRoot, root, 1e-3 );
		}
	}

	@Test
	public void inPlace() throws Exception
	{
		final Img< FloatType > img = source();
		final Img< FloatType > ref = ArrayImgs.floats( DIMS );
		Gauss3.gauss( SIGMA, Views.extendBorder( toListImg( source() ) ), ref );
		Gauss3.gauss( SIGMA, Views.extendBorder( img ), img );
		assertClose( "in-place", ref, img, 1e-3 );
	}

	@Test
	public void unsignedByteCellImgTarget() throws Exception
	{
		final Img< FloatType > source = source();
		final Img< UnsignedByteType > target = new CellImgFactory<>( new UnsignedByteType(), 16, 10, 7 ).create( DIMS );
		final Img< UnsignedByteType > ref = new ListImgFactory<>( new UnsignedByteType() ).create( DIMS );
		Gauss3.gauss( SIGMA, Views.extendBorder( source ), target );
		Gauss3.gauss( SIGMA, Views.extendBorder( toListImg( source ) ), ref );
		final Cursor< UnsignedByteType > a = Views.flatIterable( target ).cursor();
		final Cursor< UnsignedByteType > e = Views.flatIterable( ref ).cursor();
		while ( a.hasNext() )
			assertEquals( e.next().get(), a.next().get() );
	}

	/**
	 * A target that {@code PrimitiveBlockWriter} cannot write at all (not even
	 * by the fall-back) must not make {@code create} throw: it returns {@code
	 * null}, and the per-line path is used.
	 */
	@Test
	public void unwritableTargetUsesPerLinePath()
	{
		final Kernel1D kernel = Kernel1D.symmetric( new double[] { 2, 1, 0.5 } );
		final RandomAccessible< FloatType > source = Views.extendBorder( source() );
		final Img< DoubleType > img = ArrayImgs.doubles( DIMS );

		// read-only converter
		final RandomAccessibleInterval< FloatType > converted = Converters.convert( ( RandomAccessibleInterval< DoubleType > ) img, ( a, b ) -> b.setReal( a.get() ), new FloatType() );
		assertNull( BlockwiseKernelConvolver.create( kernel, source, converted, 0 ) );

		// out-of-bounds extension
		final RandomAccessibleInterval< FloatType > extended = Views.interval( Views.extendBorder( ArrayImgs.floats( DIMS ) ), new FinalInterval( DIMS ) );
		assertNull( BlockwiseKernelConvolver.create( kernel, source, extended, 0 ) );
	}
}
