package me.nillerusr;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.venomxtreme.valvesource.R;

import java.io.File;
import java.util.Locale;

/**
 * Full-screen, non-cancelable gate that keeps VX Client locked until the
 * install is verified against the release channel:
 *
 *   CHECKING -> CURRENT    : release everything
 *            -> OFFLINE    : stay locked, offer RETRY
 *            -> OUTDATED   : stay locked, download + verify + install
 *            -> UNVERIFIED : release (channel down, nothing says we are behind)
 *
 * The same gate is also the "System update" row in the launcher card.
 */
public final class UpdateGate implements UpdateManager.Callback
{
	public interface RowListener
	{
		void onUpdateRow( String label, int color );
	}

	private enum Ui { CHECKING, OFFLINE, OUTDATED, DOWNLOADING, INSTALLING, FAILED }

	private final Activity activity;

	private Dialog dialog;
	private View stateDot, notesCard, infoCard, progressBlock;
	private ImageView stateIcon;
	private TextView chip, title, detail, notes, notesCount, progressLabel, progressPercent;
	private TextView installed, latest, latestLabel, channelLine;
	private TextView infoPackage, infoSize, infoPublished, infoChecksum;
	private ProgressBar progress;
	private Button primary, secondary;

	private Ui ui;
	private UpdateManager.Release pending;
	private boolean allowed;
	private volatile boolean cancelled;
	private boolean downloadRunning;
	private boolean waitingForInstallPermission;
	private Runnable onAllowed;
	private RowListener rowListener;

	public UpdateGate( Activity activity )
	{
		this.activity = activity;
	}

	public boolean isAllowed()
	{
		return allowed;
	}

	public void setRowListener( RowListener listener )
	{
		rowListener = listener;
	}

	/** Begins the launch check; runs {@code onAllowed} once the client may start. */
	public void start( Runnable onAllowed )
	{
		this.onAllowed = onAllowed;

		// No update channel configured (test / no-prompt release): skip the
		// gate entirely.  No checking dialog, no lock, online or offline.
		if( !UpdateManager.isUpdateChannelConfigured( activity ) )
		{
			allowed = true;
			hideDialog();
			Runnable run = onAllowed;
			this.onAllowed = null;
			if( run != null )
				run.run();
			return;
		}

		ensureDialog();
		showChecking();
		UpdateManager.check( activity, this );
	}

	//------------------------------------------------------------------- dialog

	private void ensureDialog()
	{
		if( dialog != null )
			return;

		dialog = new Dialog( activity, R.style.AboutDialogTheme );
		dialog.requestWindowFeature( Window.FEATURE_NO_TITLE );
		dialog.setContentView( R.layout.dialog_update );
		dialog.setCancelable( false );
		dialog.setCanceledOnTouchOutside( false );

		Window window = dialog.getWindow();
		if( window != null )
		{
			window.setBackgroundDrawable( new ColorDrawable( Color.TRANSPARENT ) );
			window.setStatusBarColor( Color.TRANSPARENT );
			window.setNavigationBarColor( activity.getColor( R.color.vx_bg ) );
		}

		chip = dialog.findViewById( R.id.update_chip );
		stateDot = dialog.findViewById( R.id.update_state_dot );
		stateIcon = dialog.findViewById( R.id.update_state_icon );
		title = dialog.findViewById( R.id.update_state_title );
		detail = dialog.findViewById( R.id.update_state_detail );
		installed = dialog.findViewById( R.id.update_installed );
		latest = dialog.findViewById( R.id.update_latest );
		latestLabel = dialog.findViewById( R.id.update_latest_label );
		channelLine = dialog.findViewById( R.id.update_channel_line );
		notesCard = dialog.findViewById( R.id.update_notes_card );
		notesCount = dialog.findViewById( R.id.update_notes_count );
		notes = dialog.findViewById( R.id.update_notes );
		infoCard = dialog.findViewById( R.id.update_info_card );
		infoPackage = dialog.findViewById( R.id.update_info_package );
		infoSize = dialog.findViewById( R.id.update_info_size );
		infoPublished = dialog.findViewById( R.id.update_info_published );
		infoChecksum = dialog.findViewById( R.id.update_info_checksum );
		progressBlock = dialog.findViewById( R.id.update_progress_block );
		progressLabel = dialog.findViewById( R.id.update_progress_label );
		progressPercent = dialog.findViewById( R.id.update_progress_percent );
		progress = dialog.findViewById( R.id.update_progress );
		primary = dialog.findViewById( R.id.update_button_primary );
		secondary = dialog.findViewById( R.id.update_button_secondary );

		primary.setOnClickListener( v -> onPrimary() );
		secondary.setOnClickListener( v -> onSecondary() );

		// The state card must open at the top, never scrolled by focus.
		View scroll = dialog.findViewById( R.id.update_scroll );
		if( scroll != null )
			scroll.post( () -> scroll.scrollTo( 0, 0 ) );
	}

