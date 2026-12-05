package com.rakazo.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;

/**
 * One tap = ssh local-forward (via Termux + tailscaled SOCKS) to a service on
 * a tailnet machine, then open the forwarded localhost port in the browser.
 * Launcher icons are activity-aliases (.R1/.R2/.R3/.N1/.O1) picking the row.
 */
public class MainActivity extends Activity {

    // {label, ssh alias, machine description, local port, remote port}
    private static final String[][] SERVICES = {
        {"Rakazo 1", "asus",     "terminal-2 · ASUS VivoBook (main)", "5173",  "5173"},
        {"Rakazo 2", "terminal", "terminal · old ASUS",               "5175",  "5173"},
        {"Rakazo 3", "acer",     "terminal-1 · Acer",                 "5174",  "5173"},
        {"ntfy",     "asus",     "terminal-2 · notifications",        "2587",  "2586"},
        {"Ollama",   "asus",     "terminal-2 · local models",         "11434", "11434"},
    };

    private static final String PERM = "com.termux.permission.RUN_COMMAND";
    private static final String TSFWD = "/data/data/com.termux/files/home/bin/tsfwd";
    private static final String PIN_DONE = "com.rakazo.app.PIN_DONE";

    private static final String[] ALIASES = {"R1", "R2", "R3", "N1", "O1"};
    private static final int[] ICONS = {
        R.drawable.ic_r1, R.drawable.ic_r2, R.drawable.ic_r3,
        R.drawable.ic_n1, R.drawable.ic_o1};

    private static final int BG = 0xFF0D1117;
    private static final int FG = 0xFFE6EDF3;
    private static final int DIM = 0xFF8B949E;
    private static final int FAINT = 0xFF6E7681;
    private static final int GREEN = 0xFF3FD97F;

