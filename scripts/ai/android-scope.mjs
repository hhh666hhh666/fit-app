// 仅为已核对的普通文件内容修改缩小范围。目录名不能证明文件与更新无关。
const root = 'android-native/app/src/';
const kotlin = '/java/com/fitapp/nativeapp/';

function sources(sourceSet, names) {
  return names.trim().split(/\s+/).map(name => root + sourceSet + kotlin + name + '.kt');
}

const client = new Set([
  ...sources('main', 'ui/theme/FitMotion ui/theme/FitTheme ui/theme/FitTypography ui/theme/Glass ui/theme/UploadBarTheme'),
  ...sources('main', 'ui/components/BodyTrendAxes ui/components/FitIcons ui/components/FloatingListPage ' +
    'ui/components/MovingSelection ui/components/NavigationMotion ui/components/PressFeedback ' +
    'ui/components/PullRefresh ui/components/SheetMotion ui/components/Trend'),
  ...sources('main', 'home/HomeMotion home/Overview home/Dashboard training/TrainingHistoryMetrics training/WorkoutMotion'),
  ...sources('main', 'training/StatsPeriod training/TrainingStatsData food/FoodControls'),
  ...sources('main', 'food/ComboEditFields food/CountingCard food/CountingFooter food/CountingMotion ' +
    'food/FoodEditorControls food/FoodLibraryRow food/MealPortionCard food/MealSummary food/Nutrition'),
  ...sources('main', 'life/BodyEnergy life/BodyEntry life/BodyFormParts life/BodyHistory life/BodyProfileForm'),
  ...sources('main', 'core/media/AlbumMotion core/media/ViewerMotion core/media/UploadBarGraphics'),
  ...sources('test', 'home/OverviewTest life/BodyTrendTest food/NutritionTest training/StatsPeriodTest training/TrainingStatsDataTest'),
  ...sources('androidTest', 'BodyTrendTest BottomTabPressTest CardPressTest CommonMotionTest CountingLayoutTest ' +
    'CountingMotionTest FloatingMotionTest FoodEditorControlsTest PressDrawingTest ProfileTypographyTest ' +
    'PullMotionTest SheetDismissMotionTest TrendDragTest ViewerMotionTest home/HomeMotionTest training/WorkoutMotionTest'),
]);

// HttpsInterop 直接运行登录与业务请求。共享 HTTPS 构造器所在的 Transport.kt 也被 RepairInterop 使用。
const network = new Set([
  ...sources('main', 'auth/LoginViewModel core/Protocol core/SessionVault life/Account core/media/Prepare'),
  ...sources('test', 'core/MockApi core/TransportMutationTest food/CountedTransportTest'),
]);

// 旧、新两个版本都要看，移除接入点也要回归。这里只能扩大范围，不能凭关键字缺失放行未知文件。
const sensitive = [
  /\.\s*update\b|\b(?:updates|updateTest|testUpdateTest|nativeUpdate\w*|NATIVE_UPDATES_ENABLED|UPDATE_\w+)\b/,
  /\b(?:InstallGuard|installGuard|UpdateCoordinator|UpdateHost|UpdateNetwork|UpdateEntry|TrackBusinessDialog)\b/,
  /\b(?:pendingLocalWork|unsafeDraft|sheetHosts|dirtySettings|PackageInstaller|IsolatedHttps|businessHttpBuilder)\b/,
  /\bBuildConfig\s*\.\s*(?:BUILD_TYPE|APPLICATION_ID)|native-updates|android\.content\.pm\b/,
  /\b(?:UpdateTrust|UpdateManifest|UpdatePolicy|InstallSubmission|RepairPlan|UpdateChecks|ApkVerification)\b/,
  /\binstalledHttps\b|\bhttps\s*\(|::\s*https\b/,
];
const transport = [
  /\b(?:okhttp3|retrofit2|Transport|SessionVault|HttpURLConnection|LoginViewModel|login|logout)\b/,
  /\/auth\/|\b(?:java|javax)\.net\.|\b(?:actionSettings|refreshFromPull|operationId)\b/,
  /\b(?:post|delete|picture|upload|submit)\s*\(|::\s*(?:get|text|post|put|delete|request|picture|upload|submit)\b/,
  /\b(?:get|put|text|request)\s*\(\s*"\/|\bapp\s*\??\s*\.\s*(?:get|put|text|request)\s*\(/,
];

// get/put 也用于缓存和 JSON。涉及 FitApp 时，带参数的同名调用保守加跑网络互通。
// Kotlin 属性的无参 get() 不属于请求。
function usesTransport(text) {
  return transport.some(pattern => pattern.test(text)) ||
    (/\bFitApp\b/.test(text) && /\b(?:get|put|text|request)\s*\(\s*[^)\s]/.test(text));
}

export const fullAndroid = ['android', 'android_tools', 'android_repair'];

export function androidChecks(changes, read) {
  if (!changes.length) return fullAndroid;
  let tools = false;
  for (const { path, regularEdit, before, after } of changes) {
    if (!regularEdit) return fullAndroid;
    if (path === root + 'main/res/values/style.xml') {
      // 只允许现有背景和强调色的十六进制色值变化，不能借同一个资源文件引入其他资源。
      const colors = text => text.replace(/(<item name="android:(?:windowBackground|colorAccent)">)#[\da-fA-F]{6}(?:[\da-fA-F]{2})?(?=<\/item>)/g, '$1\0');
      const oldStyle = read(before), newStyle = read(after);
      if (oldStyle === newStyle || oldStyle.includes('\0') || newStyle.includes('\0') ||
        colors(oldStyle) !== colors(newStyle)) return fullAndroid;
      continue;
    }
    if (!client.has(path) && !network.has(path)) return fullAndroid;
    if (network.has(path)) tools = true;
    for (const id of [before, after]) {
      const text = read(id);
      if (!/^package com\.fitapp\.nativeapp\s*$/m.test(text) || text.includes('\0') ||
        sensitive.some(pattern => pattern.test(text))) return fullAndroid;
      if (usesTransport(text)) tools = true;
    }
  }
  return tools ? fullAndroid.slice(0, 2) : ['android'];
}