	private void showDialog()
	{
		if( dialog == null )
			return;

		if( !dialog.isShowing() )
		{
			dialog.show();
			Window window = dialog.getWindow();
			if( window != null )
				window.setLayout( ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT );
		}
	}

	private void hideDialog()
	{
		if( dialog != null && dialog.isShowing() )
			dialog.dismiss();
	}

	//------------------------------------------------------------------- states

	private void showChecking()
	{
		ui = Ui.CHECKING;
		setChip( "v" + UpdateManager.installedVersionName( activity ), R.color.vx_orange_hot );
		setHero( R.drawable.ic_update_sync, R.color.vx_cyan );

		title.setText( R.string.update_checking );
		title.setTextColor( activity.getColor( R.color.vx_text ) );
		detail.setText( R.string.update_checking_detail );

		setVersions( installedLine(),
				activity.getString( R.string.update_channel_label ),
				activity.getString( R.string.update_channel_name_value ) );
		if( channelLine != null )
			channelLine.setText( R.string.update_channel_checking );

		hideReleaseExtras();
		setProgress( true, true );
		if( progressLabel != null )
			progressLabel.setText( R.string.update_contacting );

		primary.setVisibility( View.GONE );
		secondary.setVisibility( View.VISIBLE );
		secondary.setEnabled( true );
		secondary.setText( R.string.update_exit );

		showDialog();
		notifyRow( activity.getString( R.string.update_row_checking ), R.color.vx_cyan );
	}

	@Override
	public void onResult( UpdateManager.Result result )
	{
		switch( result.status )
		{
			case CURRENT:
				pass( result );
				break;
			case UNVERIFIED:
				notifyRow( activity.getString( R.string.update_row_unverified ), R.color.vx_orange );
				pass( result );
				break;
			case OFFLINE:
				showOffline( result );
				break;
			case OUTDATED:
				showOutdated( result );
				break;
			default:
				showFailed( result.message );
				break;
		}
	}

	private void pass( UpdateManager.Result result )
	{
		allowed = true;

		UpdateManager.Release r = result.release;
		if( r != null && result.status == UpdateManager.Status.CURRENT )
			notifyRow( activity.getString( R.string.update_row_latest ), R.color.vx_green );
		else if( result.status == UpdateManager.Status.UNVERIFIED )
			notifyRow( activity.getString( R.string.update_row_unverified ), R.color.vx_orange );

		hideDialog();

		Runnable run = onAllowed;
		onAllowed = null;
		if( run != null )
			run.run();
	}

	private void showOffline( UpdateManager.Result result )
	{
		ui = Ui.OFFLINE;
		setChip( "OFFLINE", R.color.vx_red );
		setHero( R.drawable.ic_update_wifi_off, R.color.vx_red );

		title.setText( R.string.update_offline );
		title.setTextColor( activity.getColor( R.color.vx_red ) );
		detail.setText( R.string.update_offline_detail );

		if( result.release != null )
		{
			setVersions( installedLine(),
					activity.getString( R.string.update_latest_label ),
					releaseLine( result.release ) );
			if( channelLine != null )
				channelLine.setText( R.string.update_channel_offline );
			showReleaseExtras( result.release );
		}
		else
		{
			setVersions( installedLine(),
					activity.getString( R.string.update_channel_label ),
					activity.getString( R.string.update_channel_offline_none ) );
			if( channelLine != null )
				channelLine.setText( R.string.update_channel_offline_none );
			hideReleaseExtras();
		}

		setProgress( false, false );

		primary.setVisibility( View.VISIBLE );
		primary.setEnabled( true );
		primary.setText( R.string.update_retry );
		secondary.setVisibility( View.VISIBLE );
		secondary.setEnabled( true );
		secondary.setText( R.string.update_exit );

		showDialog();
		notifyRow( activity.getString( R.string.update_row_offline ), R.color.vx_red );
	}

