package me.nillerusr;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;

import com.mohakun.cstrike.R;

import java.io.File;

/**
 * Steam sign-in through Steam's own web page, inside a WebView.
 *
 * This is the shape that avoids every problem the direct CM password logon has:
 * the password is typed into steamcommunity.com, so Steam Guard, email codes,
 * captcha and device confirmation are all handled by the page that owns them.
 * Nothing secret ever passes through this app.
 *
 * What comes back is the refresh token Steam leaves in its own cookie. That is
 * exchanged for an access token, which is what ClientLogon field 108 wants -
 * and unlike a password, it is reusable, so the ticket keeps refreshing without
 * asking anything again.
 */
public class SteamWebLoginActivity extends Activity
{
    public static final String EXTRA_GAME_PATH = "game_path";

    private static final String LOGIN_URL = "https://steamcommunity.com/login/home/?goto=";
    private static final long POLL_MS = 1500L;
    private static final long GIVE_UP_MS = 300000L;

    private WebView web;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private File gameDir;
    private volatile boolean exchanging;
    private boolean done;
    private long startedAt;

    private final Runnable poll = new Runnable()
    {
        @Override
        public void run()
        {
            if (done)
                return;

            if (tryHarvest())
                return;

            if (System.currentTimeMillis() - startedAt > GIVE_UP_MS)
            {
                SteamAuth.toast(SteamWebLoginActivity.this,
                        "no Steam cookie after 5 minutes - sign in on the page, then wait");
                startedAt = System.currentTimeMillis();
            }

            handler.postDelayed(this, POLL_MS);
        }
    };

    @Override
    public void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT >= 21)
            setTheme(0x01030224);
        else
            setTheme(0x01030005);

        setContentView(R.layout.activity_steam_web);

        String path = getIntent().getStringExtra(EXTRA_GAME_PATH);
        gameDir = new File(path != null && !path.isEmpty()
                ? path : LauncherActivity.getDefaultDir() + "/srceng");

        web = (WebView) findViewById(R.id.steam_web);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setUserAgentString(settings.getUserAgentString() + " VXClient/1.0");

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= 21)
            cookies.setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient()
        {
            @Override
            public void onPageFinished(WebView view, String url)
            {
                tryHarvest();
            }
        });

        ((Button) findViewById(R.id.steam_web_cancel)).setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                finish();
            }
        });

        startedAt = System.currentTimeMillis();
        web.loadUrl(LOGIN_URL);
        handler.postDelayed(poll, 3000);
    }

    /**
     * Looks for Steam's refresh cookie. Its value is "steamid|||token", which is
     * exactly the pair the token exchange needs.
     */
    private boolean tryHarvest()
    {
        if (done || exchanging)
            return false;

        CookieManager cookies = CookieManager.getInstance();
        String[] hosts = {
                "https://login.steampowered.com",
                "https://steamcommunity.com",
                "https://store.steampowered.com",
        };

        String steamId = null;
        String accessToken = null;
        String refreshToken = null;

        for (String host : hosts)
        {
            String header = cookies.getCookie(host);
            if (header == null)
                continue;

            for (String pair : header.split(";"))
            {
                String entry = pair.trim();
                int equals = entry.indexOf('=');
                if (equals <= 0)
                    continue;

                String name = entry.substring(0, equals);
                String value = android.net.Uri.decode(entry.substring(equals + 1));

                // steamLoginSecure carries steamid<sep>accessToken - the same
                // access token ClientLogon field 108 takes, no exchange needed.
                if (name.equals("steamLoginSecure") && accessToken == null)
                {
                    int split = separator(value);
                    if (split > 0 && split + 2 < value.length())
                    {
                        steamId = value.substring(0, split);
                        accessToken = value.substring(split + width(value, split));
                    }
                    continue;
                }

                // steamRefresh_steam carries steamid<sep>refreshToken.
                if ((name.equals("steamRefresh_steam") || name.equals("steamRefresh"))
                        && refreshToken == null)
                {
                    int split = separator(value);
                    if (split > 0 && split + 2 < value.length())
                    {
                        if (steamId == null)
                            steamId = value.substring(0, split);
                        refreshToken = value.substring(split + width(value, split));
                    }
                }
            }
        }

        if (steamId == null || (accessToken == null && refreshToken == null))
            return false;

        System.out.println("[steamweb] harvest for " + steamId
                + " access=" + (accessToken != null)
                + " refresh=" + (refreshToken != null));
        System.out.println("[steamweb] access prefix " + prefix(accessToken)
                + ", refresh prefix " + prefix(refreshToken));

        exchanging = true;
        harvestInBackground(steamId, accessToken, refreshToken);
        return true;
    }

    /** Index of the steamid separator, either ||| or ||, or -1. */
    private static int separator(String value)
    {
        int triple = value.indexOf("|||");
        if (triple > 0)
            return triple;
        return value.indexOf("||");
    }

    private static int width(String value, int split)
    {
        return value.startsWith("|||", split) ? 3 : 2;
    }

    /** First six characters only - enough to tell a JWT from a hex blob. */
    private static String prefix(String value)
    {
        if (value == null || value.isEmpty())
            return "none";
        return value.length() <= 6 ? value : value.substring(0, 6) + "...(" + value.length() + ")";
    }

    private void harvestInBackground(final String steamId, final String accessToken,
                                     final String refreshToken)
    {
        handler.postDelayed(new Runnable()
        {
            @Override
            public void run()
            {
                done = true;
            }
        }, GIVE_UP_MS);

        Thread thread = new Thread(new Runnable()
        {
            @Override
            public void run()
            {
                final String result = SteamAuth.signInWithToken(
                        SteamWebLoginActivity.this, gameDir, steamId, accessToken, refreshToken);

                handler.post(new Runnable()
                {
                    @Override
                    public void run()
                    {
                        done = true;
                        handler.removeCallbacks(poll);

                        if (SteamAuth.getSteamId() != 0)
                        {
                            setResult(RESULT_OK);
                            finish();
                            return;
                        }

                        exchanging = false;
                        SteamAuth.toast(SteamWebLoginActivity.this, result);
                    }
                });
            }
        }, "SteamWebSignIn");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void onBackPressed()
    {
        if (web != null && web.canGoBack())
            web.goBack();
        else
            super.onBackPressed();
    }

    @Override
    public void onDestroy()
    {
        handler.removeCallbacksAndMessages(null);
        if (web != null)
        {
            web.stopLoading();
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
