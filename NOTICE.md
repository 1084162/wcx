# NOTICE — 呆萌定制

本项目（品牌名「呆萌定制」）基于 WCX 开源项目（GNU General Public License v3.0，
见仓库根目录 `LICENSE`），源码保持公开：fork 仓库本身就是公开的，任何人都可以
查看、下载本仓库的全部源代码。

## 卖的是什么

- 卖的是**卡密激活服务**（按月 / 季 / 年 / 永久计费的激活码），不是代码本身。
- 代码按 GPL-3.0 开源；卡密只决定模块里的功能与液态玻璃效果是否启用，
  不改变源码的公开状态。
- 卡密校验在模块端做离线验签（内嵌 RSA 公钥验服务端签发的租约），
  租约只绑定一台设备（Android ID），到期或换机后需重新激活。

## 改动说明

- 品牌：应用名「呆萌定制」、粉色兔子图标；包名仍为 `com.Johnny.wcx`。
- 功能默认值：低风险功能默认开启、高风险功能默认关闭（详见提交记录）。
- 卡密系统：`app/src/main/java/com/Johnny/wcx/license/`（LicenseManager、
  LiquidGlassGate、LiquidGlassViews、LiquidGlassUi）与激活页
  `app/src/main/java/com/Johnny/wcx/activity/settings/LicenseActivationScreen.kt`。
- 液态玻璃：模块自己的界面用仓库内已 vendored 的 Kyant AndroidLiquidGlass
  折射实现（Apache-2.0，见 `app/src/main/java/com/Johnny/wcx/ui/content/liquid/`）；
  微信原生界面只做磨砂质感近似（半透明 + 高光描边），无真折射。
- 液态玻璃只在「已激活 AND 当前主题为默认主题」时生效；应用了主题商城的
  主题后，玻璃让位给主题，切回默认主题后恢复。

## 权利与责任

- 本项目与微信官方无关；使用改版微信 / Xposed 模块存在封号风险，
  本项目不承诺不封号。
- 按 GPL-3.0，本项目不提供任何担保（NO WARRANTY），使用风险自担。
