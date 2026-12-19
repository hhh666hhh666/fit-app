package com.fitapp.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.Display;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.webkit.WebViewAssetLoader;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 壳应用：WebView 加载 H5，走**双轨**——本地产物优先、线上地址兜底。
 *
 * <h3>双轨怎么跑（2026-10-20 起）</h3>
 * 1. 启动最早期先 {@link WebUpdater#applyPending()}，把上次下好的新版切成正式目录；
 * 2. 若本地有产物（下载版或 apk 内置的 {@code assets/web}），经
 *    {@link LocalWeb} 的虚拟域加载——**零网络等待**，这是消灭「点图标后白屏几秒」的关键；
 * 3. 两侧都没有产物时才回落线上地址（{@code app_url}），保证壳永远是能用的容器；
 * 4. 后台探测 {@code /web/version.json}，有新版就悄悄下好，**下次启动生效**。
 *
 * 这条路线替代了早先「只加载线上地址」的做法：原来的取舍是为了「网站更新 App 无需重发」，
 * 代价是每次冷启动都要等网络把 HTML 与 JS 拉完。现在两者都要——本地有产物所以快，
 * 后台自动更新所以仍然不用重发 apk。**例外**：若某次前端改动必须立刻在手机上看到，
 * 仍以线上版为准（本地版要等下一次启动才换）。
 *
 * <h3>API 因此变成跨域</h3>
 * 页面 origin 是 {@code https://appassets.androidplatform.net}，接口在线上域名，
 * 后端必须放行该 origin（{@code FITAPP_CORS_ALLOWED_ORIGINS}）。漏配的表现是
 * 「页面能开、数据全是网络异常」。
 *
 * <h3>登录态会因此重置一次</h3>
 * localStorage 按 origin 隔离：换到虚拟域后，原先存在线上域名下的 token 读不到，
 * 升级后需要重新登录一次——**只此一次**，之后都在虚拟域里。
 *
 * H5 是 hash 路由（src/manifest.json 的 h5.router.mode），
 * 所以返回键的 canGoBack 语义天然贴合「页面内后退、到根页退出」。
 * 后退之前先问 H5 一句 {@code window.__ftBack()}：有弹层开着就只关弹层（onBackPressed）。
 *
 * ⚠️ 文件选择器（2026-10-13）：H5 的 `uni.chooseImage` 底层是
 * 「创建一个隐藏的 <input type="file"> 再 click()」。**浏览器**会接管这个点击弹出系统选择器；
 * 而 WebView **只有实现 WebChromeClient.onShowFileChooser 才会接管**，默认实现直接返回 false
 * —— 点击被静默吞掉，表现就是「点『拍照记录这一餐』没反应」（手机浏览器正常、App 里没反应）。
 * 这里补上该回调，并提供「相册 ＋ 拍照」两个来源。
 */
public class MainActivity extends Activity {

    /** 文件选择器的请求码（相册与拍照共用一次 startActivityForResult）。 */
    private static final int REQ_FILE_CHOOSER = 1001;

    private WebView webView;

    /** 本地资源拦截器（虚拟域 → filesDir/web → assets/web）。 */
    private WebViewAssetLoader assetLoader;

    /** 后台更新器：只在 onCreate 里用来触发探测。 */
    private WebUpdater updater;

    /** 已下好、等着重启生效的版本号；null ＝ 没有待提示的更新。 */
    private String stagedVersion;

    /** 弹窗只弹一次，避免 onResume 反复触发。 */
    private boolean updateDialogShown;

    /** WebView 的文件选择回调：结果回来前必须一直持有，且只能回传一次。 */
    private ValueCallback<Uri[]> filePathCallback;

    /** 走「拍照」时的输出地址；相册结果不经过它（用于区分二者判断）。 */
    private Uri cameraOutputUri;
    private PhotoSaver photoSaver;

    /**
     * 状态栏（含挖孔）高度，单位是 CSS px（物理像素 ÷ density）。H5 经
     * {@link ShellBridge#statusBarHeight()} 读它；JS 桥在后台线程上调，所以 volatile。
     */
    private volatile float topInsetCss;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferHighestRefreshRate();
        setupSystemBars();
        updater = new WebUpdater(this);
        // 必须在任何页面加载之前：切换靠 rename，此时还没人读 filesDir/web
        updater.applyPending();

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        // localStorage：登录 token 等存这里，必须开
        settings.setDomStorageEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        // 本地产物 + 静态资源基本都是瞬时的，这一层只影响兜底时的线上加载
        webView.setBackgroundColor(0xFFFFFFFF);

        // H5 可调的壳能力（目前只有震动），见 ShellBridge
        webView.addJavascriptInterface(new ShellBridge(this), "FitShell");
        photoSaver = new PhotoSaver(this, webView, siteRoot());

        // 站点内的跳转留在 App 内，不抛去系统浏览器；虚拟域的请求交给 LocalWeb
        assetLoader = LocalWeb.loader(this);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                photoSaver.cancel();
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                // 非虚拟域（线上地址、API）返回 null ＝ 不拦截，交回网络
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }
        });

        // 见类注释：不设这个，H5 里的 <input type="file"> 点击不会有任何反应
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view,
                                             ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                // 连续触发时先放弃上一个未完成的回调，避免回调泄漏
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                cameraOutputUri = null;

                Intent gallery = new Intent(Intent.ACTION_GET_CONTENT);
                gallery.addCategory(Intent.CATEGORY_OPENABLE);
                gallery.setType("image/*");

                Intent chooser = Intent.createChooser(gallery, "选择照片");
                // 「拍照」作为附加入口与相册并列出现在选择器里
                Intent camera = buildCameraIntent();
                if (camera != null) {
                    chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{camera});
                }
                startActivityForResult(chooser, REQ_FILE_CHOOSER);
                return true;
            }
        });

        if (savedInstanceState == null) {
            // 本地优先、线上兜底——这一行就是「白屏几秒」与「即开即用」的分界
            String localEntry = LocalWeb.entryUrl(this);
            webView.loadUrl(localEntry != null ? localEntry : getString(R.string.app_url));
            // 后台探测新版：下好了提示重启，主人点了才换（见 onUpdateStaged）
            updater.checkAsync(siteRoot(), this::onUpdateStaged);
        } else {
            webView.restoreState(savedInstanceState);
        }
        setContentView(wrapWithInsets(webView));
    }

    /**
     * 向系统要这块屏幕的最高刷新率（同分辨率下 Hz 最大的那个模式，0.1.7 起）。
     *
     * 不要的话，不少机型（MIUI / ColorOS 一类的「智能刷新率」）会把没表态的第三方应用
     * 锁在 60Hz，WebView 里的动效再怎么只动合成层也只有 60 帧——主人 120Hz 的手机上
     * 弹层、切页看着「不够丝滑」就是这个。代价是 App 在前台时屏幕一直跑高刷，多耗一点电。
     * 个别厂商还有自己的白名单，这里要了也不一定给，那就只能在系统设置里手动给本应用开高刷。
     */
    /**
     * 透明状态栏（0.1.9 起）：页面画到状态栏底下，页面渐变一直铺到屏幕顶；导航栏仍是页面底色。
     *
     * 0.1.8 曾把状态栏染成 {@code $app-canvas-top}（{@code #E4ECF5}），但页面渐变右上角有一团光晕，
     * 纯色状态栏和它接不上，看着像顶上多了一条色带（2026-11-23 主人反馈）。
     *
     * 做法：{@link WindowCompat#setDecorFitsSystemWindows} 关掉系统自动避让，由
     * {@link #wrapWithInsets} 自己给 WebView 让出导航栏与键盘（顶部不让）；状态栏高度经 JS 桥交给 H5，
     * H5 用它给各页顶部留白（{@code frontend/src/utils/statusBar.ts}）。
     * 导航栏颜色取 {@code frontend/src/uni.scss} 的 {@code $app-canvas-bottom}，改那个值要回来同步这里。
     */
    private void setupSystemBars() {
        Window w = getWindow();
        w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        WindowCompat.setDecorFitsSystemWindows(w, false);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(NAV_BAR_COLOR);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // 别让系统在透明状态栏后面自己垫一层半透明遮罩
            w.setStatusBarContrastEnforced(false);
        }
        WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(w, w.getDecorView());
        bars.setAppearanceLightStatusBars(true);
        bars.setAppearanceLightNavigationBars(true);
        // 第一次分发 insets 之前 H5 可能就来问了：先用系统资源里的状态栏高度垫上
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resId > 0) {
            topInsetCss = getResources().getDimensionPixelSize(resId) / getResources().getDisplayMetrics().density;
        }
    }

    /** 页面底色（{@code $app-canvas-bottom}）：导航栏与它后面让出来的那一截都用它。 */
    private static final int NAV_BAR_COLOR = 0xFFF6F9FC;

    /**
     * 包一层容器自己处理系统栏：左右与底部让出导航栏（键盘弹起时让出键盘），**顶部不让**——
     * 状态栏那一截由 H5 自己留白。状态栏高度变了（分屏、横竖屏）就推给 H5 的 {@code window.__ftSetTopInset}。
     */
    private View wrapWithInsets(WebView view) {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(NAV_BAR_COLOR);
        root.addView(view, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            v.setPadding(sys.left, 0, sys.right, Math.max(sys.bottom, ime.bottom));
            float top = sys.top / getResources().getDisplayMetrics().density;
            if (top > 0 && Math.abs(top - topInsetCss) > 0.5f) {
                topInsetCss = top;
                webView.evaluateJavascript(
                        "window.__ftSetTopInset&&window.__ftSetTopInset(" + top + ")", null);
            }
            return WindowInsetsCompat.CONSUMED;
        });
        return root;
    }

    /** 给 JS 桥：状态栏高度（CSS px）。 */
    float statusBarHeightCss() {
        return topInsetCss;
    }

    /** 给 JS 桥：黑底层（全屏看图、头像裁剪）开着时把状态栏图标换成白色，关掉换回深色。 */
    void setStatusBarIconsLight(boolean light) {
        runOnUiThread(() -> {
            Window w = getWindow();
            WindowCompat.getInsetsController(w, w.getDecorView()).setAppearanceLightStatusBars(!light);
        });
    }

    private void preferHighestRefreshRate() {
        try {
            Display display = getWindowManager().getDefaultDisplay();
            Display.Mode current = display.getMode();
            Display.Mode best = current;
            for (Display.Mode m : display.getSupportedModes()) {
                // 只在同分辨率里挑：换分辨率会让屏幕闪一下
                if (m.getPhysicalWidth() == current.getPhysicalWidth()
                        && m.getPhysicalHeight() == current.getPhysicalHeight()
                        && m.getRefreshRate() > best.getRefreshRate()) {
                    best = m;
                }
            }
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.preferredDisplayModeId = best.getModeId();
            getWindow().setAttributes(lp);
        } catch (Exception ignored) {
            // 拿不到模式列表就按系统默认，不影响使用
        }
    }

    /**
     * 线上站点根（形如 {@code https://fit.11-2.cn}），由 {@code app_url} 推导。
     * 换环境只改 strings.xml 一处，版本清单地址与兜底地址都跟着走。
     */
    private String siteRoot() {
        try {
            Uri u = Uri.parse(getString(R.string.app_url));
            if (u.getScheme() == null || u.getHost() == null) {
                return "";
            }
            StringBuilder sb = new StringBuilder(u.getScheme()).append("://").append(u.getHost());
            if (u.getPort() > 0) {
                sb.append(':').append(u.getPort());
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 新产物已下好（**后台线程**回调）→ 切回主线程弹提示。 */
    private void onUpdateStaged(String version) {
        runOnUiThread(() -> {
            stagedVersion = version;
            maybeShowUpdateDialog();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 下载可能是在 App 处于后台时完成的：回到前台补一次提示
        maybeShowUpdateDialog();
    }

    /**
     * 提示「新版本已下载，重启生效」。
     *
     * <h3>为什么不在下载完直接换</h3>
     * 运行中替换 {@code filesDir/web} 会把 WebView 正在读取的文件抽掉，页面会直接崩。
     * 所以下载只落 {@code web-staging}，真正的切换发生在**新实例的 onCreate 最早期**。
     *
     * <h3>为什么「立即重启」要用全新实例</h3>
     * {@code recreate()} 会把 savedInstanceState 带回来，走 {@code webView.restoreState()}，
     * 结果是**资源是新的、页面快照是旧的**，看起来像没更新。用
     * {@code NEW_TASK | CLEAR_TASK} 起一个干净实例，onCreate 拿到 null，
     * 直接按新产物 loadUrl。
     */
    private void maybeShowUpdateDialog() {
        if (stagedVersion == null || updateDialogShown || isFinishing() || isDestroyed()) {
            return;
        }
        updateDialogShown = true;
        new AlertDialog.Builder(this)
                .setTitle("新版本已下载")
                .setMessage("重启后生效（" + stagedVersion + "）。当前正在进行的操作不会丢失。")
                .setPositiveButton("立即重启", (dialog, which) -> restartIntoNewVersion())
                .setNegativeButton("稍后", null)
                .show();
    }

    /** 立即重启到新产物。 */
    private void restartIntoNewVersion() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
        overridePendingTransition(0, 0);
    }

    /**
     * 构造「拍照」意图：输出到应用私有目录，经 FileProvider 以 content:// 授权给相机应用，
     * 因此**无需申请相机/存储权限**（minSdk 26 起 FileProvider 可用）。
     * 设备无可用相机时返回 null —— 选择器里就只剩相册入口，不影响其它功能。
     */
    private Intent buildCameraIntent() {
        try {
            File dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
            if (dir == null || (!dir.exists() && !dir.mkdirs())) {
                return null;
            }
            String name = "shot_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                    .format(new Date()) + ".jpg";
            File out = new File(dir, name);
            cameraOutputUri = FileProvider.getUriForFile(
                    this, getPackageName() + ".fileprovider", out);

            Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, cameraOutputUri);
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return intent;
        } catch (Exception e) {
            cameraOutputUri = null;
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == PhotoSaver.CREATE_DOCUMENT) {
            photoSaver.selected(resultCode == RESULT_OK && data != null ? data.getData() : null);
            return;
        }
        if (requestCode == REQ_FILE_CHOOSER) {
            Uri[] results = null;
            if (resultCode == RESULT_OK) {
                if (data != null && data.getData() != null) {
                    // 相册/文件：结果 URI 在 data 里
                    results = new Uri[]{data.getData()};
                } else if (cameraOutputUri != null) {
                    // 拍照：结果不回 data，值就在既定的输出 URI 上
                    results = new Uri[]{cameraOutputUri};
                }
            }
            if (filePathCallback != null) {
                filePathCallback.onReceiveValue(results); // null ＝ 用户取消
                filePathCallback = null;
            }
            cameraOutputUri = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onDestroy() {
        photoSaver.close();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        webView.saveState(outState);
    }

    @Override
    public void onBackPressed() {
        if (webView == null) {
            super.onBackPressed();
            return;
        }
        // 先问 H5 有没有开着的弹层（frontend/src/utils/backStack.ts）：它关掉了一层就到此为止，
        // 否则页面一退，弹层里填到一半的内容跟着丢。旧版 H5 没有 __ftBack，表达式得 false，照常后退。
        webView.evaluateJavascript(
                "(function(){try{return !!(window.__ftBack&&window.__ftBack());}catch(e){return false;}})()",
                value -> {
                    if ("true".equals(value)) return;
                    goBackOrExit();
                });
    }

    /** 页面内可后退就后退（H5 是 hash 路由，WebView 会认），到根页再退出 */
    private void goBackOrExit() {
        if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
