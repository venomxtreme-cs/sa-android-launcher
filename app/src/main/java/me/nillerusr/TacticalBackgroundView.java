package me.nillerusr;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Neon-glass HUD backdrop: navy-black gradient, cyan and orange bloom, faint
 * tactical grid, diagonal light streaks, corner brackets and a slow scan line.
 * Shaders are built in onSizeChanged so onDraw stays allocation-free.
 */
public class TacticalBackgroundView extends View
{
	private final Paint fillPaint = new Paint( Paint.ANTI_ALIAS_FLAG );
	private final Paint gridPaint = new Paint( Paint.ANTI_ALIAS_FLAG );
	private final Paint beamPaint = new Paint( Paint.ANTI_ALIAS_FLAG );
	private final Paint bracketPaint = new Paint( Paint.ANTI_ALIAS_FLAG );
	private final Paint bracketAccentPaint = new Paint( Paint.ANTI_ALIAS_FLAG );
	private final Paint scanPaint = new Paint( Paint.ANTI_ALIAS_FLAG );
	private final Paint watermarkPaint = new Paint( Paint.ANTI_ALIAS_FLAG );

	private final float density;

	private Shader backgroundShader;
	private Shader cyanGlowShader;
	private Shader orangeGlowShader;
	private Shader vignetteShader;
	private Shader scanShader;

	private float viewWidth;
	private float viewHeight;
	private float sweep;
	private ValueAnimator sweepAnimator;

	public TacticalBackgroundView( Context context, AttributeSet attrs )
	{
		super( context, attrs );
		density = context.getResources().getDisplayMetrics().density;
		init();
	}

	private void init()
	{
		setClickable( false );
		setFocusable( false );
		setImportantForAccessibility( IMPORTANT_FOR_ACCESSIBILITY_NO );

		gridPaint.setStyle( Paint.Style.STROKE );
		gridPaint.setStrokeWidth( dp( 0.6f ) );
		gridPaint.setColor( 0x12FFFFFF );

		beamPaint.setStyle( Paint.Style.STROKE );
		beamPaint.setStrokeWidth( dp( 1f ) );

		bracketPaint.setStyle( Paint.Style.STROKE );
		bracketPaint.setStrokeWidth( dp( 2f ) );
		bracketPaint.setStrokeCap( Paint.Cap.SQUARE );
		bracketPaint.setColor( 0x803FE6FF );

		bracketAccentPaint.setStyle( Paint.Style.STROKE );
		bracketAccentPaint.setStrokeWidth( dp( 2f ) );
		bracketAccentPaint.setStrokeCap( Paint.Cap.SQUARE );
		bracketAccentPaint.setColor( 0x66FF9F1C );

		scanPaint.setStyle( Paint.Style.FILL );

		watermarkPaint.setTypeface( Typeface.create( "sans-serif-condensed", Typeface.BOLD ) );
		watermarkPaint.setColor( 0x0AFFFFFF );
		watermarkPaint.setTextAlign( Paint.Align.CENTER );
	}

	private float dp( float value )
	{
		return value * density;
	}

	@Override
	protected void onSizeChanged( int w, int h, int oldw, int oldh )
	{
		super.onSizeChanged( w, h, oldw, oldh );

		viewWidth = w;
		viewHeight = h;

		if( w <= 0 || h <= 0 )
			return;

		backgroundShader = new LinearGradient(
				0, 0, w, h,
				new int[] { 0xFF0C1428, 0xFF060A14, 0xFF02040A },
				new float[] { 0f, 0.55f, 1f },
				Shader.TileMode.CLAMP );

		cyanGlowShader = new RadialGradient(
				w * 0.12f, h * 0.02f, Math.max( w, h ) * 0.72f,
				new int[] { 0x553FE6FF, 0x163FE6FF, 0x003FE6FF },
				new float[] { 0f, 0.4f, 1f },
				Shader.TileMode.CLAMP );

		orangeGlowShader = new RadialGradient(
				w * 0.92f, h * 0.96f, Math.max( w, h ) * 0.62f,
				new int[] { 0x40FF9F1C, 0x14FF9F1C, 0x00FF9F1C },
				new float[] { 0f, 0.42f, 1f },
				Shader.TileMode.CLAMP );

		vignetteShader = new RadialGradient(
				w * 0.5f, h * 0.5f, Math.max( w, h ) * 0.78f,
				new int[] { 0x00000000, 0x00000000, 0xCC000000 },
				new float[] { 0f, 0.55f, 1f },
				Shader.TileMode.CLAMP );

		scanShader = new LinearGradient(
				0, 0, w, 0,
				new int[] { 0x003FE6FF, 0x553FE6FF, 0x00FF9F1C },
				new float[] { 0f, 0.5f, 1f },
				Shader.TileMode.CLAMP );

		watermarkPaint.setTextSize( Math.min( w, h ) * 0.58f );
	}

