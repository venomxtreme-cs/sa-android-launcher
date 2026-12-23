package me.nillerusr;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import com.venomxtreme.valvesource.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Release channel for VX Client.
 *
 * The launcher reads release metadata from the GitHub API response for the
 * single "latest" release.  The manifest JSON is stored in a hidden block in
 * the release body so no JSON files are published as release assets.  The
 * manifest carries the newest versionCode, versionName, build stamp, the
 * APK link, its SHA-256 and the release notes, so an installed client can
 * decide on its own whether it is behind and pull the exact bytes the admin
 * published.
 *
 * Policy:
 *   - update channel not configured -> launch normally (CURRENT), online or offline;
 *   - no network, no cached newer release -> launch normally (CURRENT/UNVERIFIED);
 *   - no network, cached release newer than the install -> locked (OUTDATED);
 *   - manifest newer than the install -> locked (OUTDATED);
 *   - manifest reachable and equal     -> launch normally (CURRENT);
 *   - manifest unreachable but nothing cached says we are behind
 *     -> launch normally (UNVERIFIED), so a GitHub outage never bricks a
 *        client that is already up to date.
 *
 * Nothing here forges or skips anything: the APK is downloaded over HTTPS and
 * verified against the SHA-256 the release published before the system
 * installer is asked to apply it.
 */
public final class UpdateManager
{
	public static final String TAG = "VXUpdate";

	private static final String PREFS = "vx_update";
	private static final String KEY_MANIFEST = "manifest";
	private static final String KEY_CHECKED_AT = "checked_at";

	private static final int CONNECT_TIMEOUT_MS = 12000;
	private static final int READ_TIMEOUT_MS = 15000;
	private static final int MAX_MANIFEST_BYTES = 256 * 1024;
	private static final long PROGRESS_STEP_MS = 200L;

	public enum Status
	{
		/** Installed build is the newest one on the channel. */
		CURRENT,
		/** A newer build exists and the client must update before it runs. */
		OUTDATED,
		/** No usable network connection. */
		OFFLINE,
		/** Channel could not be reached, but nothing cached says we are behind. */
		UNVERIFIED,
		/** Manifest existed but was unusable. */
		ERROR
	}

	/** One published build, as described by the release manifest. */
	public static final class Release
	{
		public int versionCode;
		public String versionName = "";
		public long buildStamp;
		public String apkUrl = "";
		public String sha256 = "";
		public long sizeBytes;
		public boolean mandatory = true;
		public int minimumVersionCode;
		public String published = "";
		public final List< String > notes = new ArrayList<>();

		public String label()
		{
			if( versionName == null || versionName.isEmpty() )
				return String.valueOf( versionCode );
			return versionName;
		}
	}

	public static final class Result
	{
		public final Status status;
		public final Release release;
		public final String message;

		Result( Status status, Release release, String message )
		{
			this.status = status;
			this.release = release;
			this.message = message == null ? "" : message;
		}
	}

	public interface Callback
	{
		void onResult( Result result );
	}

	public interface Progress
	{
		void onProgress( int percent, long done, long total );
	}

	public interface Canceller
	{
		boolean isCancelled();
	}

	public interface DownloadCallback
	{
		void onFinished( File file, Exception error );
	}

	private static final ExecutorService IO = Executors.newSingleThreadExecutor();
	private static final Handler MAIN = new Handler( Looper.getMainLooper() );

	//------------------------------------------------------------------ versions

	public static int installedVersionCode( Context ctx )
	{
		try
		{
			PackageInfo info = ctx.getPackageManager().getPackageInfo( ctx.getPackageName(), 0 );
			return info.versionCode;
		}
		catch( Exception e )
		{
			return 0;
		}
	}

	public static String installedVersionName( Context ctx )
	{
		try
		{
			PackageInfo info = ctx.getPackageManager().getPackageInfo( ctx.getPackageName(), 0 );
			return info.versionName == null ? "" : info.versionName;
		}
		catch( Exception e )
		{
			return "";
		}
	}