	private void showOutdated( UpdateManager.Result result )
	{
		UpdateManager.Release release = result.release;
		if( release == null )
		{
			showOffline( result );
			return;
		}

		pending = release;
		ui = Ui.OUTDATED;

		boolean canInstall = UpdateManager.canInstallPackages( activity );
		setChip( "v" + release.label(), R.color.vx_orange_hot );
		setHero( R.drawable.ic_update_download, R.color.vx_orange_hot );

		boolean mandatory = release.mandatory;
		title.setText( mandatory ? R.string.update_required : R.string.update_available );
		title.setTextColor( activity.getColor( R.color.vx_orange_hot ) );

		if( !result.message.isEmpty() )
			detail.setText( result.message );
		else
			detail.setText( mandatory ? R.string.update_required_detail : R.string.update_available_detail );

		setVersions( installedLine(),
				activity.getString( R.string.update_latest_label ),
				releaseLine( release ) );
		if( channelLine != null )
			channelLine.setText( R.string.update_channel_live );
		showReleaseExtras( release );

		setProgress( false, false );

		primary.setVisibility( View.VISIBLE );
		primary.setEnabled( true );
		primary.setText( canInstall ? R.string.update_download : R.string.update_allow_installs );

		secondary.setVisibility( View.VISIBLE );
		secondary.setEnabled( true );
		secondary.setText( mandatory ? R.string.update_exit : R.string.update_later );

		showDialog();
		notifyRow( "v" + release.label(), R.color.vx_orange );
	}

	private void showDownloading()
	{
		ui = Ui.DOWNLOADING;
		UpdateManager.Release release = pending;

		setHero( R.drawable.ic_update_download, R.color.vx_cyan );
		title.setText( R.string.update_downloading );
		title.setTextColor( activity.getColor( R.color.vx_text ) );
		detail.setText( activity.getString( R.string.update_downloading_detail,
				release != null ? release.label() : "" ) );

		setProgress( true, false );
		progress.setProgress( 0 );
		if( progressPercent != null )
			progressPercent.setText( "0%" );
		progressLabel.setText( R.string.update_waiting_for_bytes );

		primary.setVisibility( View.VISIBLE );
		primary.setEnabled( true );
		primary.setText( R.string.update_cancel );
		secondary.setVisibility( View.GONE );
	}

	private void showInstalling()
	{
		ui = Ui.INSTALLING;

		setHero( R.drawable.ic_update_check, R.color.vx_cyan );
		title.setText( R.string.update_installing );
		title.setTextColor( activity.getColor( R.color.vx_cyan ) );
		detail.setText( R.string.update_installing_detail );

		setProgress( true, true );
		progressLabel.setText( R.string.update_waiting_for_installer );

		primary.setVisibility( View.GONE );
		secondary.setVisibility( View.GONE );

		notifyRow( activity.getString( R.string.update_row_installing ), R.color.vx_cyan );
	}

	private void showFailed( String message )
	{
		ui = Ui.FAILED;
		setChip( "ERROR", R.color.vx_red );
		setHero( R.drawable.ic_update_error, R.color.vx_red );

		title.setText( R.string.update_failed );
		title.setTextColor( activity.getColor( R.color.vx_red ) );
		detail.setText( message == null || message.isEmpty()
				? activity.getString( R.string.update_failed_detail )
				: message );

		setProgress( false, false );
		if( pending != null )
			showReleaseExtras( pending );
		else
			hideReleaseExtras();

		primary.setVisibility( View.VISIBLE );
		primary.setEnabled( true );
		primary.setText( R.string.update_retry );
		secondary.setVisibility( View.VISIBLE );
		secondary.setEnabled( pending != null && !pending.apkUrl.isEmpty() );
		secondary.setText( R.string.update_open_release );

		showDialog();
		notifyRow( activity.getString( R.string.update_row_failed ), R.color.vx_red );
	}

	//------------------------------------------------------------------ actions

	private void onPrimary()
	{
		if( ui == null )
			return;

		switch( ui )
		{
			case OFFLINE:
			case FAILED:
				showChecking();
				UpdateManager.check( activity, this );
				break;

			case OUTDATED:
				if( !UpdateManager.canInstallPackages( activity ) )
				{
					waitingForInstallPermission = true;
					UpdateManager.openInstallSettings( activity );
					return;
				}
				beginDownload();
				break;

			case DOWNLOADING:
				cancelled = true;
				break;

			default:
				break;
		}
	}

