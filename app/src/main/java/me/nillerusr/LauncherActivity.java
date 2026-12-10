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

		// Steam is not part of the launcher UI.  If /sdcard/srceng/steam_login.txt
		// exists the session starts silently in the background and keeps
		// cstrike/steamticket.bin fresh; if it does not, the engine plays with a
		// custom identity and nothing is asked of the user.
		SteamAuth.ensure( this, GamePath.getText().toString() );

		writeNoSteamDefaults( GamePath.getText().toString() );

		boolean isCommitEmpty = getResources().getString( R.string.current_commit ).isEmpty();
		boolean isURLEmpty = getResources().getString( R.string.update_url ).isEmpty();

		if( !isCommitEmpty && !isURLEmpty )
		{
			UpdateSystem upd = new UpdateSystem( this );
			upd.execute();
		}
	}

	//----------------------------------------------------------------------------------------
	// Cookie-shape defaults
	//
	// The engine has its own identity ladder (cl_customsteamid_mode) and its own
	// ticket source (cl_steamticket_url / cl_steamticket_file).  Auto (0) is the
	// shape that plays BOTH server families: it starts with the real ticket and
	// walks down to the LAN identity when a server will not take one.  Pinning a
	// fixed shape disables the ladder, which is why no-Steam play used to break
	// ticket servers.
	//
	// /sdcard/srceng/steam_agent.txt holds the ticket agent URL on its first
	// line.  When present it is written into the block, so dropping that file on
	// the device turns ticket servers on without touching the game console.
	// The block is rewritten on every launch so a stale URL never survives.
	//----------------------------------------------------------------------------------------
	private void writeNoSteamDefaults( String gamePath )
	{
		if ( gamePath == null || gamePath.isEmpty() )
			return;

		final String begin = "// vx-cookie-defaults begin";
		final String end = "// vx-cookie-defaults end";

		String agentUrl = readAgentUrl();

		StringBuilder block = new StringBuilder();
		block.append( begin ).append( '\n' );
		block.append( "cl_customsteamid_mode 0\n" );
		block.append( "cl_steamticket_autoretry 1\n" );
		block.append( "cl_steamticket_url \"" ).append( agentUrl ).append( "\"\n" );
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
			Log.w( TAG, "cookie defaults skipped: " + e );
		}
	}

	// First non-empty line of /sdcard/srceng/steam_agent.txt, or "" when the file
	// is absent.  Bounded read: the file is a single URL.
	private String readAgentUrl()
	{
		File spec = new File( Environment.getExternalStorageDirectory(), "srceng/steam_agent.txt" );
		if ( !spec.isFile() )
			return "";

		try
		{
			RandomAccessFile raf = new RandomAccessFile( spec, "r" );
			try
			{
				long len = raf.length();
				if ( len <= 0 || len > 1024 )
					return "";

				byte[] data = new byte[(int) len];
				raf.readFully( data );

				for ( String line : new String( data, "UTF-8" ).split( "\n" ) )
				{
					String url = line.trim();
					if ( url.isEmpty() )
						continue;
					if ( !url.startsWith( "http://" ) && !url.startsWith( "https://" ) )
						return "";
					return url;
				}
			}
			finally
			{
				raf.close();
			}
		}
		catch ( IOException | SecurityException e )
		{
			Log.w( TAG, "agent url unreadable: " + e );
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

		// No Steam UI anywhere: hand the engine its arguments and go.  Ticket
		// minting, when a credential file is present, runs on its own thread and
		// updates cstrike/steamticket.bin while the game is already loading.
		final String gamePath = GamePath.getText().toString();
		SteamAuth.ensure( this, gamePath );

		startActivity( prepareIntent( new Intent( LauncherActivity.this, SDLActivity.class ) ) );
	}

	public void onPause()
	{
		saveSettings( mPref.edit() );
		super.onPause();
	}
}
