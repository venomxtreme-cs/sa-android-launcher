package me.nillerusr;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

import org.libsdl.app.SDLActivity;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Environment;
import android.text.method.LinkMovementMethod;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.mohakun.cstrike.R;
import me.sanyasho.util.SharedUtil;
import su.xash.fwgslib.CertCheck;

public class LauncherActivity extends Activity
{
	public static String TAG = "LauncherActivity";

	public static String MOD_NAME = "cstrike";
	public static String PKG_NAME;

	static EditText cmdArgs = null, GamePath = null;
	public SharedPreferences mPref;

	final static int REQUEST_PERMISSIONS = 42;

	public void applyPermissions( final String[] permissions, final int code )
	{
		List< String > requestPermissions = new ArrayList<>();
		for( String permission : permissions )
		{
			if( checkSelfPermission( permission ) != PackageManager.PERMISSION_GRANTED )
				requestPermissions.add( permission );
		}

		if( !requestPermissions.isEmpty() )
		{
			String[] requestPermissionsArray = new String[ requestPermissions.size() ];
			for( int i = 0; i < requestPermissions.size(); i++ )
				requestPermissionsArray[ i ] = requestPermissions.get( i );
			requestPermissions( requestPermissionsArray, code );
		}
	}

	public void onRequestPermissionsResult( int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults )
	{
		if( requestCode == REQUEST_PERMISSIONS )
		{
			if( grantResults[ 0 ] == PackageManager.PERMISSION_DENIED )
			{
				Toast.makeText( this, R.string.srceng_launcher_error_no_permission, Toast.LENGTH_LONG ).show();
				finish();
			}
		}
	}

	public static String getDefaultDir()
	{
		File dir = Environment.getExternalStorageDirectory();
		if( dir == null || !dir.exists() )
			return "/sdcard/";
		return dir.getPath();
	}

	public void onCreate( Bundle savedInstanceState )
	{
		super.onCreate( savedInstanceState );
		PKG_NAME = getApplication().getPackageName();
		requestWindowFeature( Window.FEATURE_NO_TITLE );

		super.setTheme( 0x01030224 );

		/*if( CertCheck.dumbAntiMoronCheck( this ) )
		{
			Toast.makeText( this, "Buckle the fuck up little doggy", Toast.LENGTH_LONG ).show();

			finish();
			return;
		}*/

		mPref = getSharedPreferences( "mod", 0 );

		setContentView( R.layout.activity_launcher );

		cmdArgs = findViewById( R.id.edit_cmdline );
		GamePath = findViewById( R.id.edit_gamepath );

		Button button = findViewById( R.id.button_launch );
		button.setOnClickListener( LauncherActivity.this::startSource );

		if( CertCheck.IsDebugBuild() )
		{
			TextView debugWarning = findViewById( R.id.internal_debug_build_warning );
			debugWarning.setVisibility( View.VISIBLE );
		}

		Button aboutButton = findViewById( R.id.button_about );
		aboutButton.setOnClickListener( this::aboutEngine );

		Button dirButton = findViewById( R.id.button_gamedir );
		dirButton.setOnClickListener( v ->
		{
			Intent intent = new Intent( LauncherActivity.this, DirchActivity.class );
			intent.addFlags( Intent.FLAG_ACTIVITY_NEW_TASK );
			startActivity( intent );
		} );

		cmdArgs.setText( mPref.getString( "argv", getString( R.string.default_commandline_arguments ) ) );
		GamePath.setText( mPref.getString( "gamepath", getDefaultDir() + "/srceng" ) );

		// permissions check
		applyPermissions( new String[] { Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.RECORD_AUDIO }, REQUEST_PERMISSIONS );

		// Identity only.  The launcher writes cstrike/autoexec.cfg from whatever
		// /sdcard/srceng/custom_steamid.txt holds, then gets out of the way.
		writeNoSteamDefaults( GamePath.getText().toString() );

		// The legacy master is gone, so the address list comes from a public
		// CSS index on a background thread.  Seeded before the engine starts
		// so the first FIND SERVERS press has something to probe.
		refreshServerList( GamePath.getText().toString() );

		boolean isCommitEmpty = getResources().getString( R.string.current_commit ).isEmpty();
		boolean isURLEmpty = getResources().getString( R.string.update_url ).isEmpty();

		if( !isCommitEmpty && !isURLEmpty )
		{
			UpdateSystem upd = new UpdateSystem( this );
			upd.execute();
		}
	}