	private void onSecondary()
	{
		if( ui == null )
			return;

		switch( ui )
		{
			case FAILED:
				openReleasePage();
				break;

			case OUTDATED:
				if( pending != null && !pending.mandatory )
				{
					allowed = true;
					hideDialog();
					Runnable run = onAllowed;
					onAllowed = null;
					if( run != null )
						run.run();
				}
				else
				{
					activity.finish();
				}
				break;

			default:
				activity.finish();
				break;
		}
	}

	private void beginDownload()
	{
		if( downloadRunning || pending == null )
			return;

		if( !UpdateManager.canInstallPackages( activity ) )
		{
			waitingForInstallPermission = true;
			UpdateManager.openInstallSettings( activity );
			return;
		}

		cancelled = false;
		downloadRunning = true;
		showDownloading();

		UpdateManager.downloadAsync( activity, pending,
				( percent, done, total ) ->
				{
					if( ui != Ui.DOWNLOADING )
						return;

					progress.setProgress( percent );
					if( progressPercent != null )
						progressPercent.setText( percent + "%" );
					String size = formatBytes( done ) +
							( total > 0 ? " / " + formatBytes( total ) : "" );
					progressLabel.setText( size + "  \u00b7  downloading" );
					notifyRow( percent + "%", R.color.vx_cyan );
				},
				() -> cancelled,
				( file, error ) ->
				{
					downloadRunning = false;

					if( cancelled )
					{
						showOutdated( new UpdateManager.Result(
								UpdateManager.Status.OUTDATED, pending, "" ) );
						return;
					}

					if( error != null || file == null )
					{
						String reason = error == null ? "Download failed" : error.getMessage();
						showFailed( activity.getString( R.string.update_download_failed, reason ) );
						return;
					}

					startInstall( file );
				} );
	}

	private void startInstall( File apk )
	{
		showInstalling();
		try
		{
			UpdateManager.install( activity, apk );
		}
		catch( Exception e )
		{
			showFailed( activity.getString( R.string.update_install_failed, String.valueOf( e.getMessage() ) ) );
		}
	}

	private void openReleasePage()
	{
		if( pending == null || pending.apkUrl.isEmpty() )
			return;

		try
		{
			android.content.Intent intent = new android.content.Intent(
					android.content.Intent.ACTION_VIEW,
					android.net.Uri.parse( pending.apkUrl ) );
			intent.addFlags( android.content.Intent.FLAG_ACTIVITY_NEW_TASK );
			activity.startActivity( intent );
		}
		catch( Exception e )
		{
			Toast.makeText( activity, "No browser available", Toast.LENGTH_SHORT ).show();
		}
	}

	//--------------------------------------------------------------------- hooks

	/** Called from the host activity's onResume. */
	public void onActivityResume()
	{
		if( allowed || dialog == null || !dialog.isShowing() )
			return;

		if( waitingForInstallPermission )
		{
			if( UpdateManager.canInstallPackages( activity ) )
			{
				waitingForInstallPermission = false;
				if( ui == Ui.OUTDATED )
				{
					showOutdated( new UpdateManager.Result( UpdateManager.Status.OUTDATED, pending, "" ) );
					beginDownload();
				}
			}
			return;
		}

		if( ui == Ui.OFFLINE && UpdateManager.isOnline( activity ) )
		{
			showChecking();
			UpdateManager.check( activity, this );
		}
	}

	/**
	 * Manual "check now" from the System update row.  When the client is
	 * already unlocked the check runs quietly and only pops the gate if the
	 * answer changes.
	 */
	public void recheck()
	{
		if( !UpdateManager.isUpdateChannelConfigured( activity ) )
			return;

		if( !allowed )
		{
			if( ui == Ui.CHECKING || ui == Ui.DOWNLOADING || ui == Ui.INSTALLING )
				return;
			showChecking();
			UpdateManager.check( activity, this );
			return;
		}

		notifyRow( activity.getString( R.string.update_row_checking ), R.color.vx_cyan );
		UpdateManager.check( activity, result ->
		{
			switch( result.status )
			{
				case OUTDATED:
					allowed = false;
					showOutdated( result );
					break;

				case OFFLINE:
					allowed = false;
					showOffline( result );
					break;

				case UNVERIFIED:
					notifyRow( activity.getString( R.string.update_row_unverified ), R.color.vx_orange );
					break;

				default:
					notifyRow( activity.getString( R.string.update_row_latest ), R.color.vx_green );
					break;
			}
		} );
	}

	/** Called from the host activity's onDestroy. */
	public void dismiss()
	{
		hideDialog();
		dialog = null;
	}

