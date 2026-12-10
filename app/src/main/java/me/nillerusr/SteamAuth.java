package me.nillerusr;

import android.content.Context;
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
 * Credentials come from /sdcard/srceng/steam_login.txt:
 *   line 1: account name
 *   line 2: password
 *   line 3: Steam Guard code (optional, only when Steam asks for one)
 */
public final class SteamAuth
{
    private static final long MINT_INTERVAL_MS = 180000L;

    private static volatile Thread worker;
    private static volatile String status = "not started";
    private static volatile long mintedSteamId;

    public static String getStatus()
    {
        return status;
    }

    public static long getSteamId()
    {
        return mintedSteamId;
    }

    /** Starts the session once; safe to call on every activity create. */
    public static void ensure(final Context context, final String gamePath)
    {
        if (worker != null && worker.isAlive())
            return;

        final File gameDir = new File(gamePath != null ? gamePath : "/sdcard/srceng");

        Thread thread = new Thread(new Runnable()
        {
            @Override
            public void run()
            {
                runSession(context, gameDir);
            }
        }, "SteamCM");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
    }

    /**
     * Blocks until a ticket minted in the last ten minutes exists, or the
     * deadline passes.  Called just before the engine starts so the connect in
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

    private static void runSession(Context context, File gameDir)
    {
        String[] credentials = readCredentials(gameDir);
        if (credentials == null)
        {
            setStatus(context, "steam_login.txt missing - no ticket");
            return;
        }

        String account = credentials[0];
        String password = credentials[1];
        String guard = credentials[2];

        SteamCm cm = new SteamCm();
        try
        {
            SteamCm.LogonResult result = cm.logon(account, password, guard, null);

            if (result.needsGuardCode)
            {
                setStatus(context, "Steam Guard code needed - add it as line 3");
                return;
            }
            if (result.steamId == 0)
            {
                setStatus(context, "logon failed: " + result.message);
                return;
            }

            mintedSteamId = result.steamId;
            setStatus(context, "Steam " + result.steamId + " logged on");

            while (true)
            {
                try
                {
                    byte[] ticket = cm.requestOwnershipTicket();
                    SteamCm.writeTicketFile(gameDir, cm.buildConnectBlob(ticket));
                    setStatus(context, "ticket " + ticket.length + " bytes for " + result.steamId);
                }
                catch (Exception mintFailure)
                {
                    setStatus(context, "mint failed: " + mintFailure.getMessage());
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
            setStatus(context, "Steam session failed: " + e);
        }
        finally
        {
            cm.close();
        }
    }

    private static String[] readCredentials(File gameDir)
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

    private static void setStatus(final Context context, final String text)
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
