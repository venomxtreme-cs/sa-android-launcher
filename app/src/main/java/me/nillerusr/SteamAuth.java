package me.nillerusr;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * Owns the phone's Steam session and keeps a fresh app ownership ticket on disk.
 *
 * The ticket file is what the engine reads through cl_steamticket_file - no PC,
 * no LAN agent, no HTTP. The CM session stays open for the life of the app so
 * the ticket is always minted by a session that is still alive, which is the
 * whole reason a replayed PC ticket was refused after ~100 s.
 *
 * Credentials come from the sign-in screen (SharedPreferences "steam"), with
 * /sdcard/srceng/steam_login.txt as a fallback for scripted installs:
 *   line 1: account name
 *   line 2: password
 *   line 3: Steam Guard code (optional)
 */
public final class SteamAuth
{
    private static final long MINT_INTERVAL_MS = 180000L;

    private static final String PREF_NAME = "steam";
    private static final String PREF_ACCOUNT = "account";
    private static final String PREF_PASSWORD = "password";
    private static final String PREF_GUARD = "guard";

    private static volatile Thread worker;
    private static volatile String status = "not started";
    private static volatile long mintedSteamId;
    private static volatile String activeSignature;

    public static String getStatus()
    {
        return status;
    }

    public static long getSteamId()
    {
        return mintedSteamId;
    }

    //----------------------------------------------------------------------------------------
    // Credentials
    //----------------------------------------------------------------------------------------
    public static void storeCredentials(Context context, String account, String password, String guard)
    {
        SharedPreferences.Editor editor = context.getSharedPreferences(PREF_NAME, 0).edit();
        editor.putString(PREF_ACCOUNT, account);
        editor.putString(PREF_PASSWORD, password);
        editor.putString(PREF_GUARD, guard != null ? guard : "");
        editor.apply();
    }

    public static void clearCredentials(Context context)
    {
        context.getSharedPreferences(PREF_NAME, 0).edit().clear().apply();
        mintedSteamId = 0;
        activeSignature = null;
        status = "signed out";
    }

    /** { account, password, guard } from preferences, or null when nothing is stored. */
    public static String[] storedCredentials(Context context)
    {
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, 0);
        String account = prefs.getString(PREF_ACCOUNT, "");
        String password = prefs.getString(PREF_PASSWORD, "");
        if (account == null || account.isEmpty() || password == null || password.isEmpty())
            return null;

