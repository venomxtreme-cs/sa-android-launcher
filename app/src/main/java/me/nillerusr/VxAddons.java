package me.nillerusr;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.util.Log;

import com.venomxtreme.valvesource.R;

/**
 * SourceMod / MetaMod addon payload handling for the Android launcher.
 *
 * The APK carries the architecture-independent addon tree as assets/addons.zip
 * (configs, gamedata, translations, scripting includes, metamod configs).  The
 * native libraries live in the APK's jniLibs as lib*.so.  On a game path we
 * extract the data tree to <gamepath>/cstrike/addons and toggle SourceMod by
 * writing or removing addons/metamod/sourcemod.vdf.
 */
public final class VxAddons
{
	private static final String TAG = "VxAddons";

	public static final String PREF_METAMOD = "vx_metamod_enabled";
	public static final String PREF_SOURCEMOD = "vx_sourcemod_enabled";
	private static final String PREF_STAMP = "vx_addons_stamp";

	private static final String ASSET_ZIP = "addons.zip";
	private static final String STAMP_FILE = ".vx_addons_stamp";
	private static final int MAX_ENTRIES = 4096;
	private static final long MAX_TOTAL_BYTES = 64L * 1024L * 1024L;

	private static final String SOURCEMOD_VDF =
			"\"Metamod Plugin\"\n" +
			"{\n" +
			"\t\"alias\"\t\t\"sourcemod\"\n" +
			"\t\"file\"\t\t\"addons/sourcemod/bin/sourcemod_mm\"\n" +
			"}\n";

	private VxAddons() {}

	public static boolean isMetaModEnabled( SharedPreferences pref )
	{
		return pref.getBoolean( PREF_METAMOD, false );
	}

	public static boolean isSourceModEnabled( SharedPreferences pref )
	{
		return pref.getBoolean( PREF_SOURCEMOD, false );
	}

	public static File addonsDir( String gamePath )
	{
		return new File( new File( gamePath ), "cstrike/addons" );
	}

	public static File sourceModVdf( String gamePath )
	{
		return new File( addonsDir( gamePath ), "metamod/sourcemod.vdf" );
	}

	/**
	 * Write or remove addons/metamod/sourcemod.vdf so the MetaMod loader picks
	 * SourceMod up only while the launcher toggle is on.
	 */
	public static boolean syncSourceModVdf( String gamePath, boolean sourceModEnabled )
	{
		if( gamePath == null || gamePath.isEmpty() )
			return false;

		File vdf = sourceModVdf( gamePath );
		try
		{
			if( !sourceModEnabled )
			{
				if( vdf.exists() )
					vdf.delete();
				return true;
			}

			File parent = vdf.getParentFile();
			if( parent != null && !parent.isDirectory() && !parent.mkdirs() )
				return false;

			FileOutputStream out = new FileOutputStream( vdf, false );
			try
			{
				out.write( SOURCEMOD_VDF.getBytes( StandardCharsets.UTF_8 ) );
				out.flush();
			}
			finally
			{
				out.close();
			}
			return true;
		}
		catch( IOException | SecurityException e )
		{
			Log.w( TAG, "sourcemod.vdf sync failed: " + e );
			return false;
		}
	}

	/** Create the SourceMod runtime directories even when the zip has no
	 *  entries for them (empty directories are not stored in the zip). */
	private static void ensureModDirs( File addons )
	{
		String[] dirs = {
			"sourcemod/plugins",
			"sourcemod/extensions",
			"sourcemod/configs",
			"sourcemod/gamedata",
			"sourcemod/translations",
			"sourcemod/logs",
			"metamod"
		};
		for( String rel : dirs )
		{
			File d = new File( addons, rel );
			if( !d.isDirectory() )
				d.mkdirs();
		}
	}

