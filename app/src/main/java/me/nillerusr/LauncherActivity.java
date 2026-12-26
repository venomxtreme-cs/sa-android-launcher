package me.nillerusr;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.libsdl.app.SDLActivity;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.text.Editable;
import android.text.Html;
import android.text.TextWatcher;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.venomxtreme.valvesource.R;
import me.sanyasho.util.SharedUtil;
import su.xash.fwgslib.CertCheck;

public class LauncherActivity extends Activity
{
	public static String TAG = "LauncherActivity";

	private static final int STEAM_AUTH_PORT = 27099;
	private static final int STEAM_AUTH_PROBE_TIMEOUT_MS = 900;
	private static final int STEAM_AUTH_PROFILE_MAX = 4096;

	public static String MOD_NAME = "cstrike";
	public static String PKG_NAME;

	static EditText cmdArgs = null, GamePath = null;
	public SharedPreferences mPref;
	private UpdateGate updateGate;

	private TextView statusText;
	private TextView statusDetail;
	private TextView configStatus;
	private TextView steamMode;
	private View statusDot;
	private ObjectAnimator statusPulse;

	private View tabMainContent;
	private View tabModsContent;
	private Button tabMainButton;
	private Button tabModsButton;
	private Switch switchMetaMod;
	private Switch switchSourceMod;
	private TextView modsStatus;
	private LinearLayout pluginsList;
	private TextView pluginsCount;
	private TextView pluginsStatus;
	private Button buttonImportAddon;
	private TextView importStatus;
	private int pluginsRequestSeq;
	private boolean updatingSwitches;
	private volatile boolean launchInProgress;

	final static int REQUEST_PERMISSIONS = 42;
	private static final int REQUEST_IMPORT_ADDON = 43;
	private static final int MAX_PLUGIN_ROWS = 250;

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
		setTheme( R.style.LauncherTheme );
		super.onCreate( savedInstanceState );
		PKG_NAME = getApplication().getPackageName();
		requestWindowFeature( Window.FEATURE_NO_TITLE );

		/*if( CertCheck.dumbAntiMoronCheck( this ) )
		{
			Toast.makeText( this, "Buckle the fuck up little doggy", Toast.LENGTH_LONG ).show();

			finish();
			return;
		}*/

		mPref = getSharedPreferences( "mod", 0 );

		setContentView( R.layout.activity_launcher );

		// Keep the initial viewport at the top: without this the focused path field
		// makes the ScrollView scroll down on first layout and clips the hero.
		View launcherContent = findViewById( R.id.launcher_content );
		launcherContent.setFocusableInTouchMode( true );
		launcherContent.requestFocus();

		View bodyScroll = findViewById( R.id.body_scroll );
		if( bodyScroll != null )
			bodyScroll.post( () -> bodyScroll.scrollTo( 0, 0 ) );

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

		setupTabs();

		// HUD status bindings
		statusText = findViewById( R.id.status_text );
		statusDetail = findViewById( R.id.status_detail );
		configStatus = findViewById( R.id.config_status );
		steamMode = findViewById( R.id.steam_mode );
		statusDot = findViewById( R.id.status_dot );

		GamePath.addTextChangedListener( new TextWatcher()
		{
			public void beforeTextChanged( CharSequence s, int start, int count, int after ) {}
			public void onTextChanged( CharSequence s, int start, int before, int count ) {}

			public void afterTextChanged( Editable s )
			{
				updateLaunchStatus();
				updateModsStatus( true );
			}
		} );

		updateLaunchStatus();
		animateLauncherIn();

		// permissions check
		applyPermissions( new String[] { Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.RECORD_AUDIO }, REQUEST_PERMISSIONS );

		// Identity and ticket source.  The launcher writes cstrike/autoexec.cfg
		// from custom_steamid.txt and the live Steam Auth companion state.
		// Probe on a worker: the companion socket can block up to a second and
		// Android kills activities that stall on the UI thread at startup.
		final String startupGamePath = GamePath.getText().toString();
		new Thread( () ->
		{
			final String startupAuthMode = writeNoSteamDefaults( startupGamePath );
			runOnUiThread( () -> updateAuthModeLabel( startupAuthMode ) );
		}, "vx-startup-auth" ).start();

		// Release gate.  The launcher stays locked only when the release channel
		// says this install is outdated.  An up-to-date or unconfigured build
		// starts normally, including with no network.
		View updateRow = findViewById( R.id.row_update );
		TextView updateStatus = findViewById( R.id.update_status );

		// Test / no-prompt release builds have no update channel.  Hide the
		// update row and skip the gate entirely so nothing is checked or shown.
		if( updateRow != null && !UpdateManager.isUpdateChannelConfigured( this ) )
			updateRow.setVisibility( View.GONE );

