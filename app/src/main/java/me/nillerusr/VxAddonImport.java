package me.nillerusr;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

/**
 * Imports a single user-selected addon file from Android's document picker and
 * places it in the SourceMod folder that owns its type.  Destination routing:
 *
 *   .smx                    -> cstrike/addons/sourcemod/plugins/
 *   .inc                    -> cstrike/addons/sourcemod/scripting/include/
 *   .sp                     -> cstrike/addons/sourcemod/scripting/
 *   .txt root "Phrases"     -> cstrike/addons/sourcemod/translations/
 *   .txt root "Games"       -> cstrike/addons/sourcemod/gamedata/
 *   .cfg named sm_*         -> cstrike/cfg/sourcemod/
 *   other .cfg / .vdf/.json -> cstrike/addons/sourcemod/configs/
 *
 * Existing files with the same name are replaced.  The read is bounded before
 * the destination is touched, so an oversized or unreadable pick leaves disk
 * state unchanged.
 */
public final class VxAddonImport
{
	private static final String TAG = "VxAddonImport";
	public static final long MAX_IMPORT_BYTES = 16L * 1024L * 1024L;
	private static final int MAX_NAME_CHARS = 128;
	private static final int SNIFF_BYTES = 8192;

	public static final class Result
	{
		public final boolean ok;
		public final String fileName;
		/** Destination relative to cstrike, e.g. addons/sourcemod/gamedata/x.txt. */
		public final String relativePath;
		/** Destination path on success, error reason on failure. */
		public final String message;

		private Result( boolean ok, String fileName, String relativePath, String message )
		{
			this.ok = ok;
			this.fileName = fileName;
			this.relativePath = relativePath;
			this.message = message;
		}

		static Result success( String fileName, String relativePath )
		{
			return new Result( true, fileName, relativePath, relativePath );
		}

		static Result failure( String reason )
		{
			return new Result( false, "", "", reason );
		}
	}

	private VxAddonImport() {}

	public static Result importFromUri( Context context, String gamePath, Uri uri )
	{
		if( context == null || uri == null || gamePath == null || gamePath.trim().isEmpty() )
			return Result.failure( "Set the game directory first." );

		File gameDir = new File( gamePath.trim() );
		if( !gameDir.isDirectory() )
			return Result.failure( "Game directory does not exist." );

		String rawName = queryDisplayName( context, uri );
		String fileName = sanitizeName( rawName );
		if( fileName == null )
			return Result.failure( "Could not read the selected file name." );

		byte[] data;
		try( InputStream in = context.getContentResolver().openInputStream( uri ) )
		{
			if( in == null )
				return Result.failure( "Could not open the selected file." );
			data = readBounded( in, MAX_IMPORT_BYTES );
		}
		catch( IOException | SecurityException e )
		{
			Log.w( TAG, "import read failed: " + e );
			return Result.failure( "Could not read file." );
		}

		if( data == null )
			return Result.failure( "File is larger than " + ( MAX_IMPORT_BYTES / ( 1024 * 1024 ) ) + " MB." );
		if( data.length == 0 )
			return Result.failure( "Selected file is empty." );

		String relDir = destinationDir( fileName, data );
		if( relDir == null )
			return Result.failure( "Unsupported file type. Use .smx, .txt, .inc, .sp, .cfg, .vdf or .json." );

		File destDir = new File( new File( gameDir, "cstrike" ), relDir );
		if( !destDir.isDirectory() && !destDir.mkdirs() )
			return Result.failure( "Could not create " + relDir + "." );

		File dest = new File( destDir, fileName );
		if( !writeAtomically( destDir, dest, data ) )
			return Result.failure( "Could not write " + relDir + "/" + fileName + "." );

		String relPath = relDir + "/" + fileName;
		Log.i( TAG, "imported " + relPath + " (" + data.length + " bytes)" );
		return Result.success( fileName, relPath );
	}

	/** Pick the cstrike-relative folder from the sanitized name and file head. */
	private static String destinationDir( String fileName, byte[] data )
	{
		String lower = fileName.toLowerCase( Locale.US );

		if( lower.endsWith( ".smx" ) )
			return "addons/sourcemod/plugins";
		if( lower.endsWith( ".inc" ) )
			return "addons/sourcemod/scripting/include";
		if( lower.endsWith( ".sp" ) )
			return "addons/sourcemod/scripting";
		if( lower.endsWith( ".txt" ) )
		{
			String root = sniffRootKey( data );
			if( lower.endsWith( ".phrases.txt" ) || "phrases".equals( root ) )
				return "addons/sourcemod/translations";
			return "addons/sourcemod/gamedata";
		}
		if( lower.endsWith( ".cfg" ) )
		{
			String base = lower.substring( 0, lower.length() - 4 );
			if( base.startsWith( "sm_" ) )
				return "cfg/sourcemod";
			return "addons/sourcemod/configs";
		}
		if( lower.endsWith( ".vdf" ) || lower.endsWith( ".json" ) )
			return "addons/sourcemod/configs";

		return null;
	}