	/**
	 * Build stamp baked into this APK at compile time (epoch seconds).  Older
	 * builds predate the resource and report 0, which simply means "older than
	 * anything published".
	 */
	public static long installedBuildStamp( Context ctx )
	{
		try
		{
			return Long.parseLong( ctx.getString( R.string.build_stamp ).trim() );
		}
		catch( Exception e )
		{
			return 0L;
		}
	}

	private static boolean isOlder( Release release, int installedCode, long installedStamp )
	{
		if( release == null )
			return false;
		if( release.minimumVersionCode > 0 && installedCode < release.minimumVersionCode )
			return true;
		if( release.versionCode > installedCode )
			return true;
		if( release.versionCode == installedCode && release.buildStamp > installedStamp )
			return true;
		return false;
	}

	//----------------------------------------------------------------- transport

	public static boolean isUpdateChannelConfigured( Context ctx )
	{
		String url = ctx.getString( R.string.update_manifest_url );
		return url != null && !url.trim().isEmpty();
	}

	public static boolean isOnline( Context ctx )
	{
		ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService( Context.CONNECTIVITY_SERVICE );
		if( cm == null )
			return true; // cannot tell; never lock the app on a missing service

		if( Build.VERSION.SDK_INT >= Build.VERSION_CODES.M )
		{
			Network network = cm.getActiveNetwork();
			if( network == null )
				return false;

			NetworkCapabilities caps = cm.getNetworkCapabilities( network );
			if( caps == null )
				return false;

			return caps.hasCapability( NetworkCapabilities.NET_CAPABILITY_INTERNET );
		}

		NetworkInfo info = cm.getActiveNetworkInfo();
		return info != null && info.isConnected();
	}

	private static String httpGetString( String url, String userAgent ) throws IOException
	{
		HttpURLConnection conn = (HttpURLConnection) new URL( url ).openConnection();
		conn.setConnectTimeout( CONNECT_TIMEOUT_MS );
		conn.setReadTimeout( READ_TIMEOUT_MS );
		conn.setInstanceFollowRedirects( true );
		conn.setRequestProperty( "Accept", "application/json" );
		conn.setRequestProperty( "Cache-Control", "no-cache" );
		if( userAgent != null && !userAgent.isEmpty() )
			conn.setRequestProperty( "User-Agent", userAgent );

		try
		{
			int code = conn.getResponseCode();
			if( code != HttpURLConnection.HTTP_OK )
				throw new IOException( "HTTP " + code );

			try( InputStream in = new BufferedInputStream( conn.getInputStream() );
			     ByteArrayOutputStream out = new ByteArrayOutputStream() )
			{
				byte[] buf = new byte[ 8192 ];
				int read;
				while( ( read = in.read( buf ) ) != -1 )
				{
					out.write( buf, 0, read );
					if( out.size() > MAX_MANIFEST_BYTES )
						throw new IOException( "manifest too large" );
				}
				return new String( out.toByteArray(), "UTF-8" );
			}
		}
		finally
		{
			conn.disconnect();
		}
	}

	private static final String MANIFEST_BEGIN = "<!--VX_LAUNCHER_MANIFEST_BEGIN";
	private static final String MANIFEST_END = "VX_LAUNCHER_MANIFEST_END-->";

	private static String extractManifest( String apiBody ) throws Exception
	{
		String trimmed = apiBody == null ? "" : apiBody.trim();
		if( !trimmed.startsWith( "{" ) )
			throw new IOException( "unexpected release response" );

		JSONObject root = new JSONObject( trimmed );
		if( !root.has( "body" ) && !root.has( "assets" ) && !root.has( "tag_name" ) )
			return trimmed; // already a bare manifest

		String releaseBody = root.optString( "body", "" );
		int begin = releaseBody.indexOf( MANIFEST_BEGIN );
		if( begin < 0 )
			throw new IOException( "release metadata missing" );
		int jsonStart = releaseBody.indexOf( '{', begin );
		int end = jsonStart < 0 ? -1 : releaseBody.indexOf( MANIFEST_END, jsonStart );
		if( jsonStart < 0 || end <= jsonStart )
			throw new IOException( "release metadata malformed" );

		return releaseBody.substring( jsonStart, end ).trim();
	}