	@Override
	protected void onDraw( Canvas canvas )
	{
		super.onDraw( canvas );

		if( viewWidth <= 0 || viewHeight <= 0 || backgroundShader == null )
			return;

		fillPaint.setShader( backgroundShader );
		canvas.drawRect( 0, 0, viewWidth, viewHeight, fillPaint );

		fillPaint.setShader( cyanGlowShader );
		canvas.drawRect( 0, 0, viewWidth, viewHeight, fillPaint );

		fillPaint.setShader( orangeGlowShader );
		canvas.drawRect( 0, 0, viewWidth, viewHeight, fillPaint );

		final float spacing = dp( 48f );
		for( float x = spacing; x < viewWidth; x += spacing )
			canvas.drawLine( x, 0, x, viewHeight, gridPaint );
		for( float y = spacing; y < viewHeight; y += spacing )
			canvas.drawLine( 0, y, viewWidth, y, gridPaint );

		beamPaint.setColor( 0x163FE6FF );
		canvas.drawLine( -viewWidth * 0.08f, viewHeight * 0.92f,
				viewWidth * 0.42f, -viewHeight * 0.10f, beamPaint );
		beamPaint.setColor( 0x12FF9F1C );
		canvas.drawLine( viewWidth * 0.58f, viewHeight * 1.10f,
				viewWidth * 1.08f, viewHeight * 0.08f, beamPaint );

		canvas.drawText( "VX", viewWidth * 0.78f, viewHeight * 0.82f, watermarkPaint );

		final float inset = dp( 10f );
		final float length = dp( 26f );

		canvas.drawLine( inset, inset, inset + length, inset, bracketPaint );
		canvas.drawLine( inset, inset, inset, inset + length, bracketPaint );
		canvas.drawLine( viewWidth - inset, inset, viewWidth - inset - length, inset, bracketPaint );
		canvas.drawLine( viewWidth - inset, inset, viewWidth - inset, inset + length, bracketPaint );

		canvas.drawLine( inset, viewHeight - inset, inset + length, viewHeight - inset, bracketAccentPaint );
		canvas.drawLine( inset, viewHeight - inset, inset, viewHeight - inset - length, bracketAccentPaint );
		canvas.drawLine( viewWidth - inset, viewHeight - inset, viewWidth - inset - length, viewHeight - inset, bracketAccentPaint );
		canvas.drawLine( viewWidth - inset, viewHeight - inset, viewWidth - inset, viewHeight - inset - length, bracketAccentPaint );

		final float scanY = dp( 20f ) + sweep * Math.max( dp( 1f ), viewHeight - dp( 40f ) );
		scanPaint.setShader( scanShader );
		canvas.drawRect( 0, scanY - dp( 0.9f ), viewWidth, scanY + dp( 0.9f ), scanPaint );

		fillPaint.setShader( vignetteShader );
		canvas.drawRect( 0, 0, viewWidth, viewHeight, fillPaint );
	}

	private void startSweep()
	{
		if( sweepAnimator != null )
			return;

		sweepAnimator = ValueAnimator.ofFloat( 0f, 1f );
		sweepAnimator.setDuration( 11000 );
		sweepAnimator.setRepeatCount( ValueAnimator.INFINITE );
		sweepAnimator.setInterpolator( new LinearInterpolator() );
		sweepAnimator.addUpdateListener( animation ->
		{
			sweep = (Float) animation.getAnimatedValue();
			invalidate();
		} );
		sweepAnimator.start();
	}

	private void stopSweep()
	{
		if( sweepAnimator == null )
			return;

		sweepAnimator.cancel();
		sweepAnimator = null;
	}

	@Override
	protected void onAttachedToWindow()
	{
		super.onAttachedToWindow();
		if( getWindowVisibility() == VISIBLE )
			startSweep();
	}

	@Override
	protected void onDetachedFromWindow()
	{
		stopSweep();
		super.onDetachedFromWindow();
	}

	@Override
	protected void onWindowVisibilityChanged( int visibility )
	{
		super.onWindowVisibilityChanged( visibility );

		if( visibility == VISIBLE )
			startSweep();
		else
			stopSweep();
	}
}
