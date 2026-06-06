package com.jlxc.carhudreceiver;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Enumeration;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final int PORT = 45678;
    private FrameLayout root;
    private ImageView imageView;
    private TextView infoText;
    private TextView statusText;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private ExecutorService serverExecutor;
    private long lastFrameTime = 0L;
    private int frameCount = 0;
    private int scaleMode = 0;
    private final ImageView.ScaleType[] scaleTypes = new ImageView.ScaleType[]{
            ImageView.ScaleType.FIT_CENTER,
            ImageView.ScaleType.CENTER_CROP,
            ImageView.ScaleType.FIT_XY
    };
    private final String[] scaleNames = new String[]{"适应", "铺满", "拉伸"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        hideSystemUi();
        buildUi();
        startServer();
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        imageView = new ImageView(this);
        imageView.setBackgroundColor(Color.BLACK);
        imageView.setScaleType(scaleTypes[scaleMode]);
        imageView.setAdjustViewBounds(false);
        root.addView(imageView, new FrameLayout.LayoutParams(-1, -1));

        infoText = new TextView(this);
        infoText.setTextColor(Color.rgb(0, 245, 212));
        infoText.setTextSize(21);
        infoText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        infoText.setGravity(Gravity.CENTER);
        infoText.setText(makeWaitingText());
        infoText.setShadowLayer(8f, 0f, 0f, Color.rgb(0, 245, 212));
        FrameLayout.LayoutParams infoLp = new FrameLayout.LayoutParams(-1, -2);
        infoLp.gravity = Gravity.CENTER;
        infoLp.leftMargin = dp(24);
        infoLp.rightMargin = dp(24);
        root.addView(infoText, infoLp);

        statusText = new TextView(this);
        statusText.setTextColor(Color.argb(210, 180, 255, 245));
        statusText.setTextSize(12);
        statusText.setTypeface(Typeface.MONOSPACE);
        statusText.setText("单击切换显示模式 | 端口 " + PORT);
        statusText.setPadding(dp(10), dp(6), dp(10), dp(6));
        FrameLayout.LayoutParams stLp = new FrameLayout.LayoutParams(-2, -2);
        stLp.gravity = Gravity.BOTTOM | Gravity.RIGHT;
        stLp.rightMargin = dp(12);
        stLp.bottomMargin = dp(10);
        root.addView(statusText, stLp);

        root.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP) {
                cycleScaleMode();
            }
            return true;
        });

        setContentView(root);
    }

    private String makeWaitingText() {
        String ip = getLocalIpAddress();
        if (TextUtils.isEmpty(ip)) ip = "未获取到IP，请确认已连接WiFi";
        return "HUD RECEIVER ONLINE\n\n红米 3S 地址：" + ip + ":" + PORT + "\n\n车机端 Sender 填这个 IP\n等待导航画面...";
    }

    private void cycleScaleMode() {
        scaleMode = (scaleMode + 1) % scaleTypes.length;
        imageView.setScaleType(scaleTypes[scaleMode]);
        statusText.setText("显示模式：" + scaleNames[scaleMode] + " | 已接收 " + frameCount + " 帧");
        hideSystemUi();
    }

    private void startServer() {
        if (running.get()) return;
        running.set(true);
        serverExecutor = Executors.newSingleThreadExecutor();
        serverExecutor.execute(() -> {
            try {
                serverSocket = new ServerSocket(PORT);
                while (running.get()) {
                    Socket socket = serverSocket.accept();
                    handleClient(socket);
                }
            } catch (Exception e) {
                runOnUiThread(() -> {
                    infoText.setVisibility(View.VISIBLE);
                    infoText.setText("接收服务启动失败\n" + e.getMessage());
                });
            }
        });
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(1800);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            String headers = readHeaders(in);
            int contentLength = parseContentLength(headers);
            if (contentLength <= 0 || contentLength > 2_500_000) {
                writeResponse(out, 400, "bad content length");
                socket.close();
                return;
            }

            byte[] body = readExact(in, contentLength);
            writeResponse(out, 200, "ok");
            socket.close();

            final Bitmap bitmap = BitmapFactory.decodeByteArray(body, 0, body.length);
            if (bitmap != null) {
                runOnUiThread(() -> updateFrame(bitmap, body.length));
            }
        } catch (Exception ignored) {
            try { socket.close(); } catch (Exception ignored2) {}
        }
    }

    private String readHeaders(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int state = 0;
        int b;
        while ((b = in.read()) != -1) {
            baos.write(b);
            if (state == 0 && b == '\r') state = 1;
            else if (state == 1 && b == '\n') state = 2;
            else if (state == 2 && b == '\r') state = 3;
            else if (state == 3 && b == '\n') break;
            else state = 0;
            if (baos.size() > 8192) break;
        }
        return baos.toString("UTF-8");
    }

    private int parseContentLength(String headers) {
        String[] lines = headers.split("\\r?\\n");
        for (String line : lines) {
            int idx = line.indexOf(':');
            if (idx > 0) {
                String key = line.substring(0, idx).trim();
                if ("content-length".equalsIgnoreCase(key)) {
                    try { return Integer.parseInt(line.substring(idx + 1).trim()); } catch (Exception ignored) {}
                }
            }
        }
        return -1;
    }

    private byte[] readExact(InputStream in, int len) throws Exception {
        byte[] data = new byte[len];
        int off = 0;
        while (off < len) {
            int r = in.read(data, off, len - off);
            if (r < 0) throw new RuntimeException("unexpected eof");
            off += r;
        }
        return data;
    }

    private void writeResponse(OutputStream out, int code, String msg) throws Exception {
        String status = code == 200 ? "OK" : "ERROR";
        String body = msg == null ? "" : msg;
        String resp = "HTTP/1.1 " + code + " " + status + "\r\n" +
                "Content-Type: text/plain\r\n" +
                "Content-Length: " + body.length() + "\r\n" +
                "Connection: close\r\n\r\n" + body;
        out.write(resp.getBytes("UTF-8"));
        out.flush();
    }

    private void updateFrame(Bitmap bitmap, int bytes) {
        Bitmap old = null;
        if (imageView.getDrawable() instanceof android.graphics.drawable.BitmapDrawable) {
            old = ((android.graphics.drawable.BitmapDrawable) imageView.getDrawable()).getBitmap();
        }
        imageView.setImageBitmap(bitmap);
        if (old != null && old != bitmap && !old.isRecycled()) {
            old.recycle();
        }
        frameCount++;
        lastFrameTime = System.currentTimeMillis();
        infoText.setVisibility(View.GONE);
        statusText.setText(String.format(Locale.US, "已接收 %d 帧 | %.1f KB | %s", frameCount, bytes / 1024f, scaleNames[scaleMode]));
        hideSystemUi();
    }

    private String getLocalIpAddress() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!addr.isLoopbackAddress() && addr instanceof Inet4Address) {
                        String ip = addr.getHostAddress();
                        if (ip != null && !ip.startsWith("127.")) return ip;
                    }
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN |
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        );
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
    }

    @Override
    protected void onDestroy() {
        running.set(false);
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        if (serverExecutor != null) serverExecutor.shutdownNow();
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