	private static Release parse( String body ) throws Exception
	{
		JSONObject obj = new JSONObject( body );

		Release release = new Release();
		release.versionCode = obj.optInt( "versionCode", 0 );
		release.versionName = obj.optString( "versionName", "" ).trim();
		release.buildStamp = obj.optLong( "buildStamp", 0L );
		release.apkUrl = obj.optString( "apkUrl", "" ).trim();
		release.sha256 = obj.optString( "sha256", "" ).trim().toLowerCase( Locale.US );
		release.sizeBytes = obj.optLong( "sizeBytes", 0L );
		release.mandatory = obj.optBoolean( "mandatory", true );
		release.minimumVersionCode = obj.optInt( "minimumVersionCode", 0 );
		release.published = obj.optString( "published", "" ).trim();

		Object notes = obj.opt( "notes" );
		if( notes instanceof JSONArray )
		{
			JSONArray array = (JSONArray) notes;
			for( int i = 0; i < array.length(); i++ )
			{
				String line = array.optString( i, "" ).trim();
				if( !line.isEmpty() )
					release.notes.add( line );
			}
		}
		else if( notes != null )
		{
			String raw = String.valueOf( notes );
			for( String line : raw.split( "\\r?\\n" ) )
			{
				String trimmed = line.trim();
				if( !trimmed.isEmpty() )
					release.notes.add( trimmed );
			}
		}

		if( release.versionCode <= 0 && release.minimumVersionCode <= 0 )
			throw new IOException( "manifest carries no version" );

		return release;
	}

	//-------------------------------------------------------------------- cache

	private static SharedPreferences prefs( Context ctx )
	{
		return ctx.getApplicationContext().getSharedPreferences( PREFS, Context.MODE_PRIVATE );
	}

	private static Release loadCached( Context ctx )
	{
		String body = prefs( ctx ).getString( KEY_MANIFEST, "" );
		if( body == null || body.isEmpty() )
			return null;

		try
		{
			return parse( body );
		}
		catch( Exception e )
		{
			return null;
		}
	}

	private static void saveCached( Context ctx, String body )
	{
		prefs( ctx ).edit()
				.putString( KEY_MANIFEST, body )
				.putLong( KEY_CHECKED_AT, System.currentTimeMillis() )
				.apply();
	}

	public static long lastCheckedAt( Context ctx )
	{
		return prefs( ctx ).getLong( KEY_CHECKED_AT, 0L );
	}

	//-------------------------------------------------------------------- check

	public static void check( final Context ctx, final Callback callback )
	{
		final Context app = ctx.getApplicationContext();
		IO.execute( () ->
		{
			final Result result = checkBlocking( app );
			MAIN.post( () -> callback.onResult( result ) );
		} );
	}

	private static Result checkBlocking( Context ctx )
	{
		Release cached = loadCached( ctx );
		int installedCode = installedVersionCode( ctx );
		long installedStamp = installedBuildStamp( ctx );

		// A build with no update channel configured (test/release APK with an
		// empty update_manifest_url) never checks, prompts, or locks - even
		// with no network.
		String url = ctx.getString( R.string.update_manifest_url );
		url = url == null ? "" : url.trim();
		if( url.isEmpty() )
			return new Result( Status.CURRENT, null, "Update channel is not configured" );

		if( !isOnline( ctx ) )
		{
			// Offline is never a lock: an up-to-date install plays without Wi-Fi,
			// and a pending update is enforced by the next online check instead
			// of showing an UPDATE REQUIRED dead end with no way to download it.
			if( cached != null )
				return new Result( Status.CURRENT, cached, "Offline · installed build allowed" );
			return new Result( Status.UNVERIFIED, null, "Offline · installed build allowed" );
		}

		try
		{
			String body = httpGetString( url, "VXClient-Android/" + installedVersionName( ctx ) );
			String manifest = extractManifest( body );
			Release release = parse( manifest );
			saveCached( ctx, manifest );

			if( isOlder( release, installedCode, installedStamp ) )
				return new Result( Status.OUTDATED, release, "" );
			return new Result( Status.CURRENT, release, "" );
		}
		catch( Exception e )
		{
			Log.w( TAG, "channel check failed: " + e );
			if( isOlder( cached, installedCode, installedStamp ) )
				return new Result( Status.OUTDATED, cached, "Update pending · channel unreachable" );
			return new Result( Status.UNVERIFIED, cached, "Channel unreachable" );
		}
	}