	//----------------------------------------------------------------------------------------
	// Identity
	//
	// There is no Steam session on this device and the engine has no ticket path
	// any more, so the only thing a server receives is a custom SteamID.  That is
	// enough for no-Steam servers: they render the scoreboard from it, and it is
	// the value any admin or privilege list matches against.
	//
	// /sdcard/srceng/custom_steamid.txt holds a SteamID64 ("76561199844625966")
	// or a legacy rendered id ("STEAM_0:0:94118019") on its first line.  When the
	// file is present the value is written into cstrike/autoexec.cfg; when it is
	// absent the block carries nothing and the engine falls back to its device
	// id.  The block is stripped and rewritten on every launch, so a stale value
	// never survives a file change.
	//----------------------------------------------------------------------------------------
	private void writeNoSteamDefaults( String gamePath )
	{
		if ( gamePath == null || gamePath.isEmpty() )
			return;

		final String begin = "// vx-identity begin";
		final String end = "// vx-identity end";

		String steamID = readCustomSteamID();

		StringBuilder block = new StringBuilder();
		block.append( begin ).append( '\n' );
		if ( !steamID.isEmpty() )
			block.append( "cl_customsteamid \"" ).append( steamID ).append( "\"\n" );
		block.append( end ).append( '\n' );

		try
		{
			File gameDir = new File( gamePath );
			if ( !gameDir.isDirectory() )
				return;

			File cfgDir = new File( gameDir, MOD_NAME + "/cfg" );
			if ( !cfgDir.isDirectory() && !cfgDir.mkdirs() )
				return;

			File autoexec = new File( cfgDir, "autoexec.cfg" );

			StringBuilder kept = new StringBuilder();
			if ( autoexec.isFile() )
			{
				RandomAccessFile raf = new RandomAccessFile( autoexec, "r" );
				try
				{
					long len = raf.length();
					if ( len > 0 && len <= 512 * 1024 )
					{
						byte[] data = new byte[(int) len];
						raf.readFully( data );

						boolean inside = false;
						for ( String line : new String( data, "UTF-8" ).split( "\n", -1 ) )
						{
							String trimmed = line.trim();
							if ( trimmed.equals( begin ) ) { inside = true; continue; }
							if ( trimmed.equals( end ) ) { inside = false; continue; }
							if ( !inside )
								kept.append( line ).append( '\n' );
						}
					}
				}
				finally
				{
					raf.close();
				}
			}

			kept.append( '\n' ).append( block );

			FileOutputStream out = new FileOutputStream( autoexec, false );
			try
			{
				out.write( kept.toString().getBytes( "UTF-8" ) );
				out.flush();
			}
			finally
			{
				out.close();
			}
		}
		catch ( IOException | SecurityException e )
		{
			Log.w( TAG, "identity block skipped: " + e );
		}
	}

	//----------------------------------------------------------------------------------------
	// Server list refresh
	//
	// Valve retired the legacy master (hl2master.steampowered.com no longer
	// resolves and the old IPs stopped answering), so an in-game scan has
	// nothing to walk and the browser lists zero servers.  The list therefore
	// comes from a public CSS index instead: fetch the page, pull every
	// "ip:port" out of it, and write the addresses where the browser reads its
	// seed list.  The engine still probes each one with A2S_INFO and keeps only
	// the servers with VAC off, so nothing here needs to know about VAC.
	//
	// Runs on its own thread and never blocks the launch.  A failed fetch
	// leaves the previous file untouched.
	//----------------------------------------------------------------------------------------
	private void refreshServerList( final String gamePath )
	{
		if ( gamePath == null || gamePath.isEmpty() )
			return;

		final String index = "https://www.gametracker.com/search/css/";

		new Thread( new Runnable()
		{
			@Override
			public void run()
			{
				java.io.InputStream in = null;
				try
				{
					File cfgDir = new File( new File( gamePath ), MOD_NAME + "/cfg" );
					if ( !cfgDir.isDirectory() && !cfgDir.mkdirs() )
						return;

					java.net.HttpURLConnection conn =
						(java.net.HttpURLConnection) new java.net.URL( index ).openConnection();
					conn.setConnectTimeout( 8000 );
					conn.setReadTimeout( 15000 );
					conn.setRequestProperty( "User-Agent", "Mozilla/5.0 (Linux; Android 13)" );
					conn.setInstanceFollowRedirects( true );

					in = conn.getInputStream();

					java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
					byte[] chunk = new byte[8192];
					int read;
					int total = 0;
					while ( ( read = in.read( chunk ) ) > 0 && total < 1024 * 1024 )
					{
						buffer.write( chunk, 0, read );
						total += read;
					}
					in.close();
					in = null;

					String html = new String( buffer.toByteArray(), "UTF-8" );

					java.util.LinkedHashSet<String> unique = new java.util.LinkedHashSet<String>();
					java.util.regex.Matcher m = java.util.regex.Pattern
						.compile( "\\b(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}):(\\d{2,5})\\b" )
						.matcher( html );

					// Bounded: the file is a seed list, not a database.
					while ( m.find() && unique.size() < 400 )
						unique.add( m.group( 1 ) + ":" + m.group( 2 ) );

					if ( unique.isEmpty() )
					{
						Log.w( TAG, "server list: page had no addresses" );
						return;
					}

					StringBuilder out = new StringBuilder();
					out.append( "# gametracker " ).append( System.currentTimeMillis() / 1000L ).append( '\n' );
					for ( String address : unique )
						out.append( address ).append( '\n' );

					File target = new File( cfgDir, "novac_servers.txt" );
					FileOutputStream fos = new FileOutputStream( target, false );
					try
					{
						fos.write( out.toString().getBytes( "UTF-8" ) );
						fos.flush();
					}
					finally
					{
						fos.close();
					}

					Log.i( TAG, "server list: " + unique.size() + " addresses -> " + target );
				}
				catch ( Exception e )
				{
					Log.w( TAG, "server list refresh failed: " + e );
				}
				finally
				{
					if ( in != null )
					{
						try { in.close(); } catch ( IOException ignored ) { }
					}
				}
			}
		}, "vx-serverlist" ).start();
	}

