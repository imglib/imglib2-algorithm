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

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import net.imglib2.algorithm.blocks.BlockAlgoUtils;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.algorithm.blocks.convolve.Convolve;
import net.imglib2.algorithm.gauss3.Gauss3;
import net.imglib2.blocks.PrimitiveBlocks;
import net.imglib2.img.Img;
import net.imglib2.img.ImgFactory;
import net.imglib2.img.array.ArrayImgFactory;
import net.imglib2.img.cell.CellImgFactory;
import net.imglib2.img.list.ListImgFactory;
import net.imglib2.parallel.Parallelization;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.DoubleType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.view.Views;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.CommandLineOptionException;
import org.openjdk.jmh.runner.options.CommandLineOptions;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

/**
 * Measures {@link Gauss3#gauss} on a 200³ image for several pixel types, image
 * types, and thread counts. {@code array} and {@code cell} images take the
 * {@link BlockwiseKernelConvolver} path, {@code list} images the per-line path.
 * <p>
 * {@code writeBack} selects how {@code BlockwiseKernelConvolver} writes
 * convolved blocks to the target ({@code copyToTarget}, the default, or the
 * previous {@code loopBuilder}; see {@link
 * BlockwiseKernelConvolver#useLoopBuilderWriteBack}). It only affects the
 * {@code gauss3} benchmark on {@code array} and {@code cell} images; {@code
 * blocksGauss} does not go through {@code BlockwiseKernelConvolver}.
 * <p>
 * {@code tileSize} is the tile size for {@code blocksGauss} ({@link
 * BlockAlgoUtils#copyToTarget}): {@code auto} lets {@code copyToTarget}
 * choose, {@code N} means {@code N} in every dimension, {@code AxBxC} gives
 * the size per dimension ({@code x}, because JMH splits {@code -p} values on
 * commas). It only affects {@code blocksGauss}.
 * <p>
 * JMH runs every benchmark for every combination of parameters, so {@code
 * gauss3} would be repeated for each {@code tileSize}, and {@code blocksGauss}
 * for each {@code writeBack}. Run them separately, e.g., {@code
 * BlockwiseKernelConvolverBenchmark.gauss3 -p tileSize=auto} and {@code
 * BlockwiseKernelConvolverBenchmark.blocksGauss -p writeBack=copyToTarget}.
 */
@Fork( 1 )
@State( Scope.Benchmark )
@Warmup( iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS )
@Measurement( iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS )
@BenchmarkMode( Mode.AverageTime )
@OutputTimeUnit( TimeUnit.MILLISECONDS )
public class BlockwiseKernelConvolverBenchmark
{
	@Param( { "float", "double", "u8", "u16" } )
//	@Param( { "float", "u8" } )
	public String type;

//	@Param( { "array", "cell", "list" } )
	@Param( { "array", "cell" } )
//	@Param( { "array" } )
	public String img;

	@Param( { "1", "all" } )
//	@Param( { "1" } )
	public String threads;

	@Param( { "copyToTarget", "loopBuilder" } )
	public String writeBack;

//	@Param( { "auto", "32", "64", "128", "256" } )
//	@Param( { "auto", "64", "128" } )
	@Param( { "auto" } )
	public String tileSize;

	private static final double SIGMA = 2.0;

	private static final long[] SIZE = { 200, 200, 200 };

	private Img< ? extends RealType< ? > > source;

	private Img< ? extends RealType< ? > > target;

	private int[] tileSizeArray;

	@Setup
	public void setup()
	{
		switch ( writeBack )
		{
		case "copyToTarget": BlockwiseKernelConvolver.useLoopBuilderWriteBack = false; break;
		case "loopBuilder": BlockwiseKernelConvolver.useLoopBuilderWriteBack = true; break;
		default: throw new IllegalArgumentException( writeBack );
		}
		tileSizeArray = tileSize.equals( "auto" )
				? new int[ 0 ]
				: Arrays.stream( tileSize.split( "x" ) ).mapToInt( Integer::parseInt ).toArray();
		source = create();
		target = create();
		final Random random = new Random( 42 );
		source.forEach( t -> t.setReal( random.nextInt( 256 ) ) );
	}

	private RealType< ? > pixelType()
	{
		switch ( type )
		{
		case "float": return new FloatType();
		case "double": return new DoubleType();
		case "u8": return new UnsignedByteType();
		case "u16": return new UnsignedShortType();
		default: throw new IllegalArgumentException( type );
		}
	}

	@SuppressWarnings( { "unchecked", "rawtypes" } )
	private Img< ? extends RealType< ? > > create()
	{
		final NativeType t = ( NativeType ) pixelType();
		final ImgFactory factory;
		switch ( img )
		{
		case "array": factory = new ArrayImgFactory( t ); break;
		case "cell": factory = new CellImgFactory( t, 64 ); break;
		case "list": factory = new ListImgFactory( t ); break;
		default: throw new IllegalArgumentException( img );
		}
		return factory.create( SIZE );
	}

//	@Benchmark
	public void blocksGauss()
	{
		if ( threads.equals( "1" ) )
			Parallelization.runSingleThreaded( this::runBlocks );
		else
			runBlocks();
	}

	@SuppressWarnings( { "unchecked", "rawtypes" } )
	private void runBlocks()
	{
		final BlockSupplier< ? > blocks = BlockSupplier.of( Views.extendBorder( ( Img ) source ) ).andThen( Convolve.gauss( SIGMA ) );
		BlockAlgoUtils.copyToTarget( blocks, ( Img ) target, tileSizeArray );
	}

	@Benchmark
	public void gauss3()
	{
		if ( threads.equals( "1" ) )
			Parallelization.runSingleThreaded( this::run );
		else
			run();
	}

	@SuppressWarnings( { "unchecked", "rawtypes" } )
	private void run()
	{
		Gauss3.gauss( SIGMA, Views.extendBorder( ( Img ) source ), ( Img ) target );
	}

	/**
	 * Without arguments, runs all benchmarks in this class. With arguments,
	 * takes the usual JMH command line, e.g., {@code
	 * BlockwiseKernelConvolverBenchmark.blocksGauss -p writeBack=copyToTarget}.
	 */
	public static void main( final String[] args ) throws RunnerException, CommandLineOptionException
	{
		final Options options = args.length > 0
				? new CommandLineOptions( args )
				: new OptionsBuilder()
						.include( BlockwiseKernelConvolverBenchmark.class.getSimpleName() )
						.build();
		new Runner( options ).run();
	}
}
