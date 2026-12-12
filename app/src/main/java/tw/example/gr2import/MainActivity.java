package tw.example.gr2import;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {
    private static final String BASE = "http://192.168.0.1/v1";
    private static final int BG = 0xFF111213;
    private static final int CARD = 0xFF1C1E20;
    private static final int LINE = 0xFF4A4E52;
    private static final int TEXT = 0xFFF2F2EF;
    private static final int MUTED = 0xFFA9ADB0;
    private static final int ACCENT = 0xFFE8B04B;
    private static final int ACCENT_TEXT = 0xFF17130A;
    private static final int GOOD = 0xFF7CCB92;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newCachedThreadPool();
    private final ExecutorService thumbs = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingDeque<Runnable>() {
                @Override
                public boolean offer(Runnable task) {
                    return offerFirst(task);
                }
            });
    private volatile long listBytes;
    private final LruCache<String, Bitmap> cache = new LruCache<>(300);
    private final StringBuilder log = new StringBuilder();

    private SharedPreferences prefs;
    private ConnectivityManager cm;
    private ConnectivityManager.NetworkCallback callback;

    // Connection state. "session" changes whenever an attempt starts or ends.
    private volatile int session;
    private volatile Network camera;
    private volatile boolean importing;
    private volatile int importRun;
    private boolean connecting;
    private boolean probing;
    private long startedAt;

    // Home screen
    private TextView headline, detail;
    private Button mainButton;
    private ProgressBar spinner;

    // Photo screen
    private final List<String> all = new ArrayList<>();
    private final List<String> shown = new ArrayList<>();
    private final Set<String> selected = new HashSet<>();
    private Set<String> done = new HashSet<>();
    private boolean showRaw;
    private boolean onPhotos;
    private PhotoAdapter adapter;
    private TextView photoStatus;
    private Button importButton, selectButton;
    private ProgressBar progress;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("gr2", MODE_PRIVATE);
        cm = getSystemService(ConnectivityManager.class);
        done = new HashSet<>(prefs.getStringSet("done", new HashSet<>()));
        showRaw = prefs.getBoolean("raw", false);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        showHome();
    }

    // ---------------------------------------------------------------- views

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView label(String text, int size, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.25f);
        return t;
    }

    private GradientDrawable shape(int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radius));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private Button button(String text, boolean primary, View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(primary ? 18 : 15);
        b.setTextColor(primary ? ACCENT_TEXT : TEXT);
        if (primary) b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(shape(primary ? ACCENT : BG, primary ? 0 : LINE, 30));
        b.setStateListAnimator(null);
        b.setOnClickListener(action);
        return b;
    }

    private LinearLayout.LayoutParams row(int height, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                height > 0 ? dp(height) : ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(top);
        return p;
    }

    private void showHome() {
        onPhotos = false;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(32), dp(24), dp(24));

        box.addView(label("GR II 匯入", 14, MUTED), row(0, 0));
        String name = prefs.getString("ssid", "");
        box.addView(label(name.isEmpty() ? "我的 GR II" : name, 30, TEXT), row(0, 4));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(20), dp(20), dp(20));
        card.setBackground(shape(CARD, 0, 18));
        headline = label("", 20, TEXT);
        headline.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(headline, row(0, 0));
        detail = label("", 15, MUTED);
        card.addView(detail, row(0, 8));
        spinner = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        spinner.setIndeterminate(true);
        card.addView(spinner, row(0, 12));
        box.addView(card, row(0, 24));

        mainButton = button("", true, v -> {
            if (connecting) disconnect("已取消", "需要時再按一次連線。");
            else connect();
        });
        box.addView(mainButton, row(60, 24));
        box.addView(button("開啟手機的 Wi-Fi 設定", false, v -> openSettings(Settings.ACTION_WIFI_SETTINGS)), row(52, 12));
        box.addView(button("相機名稱與密碼", false, v -> editCamera(false)), row(52, 12));
        box.addView(button("複製診斷紀錄", false, v -> copyLog()), row(52, 12));
        box.addView(label("版本 0.4・非官方測試版", 12, MUTED), row(0, 16));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.addView(box);
        setContentView(scroll);
        status("尚未連線", "打開相機的 Wi-Fi，再按下方按鈕。", false);
    }

    private void status(String title, String text, boolean busy) {
        if (onPhotos) return;
        headline.setText(title);
        detail.setText(text);
        spinner.setVisibility(busy ? View.VISIBLE : View.GONE);
        mainButton.setText(busy ? "取消" : "連線相機");
    }

    private void editCamera(boolean thenConnect) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        EditText ssid = new EditText(this);
        ssid.setHint("Wi-Fi 名稱，例如 RICOH_XXXXXX");
        ssid.setSingleLine(true);
        ssid.setText(prefs.getString("ssid", ""));
        box.addView(ssid);
        EditText password = new EditText(this);
        password.setHint("密碼（相機「Wi-Fi 資訊」）");
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        password.setText(prefs.getString("password", ""));
        box.addView(password);
        new AlertDialog.Builder(this)
                .setTitle("相機名稱與密碼")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("儲存", (d, w) -> {
                    prefs.edit().putString("ssid", ssid.getText().toString().trim())
                            .putString("password", password.getText().toString().trim()).apply();
                    showHome();
                    if (thenConnect) connect();
                })
                .show();
    }

    private void openSettings(String action) {
        try {
            startActivity(new Intent(action));
        } catch (ActivityNotFoundException e) {
            toast("請從手機的「設定」開啟。");
        }
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private void note(String line) {
        String entry = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + " " + line + "\n";
        synchronized (log) {
            log.append(entry);
        }
    }

    private void copyLog() {
        String text;
        synchronized (log) {
            text = "版本 0.4, Android SDK " + android.os.Build.VERSION.SDK_INT + ", "
                    + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + "\n" + log;
        }
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("GR II log", text));
        toast("已複製，可以直接貼到對話裡。");
    }

    // ---------------------------------------------------------------- connection

    private boolean vpnActive() {
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }

    private void connect() {
        note("connect pressed");
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (!wifi.isWifiEnabled()) {
            note("wifi off");
            status("手機的 Wi-Fi 是關閉的", "請開啟 Wi-Fi 後再按一次連線。", false);
            openSettings(Settings.ACTION_WIFI_SETTINGS);
            return;
        }
        if (vpnActive()) {
            note("vpn active");
            new AlertDialog.Builder(this)
                    .setTitle("偵測到 VPN")
                    .setMessage("AdGuard 這類阻擋程式也算 VPN，通常會讓 App 連不到相機。請先暫停，再按連線。")
                    .setPositiveButton("開啟 VPN 設定", (d, w) -> openSettings(Settings.ACTION_VPN_SETTINGS))
                    .setNegativeButton("仍要嘗試", (d, w) -> begin())
                    .show();
            return;
        }
        begin();
    }

    private void begin() {
        disconnectQuietly();
        connecting = true;
        startedAt = System.currentTimeMillis();
        int mine = ++session;
        status("正在連線", "檢查手機是否已連上相機…", true);
        probeExisting(mine, true);
    }

    /** Uses a Wi-Fi the phone has already joined (for example from system settings). */
    private void probeExisting(int mine, boolean thenRequest) {
        if (probing) return;
        probing = true;
        work.execute(() -> {
            Network found = null;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities c = cm.getNetworkCapabilities(n);
                if (c == null || !c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                if (model(n, 3000) != null) {
                    found = n;
                    break;
                }
            }
            Network result = found;
            ui.post(() -> {
                probing = false;
                if (mine != session || camera != null) return;
                if (result != null) {
                    note("already on camera wifi");
                    useCamera(mine, result);
                } else if (thenRequest) {
                    requestCamera(mine);
                }
            });
        });
    }

    private void requestCamera(int mine) {
        String name = prefs.getString("ssid", "");
        String key = prefs.getString("password", "");
        if (name.isEmpty() || key.length() < 8 || key.length() > 63) {
            disconnect("還沒有相機資料", "輸入相機的 Wi-Fi 名稱和密碼（至少 8 碼）。");
            editCamera(true);
            return;
        }
        LocationManager location = getSystemService(LocationManager.class);
        boolean locationOn = location == null || location.isLocationEnabled();
        note("request wifi, location=" + locationOn);
        NetworkRequest request;
        try {
            request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(new WifiNetworkSpecifier.Builder()
                            .setSsid(name).setWpa2Passphrase(key).build())
                    .build();
        } catch (IllegalArgumentException e) {
            disconnect("名稱或密碼格式不對", "請重新輸入。");
            return;
        }
        callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                ui.post(() -> {
                    if (mine != session || camera != null) return;
                    note("wifi joined");
                    useCamera(mine, network);
                });
            }

            @Override
            public void onUnavailable() {
                ui.post(() -> {
                    if (mine != session || camera != null) return;
                    note("wifi unavailable");
                    disconnect("找不到相機或加入失敗",
                            "1. 確認相機 Wi-Fi 已開啟\n2. 核對名稱與密碼\n3. 開啟手機定位\n"
                                    + "4. 仍不行時，按「開啟手機的 Wi-Fi 設定」手動連上相機，再回來按連線。");
                });
            }

            @Override
            public void onLost(Network network) {
                ui.post(() -> {
                    if (mine != session || !network.equals(camera)) return;
                    note("wifi lost");
                    disconnect("連線中斷", "重新連線後，只會傳還沒完成的照片。");
                });
            }
        };
        try {
            cm.requestNetwork(request, callback, 45000);
        } catch (RuntimeException e) {
            note("request failed " + e);
            callback = null;
            disconnect("手機拒絕連線要求", "請按「開啟手機的 Wi-Fi 設定」手動連上相機，再回來按連線。");
            return;
        }
        tick(mine, name, locationOn);
    }

    private void tick(int mine, String name, boolean locationOn) {
        if (mine != session || camera != null) return;
        long seconds = (System.currentTimeMillis() - startedAt) / 1000;
        status("正在尋找 " + name, "已等待 " + seconds + " 秒。跳出確認視窗時請按「連線」。"
                + (locationOn ? "" : "\n手機定位目前關閉，可能找不到相機。"), true);
        ui.postDelayed(() -> tick(mine, name, locationOn), 1000);
    }

    private String listKey() {
        return "list:" + prefs.getString("ssid", "");
    }

    private void useCamera(int mine, Network network) {
        camera = network;
        String saved = prefs.getString(listKey(), "");
        boolean cached = !saved.isEmpty();
        if (cached) {
            connecting = false;
            all.clear();
            all.addAll(Arrays.asList(saved.split("\n")));
            showPhotos();
            photoStatus.setText("先顯示上次的清單，正在向相機更新…");
        } else {
            listBytes = 0;
            waitForList(mine, System.currentTimeMillis());
        }
        work.execute(() -> {
            try {
                long start = System.currentTimeMillis();
                List<String> found = list(mine, network);
                note("listed " + found.size() + " in " + (System.currentTimeMillis() - start) + " ms");
                ui.post(() -> {
                    if (mine != session) return;
                    prefs.edit().putString(listKey(), String.join("\n", found)).apply();
                    connecting = false;
                    if (!cached) {
                        all.clear();
                        all.addAll(found);
                        showPhotos();
                    } else {
                        update(found);
                    }
                });
            } catch (Exception e) {
                note("list failed " + e);
                ui.post(() -> {
                    if (mine != session) return;
                    if (cached) {
                        if (!importing) photoStatus.setText("清單更新失敗，目前顯示上次的清單。");
                    } else {
                        disconnect("連上 Wi-Fi，但讀不到照片清單",
                                "請再按一次連線。仍失敗時，按「複製診斷紀錄」回報。\n(" + e.getMessage() + ")");
                    }
                });
            }
        });
    }

    private void waitForList(int mine, long start) {
        if (mine != session || !connecting || onPhotos) return;
        long seconds = (System.currentTimeMillis() - start) / 1000;
        status("已加入相機 Wi-Fi", "正在讀取照片清單，已 " + seconds + " 秒，收到 " + listBytes / 1024
                + " KB。\n照片多時第一次會比較久。", true);
        ui.postDelayed(() -> waitForList(mine, start), 1000);
    }

    /** Merges a fresh list into the screen without undoing the user's choices. */
    private void update(List<String> found) {
        Set<String> before = new HashSet<>(all);
        all.clear();
        all.addAll(found);
        shown.clear();
        for (String path : all) {
            if (!showRaw && path.toUpperCase(Locale.US).endsWith(".DNG")) continue;
            shown.add(path);
            if (!before.contains(path) && !done.contains(path) && selected.size() < 30) selected.add(path);
        }
        selected.retainAll(new HashSet<>(shown));
        if (!importing) photoStatus.setText("清單已更新，共 " + shown.size() + " 張，已選 " + selected.size() + " 張");
        refresh();
    }

    private void disconnectQuietly() {
        session++;
        importRun++;
        importing = false;
        connecting = false;
        camera = null;
        if (callback != null) {
            try {
                cm.unregisterNetworkCallback(callback);
            } catch (IllegalArgumentException ignored) {
                // already released by the system
            }
            callback = null;
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void disconnect(String title, String text) {
        disconnectQuietly();
        if (onPhotos) showHome();
        status(title, text, false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // The user may have joined the camera from system settings while we were waiting.
        if (connecting && camera == null) probeExisting(session, false);
    }

    @Override
    public void onBackPressed() {
        if (onPhotos) disconnect("已離開相機", "需要時再按一次連線。");
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        disconnectQuietly();
        work.shutdownNow();
        thumbs.shutdownNow();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- camera

    private HttpURLConnection open(Network network, String path, int timeout) throws IOException {
        HttpURLConnection c = (HttpURLConnection) network.openConnection(new URL(BASE + path));
        c.setConnectTimeout(timeout);
        c.setReadTimeout(path.equals("/photos") ? 90000 : Math.max(timeout, 15000));
        int code = c.getResponseCode();
        if (code != 200) {
            c.disconnect();
            throw new IOException("HTTP " + code);
        }
        return c;
    }

    private byte[] fetch(Network network, String path, int timeout) throws IOException {
        HttpURLConnection c = open(network, path, timeout);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) != -1; ) {
                out.write(buffer, 0, n);
                if (path.equals("/photos")) listBytes = out.size();
            }
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    private String model(Network network, int timeout) {
        try {
            String model = new JSONObject(new String(fetch(network, "/props", timeout), "UTF-8"))
                    .optString("model");
            note("props model=" + model);
            return model.contains("GR") || model.contains("RICOH") ? model : null;
        } catch (Exception e) {
            note("props failed " + e);
            return null;
        }
    }

    private List<String> list(int mine, Network network) throws Exception {
        Exception last = new IOException("cancelled");
        for (int attempt = 0; attempt < 2 && mine == session; attempt++) {
            if (attempt > 0) Thread.sleep(1000L << (attempt - 1));
            try {
                JSONArray dirs = new JSONObject(new String(fetch(network, "/photos", 8000), "UTF-8"))
                        .getJSONArray("dirs");
                List<String> found = new ArrayList<>();
                for (int i = 0; i < dirs.length(); i++) {
                    JSONObject dir = dirs.getJSONObject(i);
                    JSONArray files = dir.getJSONArray("files");
                    for (int j = 0; j < files.length(); j++) {
                        String file = files.getString(j);
                        String upper = file.toUpperCase(Locale.US);
                        if (upper.endsWith(".JPG") || upper.endsWith(".DNG")) {
                            found.add(dir.getString("name") + "/" + file);
                        }
                    }
                }
                Collections.reverse(found);
                return found;
            } catch (IOException e) {
                note("list attempt " + (attempt + 1) + " " + e);
                last = e;
            }
        }
        throw last;
    }

    // ---------------------------------------------------------------- photos

    private void showPhotos() {
        onPhotos = true;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(BG);
        box.setPadding(dp(12), dp(16), dp(12), dp(12));

        TextView title = label("相機裡的照片", 22, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title, row(0, 0));
        photoStatus = label("", 14, MUTED);
        box.addView(photoStatus, row(0, 4));

        LinearLayout tools = new LinearLayout(this);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        CheckBox raw = new CheckBox(this);
        raw.setText("顯示 RAW");
        raw.setTextColor(TEXT);
        raw.setChecked(showRaw);
        raw.setOnCheckedChangeListener((v, checked) -> {
            if (importing) {
                v.setChecked(showRaw);
                return;
            }
            showRaw = checked;
            prefs.edit().putBoolean("raw", checked).apply();
            filter();
        });
        tools.addView(raw, new LinearLayout.LayoutParams(0, dp(48), 1));
        selectButton = button("", false, v -> {
            if (importing) return;
            if (selected.isEmpty()) selectNewest();
            else selected.clear();
            refresh();
        });
        tools.addView(selectButton, new LinearLayout.LayoutParams(dp(140), dp(44)));
        box.addView(tools, row(0, 4));

        GridView grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(4));
        grid.setVerticalSpacing(dp(4));
        adapter = new PhotoAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            if (importing) return;
            String path = shown.get(position);
            if (!selected.remove(path)) selected.add(path);
            refresh();
        });
        LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        fill.topMargin = dp(8);
        box.addView(grid, fill);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setVisibility(View.GONE);
        box.addView(progress, row(0, 8));
        importButton = button("", true, v -> {
            if (importing) stopImport("已停止。已完成的照片都保留著。");
            else startImport();
        });
        box.addView(importButton, row(56, 8));
        setContentView(box);
        filter();
    }

    /** Applies the RAW filter and preselects everything not yet imported. */
    private void filter() {
        shown.clear();
        selected.clear();
        for (String path : all) {
            if (!showRaw && path.toUpperCase(Locale.US).endsWith(".DNG")) continue;
            shown.add(path);
        }
        selectNewest();
        photoStatus.setText("共 " + shown.size() + " 張，已先選最新 " + selected.size() + " 張未匯入的照片");
        refresh();
    }

    /** A full card takes hours over the camera's Wi-Fi, so only the newest few are preselected. */
    private void selectNewest() {
        for (String path : shown) {
            if (selected.size() >= 30) break;
            if (!done.contains(path)) selected.add(path);
        }
    }

    private void refresh() {
        selectButton.setText(selected.isEmpty() ? "選最新 30 張" : "取消選取");
        importButton.setText(importing ? "停止" : selected.isEmpty() ? "請點選照片" : "匯入 " + selected.size() + " 張");
        importButton.setEnabled(importing || !selected.isEmpty());
        importButton.setAlpha(importButton.isEnabled() ? 1f : 0.4f);
        adapter.notifyDataSetChanged();
    }

    private class PhotoAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View old, ViewGroup parent) {
            FrameLayout cell = (FrameLayout) old;
            if (cell == null) {
                cell = new FrameLayout(MainActivity.this);
                cell.setLayoutParams(new GridView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(112)));
                ImageView image = new ImageView(MainActivity.this);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setBackgroundColor(CARD);
                cell.addView(image);
                TextView name = label("", 10, Color.WHITE);
                name.setBackgroundColor(0xAA000000);
                name.setPadding(dp(4), 0, dp(4), 0);
                cell.addView(name, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START));
                TextView mark = label("✓", 16, ACCENT_TEXT);
                mark.setGravity(Gravity.CENTER);
                mark.setBackground(shape(ACCENT, 0, 14));
                cell.addView(mark, new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP | Gravity.END));
            }
            String path = shown.get(position);
            ImageView image = (ImageView) cell.getChildAt(0);
            TextView name = (TextView) cell.getChildAt(1);
            View mark = cell.getChildAt(2);
            name.setText(path.substring(path.indexOf('/') + 1) + (done.contains(path) ? "・已匯入" : ""));
            name.setTextColor(done.contains(path) ? GOOD : Color.WHITE);
            mark.setVisibility(selected.contains(path) ? View.VISIBLE : View.GONE);
            cell.setContentDescription(name.getText() + (selected.contains(path) ? "，已選取" : ""));
            loadThumb(image, path);
            return cell;
        }
    }

    private void loadThumb(ImageView image, String path) {
        image.setTag(path);
        Bitmap ready = cache.get(path);
        image.setImageBitmap(ready);
        Network network = camera;
        // Photos have priority over thumbnails on the camera's slow Wi-Fi.
        if (ready != null || network == null) return;
        String camName = prefs.getString("ssid", "");
        File file = new File(getCacheDir(), "t_" + (camName + "_" + path).replaceAll("[^A-Za-z0-9._-]", "_"));
        thumbs.execute(() -> {
            if (!path.equals(image.getTag())) return;
            try {
                byte[] data;
                if (file.length() > 0) {
                    data = Files.readAllBytes(file.toPath());
                } else {
                    if (importing) return;
                    long start = System.currentTimeMillis();
                    data = fetch(network, "/photos/" + Uri.encode(path, "/") + "?size=thumb", 8000);
                    note("thumb " + data.length / 1024 + " KB " + (System.currentTimeMillis() - start) + " ms");
                }
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, options);
                options.inSampleSize = 1;
                while (options.outWidth / (options.inSampleSize * 2) >= 240) options.inSampleSize *= 2;
                options.inJustDecodeBounds = false;
                Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, options);
                if (bitmap == null) return;
                if (file.length() == 0 && data.length < 500_000) {
                    try (FileOutputStream out = new FileOutputStream(file)) {
                        out.write(data);
                    }
                }
                cache.put(path, bitmap);
                ui.post(() -> {
                    if (path.equals(image.getTag())) image.setImageBitmap(bitmap);
                });
            } catch (IOException e) {
                note("thumb failed " + e);
            }
        });
    }

    // ---------------------------------------------------------------- import

    private void startImport() {
        Network network = camera;
        if (network == null) return;
        List<String> todo = new ArrayList<>();
        for (String path : shown) if (selected.contains(path)) todo.add(path);
        importing = true;
        int mine = ++importRun;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        progress.setMax(todo.size());
        progress.setProgress(0);
        progress.setVisibility(View.VISIBLE);
        refresh();
        work.execute(() -> {
            int ok = 0, failed = 0, inRow = 0;
            try {
                for (String path : todo) {
                    if (mine != importRun) return;
                    String text = "匯入中 " + (ok + failed + 1) + " / " + todo.size() + "，請保持畫面開啟";
                    ui.post(() -> {
                        if (mine == importRun) photoStatus.setText(text);
                    });
                    boolean saved = download(mine, network, path);
                    if (saved) {
                        ok++;
                        inRow = 0;
                    } else {
                        failed++;
                        inRow++;
                    }
                    int count = ok + failed;
                    ui.post(() -> {
                        // A finished file is recorded even if the user pressed stop meanwhile.
                        if (saved) {
                            done.add(path);
                            selected.remove(path);
                            prefs.edit().putStringSet("done", new HashSet<>(done)).apply();
                        }
                        if (mine != importRun) return;
                        progress.setProgress(count);
                        refresh();
                    });
                    if (inRow == 3) break;
                }
            } catch (InterruptedException e) {
                return;
            }
            String result = "完成 " + ok + " 張" + (failed > 0 ? "，失敗 " + failed + " 張，可再按一次重試" : "")
                    + "。存在相簿 Pictures/GRII。";
            ui.post(() -> {
                if (mine == importRun) stopImport(result);
            });
        });
    }

    private void stopImport(String message) {
        importRun++;
        importing = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        progress.setVisibility(View.GONE);
        photoStatus.setText(message);
        refresh();
    }

    private boolean download(int mine, Network network, String path) throws InterruptedException {
        String file = path.substring(path.indexOf('/') + 1);
        String type = file.toUpperCase(Locale.US).endsWith(".DNG") ? "image/x-adobe-dng" : "image/jpeg";
        ContentResolver resolver = getContentResolver();
        for (int attempt = 0; attempt < 4; attempt++) {
            if (attempt > 0) Thread.sleep(1000L << (attempt - 1));
            if (mine != importRun) return false;
            Uri uri = null;
            HttpURLConnection c = null;
            try {
                c = open(network, "/photos/" + Uri.encode(path, "/"), 10000);
                long expected = c.getContentLengthLong();
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, file);
                values.put(MediaStore.MediaColumns.MIME_TYPE, type);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/GRII");
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) throw new IOException("cannot create file");
                long total = 0;
                try (InputStream in = c.getInputStream();
                     OutputStream out = resolver.openOutputStream(uri)) {
                    byte[] buffer = new byte[65536];
                    for (int n; (n = in.read(buffer)) != -1; ) {
                        if (mine != importRun) throw new IOException("stopped");
                        out.write(buffer, 0, n);
                        total += n;
                    }
                }
                if (total == 0 || (expected >= 0 && total != expected)) throw new IOException("incomplete");
                values.clear();
                values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(uri, values, null, null);
                return true;
            } catch (IOException | RuntimeException e) {
                note("download " + file + " " + e);
                if (uri != null) resolver.delete(uri, null, null);
            } finally {
                if (c != null) c.disconnect();
            }
        }
        return false;
    }
}
