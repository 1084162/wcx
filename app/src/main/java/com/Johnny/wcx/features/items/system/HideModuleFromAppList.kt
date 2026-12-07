package com.Johnny.wcx.features.items.system

import android.app.ApplicationPackageManager
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.constants.PackageNames
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger

@Feature(name = "隐藏模块应用", categories = ["系统与隐私"], description = "在不影响模块功能的情况下防止微信查询模块安装状态 (实验性)")
object HideModuleFromAppList : SwitchFeature() {
    // 防封收敛：已改默认关。本功能直接改微信遥测会枚举的已装应用列表（过滤
    // queryIntentActivities / getPackageInfo / getApplicationInfo 的结果），
    // 按“默认开只留严格只读本地”的标准，它改的是服务端可见的上报字段；
    // 且检测方可直接读 /data/system/packages.list 与 API 返回比对，对不上即
    // 自证隐藏行为——隐藏本身成了检测特征。代码保留，改关后不再默认启用。
    override val defaultEnabled: Boolean = false

    private const val TAG = "HideModuleFromAppList"

    override fun onEnable() {
        ApplicationPackageManager::class.reflekt().apply {
            firstMethod {
                name = "queryIntentActivities"
            }.hookAfter {
                @Suppress("UNCHECKED_CAST")
                val infos = result as MutableList<ResolveInfo>
                infos.removeAll { info ->
                    (info.activityInfo.packageName == PackageNames.MODULE).also {
                        if (it) WeLogger.i(TAG, "removed module from PackageManager::queryIntentActivities")
                    }
                }
            }

            methods {
                name = "getPackageInfo"
                parameters { it[0] == String::class.java }
            }.forEach {
                it.hookBefore {
                    val pkg = args[0] as String
                    if (pkg == PackageNames.MODULE) {
                        throwable = PackageManager.NameNotFoundException(pkg)
                        WeLogger.i(TAG, "thrown NameNotFoundException from PackageManager::getPackageInfo")
                    }
                }
            }

            methods {
                name = "getApplicationInfo"
                parameters { it[0] == String::class.java }
            }.forEach {
                it.hookBefore {
                    val pkg = args[0] as String
                    if (pkg == PackageNames.MODULE) {
                        throwable = PackageManager.NameNotFoundException(pkg)
                        WeLogger.i(TAG, "thrown NameNotFoundException from PackageManager::getApplicationInfo")
                    }
                }
            }
        }
    }
}
