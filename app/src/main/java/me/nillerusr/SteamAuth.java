package me.nillerusr;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * Owns the phone's Steam session and keeps a fresh app ownership ticket on disk.
 *
 * The ticket file is what the engine reads through cl_steamticket_file - no PC,
 * no LAN agent, no HTTP. The CM session stays open for the life of the app so
 * the ticket is always minted by a session that is still alive, which is the
 * whole reason a replayed PC ticket was refused after ~100 s.
 *
 * Two ways in:
 *   - the Steam web page in a WebView, which leaves a refresh token behind.
 *     Preferred: the password never touches this app, and Steam Guard, captcha
 *     and device confirmation are all handled by Steam's own form.
 *   - account + password typed into the sign-in screen, for when the web flow
 *     is not available.
 */
public final class SteamAuth
{
    private static final long MINT_INTERVAL_MS = 180000L;

    private static final String PREF_NAME = "steam";
    private static final String PREF_ACCOUNT = "account";
    private static final String PREF_PASSWORD = "password";
    private static final String PREF_GUARD = "guard";
    private static final String PREF_STEAMID = "steamid";
    private static final String PREF_REFRESH = "refresh_token";
    private static final String PREF_ACCESS = "access_token";

    private static final String TOKEN_URL =
            "https://api.steampowered.com/IAuthenticationService/GenerateAccessTokenForApp/v1/";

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

    public static void storeToken(Context context, String steamId, String accessToken, String refreshToken)
    {
        SharedPreferences.Editor editor = context.getSharedPreferences(PREF_NAME, 0).edit();
        editor.putString(PREF_STEAMID, steamId);
        if (accessToken != null && !accessToken.isEmpty())
            editor.putString(PREF_ACCESS, accessToken);
        else
            editor.remove(PREF_ACCESS);
        if (refreshToken != null && !refreshToken.isEmpty())
            editor.putString(PREF_REFRESH, refreshToken);
        else
            editor.remove(PREF_REFRESH);

        editor.remove(PREF_PASSWORD);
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

    /**
     * { steamid, access token, refresh token }; access or refresh may be null
     * but never both. Null only when nothing is stored.
     */
    public static String[] storedToken(Context context)
    {
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, 0);
        String steamId = prefs.getString(PREF_STEAMID, "");
        String access = prefs.getString(PREF_ACCESS, "");
        String refresh = prefs.getString(PREF_REFRESH, "");

        if (steamId == null || steamId.isEmpty())
            return null;

        boolean hasAccess = access != null && !access.isEmpty();
        boolean hasRefresh = refresh != null && !refresh.isEmpty();
        if (!hasAccess && !hasRefresh)
            return null;

        return new String[] { steamId, hasAccess ? access : null, hasRefresh ? refresh : null };
    }

    public static boolean hasSavedLogin(Context context)
    {
        return storedToken(context) != null || storedCredentials(context) != null;
    }

    public static boolean hasFreshTicket(File gameDir)
    {
        File ticket = new File(new File(gameDir, "cstrike"), "steamticket.bin");
        return ticket.exists() && ticket.length() > 8
                && System.currentTimeMillis() - ticket.lastModified() < 600000L;
    }

    //----------------------------------------------------------------------------------------
    // Refresh token -> access token
    //----------------------------------------------------------------------------------------

