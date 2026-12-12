package tw.example.gr2import;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MainActivity extends Activity {
    private static final String BASE = "http://192.168.0.1/v1";

    private EditText ssid, password;
    private CheckBox raw;
    private Button button;
    private TextView status;
    private ProgressBar bar;
    private SharedPreferences prefs;
    private ConnectivityManager cm;
    private ConnectivityManager.NetworkCallback callback;
    private volatile Thread worker;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("gr2", MODE_PRIVATE);
        cm = getSystemService(ConnectivityManager.class);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad * 2, pad, pad);

        TextView title = new TextView(this);
        title.setText("GR II 照片匯入");
        title.setTextSize(24);
        box.addView(title);

        ssid = new EditText(this);
        ssid.setHint("相機 Wi-Fi 名稱 (SSID)");
        ssid.setSingleLine(true);
        ssid.setText(prefs.getString("ssid", ""));
        box.addView(ssid);

        password = new EditText(this);
        password.setHint("密碼");
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setText(prefs.getString("password", ""));
        box.addView(password);

        raw = new CheckBox(this);
        raw.setText("同時匯入 RAW (DNG)");
        raw.setChecked(prefs.getBoolean("raw", false));
        box.addView(raw);

        button = new Button(this);
        button.setText("連線並匯入新照片");
        button.setOnClickListener(v -> {
            if (callback == null) connect();
            else stop("已停止。下次只會傳還沒完成的照片。");
        });
        box.addView(button);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        box.addView(bar);

        status = new TextView(this);
        status.setTextSize(16);
        status.setText("先打開相機的 Wi-Fi，再按按鈕。傳輸時請讓本畫面保持開啟。");
        box.addView(status);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        setContentView(scroll);
    }

    private void connect() {
        String name = ssid.getText().toString().trim();
        String key = password.getText().toString();
        if (name.isEmpty() || key.length() < 8 || key.length() > 63) {
            status.setText("請輸入相機的 Wi-Fi 名稱和密碼（至少 8 碼）。");
            return;
        }
        prefs.edit().putString("ssid", name).putString("password", key)
                .putBoolean("raw", raw.isChecked()).apply();
        final boolean withRaw = raw.isChecked();

        NetworkRequest request;
        try {
            request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(new WifiNetworkSpecifier.Builder()
                            .setSsid(name).setWpa2Passphrase(key).build())
                    .build();
        } catch (IllegalArgumentException e) {
            status.setText("名稱或密碼含有無法使用的字元。");
            return;
        }

        callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                runOnUiThread(() -> {
                    if (callback != this || worker != null) return;
                    worker = new Thread(() -> importPhotos(network, withRaw));
                    worker.start();
                });
            }

            @Override
            public void onUnavailable() {
                runOnUiThread(() -> {
                    if (callback == this) stop("連不上相機。請確認相機 Wi-Fi 已開啟、密碼正確。");
                });
            }

            @Override
            public void onLost(Network network) {
                runOnUiThread(() -> {
                    if (callback == this) stop("連線中斷。重新按按鈕，只會傳剩下的照片。");
                });
            }
        };
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        button.setText("停止");
        status.setText("正在加入相機 Wi-Fi。若手機跳出確認視窗，請按「連線」。");
        cm.requestNetwork(request, callback, 30000);
    }

    private void stop(String message) {
        Thread t = worker;
        worker = null;
        if (t != null) t.interrupt();
        if (callback != null) {
            cm.unregisterNetworkCallback(callback);
            callback = null;
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        button.setText("連線並匯入新照片");
        status.setText(message);
    }

    @Override
    protected void onDestroy() {
        if (callback != null) stop("");
        super.onDestroy();
    }

    private boolean cancelled() {
        return worker != Thread.currentThread();
    }

    private void say(String message, int done, int total) {
        Thread from = Thread.currentThread();
        runOnUiThread(() -> {
            if (worker != from) return;
            status.setText(message);
            bar.setMax(Math.max(total, 1));
            bar.setProgress(done);
        });
    }

    private void finishWith(String message) {
        Thread from = Thread.currentThread();
        runOnUiThread(() -> {
            if (worker == from) stop(message);
        });
    }

    private HttpURLConnection open(Network network, String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) network.openConnection(new URL(BASE + path));
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        if (c.getResponseCode() != 200) {
            int code = c.getResponseCode();
            c.disconnect();
            throw new IOException("HTTP " + code);
        }
        return c;
    }

    private String list(Network network) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            if (attempt > 0) Thread.sleep(1000L << (attempt - 1));
            try {
                HttpURLConnection c = open(network, "/photos");
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
                    return out.toString("UTF-8");
                } finally {
                    c.disconnect();
                }
            } catch (IOException e) {
                last = e;
            }
        }
        throw last;
    }

    private void importPhotos(Network network, boolean withRaw) {
        try {
            say("讀取照片清單…", 0, 1);
            Set<String> done = new HashSet<>(prefs.getStringSet("done", new HashSet<>()));
            List<String> todo = new ArrayList<>();
            JSONArray dirs = new JSONObject(list(network)).getJSONArray("dirs");
            for (int i = 0; i < dirs.length(); i++) {
                JSONObject dir = dirs.getJSONObject(i);
                JSONArray files = dir.getJSONArray("files");
                for (int j = 0; j < files.length(); j++) {
                    String file = files.getString(j);
                    String upper = file.toUpperCase();
                    boolean wanted = upper.endsWith(".JPG") || (withRaw && upper.endsWith(".DNG"));
                    String path = dir.getString("name") + "/" + file;
                    if (wanted && !done.contains(path)) todo.add(path);
                }
            }
            int ok = 0, failed = 0, inRow = 0;
            for (String path : todo) {
                if (cancelled()) return;
                say("匯入中 " + (ok + failed + 1) + " / " + todo.size() + "\n" + path, ok, todo.size());
                if (download(network, path)) {
                    ok++;
                    inRow = 0;
                    done.add(path);
                    prefs.edit().putStringSet("done", new HashSet<>(done)).apply();
                } else {
                    if (cancelled()) return;
                    failed++;
                    if (++inRow == 3) {
                        finishWith("連續 3 張失敗，已停止。完成 " + ok + " 張。");
                        return;
                    }
                }
            }
            finishWith(todo.isEmpty() ? "沒有新照片。"
                    : "完成 " + ok + " 張" + (failed > 0 ? "，失敗 " + failed + " 張（再按一次重試）" : "")
                    + "。照片在相簿的 Pictures/GRII。");
        } catch (InterruptedException e) {
            // stopped by the user
        } catch (Exception e) {
            finishWith("讀取失敗：" + e.getMessage() + "\n請關閉 VPN，並確認相機不在錄影模式。");
        }
    }

    private boolean download(Network network, String path) throws InterruptedException {
        String file = path.substring(path.indexOf('/') + 1);
        String type = file.toUpperCase().endsWith(".DNG") ? "image/x-adobe-dng" : "image/jpeg";
        ContentResolver resolver = getContentResolver();
        for (int attempt = 0; attempt < 4; attempt++) {
            if (attempt > 0) Thread.sleep(1000L << (attempt - 1));
            if (cancelled()) return false;
            Uri uri = null;
            HttpURLConnection c = null;
            try {
                c = open(network, "/photos/" + Uri.encode(path, "/"));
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
                        if (cancelled()) throw new IOException("stopped");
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
                if (uri != null) resolver.delete(uri, null, null);
            } finally {
                if (c != null) c.disconnect();
            }
        }
        return false;
    }
}