    private int idx;
    private TextView titleView;
    private TextView subView;
    private TextView statusView;
    private TextView detailView;
    private Button retryButton;
    private boolean waiting;
    private boolean permDenied;
    private BroadcastReceiver pinReceiver;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        handle(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handle(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // coming back from the permission settings page after granting
        if (permDenied && Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED) {
            permDenied = false;
            startTunnel();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (pinReceiver != null) {
            try { unregisterReceiver(pinReceiver); } catch (Exception ignored) {}
            pinReceiver = null;
        }
    }

    private void handle(Intent intent) {
        String comp = "";
        try { comp = intent.getComponent().getShortClassName(); } catch (Exception ignored) {}
        if (comp.endsWith("R2")) idx = 1;
        else if (comp.endsWith("R3")) idx = 2;
        else if (comp.endsWith("N1")) idx = 3;
        else if (comp.endsWith("O1")) idx = 4;
        else idx = 0;
        titleView.setText(SERVICES[idx][0]);
        subView.setText(SERVICES[idx][2]);
        go();
    }

    private void go() {
        permDenied = false;
        retryButton.setText("RETRY");
        retryButton.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(PERM) != PackageManager.PERMISSION_GRANTED) {
            setStatus("Termux permission required",
                    "allow RUN_COMMAND so the ssh tunnel can start");
            retryButton.setVisibility(View.VISIBLE);
            requestPermissions(new String[]{PERM}, 7);
            return;
        }
        startTunnel();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != 7) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startTunnel();
        } else {
            // once denied, Android often won't show the dialog again —
            // send the user to the app permission page instead
            permDenied = true;
            setStatus("Permission denied",
                    "tap below → Permissions → allow \"run commands in Termux\"");
            retryButton.setText("OPEN PERMISSION SETTINGS");
            retryButton.setVisibility(View.VISIBLE);
        }
    }

    private void startTunnel() {
        setStatus("Connecting…", "starting ssh tunnel to " + SERVICES[idx][2]);
        try {
            Intent i = new Intent("com.termux.service_execute");
            i.setClassName("com.termux", "com.termux.app.TermuxService");
            i.putExtra("com.termux.execute.command", TSFWD);
            i.putExtra("com.termux.execute.arguments", new String[]{
                    SERVICES[idx][1], SERVICES[idx][3], SERVICES[idx][4]});
            i.putExtra("com.termux.execute.working_directory",
                    "/data/data/com.termux/files/home");
            i.putExtra("com.termux.execute.background", true);
            i.putExtra("com.termux.execute.session_action", "new");
            startService(i);
        } catch (Exception e) {
            setStatus("Couldn't reach Termux", String.valueOf(e.getMessage()));
            retryButton.setVisibility(View.VISIBLE);
            return;
        }
        poll();
    }

    private void poll() {
        if (waiting) return;
        waiting = true;
        final int port = Integer.parseInt(SERVICES[idx][3]);
        new Thread(new Runnable() {
            public void run() {
                boolean up = false;
                long end = System.currentTimeMillis() + 25000;
                while (System.currentTimeMillis() < end) {
                    Socket s = new Socket();
                    try {
                        s.connect(new InetSocketAddress("127.0.0.1", port), 700);
                        up = true;
                    } catch (Exception ignored) {}
                    try { s.close(); } catch (Exception ignored) {}
                    if (up) break;
                    try { Thread.sleep(600); } catch (InterruptedException ignored) {}
                }
                final boolean ok = up;
                runOnUiThread(new Runnable() {
                    public void run() {
                        waiting = false;
                        if (ok) {
                            openService(port);
                        } else {
                            setStatus("No answer from " + SERVICES[idx][2],
                                    "machine may be offline. If the phone just rebooted, "
                                    + "open Termux once, then tap Retry.");
                            retryButton.setVisibility(View.VISIBLE);
                        }
                    }
                });
            }
        }).start();
    }

    private void openService(int port) {
        setStatus("Tunnel up — opening " + SERVICES[idx][0],
                "http://127.0.0.1:" + port);
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("http://127.0.0.1:" + port)));
        } catch (ActivityNotFoundException e) {
            setStatus("No browser installed", "");
        }
    }

    private void setStatus(String s, String d) {
        statusView.setText(s);
        detailView.setText(d == null ? "" : d);
    }

    // Pin icons to the home screen ONE AT A TIME: each accepted dialog
    // triggers the next via the PIN_DONE callback; if a dialog is dismissed
    // the user taps the button again to continue where it left off.
    private void pinAll() {
        if (Build.VERSION.SDK_INT < 26) {
            Toast.makeText(this, "Long-press the app in the app list → Add to Home",
                    Toast.LENGTH_LONG).show();
            return;
        }
        ShortcutManager sm = getSystemService(ShortcutManager.class);
        if (sm == null || !sm.isRequestPinShortcutSupported()) {
            Toast.makeText(this, "Launcher can't pin icons — drag them from the app list",
                    Toast.LENGTH_LONG).show();
            return;
        }
        List<ShortcutInfo> pinned = sm.getPinnedShortcuts();
        int next = -1;
        int left = 0;
        for (int i = 0; i < SERVICES.length; i++) {
            boolean have = false;
            for (ShortcutInfo p : pinned) {
                if (("pin_" + ALIASES[i]).equals(p.getId())) { have = true; break; }
            }
            if (!have) { if (next < 0) next = i; left++; }
        }
        if (next < 0) {
            Toast.makeText(this, "All icons are on your home screen already",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (pinReceiver == null) {
            pinReceiver = new BroadcastReceiver() {
                public void onReceive(Context c, Intent i) { pinAll(); }
            };
            IntentFilter f = new IntentFilter(PIN_DONE);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(pinReceiver, f, 4 /* RECEIVER_NOT_EXPORTED */);
            } else {
                registerReceiver(pinReceiver, f);
            }
        }
        Intent launch = new Intent(Intent.ACTION_MAIN);
        launch.setComponent(new ComponentName(this, "com.rakazo.app." + ALIASES[next]));
        launch.addCategory(Intent.CATEGORY_LAUNCHER);
        ShortcutInfo si = new ShortcutInfo.Builder(this, "pin_" + ALIASES[next])
                .setShortLabel(SERVICES[next][0])
                .setIcon(Icon.createWithResource(this, ICONS[next]))
                .setIntent(launch)
                .build();
        Intent cb = new Intent(PIN_DONE);
        cb.setPackage(getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(this, next, cb,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Toast.makeText(this, "Tap Add — " + left + " icon" + (left > 1 ? "s" : "")
                + " left", Toast.LENGTH_SHORT).show();
        sm.requestPinShortcut(si, pi.getIntentSender());
    }

    private LinearLayout.LayoutParams lp(int topMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = (int) (topMarginDp * getResources().getDisplayMetrics().density);
        return p;
    }

    private void buildUi() {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(BG);
        int pad = (int) (28 * d);
        root.setPadding(pad, pad, pad, pad);

        titleView = new TextView(this);
        titleView.setTextColor(FG);
        titleView.setTextSize(34);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setGravity(Gravity.CENTER);
        root.addView(titleView, lp(0));

        subView = new TextView(this);
        subView.setTextColor(DIM);
        subView.setTextSize(15);
        subView.setGravity(Gravity.CENTER);
        root.addView(subView, lp(6));

        statusView = new TextView(this);
        statusView.setTextColor(GREEN);
        statusView.setTextSize(17);
        statusView.setTypeface(Typeface.DEFAULT_BOLD);
        statusView.setGravity(Gravity.CENTER);
        root.addView(statusView, lp(30));

        detailView = new TextView(this);
        detailView.setTextColor(DIM);
        detailView.setTextSize(13);
        detailView.setGravity(Gravity.CENTER);
        root.addView(detailView, lp(6));

        retryButton = new Button(this);
        retryButton.setText("RETRY");
        retryButton.setTextColor(0xFF06110B);
        retryButton.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable gb = new GradientDrawable();
        gb.setColor(GREEN);
        gb.setCornerRadius(22 * d);
        retryButton.setBackground(gb);
        retryButton.setVisibility(View.GONE);
        retryButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (permDenied) {
                    try {
                        startActivity(new Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) {
                        requestPermissions(new String[]{PERM}, 7);
                    }
                } else {
                    go();
                }
            }
        });
        root.addView(retryButton, lp(26));

        Button pinButton = new Button(this);
        pinButton.setText("ADD ICONS TO HOME SCREEN");
        pinButton.setTextColor(FG);
        GradientDrawable pb = new GradientDrawable();
        pb.setColor(0xFF1C2128);
        pb.setStroke((int) d, 0xFF3FD97F);
        pb.setCornerRadius(22 * d);
        pinButton.setBackground(pb);
        pinButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pinAll(); }
        });
        root.addView(pinButton, lp(16));

        TextView hint = new TextView(this);
        hint.setTextColor(FAINT);
        hint.setTextSize(11);
        hint.setGravity(Gravity.CENTER);
        hint.setText("ssh tunnel via Termux + tailscaled → machine service\n"
                + "after a phone reboot, open Termux once so the tunnel daemon starts");
        root.addView(hint, lp(40));

        setContentView(root);
    }
}