    /**
     * Steam hands out a refresh token to its own web pages. The CM logon wants
     * an access token (ClientLogon field 108), so this is the exchange that
     * bridges the two - the same call the desktop client makes after a web
     * sign-in.
     */
    public static String exchangeRefreshToken(String steamId, String refreshToken)
            throws java.io.IOException
    {
        String body = "steamid=" + URLEncoder.encode(steamId, "UTF-8")
                + "&refresh_token=" + URLEncoder.encode(refreshToken, "UTF-8")
                + "&renewal_type=0";

        HttpURLConnection connection = null;
        InputStream stream = null;
        try
        {
            connection = (HttpURLConnection) new URL(TOKEN_URL).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type",
                    "application/x-www-form-urlencoded");
            connection.setRequestProperty("User-Agent", "Valve/Steam HTTP Client 1.0");

            OutputStream out = connection.getOutputStream();
            try
            {
                out.write(body.getBytes("UTF-8"));
                out.flush();
            }
            finally
            {
                out.close();
            }

            int code = connection.getResponseCode();
            stream = code == 200 ? connection.getInputStream() : connection.getErrorStream();

            ByteArrayOutputStream buffer = new ByteArrayOutputStream(2048);
            if (stream != null)
            {
                byte[] chunk = new byte[1024];
                int read;
                while ((read = stream.read(chunk)) > 0 && buffer.size() < 65536)
                    buffer.write(chunk, 0, read);
            }

            String text = buffer.toString("UTF-8");
            if (code != 200)
                throw new java.io.IOException("token exchange HTTP " + code + ": " + text);

            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("\"access_token\"\\s*:\\s*\"([^\"]+)\"")
                    .matcher(text);
            if (!matcher.find())
                throw new java.io.IOException("token exchange gave no access_token: " + text);

            return matcher.group(1);
        }
        finally
        {
            try
            {
                if (stream != null)
                    stream.close();
            }
            catch (java.io.IOException ignored)
            {
            }
            if (connection != null)
                connection.disconnect();
        }
    }

    //----------------------------------------------------------------------------------------
    // One-shot sign-in from the password screen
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
                status = "sign-in failed - " + result.message;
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
            status = "sign-in failed - " + reason(e);
            return status;
        }
        finally
        {
            cm.close();
        }
    }

    public static String signInWithAccessToken(Context context, File gameDir, String accessToken)
    {
        SteamCm cm = new SteamCm();
        try
        {
            SteamCm.LogonResult result = cm.logon(null, null, null, accessToken);
            if (result.steamId == 0)
            {
                status = "token sign-in failed - " + result.message;
                return status;
            }

            byte[] ticket = cm.requestOwnershipTicket();
            SteamCm.writeTicketFile(gameDir, cm.buildConnectBlob(ticket));

            mintedSteamId = result.steamId;
            storeToken(context, Long.toString(result.steamId), accessToken, null);
            status = "signed in " + result.steamId + " with token, ticket "
                    + ticket.length + " bytes";
            return status;
        }
        catch (Exception e)
        {
            status = "token sign-in failed - " + reason(e);
            return status;
        }
        finally
        {
            cm.close();
        }
    }

    //----------------------------------------------------------------------------------------
    // One-shot sign-in from the web page
    //----------------------------------------------------------------------------------------
    public static String signInWithToken(Context context, File gameDir, String steamId,
                                         String accessToken, String refreshToken)
    {
        SteamCm cm = new SteamCm();
        try
        {
            SteamCm.LogonResult result = null;

            if (accessToken != null && !accessToken.isEmpty())
            {
                // Steam's own cookie token is already an access token; this is
                // the same value the desktop client puts in field 108.
                result = cm.logon(null, null, null, accessToken);
                status = "logon with cookie token: " + result.message;
                if (result.steamId == 0)
                {
                    System.out.println("[steamcm] cookie token refused: " + result.message);
                    cm.close();
                    cm = new SteamCm();
                    result = null;
                }
            }

            if (result == null)
            {
                if (refreshToken == null || refreshToken.isEmpty())
                {
                    status = "web sign-in failed - cookie token refused and no refresh token";
                    return status;
                }

                String access = exchangeRefreshToken(steamId, refreshToken);
                result = cm.logon(null, null, null, access);
                if (result.steamId != 0)
                    accessToken = access;
            }

            if (result.steamId == 0)
            {
                status = "web sign-in failed - " + result.message;
                return status;
            }

            byte[] ticket = cm.requestOwnershipTicket();
            SteamCm.writeTicketFile(gameDir, cm.buildConnectBlob(ticket));

            mintedSteamId = result.steamId;
            storeToken(context, Long.toString(result.steamId), accessToken, refreshToken);
            status = "signed in " + result.steamId + " via Steam web, ticket "
                    + ticket.length + " bytes";
            return status;
        }
        catch (Exception e)
        {
            status = "web sign-in failed - " + reason(e);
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
        final File gameDir = new File(gamePath != null ? gamePath : "/sdcard/srceng");

        String[] token = storedToken(context);
        String[] credentials = token == null ? storedCredentials(context) : null;

        if (token == null && credentials == null)
            credentials = readCredentialsFile(gameDir);

        if (token == null && credentials == null)
            return;

        final String signature = token != null
                ? "token:" + token[0]
                : "pass:" + credentials[0] + '\u0000' + credentials[1] + '\u0000' + credentials[2];

        if (worker != null && worker.isAlive() && signature.equals(activeSignature))
            return;

        activeSignature = signature;

        final String[] tokenCopy = token;
        final String[] credentialsCopy = credentials;

        Thread thread = new Thread(new Runnable()
        {
            @Override
            public void run()
            {
                runSession(context, gameDir, tokenCopy, credentialsCopy);
            }
        }, "SteamCM");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
    }

    private static void runSession(Context context, File gameDir, String[] token, String[] credentials)
    {
        SteamCm cm = new SteamCm();
        try
        {
            SteamCm.LogonResult result;

            if (token != null)
            {
                String access = token[1];
                if (access == null || access.isEmpty())
                {
                    status = "exchanging web token";
                    access = exchangeRefreshToken(token[0], token[2]);
                }
                result = cm.logon(null, null, null, access);
            }
            else
            {
                result = cm.logon(credentials[0], credentials[1], credentials[2], null);
            }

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
            status = "Steam session failed: " + reason(e);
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

    private static String reason(Exception e)
    {
        String text = e.getClass().getSimpleName();
        if (e.getMessage() != null && !e.getMessage().isEmpty())
            text += ": " + e.getMessage();
        return text;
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
