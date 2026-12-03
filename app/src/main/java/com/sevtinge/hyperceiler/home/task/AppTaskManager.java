package com.sevtinge.hyperceiler.home.task;

import android.content.Context;

import com.sevtinge.hyperceiler.common.utils.PrefsBridge;
import com.sevtinge.hyperceiler.common.utils.shell.ShellInit;
import com.sevtinge.hyperceiler.home.manager.PageDecorator;
import com.sevtinge.hyperceiler.search.SearchHelper;
import com.sevtinge.hyperceiler.ui.HomePageActivity;
import com.sevtinge.hyperceiler.utils.LSPosedScopeHelper;
import com.sevtinge.hyperceiler.utils.LanguageHelper;
import com.sevtinge.hyperceiler.utils.LogServiceUtils;


import io.github.libxposed.service.XposedServiceHelper;

/**
 * 业务管理类：定义任务图及原本属于 Activity 的计算逻辑
 */
public class AppTaskManager {

    public static void attach(Context context) {
        TaskRunner runner = TaskRunner.getInstance();

        runner.addTask(new Task("attachBaseContext", false) { // 主线程同步执行
            @Override
            public void execute() {
                if (context instanceof XposedServiceHelper.OnServiceListener listener) {
                    XposedServiceHelper.registerListener(listener);
                }
                PrefsBridge.initForApp(context);
            }
        });
    }

    /**
     * 第一阶段任务定义：Application 级别
     */
    public static void setupAppTasks(Context context) {
        TaskRunner runner = TaskRunner.getInstance();

        runner.addTask(new Task("LanguageInit", false) { // 主线程同步执行
            @Override
            public void execute() {
                // 提前初始化语言，保证首屏渲染就是正确的语言
                LanguageHelper.init(context);
            }
        });

        runner.addTask(new Task("BaseEnv", false) {
            @Override
            public void execute() {
                LSPosedScopeHelper.init();
            }
        });
    }

    /**
     * 第二阶段任务定义：Activity 级别
     */
    public static void setupActivityTasks(HomePageActivity activity, Context context) {
        TaskRunner runner = TaskRunner.getInstance();

        // UI 装饰任务：必须在主线程执行 (isAsync = false)
        runner.addTask(new Task("UI_Theme", false) {
            @Override
            public void execute() {
                // 调用装饰器：处理滤镜和节日特效
                PageDecorator.decorate(activity);
                LogServiceUtils.init(activity);

                // HyperTool: 已移除联网公告检查
            }
        });

        // 异步业务逻辑：初始化 Shell、执行签名校验
        runner.addTask(new Task("BusinessLogic", true, "BaseEnv", "attachBaseContext") {
            @Override
            public void execute() {
                ShellInit.init(activity);
            }
        });

        runner.addTask(new Task("UI_Effect", false) {
            @Override
            public void execute() {
                SearchHelper.initIndex(activity, true);
            }
        });
    }

}