	// First non-empty line of /sdcard/srceng/custom_steamid.txt that parses as a
	// SteamID64 or a STEAM_X:Y:Z string, or "" when the file is absent or holds
	// something the engine would refuse.  Bounded read: the file is one id.
	private String readCustomSteamID()
	{
		File spec = new File( Environment.getExternalStorageDirectory(), "srceng/custom_steamid.txt" );
		if ( !spec.isFile() )
			return "";

		try
		{
			RandomAccessFile raf = new RandomAccessFile( spec, "r" );
			try
			{
				long len = raf.length();
				if ( len <= 0 || len > 256 )
					return "";

				byte[] data = new byte[(int) len];
				raf.readFully( data );

				for ( String line : new String( data, "UTF-8" ).split( "\n" ) )
				{
					String id = line.trim();
					if ( id.isEmpty() )
						continue;

					// Same two forms ParseSteamIDString accepts in the engine.
					if ( id.matches( "\\d{17}" ) )
						return id;
					if ( id.matches( "STEAM_[0-9]:[01]:\\d{1,10}" ) )
						return id;

					Log.w( TAG, "custom_steamid.txt: unusable value '" + id + "'" );
					return "";
				}
			}
			finally
			{
				raf.close();
			}
		}
		catch ( IOException | SecurityException e )
		{
			Log.w( TAG, "custom_steamid.txt unreadable: " + e );
		}

		return "";
	}

	public void aboutEngine( View view )
	{
		final Activity a = this;
		this.runOnUiThread( () ->
		{
			final Dialog dialog = new Dialog( a );
			dialog.requestWindowFeature( Window.FEATURE_NO_TITLE ); // hide the dialog title
			dialog.setContentView( R.layout.about );
			dialog.setCancelable( true );
			dialog.show();

			TextView Links = dialog.findViewById( R.id.about_links );
			Links.setMovementMethod( LinkMovementMethod.getInstance() );

			dialog.findViewById( R.id.about_button_ok ).setOnClickListener( v -> dialog.cancel() );

		} );
	}

	public void saveSettings( SharedPreferences.Editor editor )
	{
		String argv = SharedUtil.prepareArgv( cmdArgs.getText().toString() );
		String gamepath = GamePath.getText().toString();

		editor.putString( "argv", argv );
		editor.putString( "gamepath", gamepath );
		editor.commit();
	}

	private Intent prepareIntent( Intent i )
	{
		String argv = SharedUtil.prepareArgv( cmdArgs.getText().toString() );
		i.addFlags( Intent.FLAG_ACTIVITY_NEW_TASK );
		saveSettings( mPref.edit() );

		/*// SanyaSho: add -force_hardware_id here
		String APKKEY = CertCheck.getApkKey();
		if( !APKKEY.isEmpty() )
		{
			argv = argv + "-force_hardware_id " + APKKEY + " ";
		}*/

		if( argv.length() != 0 )
			i.putExtra( "argv", argv );

		i.putExtra( "gamedir", MOD_NAME );

		return i;
	}

	public void startSource( View view )
	{
		String argv = SharedUtil.prepareArgv( cmdArgs.getText().toString() );
		SharedPreferences.Editor editor = mPref.edit();
		editor.putString( "argv", argv );

		if( argv.contains( "-game " ) )
		{
			new AlertDialog.Builder( this )
					.setTitle( R.string.srceng_launcher_error )
					.setMessage( R.string.cstrike_game_check )
					.setPositiveButton( R.string.srceng_launcher_ok, null )
					.show();

			return;
		}

		saveSettings( editor );

		// No Steam anywhere: write the identity block and go.
		writeNoSteamDefaults( GamePath.getText().toString() );

		// The legacy master is gone, so the address list comes from a public
		// CSS index on a background thread.  Seeded before the engine starts
		// so the first FIND SERVERS press has something to probe.
		refreshServerList( GamePath.getText().toString() );

		startActivity( prepareIntent( new Intent( LauncherActivity.this, SDLActivity.class ) ) );
	}

	public void onPause()
	{
		saveSettings( mPref.edit() );
		super.onPause();
	}
}