        String guard = prefs.getString(PREF_GUARD, "");
        return new String[] { account, password, guard != null ? guard : "" };
    }

    //----------------------------------------------------------------------------------------
    // One-shot sign-in from the login screen: logon, mint, write the blob.
    //----------------------------------------------------------------------------------------
    public static String signIn(Context context, File gameDir, String account, String password, String guard)
    {
        SteamCm cm = new SteamCm();
        try
        {
            SteamCm.LogonResult result = cm.logon(account, password, guard, null);

            if (result.needsGuardCode)
            {
                status = "Steam Guard code required";
                return status;
            }
            if (result.steamId == 0)
            {
                status = "sign-in failed: " + result.message;
                return status;
            }

            byte[] ticket = cm.requestOwnershipTicket();
            SteamCm.writeTicketFile(gameDir, cm.buildConnectBlob(ticket));

            mintedSteamId = result.steamId;
            storeCredentials(context, account, password, guard);
            status = "signed in " + result.steamId + ", ticket " + ticket.length + " bytes";
            return status;
        }
        catch (Exception e)
        {
            String reason = e.getClass().getSimpleName();
            if (e.getMessage() != null && !e.getMessage().isEmpty())
                reason += ": " + e.getMessage();
            status = "sign-in failed - " + reason;
            return status;
        }
        finally
        {
            cm.close();
        }
    }

    //----------------------------------------------------------------------------------------
    // Background session
    //----------------------------------------------------------------------------------------
    /** Starts the session once; safe to call on every activity create. */
    public static void ensure(final Context context, final String gamePath)
    {
        String[] credentials = storedCredentials(context);
        if (credentials == null)
        {
            String[] fromFile = readCredentialsFile(new File(gamePath != null ? gamePath : "/sdcard/srceng"));
            if (fromFile == null)
                return;
            credentials = fromFile;
        }

        final String signature = credentials[0] + '\u0000' + credentials[1] + '\u0000' + credentials[2];
        if (worker != null && worker.isAlive() && signature.equals(activeSignature))
            return;

        activeSignature = signature;
        final File gameDir = new File(gamePath != null ? gamePath : "/sdcard/srceng");
        final String account = credentials[0];
        final String password = credentials[1];
        final String guard = credentials[2];

        Thread thread = new Thread(new Runnable()
        {
            @Override
            public void run()
            {
                runSession(context, gameDir, account, password, guard);
            }
        }, "SteamCM");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
    }

    private static void runSession(Context context, File gameDir, String account,
                                   String password, String guard)
    {
        SteamCm cm = new SteamCm();
        try
        {
            SteamCm.LogonResult result = cm.logon(account, password, guard, null);

            if (result.needsGuardCode)
            {
                status = "Steam Guard code required";
                return;
            }
            if (result.steamId == 0)
            {
                status = "logon failed: " + result.message;
                return;
            }

            mintedSteamId = result.steamId;
            status = "Steam " + result.steamId + " logged on";

            while (true)
            {
                try
                {
                    byte[] ticket = cm.requestOwnershipTicket();
                    SteamCm.writeTicketFile(gameDir, cm.buildConnectBlob(ticket));
                    status = "ticket " + ticket.length + " bytes for " + result.steamId;
                }
                catch (Exception mintFailure)
                {
                    status = "mint failed: " + mintFailure.getMessage();
                }

                // Keep the connection healthy between mints; this also drains
                // the heartbeats the CM sends while we idle.
                long deadline = System.currentTimeMillis() + MINT_INTERVAL_MS;
                while (System.currentTimeMillis() < deadline)
                    cm.pump(15000);
            }
        }
        catch (Exception e)
        {
            status = "Steam session failed: " + e;
        }
        finally
        {
            cm.close();
        }
    }

    /**
     * Blocks until a ticket minted in the last ten minutes exists, or the
     * deadline passes. Called just before the engine starts so the connect in
     * autoexec finds a fresh blob on the first attempt.
     */
    public static boolean waitForTicket(File gameDir, long maxMs)
    {
        File ticket = new File(new File(gameDir, "cstrike"), "steamticket.bin");
        long deadline = System.currentTimeMillis() + maxMs;

        while (System.currentTimeMillis() < deadline)
        {
            if (ticket.exists() && ticket.length() > 8
                    && System.currentTimeMillis() - ticket.lastModified() < 600000L)
                return true;

            try
            {
                Thread.sleep(250);
            }
            catch (InterruptedException interrupted)
            {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return false;
    }

    public static boolean hasFreshTicket(File gameDir)
    {
        File ticket = new File(new File(gameDir, "cstrike"), "steamticket.bin");
        return ticket.exists() && ticket.length() > 8
                && System.currentTimeMillis() - ticket.lastModified() < 600000L;
    }

    private static String[] readCredentialsFile(File gameDir)
    {
        File file = new File(gameDir, "steam_login.txt");
        if (!file.exists())
            file = new File("/sdcard/srceng/steam_login.txt");
        if (!file.exists())
            return null;

        String[] lines = new String[3];
        int count = 0;
        try
        {
            BufferedReader reader = new BufferedReader(new FileReader(file));
            try
            {
                String line;
                while (count < 3 && (line = reader.readLine()) != null)
                    lines[count++] = line.trim();
            }
            finally
            {
                reader.close();
            }
        }
        catch (Exception e)
        {
            return null;
        }

        if (count < 2 || lines[0].isEmpty() || lines[1].isEmpty())
            return null;

        return new String[] { lines[0], lines[1], lines[2] != null ? lines[2] : "" };
    }

    public static void toast(final Context context, final String text)
    {
        status = text;
        System.out.println("[steamcm] " + text);

        if (context == null)
            return;

        new Handler(Looper.getMainLooper()).post(new Runnable()
        {
            @Override
            public void run()
            {
                Toast.makeText(context, "Steam: " + text, Toast.LENGTH_LONG).show();
            }
        });
    }
}
