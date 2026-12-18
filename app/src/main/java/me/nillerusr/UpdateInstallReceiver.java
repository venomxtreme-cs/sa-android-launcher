package me.nillerusr;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;
import android.widget.Toast;

/**
 * Receives the platform installer's verdict for an update session.
 *
 * STATUS_PENDING_USER_ACTION carries the system confirmation activity, which
 * must be started right away; the other statuses are just surfaced as a toast
 * so a failed install is never silent.
 */
public class UpdateInstallReceiver extends BroadcastReceiver
{
	public static final String ACTION_STATUS = "me.nillerusr.UPDATE_INSTALL_STATUS";

	@Override
	public void onReceive( Context context, Intent intent )
	{
		if( intent == null || !ACTION_STATUS.equals( intent.getAction() ) )
			return;

		int status = intent.getIntExtra( PackageInstaller.EXTRA_STATUS, -1 );

		if( status == PackageInstaller.STATUS_PENDING_USER_ACTION )
		{
			Intent confirm = intent.getParcelableExtra( Intent.EXTRA_INTENT );
			if( confirm == null )
				return;

			confirm.addFlags( Intent.FLAG_ACTIVITY_NEW_TASK );
			try
			{
				context.startActivity( confirm );
			}
			catch( Exception e )
			{
				Log.w( UpdateManager.TAG, "cannot start installer UI", e );
				Toast.makeText( context, "Installer could not be opened", Toast.LENGTH_LONG ).show();
			}
			return;
		}

		if( status == PackageInstaller.STATUS_SUCCESS )
			return; // the app is being replaced; the process goes away

		String message = intent.getStringExtra( PackageInstaller.EXTRA_STATUS_MESSAGE );
		if( message == null || message.trim().isEmpty() )
			message = "code " + status;

		Log.w( UpdateManager.TAG, "install failed: " + message );
		Toast.makeText( context, "Update failed: " + message, Toast.LENGTH_LONG ).show();
	}
}