	/**
	 * Read the first top-level quoted key of a SourceMod text file, skipping a
	 * UTF-8 BOM, whitespace, // line comments and block comments.  Only the
	 * first 8 KiB are inspected; headers are always far smaller than that.
	 */
	private static String sniffRootKey( byte[] data )
	{
		int len = Math.min( data.length, SNIFF_BYTES );
		String head = new String( data, 0, len, StandardCharsets.UTF_8 );
		int i = 0;
		int n = head.length();
		if( n > 0 && head.charAt( 0 ) == '\uFEFF' )
			i = 1;

		while( i < n )
		{
			char c = head.charAt( i );
			if( Character.isWhitespace( c ) )
			{
				i++;
				continue;
			}
			if( c == '/' && i + 1 < n && head.charAt( i + 1 ) == '/' )
			{
				i += 2;
				while( i < n && head.charAt( i ) != '\n' && head.charAt( i ) != '\r' )
					i++;
				continue;
			}
			if( c == '/' && i + 1 < n && head.charAt( i + 1 ) == '*' )
			{
				i += 2;
				while( i + 1 < n && !( head.charAt( i ) == '*' && head.charAt( i + 1 ) == '/' ) )
					i++;
				i = Math.min( n, i + 2 );
				continue;
			}
			break;
		}

		if( i >= n || head.charAt( i ) != '"' )
			return "";
		int end = head.indexOf( '"', i + 1 );
		if( end <= i + 1 )
			return "";
		return head.substring( i + 1, end ).toLowerCase( Locale.US );
	}

	private static String queryDisplayName( Context context, Uri uri )
	{
		ContentResolver cr = context.getContentResolver();
		Cursor cursor = null;
		try
		{
			cursor = cr.query( uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null );
			if( cursor != null && cursor.moveToFirst() )
			{
				int idx = cursor.getColumnIndex( OpenableColumns.DISPLAY_NAME );
				if( idx >= 0 )
				{
					String name = cursor.getString( idx );
					if( name != null && !name.trim().isEmpty() )
						return name;
				}
			}
		}
		catch( Exception e )
		{
			Log.w( TAG, "display name query failed: " + e );
		}
		finally
		{
			if( cursor != null )
			{
				try
				{
					cursor.close();
				}
				catch( Exception ignored ) {}
			}
		}

		String last = uri.getLastPathSegment();
		if( last != null )
		{
			int slash = Math.max( last.lastIndexOf( '/' ), last.lastIndexOf( '\\' ) );
			if( slash >= 0 )
				last = last.substring( slash + 1 );
			if( !last.isEmpty() )
				return last;
		}
		return null;
	}

	private static String sanitizeName( String raw )
	{
		if( raw == null )
			return null;
		String name = raw.trim();
		int slash = Math.max( name.lastIndexOf( '/' ), name.lastIndexOf( '\\' ) );
		if( slash >= 0 )
			name = name.substring( slash + 1 );
		if( name.isEmpty() || name.equals( "." ) || name.equals( ".." ) )
			return null;

		StringBuilder sb = new StringBuilder( name.length() );
		for( int i = 0; i < name.length(); i++ )
		{
			char c = name.charAt( i );
			if( c < 0x20 || c == 0x7f || c == '<' || c == '>' || c == ':' || c == '"'
					|| c == '/' || c == '\\' || c == '|' || c == '?' || c == '*' )
				sb.append( '_' );
			else
				sb.append( c );
		}

		name = sb.toString().trim();
		if( name.isEmpty() || name.equals( "." ) || name.equals( ".." ) )
			return null;
		if( name.length() > MAX_NAME_CHARS )
		{
			int dot = name.lastIndexOf( '.' );
			String ext = ( dot > 0 && name.length() - dot <= 12 ) ? name.substring( dot ) : "";
			int keep = Math.max( 1, MAX_NAME_CHARS - ext.length() );
			name = name.substring( 0, keep ) + ext;
		}
		return name;
	}

	/** Return null when the stream exceeds maxBytes; otherwise its bytes. */
	private static byte[] readBounded( InputStream in, long maxBytes ) throws IOException
	{
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buf = new byte[ 8192 ];
		long total = 0;
		int n;
		while( ( n = in.read( buf ) ) != -1 )
		{
			if( n == 0 )
				continue;
			total += n;
			if( total > maxBytes )
				return null;
			out.write( buf, 0, n );
		}
		return out.toByteArray();
	}

	private static boolean writeAtomically( File destDir, File dest, byte[] data )
	{
		File tmp = new File( destDir, dest.getName() + ".vximport.tmp" );
		try
		{
			try( OutputStream out = new FileOutputStream( tmp, false ) )
			{
				out.write( data );
				out.flush();
			}

			// rename(2) on Android replaces the existing destination in one step.
			if( tmp.renameTo( dest ) )
				return true;

			if( dest.exists() && !dest.delete() )
			{
				tmp.delete();
				return false;
			}
			if( tmp.renameTo( dest ) )
				return true;

			try( OutputStream out = new FileOutputStream( dest, false ) )
			{
				out.write( data );
				out.flush();
			}
			tmp.delete();
			return true;
		}
		catch( IOException | SecurityException e )
		{
			Log.w( TAG, "import write failed: " + e );
			tmp.delete();
			return false;
		}
	}
}
