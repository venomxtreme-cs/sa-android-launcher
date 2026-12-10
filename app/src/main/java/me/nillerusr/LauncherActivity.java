package me.nillerusr;

import java.io.File;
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
	final static int REQUEST_STEAM_LOGIN = 43;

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

		// Sign in here, in the launcher, before the engine ever starts.  The CM
		// session outlives this activity, so once the account is stored the
		// ticket keeps refreshing itself and this screen stays out of the way.
		SteamAuth.ensure( this, GamePath.getText().toString() );

		if( !SteamAuth.hasSavedLogin( this ) )
			openSteamLogin();

		boolean isCommitEmpty = getResources().getString( R.string.current_commit ).isEmpty();
		boolean isURLEmpty = getResources().getString( R.string.update_url ).isEmpty();

		if( !isCommitEmpty && !isURLEmpty )
		{
			UpdateSystem upd = new UpdateSystem( this );
			upd.execute();
		}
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

		// The Steam auth ticket is minted on this device, from this device's own
		// CM session, and written to cstrike/steamticket.bin - the engine reads
		// it through cl_steamticket_file.  Nothing here needs a PC.
		final String gamePath = GamePath.getText().toString();
		SteamAuth.ensure( this, gamePath );

		// No saved login is not a blocker: the engine falls back to
		// cl_customsteamid / the device id and plays no-VAC servers.  Steam
		// authentication is only needed for VAC-secured ones.
		if( !SteamAuth.hasSavedLogin( this ) && !SteamAuth.hasFreshTicket( new File( gamePath ) ) )
			Toast.makeText( this, "No Steam login: custom id, no-VAC servers only",
					Toast.LENGTH_LONG ).show();

		final Intent engineIntent = prepareIntent(
				new Intent( LauncherActivity.this, SDLActivity.class ) );

		// The wait is up to 12 s when the first mint is still in flight, so it
		// runs off the UI thread and hands the launch back when the blob lands.
		Toast.makeText( this, "Steam: " + SteamAuth.getStatus(), Toast.LENGTH_SHORT ).show();

		Thread waiter = new Thread( () ->
		{
			SteamAuth.waitForTicket( new File( gamePath ), 12000 );

			runOnUiThread( () -> startActivity( engineIntent ) );
		}, "SteamTicketWait" );
		waiter.setDaemon( true );
		waiter.start();
	}

	private void openSteamLogin()
	{
		Intent intent = new Intent( LauncherActivity.this, SteamLoginActivity.class );
		intent.putExtra( SteamLoginActivity.EXTRA_GAME_PATH, GamePath.getText().toString() );
		startActivityForResult( intent, REQUEST_STEAM_LOGIN );
	}

	@Override
	protected void onActivityResult( int requestCode, int resultCode, Intent data )
	{
		super.onActivityResult( requestCode, resultCode, data );

		if( requestCode == REQUEST_STEAM_LOGIN && resultCode == RESULT_OK )
			Toast.makeText( this, "Steam: " + SteamAuth.getStatus(), Toast.LENGTH_LONG ).show();
	}

	public void onPause()
	{
		saveSettings( mPref.edit() );
		super.onPause();
	}
}
