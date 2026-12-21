# Bambi Reminder

一个面向 Android 的本地音频播放器 / 日程提醒 / 打卡与自我约束工具。项目用 Kotlin + Jetpack Compose 实现，数据保存在本地（SharedPreferences + JSON），不依赖后端服务。

> **18+ 提示**：本项目的界面文案与使用场景围绕成人向催眠音频（Bambi Sleep 系列）设计，仓库中含有成人向文字。未成年人请勿使用。本项目与 Bambi Sleep 的原作者、版权方或任何官方站点没有关联。
>
> 仓库**不分发任何音频、壁纸或触发提示音素材**。使用本项目时，你需要自行准备拥有合法使用权的资源包（音频包 / 壁纸包）。
>
> 本软件会使用无障碍服务、设备所有者 / Profile Owner（设备管理 API）来实现"项圈（防卸载）"、限制应用、手机制服等系统级功能。这些功能有真实副作用（例如标准模式会触发系统的私密空间 / 应用分身限制，项圈开启后应用不能直接卸载）。请先阅读代码和界面说明，确认理解后再启用。

## 功能

- 本地音频播放、进度保存、轮次与打卡；支持导入自己的音频包与壁纸包（zip / `pack.json` 清单）
- 20 天 / 9 天日程模板；可用资源包替换
- 提醒与通知、桌面小组件、锁屏/桌面壁纸（手机制服）、系统铃声切换
- 三档接管模式（沉浸 / 约束 / 支配，均为本地功能）：约束档播放期间锁定控制，支配档可叠加限制应用、暂静通知、手机制服等
- 「锁打卡」拍照 + 可配置的视觉 API 判定（Key 只保存在本机）
- 「项圈」：通过无线 ADB 配对完成设备所有者（DO）或主用户 Profile Owner（PO）激活，开启后阻止卸载；关闭有阶梯条件（累计收听时长）。**默认使用 PO（私密模式）**，对系统私密空间 / 应用分身影响最小
- 诊断报告导出、导入失败诊断日志
- 中文 / English / 日本語 界面（`BAMBI_EN=1` 构建英文包）

> 部分功能（触发器音效、手机制服铃声等）依赖本仓库不包含的第三方音频片段，未提供时应用会正常运行但对应功能静默不生效；见 `app/src/main/assets/triggers/README.md`。

## 仓库不包含

- 任何音频、壁纸资源包（`app/src/media/` 被忽略；资源包由 `tools/make-packs.ps1` 根据你自己的素材生成）
- 触发提示音 `app/src/main/assets/triggers/*.mp3`
- 签名密钥（`keystore/`、`*.jks` 等）
- 内部交接文档、调研资料与用户反馈
- 任何测试后门、隐藏解锁入口或 `files/unlock` 文件钩子

## 构建

环境：

- JDK 17
- Android SDK：platform 36、build-tools 36.1.0
- Gradle 9.3.1（如仓库带有 `gradlew` 可直接用；没有的话用同版本 Gradle）
- 首次构建需要联网下载依赖（Gradle 插件、AndroidX / Compose、Kotlin 等）；`libs-repo/` 里有三个本地依赖（libadb、spake2、BouncyCastle）

```bash
# 调试包（使用你自己的 ~/.android/debug.keystore）
gradle :app:assembleDebug
# 无签名发布包（输出 app/build/outputs/apk/release/app-release-unsigned.apk）
gradle :app:assembleRelease
```

要产出**已签名**的发布包，请使用自己的 keystore（仓库里没有、也不应提交任何 keystore）：

```bash
export BAMBI_RELEASE_STORE_FILE=/absolute/path/to/your-release.keystore
export BAMBI_RELEASE_STORE_PASSWORD=...
export BAMBI_RELEASE_KEY_ALIAS=...
export BAMBI_RELEASE_KEY_PASSWORD=...
gradle :app:assembleRelease
```

也可以改用 Gradle 属性：`-Pbambi.release.storeFile=...`、`-Pbambi.release.storePassword=...`、`-Pbambi.release.keyAlias=...`、`-Pbambi.release.keyPassword=...`。

可选环境变量：

| 变量 | 作用 |
|---|---|
| `BAMBI_VERSION_CODE` / `BAMBI_VERSION_NAME` | 覆盖 versionCode / versionName |
| `BAMBI_APP_ID` | 覆盖 applicationId（默认 `com.local.bambi`） |
| `BAMBI_EN=1` | 英文构建（只挂英文日程与英文系统级文案） |
| `BAMBI_IMPORT=0` | 关闭资源导入与课程编辑器入口 |
| `BAMBI_BUILD_DIR` | 指定输出目录（默认 `app/build`） |

离线构建（依赖已经在 Gradle 缓存中）可加 `--offline`；AGP 若找不到 aapt2，可用 `-Pandroid.aapt2FromMavenOverride=/path/to/android-sdk/build-tools/36.1.0/aapt2` 指向 SDK 自带版本。

> 公网用户请不要使用原项目的 release 签名证书；使用自己的证书签出的包与原有安装包签名不同，需要卸载旧包后才能安装（项圈开启时卸载会被系统拦截）。

## 资源包（可选）

应用不内置音频。资源包是 zip：音频包包含 `pack.json` + 音频文件（清单/自动识别），壁纸包包含 `pack.json` + `jpg/jpeg/png/webp`。生成脚本在 `tools/make-packs.ps1`（需要自己在 `app/src/media/` 下准备素材，按脚本里的目录约定放置；脚本不会附带任何素材）。

在 App 内：设置 → 资源管理 → 导入音频包 / 导入壁纸包。

## 权限与系统功能说明

- **无障碍服务**：用于识别前台应用并拦截受限应用、自动完成项圈激活的设置导航、读取系统配对码页面等。可在系统设置中随时关闭。
- **设备所有者 / Profile Owner**：仅在你主动开启「项圈」并完成无线 ADB 配对后激活。标准模式（DO）会激活系统对私密空间和应用分身的限制；私密模式（PO）不会。源码默认选择私密模式。
- **卸载拦截**：开启项圈后，系统会阻止从设置或 ADB 卸载本应用（`setUninstallBlocked`）。关闭项圈需要满足应用内规定的条件。请只在明确了解其行为时使用。
- **修改系统设置 / 通知使用权 / 悬浮窗 / 使用情况访问** 等：用于壁纸、铃声、勿扰、拦截页、前台识别等本地功能，均在应用内说明并由你自行授权。

## 目录结构

```
app/src/main/           主要源码与资源
app/src/nohook/         项圈页附加钩子的空实现（无隐藏入口）
app/src/plans/          日程模板 JSON（供资源包使用）
app/src/enSys/          英文系统级资源覆盖
libs-repo/              本地 Maven 依赖（libadb / spake2 / BouncyCastle）
tools/                  ADB 修复脚本、资源包生成脚本、libadb 补丁、owner_shell 源码
gradle/cached-forces.gradle  依赖版本对齐
```

## 许可证

本项目以 [MIT License](LICENSE) 发布。第三方依赖及其许可证见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 免责声明

本项目按「现状」提供，不附带任何明示或默示担保。使用者应自行确认所在地区的法律法规、年龄限制与使用场景，并对自己的设备和数据负责。作者不对因使用本软件导致的设备设置变化、数据丢失或第三方内容版权纠纷承担责任。