	/**
	 * Extract assets/addons.zip into <gamepath>/cstrike/addons when missing or
	 * when the APK's addon stamp changed.  Shared libraries (.so) are never
	 * extracted; those load from the APK's native library directory.
	 */
	public static boolean ensureAddonsExtracted( Context context, String gamePath )
	{
		if( context == null || gamePath == null || gamePath.isEmpty() )
			return false;

		File addons = addonsDir( gamePath );
		String stamp = context.getString( R.string.vx_addons_stamp );
		File stampFile = new File( addons, STAMP_FILE );
		SharedPreferences pref = context.getSharedPreferences( "mod", 0 );

		if( addons.isDirectory()
				&& stampFile.isFile()
				&& stamp.equals( pref.getString( PREF_STAMP, "" ) )
				&& readSmallText( stampFile ).trim().equals( stamp ) )
		{
			ensureModDirs( addons );
			return true;
		}

		if( !addons.isDirectory() && !addons.mkdirs() )
		{
			Log.w( TAG, "cannot create " + addons );
			return false;
		}
		ensureModDirs( addons );

		AssetManager am = context.getAssets();
		int entries = 0;
		long total = 0;

		try( ZipInputStream zin = new ZipInputStream( new BufferedInputStream( am.open( ASSET_ZIP ) ) ) )
		{
			ZipEntry entry;
			byte[] buf = new byte[ 8192 ];

			while( ( entry = zin.getNextEntry() ) != null )
			{
				if( ++entries > MAX_ENTRIES )
				{
					Log.w( TAG, "addons.zip entry cap exceeded" );
					return false;
				}

				String name = entry.getName().replace( '\\', '/' );
				if( name.endsWith( "/" ) || entry.isDirectory() )
					continue;

				// MetaMod/SourceMod binaries come from jniLibs, never the zip.
				if( name.toLowerCase().endsWith( ".so" ) )
					continue;

				if( name.startsWith( "/" ) || name.contains( ".." ) )
				{
					Log.w( TAG, "skipping unsafe zip entry: " + name );
					continue;
				}

				File dst = new File( addons, name );
				File parent = dst.getParentFile();
				if( parent != null && !parent.isDirectory() && !parent.mkdirs() )
					return false;

				long written = 0;
				FileOutputStream out = new FileOutputStream( dst, false );
				try
				{
					int n;
					while( ( n = zin.read( buf ) ) != -1 )
					{
						if( n == 0 )
							continue;
						written += n;
						total += n;
						if( total > MAX_TOTAL_BYTES )
						{
							Log.w( TAG, "addons.zip size cap exceeded" );
							out.close();
							return false;
						}
						out.write( buf, 0, n );
					}
					out.flush();
				}
				finally
				{
					out.close();
				}
				Log.v( TAG, "extracted " + name + " (" + written + " bytes)" );
			}
		}
		catch( IOException | SecurityException e )
		{
			Log.w( TAG, "addons.zip extraction failed: " + e );
			return false;
		}

		try
		{
			FileOutputStream out = new FileOutputStream( stampFile, false );
			try
			{
				out.write( stamp.getBytes( StandardCharsets.UTF_8 ) );
				out.flush();
			}
			finally
			{
				out.close();
			}
		}
		catch( IOException e )
		{
			Log.w( TAG, "addons stamp write failed: " + e );
		}

		pref.edit().putString( PREF_STAMP, stamp ).commit();
		Log.i( TAG, "addons extracted: " + entries + " entries, " + total + " bytes" );
		return true;
	}

	/**
	 * Apply the persisted toggles to disk before the engine starts.
	 * Returns true when the addon data is ready for the requested state.
	 */
	public static boolean prepareForLaunch( Context context, String gamePath, boolean metaMod, boolean sourceMod )
	{
		boolean ok = true;
		if( metaMod || sourceMod )
			ok = ensureAddonsExtracted( context, gamePath );

		syncSourceModVdf( gamePath, metaMod && sourceMod );
		return ok;
	}

	/** Number of files in <gamepath>/cstrike/addons, used for the MODS status line. */
	public static int countFiles( String gamePath )
	{
		File addons = addonsDir( gamePath );
		if( !addons.isDirectory() )
			return 0;

		int count = 0;
		// Bounded walk; the tree has fewer than a thousand files.
		java.util.ArrayDeque<String> dirs = new java.util.ArrayDeque<>();
		dirs.add( addons.getAbsolutePath() );
		while( !dirs.isEmpty() && count < 10000 )
		{
			File dir = new File( dirs.removeFirst() );
			File[] list = dir.listFiles();
			if( list == null )
				continue;
			for( File f : list )
			{
				if( f.isDirectory() )
					dirs.addLast( f.getAbsolutePath() );
				else
					count++;
			}
		}
		return count;
	}

	private static String readSmallText( File file )
	{
		try( InputStream in = new java.io.FileInputStream( file ) )
		{
			byte[] buf = new byte[ 128 ];
			int n = in.read( buf );
			if( n <= 0 )
				return "";
			return new String( buf, 0, n, StandardCharsets.UTF_8 );
		}
		catch( IOException e )
		{
			return "";
		}
	}
}