		updateGate = new UpdateGate( this );
		if( updateRow != null )
			updateRow.setOnClickListener( v -> updateGate.recheck() );
		if( updateStatus != null )
			updateGate.setRowListener( ( label, color ) ->
			{
				updateStatus.setText( label );
				updateStatus.setTextColor( color );
			} );
		updateGate.start( null );
	}

	//----------------------------------------------------------------------------------------
	// Tabs + Mods/Addons tab
	//----------------------------------------------------------------------------------------
	private void setupTabs()
	{
		tabMainContent = findViewById( R.id.tab_main_content );
		tabModsContent = findViewById( R.id.tab_mods_content );
		tabMainButton = findViewById( R.id.tab_main );
		tabModsButton = findViewById( R.id.tab_mods );
		switchMetaMod = findViewById( R.id.switch_metamod );
		switchSourceMod = findViewById( R.id.switch_sourcemod );
		modsStatus = findViewById( R.id.mods_status );
		pluginsList = findViewById( R.id.plugins_list );
		pluginsCount = findViewById( R.id.plugins_count );
		pluginsStatus = findViewById( R.id.plugins_status );
		buttonImportAddon = findViewById( R.id.button_import_addon );
		importStatus = findViewById( R.id.import_status );

		tabMainButton.setOnClickListener( v -> selectTab( true ) );
		tabModsButton.setOnClickListener( v -> selectTab( false ) );
		if( buttonImportAddon != null )
			buttonImportAddon.setOnClickListener( v -> openAddonPicker() );

		boolean meta = VxAddons.isMetaModEnabled( mPref );
		boolean source = VxAddons.isSourceModEnabled( mPref ) && meta;

		updatingSwitches = true;
		switchMetaMod.setChecked( meta );
		switchSourceMod.setChecked( source );
		updatingSwitches = false;

		switchMetaMod.setOnCheckedChangeListener( ( button, checked ) ->
		{
			if( updatingSwitches )
				return;
			updatingSwitches = true;
			if( !checked )
				switchSourceMod.setChecked( false );
			updatingSwitches = false;
			persistModToggles();
		} );

		switchSourceMod.setOnCheckedChangeListener( ( button, checked ) ->
		{
			if( updatingSwitches )
				return;
			updatingSwitches = true;
			if( checked && !switchMetaMod.isChecked() )
				switchMetaMod.setChecked( true );
			updatingSwitches = false;
			persistModToggles();
		} );

		selectTab( true );
		updateModsStatus( true );
		refreshPlugins();
	}

	private void selectTab( boolean mainTab )
	{
		if( tabMainContent == null || tabModsContent == null )
			return;
		tabMainContent.setVisibility( mainTab ? View.VISIBLE : View.GONE );
		tabModsContent.setVisibility( mainTab ? View.GONE : View.VISIBLE );
		tabMainButton.setAlpha( mainTab ? 1f : 0.55f );
		tabModsButton.setAlpha( mainTab ? 0.55f : 1f );
		tabMainButton.setSelected( mainTab );
		tabModsButton.setSelected( !mainTab );
		if( !mainTab )
			refreshPlugins();
	}

	private void persistModToggles()
	{
		final boolean meta = switchMetaMod != null && switchMetaMod.isChecked();
		final boolean source = meta && switchSourceMod != null && switchSourceMod.isChecked();

		mPref.edit()
				.putBoolean( VxAddons.PREF_METAMOD, meta )
				.putBoolean( VxAddons.PREF_SOURCEMOD, source )
				.commit();

		updateModsStatus( true );

		final String gamePath = GamePath != null ? GamePath.getText().toString().trim() : "";
		if( meta || source )
		{
			new Thread( () ->
			{
				boolean ok = VxAddons.ensureAddonsExtracted( getApplicationContext(), gamePath );
				VxAddons.syncSourceModVdf( gamePath, source );
				final boolean extractedOk = ok;
				runOnUiThread( () ->
				{
					updateModsStatus( extractedOk );
					refreshPlugins();
				} );
			}, "vx-addons-extract" ).start();
		}
		else
		{
			VxAddons.syncSourceModVdf( gamePath, false );
		}
	}

	private void updateModsStatus( boolean extractedOk )
	{
		if( modsStatus == null || switchMetaMod == null || switchSourceMod == null )
			return;

		boolean meta = switchMetaMod.isChecked();
		boolean source = meta && switchSourceMod.isChecked();
		String gamePath = GamePath != null ? GamePath.getText().toString().trim() : "";
		StringBuilder sb = new StringBuilder();

		if( !meta )
			sb.append( getString( R.string.launcher_mods_status_off ) );
		else if( source )
			sb.append( getString( R.string.launcher_mods_status_on_both ) );
		else
			sb.append( getString( R.string.launcher_mods_status_on_meta ) );

		if( meta || source )
		{
			int files = VxAddons.countFiles( gamePath );
			sb.append( "  " );
			if( !extractedOk )
				sb.append( getString( R.string.launcher_mods_files_failed ) );
			else if( files > 0 )
				sb.append( getString( R.string.launcher_mods_files_ready, files ) );
			else
				sb.append( getString( R.string.launcher_mods_files_missing ) );
		}

		modsStatus.setText( sb.toString() );
		modsStatus.setTextColor( getColor( meta ? R.color.vx_green : R.color.vx_cyan ) );
	}

	//----------------------------------------------------------------------------------------
	// Mods tab: per-plugin switches + addon file import
	//----------------------------------------------------------------------------------------
	private void refreshPlugins()
	{
		if( pluginsList == null )
			return;

		final int seq = ++pluginsRequestSeq;
		final String gamePath = GamePath != null ? GamePath.getText().toString().trim() : "";

		if( pluginsStatus != null )
		{
			pluginsStatus.setVisibility( View.VISIBLE );
			pluginsStatus.setText( R.string.launcher_mods_plugins_scanning );
		}

		new Thread( () ->
		{
			final List<VxAddons.PluginEntry> plugins = VxAddons.listPlugins( gamePath );
			runOnUiThread( () ->
			{
				if( seq != pluginsRequestSeq || isFinishing() || isDestroyed() )
					return;
				renderPlugins( plugins, gamePath );
			} );
		}, "vx-plugins-scan" ).start();
	}

	private void renderPlugins( List<VxAddons.PluginEntry> plugins, String gamePath )
	{
		if( pluginsList == null )
			return;

		pluginsList.removeAllViews();

		int enabledCount = 0;
		int disabledCount = 0;
		for( VxAddons.PluginEntry entry : plugins )
		{
			if( entry.enabled )
				enabledCount++;
			else
				disabledCount++;
		}

		if( pluginsCount != null )
		{
			pluginsCount.setText( plugins.isEmpty() ? ""
					: getString( R.string.launcher_mods_plugins_count, enabledCount, disabledCount ) );
		}

		if( pluginsStatus != null )
		{
			if( plugins.isEmpty() )
			{
				pluginsStatus.setVisibility( View.VISIBLE );
				pluginsStatus.setText( R.string.launcher_mods_plugins_empty );
			}
			else
			{
				pluginsStatus.setVisibility( View.GONE );
				pluginsStatus.setText( "" );
			}
		}

		LayoutInflater inflater = LayoutInflater.from( this );
		int rowCount = Math.min( plugins.size(), MAX_PLUGIN_ROWS );
		for( int i = 0; i < rowCount; i++ )
		{
			final VxAddons.PluginEntry entry = plugins.get( i );
			View row = inflater.inflate( R.layout.item_plugin, pluginsList, false );
			TextView name = row.findViewById( R.id.plugin_name );
			TextView path = row.findViewById( R.id.plugin_path );
			Switch sw = row.findViewById( R.id.plugin_switch );

			name.setText( entry.name );
			name.setTextColor( getColor( entry.enabled ? R.color.vx_text : R.color.vx_muted ) );
			path.setText( ( entry.enabled ? "plugins/" : "plugins/disabled/" ) + entry.relPath );
			bindPluginSwitch( sw, entry, gamePath );
			pluginsList.addView( row );
		}

		if( plugins.size() > MAX_PLUGIN_ROWS && pluginsStatus != null )
		{
			pluginsStatus.setVisibility( View.VISIBLE );
			pluginsStatus.setText( getString( R.string.launcher_mods_plugins_truncated, MAX_PLUGIN_ROWS ) );
		}
	}

	private void stylePluginSwitch( Switch sw, boolean enabled )
	{
		sw.setThumbTintList( ColorStateList.valueOf(
				getColor( enabled ? R.color.vx_green : R.color.vx_muted_dim ) ) );
		sw.setTrackTintList( ColorStateList.valueOf(
				getColor( enabled ? R.color.vx_green_dim : R.color.vx_stroke_soft ) ) );
	}

	private void bindPluginSwitch( final Switch sw, final VxAddons.PluginEntry entry, final String gamePath )
	{
		sw.setOnCheckedChangeListener( null );
		sw.setChecked( entry.enabled );
		stylePluginSwitch( sw, entry.enabled );
		sw.setOnCheckedChangeListener( ( button, checked ) ->
		{
			if( checked == entry.enabled )
				return;
			button.setEnabled( false );
			new Thread( () ->
			{
				final boolean ok = VxAddons.setPluginEnabled( gamePath, entry.relPath, checked );
				runOnUiThread( () ->
				{
					if( isFinishing() || isDestroyed() )
						return;
					button.setEnabled( true );
					if( ok )
					{
						Toast.makeText( LauncherActivity.this,
								getString( checked ? R.string.launcher_mods_plugin_on : R.string.launcher_mods_plugin_off,
										entry.relPath ),
								Toast.LENGTH_SHORT ).show();
						refreshPlugins();
					}
					else
					{
						bindPluginSwitch( sw, entry, gamePath );
						Toast.makeText( LauncherActivity.this,
								getString( R.string.launcher_mods_plugin_move_failed, entry.relPath ),
								Toast.LENGTH_LONG ).show();
					}
				} );
			}, "vx-plugin-toggle" ).start();
		} );
	}

	private void openAddonPicker()
	{
		String gamePath = GamePath != null ? GamePath.getText().toString().trim() : "";
		if( gamePath.isEmpty() || !new File( gamePath ).isDirectory() )
		{
			Toast.makeText( this, R.string.launcher_mods_import_need_path, Toast.LENGTH_SHORT ).show();
			return;
		}

		Intent intent = new Intent( Intent.ACTION_OPEN_DOCUMENT );
		intent.addCategory( Intent.CATEGORY_OPENABLE );
		intent.setType( "*/*" );
		intent.addFlags( Intent.FLAG_GRANT_READ_URI_PERMISSION );
		try
		{
			startActivityForResult( intent, REQUEST_IMPORT_ADDON );
		}
		catch( ActivityNotFoundException e )
		{
			Toast.makeText( this, R.string.launcher_mods_import_no_picker, Toast.LENGTH_SHORT ).show();
		}
	}

	@Override
	protected void onActivityResult( int requestCode, int resultCode, Intent data )
	{
		super.onActivityResult( requestCode, resultCode, data );
		if( requestCode != REQUEST_IMPORT_ADDON || resultCode != RESULT_OK || data == null )
			return;

		final Uri uri = data.getData();
		if( uri == null )
			return;

		final String gamePath = GamePath != null ? GamePath.getText().toString().trim() : "";
		if( importStatus != null )
		{
			importStatus.setTextColor( getColor( R.color.vx_muted ) );
			importStatus.setText( R.string.launcher_mods_import_busy );
		}
		if( buttonImportAddon != null )
			buttonImportAddon.setEnabled( false );

		new Thread( () ->
		{
			final VxAddonImport.Result result = VxAddonImport.importFromUri(
					getApplicationContext(), gamePath, uri );
			runOnUiThread( () ->
			{
				if( isFinishing() || isDestroyed() )
					return;
				if( buttonImportAddon != null )
					buttonImportAddon.setEnabled( true );

				if( result.ok )
				{
					String msg = getString( R.string.launcher_mods_import_done,
							result.fileName, result.relativePath );
					if( importStatus != null )
					{
						importStatus.setTextColor( getColor( R.color.vx_green ) );
						importStatus.setText( msg );
					}
					Toast.makeText( LauncherActivity.this, msg, Toast.LENGTH_LONG ).show();
					updateModsStatus( true );
					refreshPlugins();
				}
				else
				{
					String msg = getString( R.string.launcher_mods_import_failed, result.message );
					if( importStatus != null )
					{
						importStatus.setTextColor( getColor( R.color.vx_orange_hot ) );
						importStatus.setText( msg );
					}
					Toast.makeText( LauncherActivity.this, msg, Toast.LENGTH_LONG ).show();
				}
			} );
		}, "vx-addon-import" ).start();
	}

	//----------------------------------------------------------------------------------------
	// Identity and ticket source
	//
	// /sdcard/srceng/custom_steamid.txt holds a SteamID64 ("76561199844625966")
	// or a legacy rendered id ("STEAM_0:0:94118019") on its first line.  When the
	// file is present the value is written into cstrike/autoexec.cfg; when it is
	// absent the block carries nothing and the engine falls back to its device
	// id.  The block is stripped and rewritten on every launch, so a stale value
	// never survives a file change.
	//
	// vx_auth_mode is chosen from the Steam Auth companion over loopback:
	// signed in and owns CS:S (AppID 240) -> "live"; companion offline, signed
	// out, still checking ownership, or the account has no CS:S -> "revemu".
	// The engine reads the live ticket only in live/auto, so a no-game account
	// never sends a Steam ticket it cannot validate.
	//----------------------------------------------------------------------------------------
	private String writeNoSteamDefaults( String gamePath )
	{
		if ( gamePath == null || gamePath.isEmpty() )
			return "revemu";

		try
		{
			File gameDir = new File( gamePath );
			if ( !gameDir.isDirectory() )
				return "revemu";

			File cfgDir = new File( gameDir, MOD_NAME + "/cfg" );
			if ( !cfgDir.isDirectory() && !cfgDir.mkdirs() )
				return "revemu";

			final String begin = "// vx-identity begin";
			final String end = "// vx-identity end";

			String steamID = readCustomSteamID();
			String authMode = resolveAuthMode();

			StringBuilder block = new StringBuilder();
			block.append( begin ).append( '\n' );
			if ( !steamID.isEmpty() )
				block.append( "cl_customsteamid \"" ).append( steamID ).append( "\"\n" );
			block.append( "vx_auth_mode \"" ).append( authMode ).append( "\"\n" );
			block.append( end ).append( '\n' );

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
			return authMode;
		}
		catch ( IOException | SecurityException e )
		{
			Log.w( TAG, "identity block skipped: " + e );
			return "revemu";
		}
	}

	// Ask the on-device companion for the signed-in account profile.  The
	// socket runs on a worker thread because Android rejects network I/O on
	// the UI thread; the caller waits at most STEAM_AUTH_PROBE_TIMEOUT_MS.
	private String resolveAuthMode()
	{
		final String[] mode = { "revemu" };
		Thread probe = new Thread( () ->
		{
			String profile = readCompanionProfile();
			if( profile != null && profileOwnsCss( profile ) )
				mode[0] = "live";
		}, "vx-auth-probe" );
		probe.setDaemon( true );
		probe.start();

		try
		{
			probe.join( STEAM_AUTH_PROBE_TIMEOUT_MS );
		}
		catch( InterruptedException e )
		{
			Thread.currentThread().interrupt();
			return "revemu";
		}

		if( probe.isAlive() )
		{
			Log.w( TAG, "Steam Auth companion probe timed out; vx_auth_mode=revemu" );
			return "revemu";
		}

		Log.i( TAG, "Steam Auth companion checked; vx_auth_mode=" + mode[0] );
		return mode[0];
	}

	private static boolean profileOwnsCss( String profile )
	{
		for( String line : profile.split( "\n" ) )
		{
			if( line.trim().equals( "owns=1" ) )
				return true;
		}
		return false;
	}

	private String readCompanionProfile()
	{
		try( Socket socket = new Socket() )
		{
			socket.connect( new InetSocketAddress( InetAddress.getLoopbackAddress(), STEAM_AUTH_PORT ), 350 );
			socket.setSoTimeout( 400 );

			socket.getOutputStream().write( "PROFILE\n".getBytes( StandardCharsets.US_ASCII ) );
			socket.getOutputStream().flush();

			DataInputStream in = new DataInputStream( socket.getInputStream() );
			byte[] lenBuf = new byte[ 4 ];
			in.readFully( lenBuf );
			int len = ( lenBuf[ 0 ] & 0xff )
					| ( ( lenBuf[ 1 ] & 0xff ) << 8 )
					| ( ( lenBuf[ 2 ] & 0xff ) << 16 )
					| ( ( lenBuf[ 3 ] & 0xff ) << 24 );
			if( len <= 0 || len > STEAM_AUTH_PROFILE_MAX )
				return null;

			byte[] body = new byte[ len ];
			in.readFully( body );
			return new String( body, StandardCharsets.UTF_8 );
		}
		catch( IOException | SecurityException e )
		{
			return null;
		}
	}

	private void updateAuthModeLabel( String authMode )
	{
		if( steamMode == null )
			return;
		steamMode.setText( "live".equals( authMode )
				? R.string.launcher_config_steam_live
				: R.string.launcher_config_steam_revemu );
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

	private void updateLaunchStatus()
	{
		if( statusText == null || GamePath == null )
			return;

		String path = GamePath.getText().toString().trim();
		boolean ready = false;

		if( !path.isEmpty() )
		{
			File gameDir = new File( path );
			File strikeDir = new File( gameDir, "cstrike" );
			ready = new File( strikeDir, "gameinfo.txt" ).isFile()
					|| new File( strikeDir, "gameinfo.gi" ).isFile();
		}

		int accent = getColor( ready ? R.color.vx_green : R.color.vx_orange );

		statusText.setText( ready ? R.string.launcher_status_ready : R.string.launcher_status_path );
		statusText.setTextColor( accent );
		statusDetail.setText( ready ? R.string.launcher_status_ready_detail : R.string.launcher_status_path_detail );
		configStatus.setText( ready ? R.string.launcher_status_ready_short : R.string.launcher_status_missing_short );
		configStatus.setTextColor( accent );
		statusDot.setBackgroundResource( ready ? R.drawable.status_dot_ready : R.drawable.status_dot_warn );

		if( statusPulse != null )
			statusPulse.cancel();

		statusDot.setAlpha( 1f );
		statusPulse = ObjectAnimator.ofFloat( statusDot, "alpha", 1f, 0.3f );
		statusPulse.setDuration( 1050 );
		statusPulse.setRepeatCount( ValueAnimator.INFINITE );
		statusPulse.setRepeatMode( ValueAnimator.REVERSE );
		statusPulse.start();
	}

	private void animateLauncherIn()
	{
		View content = findViewById( R.id.launcher_content );
		if( content == null )
			return;

		float density = getResources().getDisplayMetrics().density;
		content.setAlpha( 0f );
		content.setTranslationY( 10f * density );
		content.post( () -> content.animate()
				.alpha( 1f )
				.translationY( 0f )
				.setDuration( 420 )
				.setInterpolator( new DecelerateInterpolator() )
				.start() );
	}

	@Override
	public void onResume()
	{
		super.onResume();
		updateLaunchStatus();
		updateModsStatus( true );
		refreshPlugins();
		new Thread( () ->
		{
			final String authMode = resolveAuthMode();
			runOnUiThread( () -> updateAuthModeLabel( authMode ) );
		}, "vx-resume-auth" ).start();
		if( updateGate != null )
			updateGate.onActivityResume();
	}

	@Override
	public void onDestroy()
	{
		if( statusPulse != null )
			statusPulse.cancel();
		if( updateGate != null )
			updateGate.dismiss();
		super.onDestroy();
	}

	private static final String ABOUT_PREFS = "about_cache";
	private static final String[] ABOUT_DEV_KEYS = { "vx", "moha" };
	private static final String[] ABOUT_DEV_HANDLES = { "vxmohamedytofficials", "moha_kun" };
	private static final String[] ABOUT_DEV_URLS = {
			"https://youtube.com/@vxmohamedytofficials",
			"https://youtube.com/@moha_kun"
	};

	private static class DeveloperProfile
	{
		String name;
		byte[] avatar;
	}

	public void aboutEngine( View view )
	{
		final Dialog dialog = new Dialog( this, R.style.AboutDialogTheme );
		dialog.requestWindowFeature( Window.FEATURE_NO_TITLE );
		dialog.setContentView( R.layout.dialog_about );
		dialog.setCancelable( true );

		Window window = dialog.getWindow();
		if( window != null )
		{
			window.setBackgroundDrawable( new ColorDrawable( Color.TRANSPARENT ) );
			window.setStatusBarColor( Color.TRANSPARENT );
			window.setNavigationBarColor( getColor( R.color.vx_bg ) );
		}

		dialog.findViewById( R.id.about_button_ok ).setOnClickListener( v -> dialog.cancel() );
		dialog.findViewById( R.id.about_button_close ).setOnClickListener( v -> dialog.cancel() );
		dialog.findViewById( R.id.about_dev_vx ).setOnClickListener( v -> openUrl( ABOUT_DEV_URLS[ 0 ] ) );
		dialog.findViewById( R.id.about_dev_moha ).setOnClickListener( v -> openUrl( ABOUT_DEV_URLS[ 1 ] ) );

		// Keep the dialog viewport at the top and off the focus-scroll path.
		View aboutContent = dialog.findViewById( R.id.about_content );
		aboutContent.setFocusableInTouchMode( true );
		aboutContent.requestFocus();

		ScrollView aboutScroll = dialog.findViewById( R.id.about_scroll );
		if( aboutScroll != null )
			aboutScroll.post( () -> aboutScroll.scrollTo( 0, 0 ) );

		final ImageView[] avatars = {
				(ImageView) dialog.findViewById( R.id.about_dev_vx_avatar ),
				(ImageView) dialog.findViewById( R.id.about_dev_moha_avatar )
		};
		final TextView[] names = {
				(TextView) dialog.findViewById( R.id.about_dev_vx_name ),
				(TextView) dialog.findViewById( R.id.about_dev_moha_name )
		};

		refreshDeveloperProfiles( dialog, avatars, names );

		animateAboutIn( dialog );
		dialog.show();

		// Some OEM builds only honour match_parent for a non-floating dialog after show().
		if( window != null )
			window.setLayout( ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT );
	}

	private void refreshDeveloperProfiles( final Dialog dialog, final ImageView[] avatars, final TextView[] names )
	{
		final SharedPreferences cache = getSharedPreferences( ABOUT_PREFS, Context.MODE_PRIVATE );

		new Thread( () ->
		{
			for( int i = 0; i < ABOUT_DEV_KEYS.length; i++ )
			{
				final int idx = i;
				final String key = ABOUT_DEV_KEYS[ idx ];

				// Show the last known profile right away, then refresh it from YouTube.
				final Bitmap cachedAvatar = loadCachedAvatar( key );
				final String cachedName = cache.getString( "name_" + key, "" );
				if( cachedAvatar != null || !cachedName.isEmpty() )
				{
					runOnUiThread( () ->
					{
						if( !cachedName.isEmpty() )
							names[ idx ].setText( cachedName );
						if( cachedAvatar != null )
							avatars[ idx ].setImageBitmap( cachedAvatar );
					} );
				}

				final DeveloperProfile fresh = fetchDeveloperProfile( ABOUT_DEV_HANDLES[ idx ] );
				if( fresh == null )
					continue;

				if( fresh.name != null && !fresh.name.isEmpty() )
					cache.edit().putString( "name_" + key, fresh.name ).apply();
				if( fresh.avatar != null )
					saveCachedAvatar( key, fresh.avatar );

				final Bitmap freshBitmap = fresh.avatar != null
						? BitmapFactory.decodeByteArray( fresh.avatar, 0, fresh.avatar.length )
						: null;

				runOnUiThread( () ->
				{
					if( fresh.name != null && !fresh.name.isEmpty() )
						names[ idx ].setText( fresh.name );
					if( freshBitmap != null )
						avatars[ idx ].setImageBitmap( freshBitmap );
				} );
			}
		}, "about-profile-refresh" ).start();
	}

	private void openUrl( String url )
	{
		try
		{
			Intent intent = new Intent( Intent.ACTION_VIEW, Uri.parse( url ) );
			intent.addFlags( Intent.FLAG_ACTIVITY_NEW_TASK );
			startActivity( intent );
		}
		catch( ActivityNotFoundException e )
		{
			Toast.makeText( this, R.string.about_no_browser, Toast.LENGTH_SHORT ).show();
		}
	}

	private void animateAboutIn( Dialog dialog )
	{
		View content = dialog.findViewById( R.id.about_content );
		if( content == null )
			return;

		float density = getResources().getDisplayMetrics().density;
		content.setAlpha( 0f );
		content.setTranslationY( 12f * density );
		content.post( () -> content.animate()
				.alpha( 1f )
				.translationY( 0f )
				.setDuration( 380 )
				.setInterpolator( new DecelerateInterpolator() )
				.start() );
	}

	private File avatarCacheFile( String key )
	{
		return new File( getFilesDir(), "about_avatar_" + key + ".jpg" );
	}

	private Bitmap loadCachedAvatar( String key )
	{
		try
		{
			File file = avatarCacheFile( key );
			if( !file.isFile() || file.length() == 0 )
				return null;
			return BitmapFactory.decodeFile( file.getAbsolutePath() );
		}
		catch( Exception e )
		{
			return null;
		}
	}

	private void saveCachedAvatar( String key, byte[] data )
	{
		try
		{
			File tmp = new File( getFilesDir(), "about_avatar_" + key + ".tmp" );
			try( FileOutputStream out = new FileOutputStream( tmp ) )
			{
				out.write( data );
			}
			File dest = avatarCacheFile( key );
			if( !tmp.renameTo( dest ) )
			{
				try( FileOutputStream out = new FileOutputStream( dest ) )
				{
					out.write( data );
				}
				tmp.delete();
			}
		}
		catch( Exception e )
		{
			Log.w( TAG, "about: failed to cache avatar " + key, e );
		}
	}

	private static byte[] httpGet( String url, int maxBytes ) throws IOException
	{
		HttpURLConnection conn = (HttpURLConnection) new URL( url ).openConnection();
		conn.setConnectTimeout( 10000 );
		conn.setReadTimeout( 15000 );
		conn.setInstanceFollowRedirects( true );
		conn.setRequestProperty( "User-Agent",
				"Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36" );
		conn.setRequestProperty( "Accept-Language", "en-US,en;q=0.9" );
		try
		{
			if( conn.getResponseCode() != HttpURLConnection.HTTP_OK )
				return null;

			try( InputStream in = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream() )
			{
				byte[] buf = new byte[ 8192 ];
				int read;
				while( ( read = in.read( buf ) ) != -1 )
				{
					out.write( buf, 0, read );
					if( out.size() > maxBytes )
						break;
				}
				return out.toByteArray();
			}
		}
		finally
		{
			conn.disconnect();
		}
	}

	private DeveloperProfile fetchDeveloperProfile( String handle )
	{
		try
		{
			byte[] pageBytes = httpGet( "https://www.youtube.com/@" + handle, 3 * 1024 * 1024 );
			if( pageBytes == null )
				return null;

			String page = new String( pageBytes, "UTF-8" );
			DeveloperProfile profile = new DeveloperProfile();

			Matcher title = Pattern.compile( "<meta property=\"og:title\" content=\"([^\"]*)\"" ).matcher( page );
			if( title.find() )
			{
				String name = Html.fromHtml( title.group( 1 ), Html.FROM_HTML_MODE_LEGACY ).toString().trim();
				name = name.replaceAll( "\\s+", " " );
				if( name.length() > 42 )
					name = name.substring( 0, 41 ).trim() + "\u2026";
				profile.name = name.toUpperCase( Locale.US );
			}

			Matcher avatar = Pattern.compile( "https://yt3\\.googleusercontent\\.com/[A-Za-z0-9_\\-]+" ).matcher( page );
			if( avatar.find() )
			{
				try
				{
					byte[] img = httpGet( avatar.group() + "=s256-c-k-c0x00ffffff-no-rj", 1024 * 1024 );
					if( img != null && img.length > 0 && BitmapFactory.decodeByteArray( img, 0, img.length ) != null )
						profile.avatar = img;
				}
				catch( Exception e )
				{
					Log.w( TAG, "about: avatar download failed for @" + handle, e );
				}
			}

			if( ( profile.name == null || profile.name.isEmpty() ) && profile.avatar == null )
				return null;
			return profile;
		}
		catch( Exception e )
		{
			Log.w( TAG, "about: profile refresh failed for @" + handle, e );
			return null;
		}
	}

	public void saveSettings( SharedPreferences.Editor editor )
	{
		String argv = SharedUtil.prepareArgv( cmdArgs.getText().toString() );
		String gamepath = GamePath.getText().toString();

		editor.putString( "argv", argv );
		editor.putString( "gamepath", gamepath );
		if( switchMetaMod != null && switchSourceMod != null )
		{
			boolean meta = switchMetaMod.isChecked();
			boolean source = meta && switchSourceMod.isChecked();
			editor.putBoolean( VxAddons.PREF_METAMOD, meta );
			editor.putBoolean( VxAddons.PREF_SOURCEMOD, source );
		}
		editor.commit();
	}

	private Intent prepareIntent( Intent i, String authMode )
	{
		String argv = SharedUtil.prepareArgv( cmdArgs.getText().toString() );
		i.addFlags( Intent.FLAG_ACTIVITY_NEW_TASK );
		saveSettings( mPref.edit() );

		// Appended last so the launcher's resolved ticket source wins over any
		// stale +vx_auth_mode typed into the command-line field.
		argv = argv + "+vx_auth_mode " + authMode + " ";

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
		if( updateGate != null && !updateGate.isAllowed() )
		{
			updateGate.recheck();
			return;
		}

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

		if( launchInProgress )
			return;
		launchInProgress = true;

		final String gamePath = GamePath.getText().toString();

		// SourceMod/MetaMod are offline-only.  Persist the toggles, make sure
		// the addon payload is on disk and sync sourcemod.vdf before the engine
		// starts.  ValveActivity2.initNatives turns the prefs into env vars.
		final boolean meta = switchMetaMod != null && switchMetaMod.isChecked();
		final boolean source = meta && switchSourceMod != null && switchSourceMod.isChecked();
		mPref.edit()
				.putBoolean( VxAddons.PREF_METAMOD, meta )
				.putBoolean( VxAddons.PREF_SOURCEMOD, source )
				.commit();

		// Autoexec write and addon extraction touch shared storage: first-run
		// extraction is ~800 files and takes seconds on a phone.  Doing it on
		// the UI thread froze the launcher into an ANR, so do the whole
		// pre-launch prep on a worker and start SDLActivity on the UI thread.
		new Thread( () ->
		{
			boolean ok = true;
			String authMode = writeNoSteamDefaults( gamePath );
			if( meta || source )
				ok = VxAddons.prepareForLaunch( getApplicationContext(), gamePath, meta, source );
			else
				VxAddons.syncSourceModVdf( gamePath, false );

			final boolean addonsOk = ok;
			final String resolvedAuthMode = authMode;
			runOnUiThread( () ->
			{
				launchInProgress = false;
				if( isFinishing() || isDestroyed() )
					return;
				updateAuthModeLabel( resolvedAuthMode );
				if( !addonsOk )
					Toast.makeText( LauncherActivity.this, R.string.launcher_mods_files_failed, Toast.LENGTH_LONG ).show();
				startActivity( prepareIntent( new Intent( LauncherActivity.this, SDLActivity.class ), resolvedAuthMode ) );
			} );
		}, "vx-launch-prep" ).start();
	}

	public void onPause()
	{
		saveSettings( mPref.edit() );
		super.onPause();
	}
}