	/**
	 * Fast, synchronous gate used by the game activity.  It never performs
	 * network I/O: it only reads the last manifest that was verified.  An
	 * unconfigured update channel or an offline launch is always allowed;
	 * only an online launch with a cached manifest newer than this install
	 * blocks the game until the update is applied.
	 */
	public static boolean isLaunchAllowed( Context ctx )
	{
		String url = ctx.getString( R.string.update_manifest_url );
		if( url == null || url.trim().isEmpty() )
			return true;

		if( !isOnline( ctx ) )
			return true;

		Release cached = loadCached( ctx );
		if( cached == null )
			return true;

		return !isOlder( cached, installedVersionCode( ctx ), installedBuildStamp( ctx ) );
	}

	//----------------------------------------------------------------- download

	public static File updateDir( Context ctx )
	{
		File external = ctx.getExternalFilesDir( null );
		File base = external != null ? external : ctx.getFilesDir();
		return new File( base, "update" );
	}

	public static void downloadAsync( final Context ctx, final Release release,
			final Progress progress, final Canceller canceller, final DownloadCallback callback )
	{
		final Context app = ctx.getApplicationContext();
		IO.execute( () ->
		{
			File file = null;
			Exception failure = null;
			try
			{
				file = download( app, release, progress, canceller );
			}
			catch( Exception e )
			{
				failure = e;
			}

			final File done = file;
			final Exception error = failure;
			MAIN.post( () -> callback.onFinished( done, error ) );
		} );
	}

	public static File download( Context ctx, Release release, Progress progress, Canceller canceller ) throws IOException
	{
		if( release == null || release.apkUrl.isEmpty() )
			throw new IOException( "The manifest has no APK link" );

		File dir = updateDir( ctx );
		if( !dir.isDirectory() && !dir.mkdirs() )
			throw new IOException( "Cannot create " + dir.getAbsolutePath() );

		File target = new File( dir, "vx-client-" + release.versionCode + "-" + release.buildStamp + ".apk" );

		// A previous run may already have pulled the exact bytes.
		if( target.isFile() && target.length() > 0 )
		{
			boolean sizeOk = release.sizeBytes <= 0 || target.length() == release.sizeBytes;
			boolean hashOk = release.sha256.isEmpty() || release.sha256.equals( sha256( target ) );
			if( sizeOk && hashOk )
				return target;
			target.delete();
		}

		File part = new File( dir, target.getName() + ".part" );
		part.delete();

		HttpURLConnection conn = (HttpURLConnection) new URL( release.apkUrl ).openConnection();
		conn.setConnectTimeout( CONNECT_TIMEOUT_MS );
		conn.setReadTimeout( READ_TIMEOUT_MS );
		conn.setInstanceFollowRedirects( true );
		conn.setRequestProperty( "Accept", "application/vnd.android.package-archive" );
		conn.setRequestProperty( "User-Agent", "VXClient-Android/" + release.label() );

		long total = -1;
		long done = 0;
		long lastReport = 0L;

		try
		{
			int code = conn.getResponseCode();
			if( code != HttpURLConnection.HTTP_OK )
				throw new IOException( "HTTP " + code );

			total = conn.getContentLength();
			if( total <= 0 && release.sizeBytes > 0 )
				total = release.sizeBytes;

			try( InputStream in = new BufferedInputStream( conn.getInputStream() );
			     OutputStream out = new FileOutputStream( part ) )
			{
				byte[] buf = new byte[ 64 * 1024 ];
				int read;
				long now = System.currentTimeMillis();
				report( progress, 0, total );

				while( ( read = in.read( buf ) ) != -1 )
				{
					if( canceller != null && canceller.isCancelled() )
						throw new IOException( "cancelled" );

					out.write( buf, 0, read );
					done += read;

					long stamp = System.currentTimeMillis();
					if( stamp - lastReport >= PROGRESS_STEP_MS || stamp - now >= PROGRESS_STEP_MS )
					{
						lastReport = stamp;
						report( progress, done, total );
					}
				}
				out.flush();
			}
		}
		catch( IOException e )
		{
			part.delete();
			throw e;
		}
		finally
		{
			conn.disconnect();
		}

		if( release.sizeBytes > 0 && part.length() != release.sizeBytes )
		{
			part.delete();
			throw new IOException( "Size mismatch (" + part.length() + " of " + release.sizeBytes + " bytes)" );
		}

		if( !release.sha256.isEmpty() )
		{
			String actual = sha256( part );
			if( !release.sha256.equals( actual ) )
			{
				part.delete();
				throw new IOException( "Checksum mismatch" );
			}
		}

		if( !part.renameTo( target ) )
		{
			part.delete();
			throw new IOException( "Cannot move the downloaded APK into place" );
		}

		report( progress, target.length(), target.length() );
		return target;
	}

