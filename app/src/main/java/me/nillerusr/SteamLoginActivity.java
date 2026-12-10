package me.nillerusr;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import com.mohakun.cstrike.R;

import java.io.File;

/**
 * Steam sign-in, in the launcher, before the game starts.
 *
 * Runs the CM logon and the app ownership ticket request on this device and
 * writes cstrike/steamticket.bin, which the engine loads through
 * cl_steamticket_file. The account is remembered, so this screen only has to be
 * used once (and again only when Steam asks for a new Guard code).
 */
public class SteamLoginActivity extends Activity
{
    public static final String EXTRA_GAME_PATH = "game_path";

    private static final int REQUEST_WEB_LOGIN = 71;

    private EditText accountField;
    private EditText passwordField;
    private EditText guardField;
    private EditText customIdField;
    private EditText tokenField;
    private TextView statusLabel;
    private Button signInButton;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private File gameDir;
    private volatile boolean busy;

    @Override
    public void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT >= 21)
            setTheme(0x01030224);
        else
            setTheme(0x01030005);

        setContentView(R.layout.activity_steam_login);

        String path = getIntent().getStringExtra(EXTRA_GAME_PATH);
        gameDir = new File(path != null && !path.isEmpty() ? path : LauncherActivity.getDefaultDir() + "/srceng");

        accountField = (EditText) findViewById(R.id.steam_account);
        passwordField = (EditText) findViewById(R.id.steam_password);
        guardField = (EditText) findViewById(R.id.steam_guard);
        customIdField = (EditText) findViewById(R.id.steam_customid);
        customIdField.setText(getSharedPreferences("steam", 0).getString("customid", ""));
        tokenField = (EditText) findViewById(R.id.steam_token);
        statusLabel = (TextView) findViewById(R.id.steam_status);
        signInButton = (Button) findViewById(R.id.steam_signin);

        String[] stored = SteamAuth.storedCredentials(this);
        if (stored != null)
        {
            accountField.setText(stored[0]);
            passwordField.setText(stored[1]);
            guardField.setText(stored[2]);
            setStatus("Saved login for " + stored[0] + " - press SIGN IN to refresh the ticket.");
        }

        signInButton.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                startSignIn();
            }
        });

        findViewById(R.id.steam_signout).setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                SteamAuth.clearCredentials(SteamLoginActivity.this);
                passwordField.setText("");
                guardField.setText("");
                setStatus("Saved login cleared.");
            }
        });

        findViewById(R.id.steam_back).setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                finish();
            }
        });

        findViewById(R.id.steam_tokensignin).setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                startTokenSignIn();
            }
        });

        findViewById(R.id.steam_weblogin).setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                Intent intent = new Intent(SteamLoginActivity.this, SteamWebLoginActivity.class);
                intent.putExtra(SteamWebLoginActivity.EXTRA_GAME_PATH, gameDir.getAbsolutePath());
                startActivityForResult(intent, REQUEST_WEB_LOGIN);
            }
        });

        findViewById(R.id.steam_skip).setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                writeNoSteamConfig(gameDir);
                setResult(RESULT_OK);
                finish();
            }        });

        findViewById(R.id.steam_show).setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                // Autofill and IME prediction both lie quietly; let the eye check it.
                boolean hidden = (passwordField.getInputType()
                        & android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0;
                passwordField.setInputType(hidden
                        ? android.text.InputType.TYPE_CLASS_TEXT
                                | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        : android.text.InputType.TYPE_CLASS_TEXT
                                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
                passwordField.setSelection(passwordField.getText().length());
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data)
    {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_WEB_LOGIN && resultCode == RESULT_OK)
        {
            setStatus(SteamAuth.getStatus());
            setResult(RESULT_OK);
            finish();
        }
    }

    /**
     * Writes the no-Steam settings into cstrike/autoexec.cfg once. The engine
     * then builds its own identity from cl_customsteamid and the device id, and
     * sends the LAN zero-ticket cookie, which is what no-VAC servers accept.
     * VAC-secured servers still need a real ticket, and will refuse this.
     */
    private void writeNoSteamConfig(File gameDir)
    {
        try
        {
            File cstrike = new File(gameDir, "cstrike");
            if (!cstrike.exists())
                cstrike.mkdirs();

            File autoexec = new File(cstrike, "autoexec.cfg");
            String existing = "";
            if (autoexec.exists())
            {
                java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.FileReader(autoexec));
                try
                {
                    StringBuilder builder = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null)
                        builder.append(line).append('\n');
                    existing = builder.toString();
                }
                finally
                {
                    reader.close();
                }
            }

            String customId = customIdField != null
                    ? customIdField.getText().toString().trim() : "";

            getSharedPreferences("steam", 0).edit().putString("customid", customId).apply();

            // Existing block: rewrite the id in place rather than stacking blocks.
            String block = "\n// VX no-Steam block - no ticket, custom identity\n"
                    + "cl_steamticket_url \"\"\n"
                    + "cl_customsteamid_mode 5\n"
                    + "cl_steamticket_autoretry 1\n"
                    + (customId.isEmpty()
                            ? "cl_customsteamid \"\"\n"
                            : "cl_customsteamid \"" + customId + "\"\n");

            if (existing.contains("// VX no-Steam block"))
            {
                int start = existing.indexOf("// VX no-Steam block");
                int end = existing.indexOf("cl_customsteamid ", start);
                if (end > 0)
                {
                    int lineEnd = existing.indexOf('\n', end);
                    if (lineEnd < 0)
                        lineEnd = existing.length();
                    existing = existing.substring(0, end) + block.substring(block.indexOf("cl_customsteamid "));
                }

                java.io.FileWriter rewrite = new java.io.FileWriter(autoexec, false);
                try
                {
                    rewrite.write(existing);
                    rewrite.flush();
                }
                finally
                {
                    rewrite.close();
                }

                setStatus(customId.isEmpty()
                        ? "No-Steam block updated - device id, no-VAC servers only."
                        : "No-Steam block updated - id " + customId + ", no-VAC servers only.");
                return;
            }

            java.io.FileWriter writer = new java.io.FileWriter(autoexec, true);
            try
            {
                writer.write(block);
                writer.flush();
            }
            finally
            {
                writer.close();
            }

            setStatus(customId.isEmpty()
                    ? "No-Steam mode written - device id, no-VAC servers only."
                    : "No-Steam mode written - id " + customId + ", no-VAC servers only.");
        }
        catch (Exception e)
        {
            setStatus("Could not write autoexec.cfg: " + e);
        }
    }

    private void setStatus(final String text)
    {
        handler.post(new Runnable()
        {
            @Override
            public void run()
            {
                statusLabel.setText(text);
            }
        });
    }

    private void startTokenSignIn()
    {
        if (busy)
            return;

        final String token = tokenField.getText().toString().trim();
        if (token.isEmpty())
        {
            setStatus("Paste the ConnectCache token from the PC first.");
            return;
        }

        busy = true;
        setStatus("Connecting to Steam with the token...");

        Thread thread = new Thread(new Runnable()
        {
            @Override
            public void run()
            {
                final String result = SteamAuth.signInWithAccessToken(
                        SteamLoginActivity.this, gameDir, token);

                handler.post(new Runnable()
                {
                    @Override
                    public void run()
                    {
                        busy = false;
                        setStatus(result);

                        if (SteamAuth.getSteamId() != 0)
                        {
                            tokenField.setText("");
                            setResult(RESULT_OK);
                            handler.postDelayed(new Runnable()
                            {
                                @Override
                                public void run()
                                {
                                    finish();
                                }
                            }, 1200);
                        }
                    }
                });
            }
        }, "SteamTokenSignIn");
        thread.setDaemon(true);
        thread.start();
    }

    private void startSignIn()
    {
        if (busy)
            return;

        final String account = accountField.getText().toString().trim();
        final String password = passwordField.getText().toString();
        final String guard = guardField.getText().toString().trim();

        if (account.isEmpty() || password.isEmpty())
        {
            setStatus("Account name and password are both required.");
            return;
        }

        busy = true;
        signInButton.setEnabled(false);
        setStatus("Connecting to Steam...");

        Thread thread = new Thread(new Runnable()
        {
            @Override
            public void run()
            {
                final String result = SteamAuth.signIn(SteamLoginActivity.this, gameDir, account, password, guard);

                handler.post(new Runnable()
                {
                    @Override
                    public void run()
                    {
                        busy = false;
                        signInButton.setEnabled(true);
                        setStatus(result);

                        if (SteamAuth.getSteamId() != 0)
                        {
                            setResult(RESULT_OK);
                            handler.postDelayed(new Runnable()
                            {
                                @Override
                                public void run()
                                {
                                    finish();
                                }
                            }, 1200);
                        }
                    }
                });
            }
        }, "SteamSignIn");
        thread.setDaemon(true);
        thread.start();
    }
}
