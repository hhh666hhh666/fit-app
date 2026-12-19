package com.fitapp.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.WebView;

import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 仅可信顶层来源可请求单张导出。网页不能指定路径、URI 或下载地址。 */
final class PhotoSaver {
    private static final int FIRST_DOCUMENT = 7304;
    private static final String PENDING_DOCUMENTS = "photoSaver.pendingDocuments";
    private static final Pattern START = Pattern.compile("start:(mp|jpg|png|webp):([1-9][0-9]{0,7})");
    private final Activity activity;
    private final ContentResolver resolver;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Runnable timeout = this::cancel;
    private Transfer current;
    // 取消后只留请求码，旧选择器迟到的结果不能交给下一次保存。
    private final Set<Integer> pendingDocuments = new HashSet<>();
    private AlertDialog dialog;

    PhotoSaver(Activity activity, WebView view, String site, Bundle state) {
        this.activity = activity;
        resolver = activity.getContentResolver();
        if (state != null) {
            ArrayList<Integer> pending = state.getIntegerArrayList(PENDING_DOCUMENTS);
            if (pending != null) pendingDocuments.addAll(pending);
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return;
        Set<String> origins = new HashSet<>();
        origins.add(LocalWeb.ORIGIN);
        if (site.startsWith("https://")) origins.add(site);
        WebViewCompat.addWebMessageListener(view, "FitPhoto", origins, (v, message, origin, top, reply) -> {
            if (top && !activity.isDestroyed() && !activity.isFinishing()
                    && message.getType() == WebMessageCompat.TYPE_STRING) {
                receive(message.getData(), reply);
            }
        });
    }

    private static void respond(JavaScriptReplyProxy reply, String id, String status) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            reply.postMessage(id + ":" + status);
        }
    }

    private void receive(String msg, JavaScriptReplyProxy reply) {
        if (msg == null || msg.length() < 34 || msg.length() > 263000 || msg.charAt(32) != ':') return;
        String id = msg.substring(0, 32);
        if (!id.matches("[0-9a-f]{32}")) return;
        String payload = msg.substring(33);
        Matcher start = START.matcher(payload);
        if (start.matches()) {
            int size = Integer.parseInt(start.group(2));
            if (current != null || size > 50 * 1024 * 1024) {
                respond(reply, id, "error");
                return;
            }
            Transfer t = new Transfer(id, reply, start.group(1), size);
            current = t;
            main.postDelayed(timeout, 120000);
            dialog = new AlertDialog.Builder(activity)
                    .setTitle("保存照片到手机？")
                    .setMessage("照片可能包含位置、实况视频和声音。退出账号或删除记录后，手机上的副本仍会保留。")
                    .setPositiveButton("保存", (d, which) -> choose(t))
                    .setNegativeButton("取消", (d, which) -> cancel())
                    .setOnCancelListener(d -> cancel()).show();
            return;
        }
        Transfer t = current;
        if (t == null || !id.equals(t.id) || t.reply != reply) return;
        if ("abort".equals(payload)) {
            cancel();
        } else if (t.ready) {
            t.ready = false;
            main.removeCallbacks(timeout);
            main.postDelayed(timeout, 30000);
            io.execute(() -> t.write(payload));
        }
    }

    private void choose(Transfer t) {
        if (current != t) return;
        main.removeCallbacks(timeout);
        if (Build.VERSION.SDK_INT >= 29) {
            main.postDelayed(timeout, 30000);
            io.execute(() -> t.open(null));
        } else {
            int code = FIRST_DOCUMENT;
            while (pendingDocuments.contains(code)) code++;
            if (code > 0xffff) {
                finish(t, "error");
                return;
            }
            pendingDocuments.add(code);
            t.requestCode = code;
            main.postDelayed(timeout, 120000);
            respond(t.reply, t.id, "choosing");
            try {
                activity.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType(t.mime)
                        .putExtra(Intent.EXTRA_TITLE, t.name), code);
            } catch (RuntimeException e) {
                pendingDocuments.remove(code);
                finish(t, "error");
            }
        }
    }

    void saveState(Bundle state) {
        state.putIntegerArrayList(PENDING_DOCUMENTS, new ArrayList<>(pendingDocuments));
    }

    boolean selected(int code, Uri uri) {
        if (!pendingDocuments.remove(code)) return false;
        Transfer t = current;
        boolean created = uri != null && "content".equals(uri.getScheme());
        if (t == null || t.requestCode != code) {
            if (created) io.execute(() -> deleteDocument(uri));
        } else if (!created) {
            cancel();
        } else {
            main.removeCallbacks(timeout);
            main.postDelayed(timeout, 30000);
            io.execute(() -> t.open(uri));
        }
        return true;
    }

    private void deleteDocument(Uri uri) {
        try {
            DocumentsContract.deleteDocument(resolver, uri);
        } catch (IOException | RuntimeException ignored) {
            // 第三方文档提供程序可能已撤销权限，不能改用路径删除。
        }
    }

    void cancel() {
        if (current != null) finish(current, "cancel");
    }

    void close() {
        cancel();
        io.shutdown();
    }

    private void finish(Transfer t, String status) {
        if (current != t) return;
        main.removeCallbacks(timeout);
        if (dialog != null) dialog.dismiss();
        dialog = null;
        current = null;
        t.cancelled = true;
        io.execute(() -> t.cleanup("saved".equals(status)));
        respond(t.reply, t.id, status);
    }

    private final class Transfer {
        final String id, name, mime;
        final JavaScriptReplyProxy reply;
        final int size;
        int requestCode;
        boolean ready;
        volatile boolean cancelled;
        // 以下字段只在 io 线程访问
        Uri dest;
        OutputStream stream;
        int written;

        Transfer(String id, JavaScriptReplyProxy reply, String ext, int size) {
            this.id = id;
            this.reply = reply;
            this.size = size;
            name = "FitApp_" + System.currentTimeMillis() + "." + ("mp".equals(ext) ? "MP.jpg" : ext);
            mime = name.endsWith(".jpg") ? "image/jpeg" : "image/" + ext;
        }

        void open(Uri selected) {
            // 系统返回时文档已经创建，即使等待 IO 期间取消，也要交给 cleanup。
            dest = selected;
            try {
                if (cancelled) return;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                    values.put(MediaStore.Images.Media.MIME_TYPE, mime);
                    values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FitApp");
                    values.put(MediaStore.Images.Media.IS_PENDING, 1);
                    dest = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                }
                if (dest == null || (stream = resolver.openOutputStream(dest)) == null) throw new IOException();
                acknowledge();
            } catch (IOException | RuntimeException e) {
                main.post(() -> finish(this, "error"));
            }
        }

        void acknowledge() {
            main.post(() -> {
                if (current != this) return;
                ready = true;
                respond(reply, id, "ready");
            });
        }

        void write(String payload) {
            try {
                if (cancelled) return;
                String prefix = written + ":";
                if (!payload.startsWith(prefix)) throw new IOException();
                byte[] part = Base64.decode(payload.substring(prefix.length()), Base64.NO_WRAP);
                if (part.length != Math.min(192 * 1024, size - written)
                        || (written == 0 && !hasSignature(part))) throw new IOException();
                stream.write(part);
                written += part.length;
                if (written < size) {
                    acknowledge();
                    return;
                }
                stream.close();
                stream = null;
                if (cancelled) return;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues publish = new ContentValues();
                    publish.put(MediaStore.Images.Media.IS_PENDING, 0);
                    if (resolver.update(dest, publish, null, null) != 1) throw new IOException();
                }
                main.post(() -> finish(this, "saved"));
            } catch (IOException | RuntimeException e) {
                main.post(() -> finish(this, "error"));
            }
        }

        boolean hasSignature(byte[] data) {
            if (data.length < 12) return false;
            if ("image/jpeg".equals(mime)) return data[0] == -1 && data[1] == -40 && data[2] == -1;
            if ("image/png".equals(mime)) return data[0] == -119 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G';
            return data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                    && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P';
        }

        void cleanup(boolean saved) {
            try {
                if (stream != null) stream.close();
            } catch (IOException | RuntimeException ignored) { }
            if (saved || dest == null) return;
            if (Build.VERSION.SDK_INT < 29) {
                deleteDocument(dest);
                return;
            }
            try {
                resolver.delete(dest, null, null);
            } catch (RuntimeException ignored) { }
        }
    }
}