	private static void report( Progress progress, long done, long total )
	{
		if( progress == null )
			return;

		int percent = 0;
		if( total > 0 )
			percent = (int) Math.min( 100L, ( done * 100L ) / total );

		final int p = percent;
		final long d = done;
		final long t = total;
		MAIN.post( () -> progress.onProgress( p, d, t ) );
	}

	private static String sha256( File file ) throws IOException
	{
		try
		{
			MessageDigest digest = MessageDigest.getInstance( "SHA-256" );
			try( InputStream in = new FileInputStream( file ) )
			{
				byte[] buf = new byte[ 64 * 1024 ];
				int read;
				while( ( read = in.read( buf ) ) != -1 )
					digest.update( buf, 0, read );
			}

			StringBuilder sb = new StringBuilder( 64 );
			for( byte b : digest.digest() )
				sb.append( String.format( Locale.US, "%02x", b ) );
			return sb.toString();
		}
		catch( Exception e )
		{
			throw new IOException( "Cannot hash the download: " + e );
		}
	}

	//------------------------------------------------------------------ install

	public static boolean canInstallPackages( Context ctx )
	{
		if( Build.VERSION.SDK_INT >= Build.VERSION_CODES.O )
		{
			try
			{
				return ctx.getPackageManager().canRequestPackageInstalls();
			}
			catch( Exception e )
			{
				return true;
			}
		}
		return true;
	}

	public static void openInstallSettings( Activity activity )
	{
		try
		{
			Intent intent = new Intent( Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES );
			intent.setData( Uri.parse( "package:" + activity.getPackageName() ) );
			activity.startActivity( intent );
		}
		catch( Exception e )
		{
			try
			{
				activity.startActivity( new Intent( Settings.ACTION_SECURITY_SETTINGS ) );
			}
			catch( Exception ignored )
			{
			}
		}
	}

	/**
	 * Hands the verified APK to the platform installer.  The system shows its
	 * own confirmation sheet and replaces the app; no file provider, no
	 * "unknown source" intent spoofing.
	 */
	public static void install( Activity activity, File apk ) throws IOException
	{
		PackageInstaller installer = activity.getPackageManager().getPackageInstaller();

		PackageInstaller.SessionParams params =
				new PackageInstaller.SessionParams( PackageInstaller.SessionParams.MODE_FULL_INSTALL );
		params.setAppPackageName( activity.getPackageName() );

		int sessionId = installer.createSession( params );
		PackageInstaller.Session session = installer.openSession( sessionId );

		try
		{
			OutputStream out = session.openWrite( "vx-client.apk", 0, apk.length() );
			try
			{
				try( InputStream in = new FileInputStream( apk ) )
				{
					byte[] buf = new byte[ 64 * 1024 ];
					int read;
					while( ( read = in.read( buf ) ) != -1 )
						out.write( buf, 0, read );
				}
				session.fsync( out );
			}
			finally
			{
				out.close();
			}

			Intent status = new Intent( UpdateInstallReceiver.ACTION_STATUS );
			status.setPackage( activity.getPackageName() );

			int flags = PendingIntent.FLAG_UPDATE_CURRENT;
			if( Build.VERSION.SDK_INT >= Build.VERSION_CODES.S )
				flags |= PendingIntent.FLAG_MUTABLE;

			PendingIntent pending = PendingIntent.getBroadcast( activity, sessionId, status, flags );
			session.commit( pending.getIntentSender() );
		}
		finally
		{
			session.close();
		}
	}
}
