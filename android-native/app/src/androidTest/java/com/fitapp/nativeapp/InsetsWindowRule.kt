package com.fitapp.nativeapp

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.rules.ExternalResource

// 与 MainActivity 一样在窗口挂载前启用边到边显示和键盘避让。
// 等到 onActivity 再配置，旧系统已经按默认的平移策略创建了窗口。
internal class InsetsWindowRule : ExternalResource() {
    private val configure = ActivityLifecycleCallback { activity, stage ->
        if (stage == Stage.CREATED && activity.javaClass == ComponentActivity::class.java) {
            (activity as ComponentActivity).enableEdgeToEdge()
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    override fun before() = ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(configure)
    override fun after() = ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(configure)
}