	//------------------------------------------------------------------- helpers

	private void setChip( String text, int colorRes )
	{
		int color = activity.getColor( colorRes );
		if( chip != null )
		{
			chip.setText( text );
			chip.setTextColor( color );
		}
		if( stateDot != null )
			stateDot.setBackgroundTintList( ColorStateList.valueOf( color ) );
	}

	private void setHero( int iconRes, int colorRes )
	{
		if( stateIcon == null )
			return;
		stateIcon.setImageResource( iconRes );
		stateIcon.setColorFilter( activity.getColor( colorRes ) );
	}

	private void setVersions( String installedValue, String latestLabelText, String latestValue )
	{
		if( installed != null )
			installed.setText( installedValue );
		if( latestLabel != null )
			latestLabel.setText( latestLabelText );
		if( latest != null )
			latest.setText( latestValue );
	}

	private void setProgress( boolean visible, boolean indeterminate )
	{
		if( progressBlock != null )
			progressBlock.setVisibility( visible ? View.VISIBLE : View.GONE );
		if( !visible || progress == null )
			return;

		progress.setVisibility( View.VISIBLE );
		progress.setIndeterminate( indeterminate );
		if( progressPercent != null )
			progressPercent.setVisibility( indeterminate ? View.GONE : View.VISIBLE );
		if( progressLabel != null )
			progressLabel.setVisibility( View.VISIBLE );
	}

	private void showReleaseExtras( UpdateManager.Release release )
	{
		if( release == null )
		{
			hideReleaseExtras();
			return;
		}

		if( notesCard != null )
			notesCard.setVisibility( View.VISIBLE );
		if( notesCount != null )
			notesCount.setText( activity.getString( R.string.update_whats_new_build, release.versionCode ) );

		StringBuilder noteText = new StringBuilder();
		for( String line : release.notes )
		{
			if( line == null || line.trim().isEmpty() )
				continue;
			if( noteText.length() > 0 )
				noteText.append( '\n' );
			noteText.append( "\u2022  " ).append( line.trim() );
		}
		if( notes != null )
		{
			if( noteText.length() > 0 )
				notes.setText( noteText.toString() );
			else
				notes.setText( R.string.update_whats_new_default );
		}

		if( infoCard != null )
			infoCard.setVisibility( View.VISIBLE );
		if( infoPackage != null )
			infoPackage.setText( activity.getPackageName() );
		if( infoSize != null )
			infoSize.setText( release.sizeBytes > 0 ? formatBytes( release.sizeBytes ) : "-" );
		if( infoPublished != null )
			infoPublished.setText( formatPublished( release.published ) );
		if( infoChecksum != null )
			infoChecksum.setText( shortSha( release.sha256 ) );
	}

	private void hideReleaseExtras()
	{
		if( notesCard != null )
			notesCard.setVisibility( View.GONE );
		if( infoCard != null )
			infoCard.setVisibility( View.GONE );
	}

	private static String formatPublished( String raw )
	{
		if( raw == null || raw.trim().isEmpty() )
			return "-";
		String s = raw.trim();
		if( s.length() >= 16 && s.charAt( 10 ) == 'T' )
			return s.substring( 0, 10 ) + " " + s.substring( 11, 16 ) + " UTC";
		return s;
	}

	private static String shortSha( String sha )
	{
		if( sha == null || sha.trim().isEmpty() )
			return "-";
		String s = sha.trim();
		if( s.length() <= 18 )
			return s;
		return s.substring( 0, 12 ) + "..." + s.substring( s.length() - 4 );
	}

	private String installedLine()
	{
		int code = UpdateManager.installedVersionCode( activity );
		String name = UpdateManager.installedVersionName( activity );
		if( name.isEmpty() )
			return String.valueOf( code );
		return name + " \u00b7 " + code;
	}

	private String releaseLine( UpdateManager.Release release )
	{
		return release.label() + " \u00b7 " + release.versionCode;
	}

	private void notifyRow( String label, int colorRes )
	{
		if( rowListener != null )
			rowListener.onUpdateRow( label, activity.getColor( colorRes ) );
	}

	private static String formatBytes( long bytes )
	{
		if( bytes <= 0 )
			return "0 B";
		if( bytes < 1024 )
			return bytes + " B";
		double kb = bytes / 1024.0;
		if( kb < 1024.0 )
			return String.format( Locale.US, "%.0f KB", kb );
		return String.format( Locale.US, "%.1f MB", kb / 1024.0 );
	}
}
