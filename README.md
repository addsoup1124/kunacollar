# KunaCollar

> by kunasoup

KunaCollar 是一个 Android 本地音频播放器 / 日程提醒 / 打卡与自我约束工具。Kotlin + Jetpack Compose，数据保存在本机（SharedPreferences / SQLite + JSON），没有开发者后端服务或账号；「锁打卡」优先用本机离线模型判定，本机未通过（或本机模型不可用）且用户已配置视觉接口时，才会调用其自行选择的视觉 API。

当前公开源码：**7.4.10（versionCode 9195）**。

已发布的安装包、SHA-256 校验值与更新说明见 [GitHub Releases](https://github.com/addsoup1124/kunacollar/releases)；资源包不随安装包提供。

> 本项目是一个本地优先的个人工具。本仓库只提供应用源码与构建所需的小体积文件：不包含任何音频、壁纸、触发提示音、示例照片、签名密钥或测试入口。播放和手机制服所需的资源包需要使用者自行准备并拥有合法使用权。
>
> 本软件会使用无障碍服务、设备所有者 / Profile Owner（设备管理 API）实现「项圈（防卸载）」、限制应用、手机制服等系统级功能。这些功能有真实副作用（例如标准模式会触发系统的私密空间 / 应用分身限制；项圈开启后应用不能直接卸载）。请先理解界面说明和源码行为，再决定是否启用。
>
> 仓库内的论坛、任务等内容包只提供本地生成用的示例文本与逻辑，均为虚构设定，不代表开发者立场。请遵守你所在地区的法律法规及平台规则，勿用于违法或伤害他人的用途。

## 功能

- 本地音频播放、进度保存、轮次与打卡
- 资源管理：导入音频包（zip + `pack.json` 清单或自动识别目录结构）与壁纸包（jpg / jpeg / png / webp）
- 提醒与通知、桌面小组件
- 三档接管模式（沉浸 / 约束 / 支配，均为本地实现）：约束档播放期间锁定控制，支配档可叠加限制应用、静音通知、手机制服等
- 手机制服：桌面 / 锁屏壁纸、系统铃声（通知 / 来电 / 闹钟）切换
- 郊狼（DG-LAB）联动（需要对应蓝牙硬件）
- 「锁打卡」：拍照后先由本机离线模型判定，本机通过即计入；本机未通过（或本机模型不可用）且已配置视觉接口时，再用视觉 API 复核；API Key 只保存在本机
- 「任务」：本地任务池，按地点类型（点 / 范围 / 无需地点）与时长生成；地图任务卡显示方向、是否需要外出与预计时长，到达范围自动计时，任务照片可由已配置的对话接口判定；任务可手动完成或**放弃（失败结局）**；任务页可按「全部 / 任务 / 记录 / 进行中 / 已结算」筛选（进行中只含未结算的任务；已结算含已完成与已放弃，二者不再出现在进行中）；完成/放弃/进行中的悬赏详情可回顾凭证照片、接取/完成/放弃时间、范围内累计时长与移动轨迹（轨迹仅在地图页前台、任务进行中时采样，不后台定位）
- 「论坛」：本地内容包生成帖子与回复；可选「API 增强生成」，帖子/回复/任务文本跟随当前界面语言（中文界面为中文），回复使用短提示词，每次刷新最多 4 次调用、每天最多 30 次，超出或失败自动回退本地生成
- 「地图」：可导入省 / 市级离线数据包（SQLite），叠加环境层（POI、建筑、范围），在线 OpenStreetMap / Overpass 作为兜底；首次联网前会展示坐标与半径并征求同意；已下载的省份包会保留，切换省份不会删除旧包（可在离线面板查看占用并手动清除全部）
- 手势与省电：主页面左右滑动切换标签、论坛动态 / 任务翻页、二级页右滑返回、地图边缘手势；播放与前台检测按状态自适应轮询，无障碍兼容设置带限时豁免
- 「项圈」：通过无线 ADB 配对激活设备所有者（标准模式 DO）或主用户 Profile Owner（私密模式 PO），开启后阻止卸载；关闭项圈有累计收听阶梯条件。**7.2.4 起默认使用 PO（私密模式）**，对系统私密空间 / 应用分身的影响最小；**7.2.9 起，已佩戴时也可直接切换标准 / 私密模式，不增加摘下次数，项圈保持已佩戴**
- 诊断：导出 / 复制诊断报告，包含最近激活失败原文、导入失败记录、用户限制、网络 / 无线调试 / SIM 状态、权限体检和日志尾部
- 界面语言：简体中文 / English / 日本語 / Deutsch / Português (Brasil)，可在设置里切换，支持 Android 13+ 系统应用语言（界面文案已覆盖五种语言，论坛 / 地图 / 锁等模块入口在所有语言下都可用；论坛「API 增强生成」的帖子/回复/任务按当前界面语言生成，本地生成内容与内置任务库仍为中文）

> **日程不内置在 APK 里**：`app/src/plans/` 下的 JSON 只是给 `tools/make-packs.ps1` 用的打包模板，不参与 Gradle 资源挂载。新装应用没有课程，需要导入资源包（见下方「资源包」）。
>
> 部分功能（触发提示音、手机制服铃声等）依赖本仓库不包含的第三方音频片段；未提供时应用仍可正常构建和运行，对应功能静默不生效。需要自行准备的文件名见 [`app/src/main/assets/triggers/README.md`](app/src/main/assets/triggers/README.md)。

## 截图

| 计划 | 设置 |
|:--:|:--:|
| ![计划页](assets/readme/home.png) | ![设置页](assets/readme/settings.png) |

| 资源管理 | 接管 | 项圈 |
|:--:|:--:|:--:|
| ![资源管理](assets/readme/resources.png) | ![接管](assets/readme/takeover.png) | ![项圈](assets/readme/collar.png) |

截图来自测试机中文界面，资源包与测试数据不在仓库中。

## 环境要求

- Android 8.0+（minSdk 26）；compileSdk / targetSdk 36
- 项圈的自动激活（无线调试 + 配对码）需要 Android 11+、Wi-Fi / 以太网连接，以及无障碍服务
- 构建：JDK 17、Android SDK platform 36、build-tools 36.1.0、Gradle 9.3.1（仓库带 wrapper）

## 安装包

- 已发布的 APK、更新说明和 SHA-256 校验值发布在 [GitHub Releases](https://github.com/addsoup1124/kunacollar/releases)；Release 说明中同时列有 APK 签名证书 SHA-256。若最新源码版本尚未发布安装包，可按下方「构建」自行构建。
- 仓库源码不包含签名密钥；自行构建的包与正式包签名不同，不能直接覆盖安装。
- 音频 / 壁纸资源包体积大且可能涉及第三方版权，不随 APK 发布，请自行准备并确认有合法使用权。

## 仓库不包含

- 任何音频、壁纸资源包（`app/src/media/` 被忽略；资源包由 `tools/make-packs.ps1` 根据你自己的素材生成）
- 触发提示音 `app/src/main/assets/triggers/*.mp3`
- 任何示例照片、用户打卡照片或用户数据
- 签名密钥（`keystore/`、`*.jks` 等）
- 内部交接文档、调研资料与用户反馈
- 任何测试后门、隐藏解锁入口或 `files/unlock` 文件钩子

## 构建

```bash
# 调试包（使用自己的 ~/.android/debug.keystore）
./gradlew :app:assembleDebug

# 无签名发布包（输出 app/build/outputs/apk/release/app-release-unsigned.apk）
./gradlew :app:assembleRelease

# JVM 单元测试（当前基线 333 条，离线可加 --offline）
./gradlew :app:testDebugUnitTest
```

Windows 下可用 `gradlew.bat` 代替 `./gradlew`。首次构建需要联网下载 Gradle 发行版与依赖（AndroidX / Compose / Kotlin 等）；`libs-repo/` 里已放好三个本地依赖（libadb、spake2、BouncyCastle）。实际产物目录还受 `BAMBI_BUILD_DIR` 影响。

要产出**已签名**的发布包，请使用自己的 keystore（仓库里没有、也不应提交任何 keystore）：

```bash
export BAMBI_RELEASE_STORE_FILE=/absolute/path/to/your-release.keystore
export BAMBI_RELEASE_STORE_PASSWORD=...
export BAMBI_RELEASE_KEY_ALIAS=...
export BAMBI_RELEASE_KEY_PASSWORD=...
./gradlew :app:assembleRelease
```

也可以改用 Gradle 属性：`-Pbambi.release.storeFile=...`、`-Pbambi.release.storePassword=...`、`-Pbambi.release.keyAlias=...`、`-Pbambi.release.keyPassword=...`。

可选环境变量：

| 变量 | 作用 |
|---|---|
| `BAMBI_VERSION_CODE` / `BAMBI_VERSION_NAME` | 覆盖 versionCode / versionName；未设置时默认 **9195 / 7.4.10**（当前公开版本，见 `app/build.gradle` 与 README 顶部） |
| `BAMBI_APP_ID` | 覆盖 applicationId（默认 `com.local.bambi`） |
| `BAMBI_EN=1` | 英文构建：默认界面为英文，并使用 `src/enSys` 的英文系统级文案（桌面名 / 无障碍名 / 小组件）。界面仍可在设置里切换语言 |
| `BAMBI_IMPORT=0` | 关闭资源导入与课程编辑器入口 |
| `BAMBI_BUILD_DIR` | 指定构建输出目录（默认 `app/build`） |
| `BAMBI_MAP_PACK_URL` | 覆盖地图离线包的默认 manifest 地址 |

离线构建可加 `--offline`；若 AGP 找不到 aapt2，可用 `-Pandroid.aapt2FromMavenOverride=/path/to/android-sdk/build-tools/36.1.0/aapt2.exe` 指向 SDK 自带版本。

> 请使用你自己的签名证书，不要使用他人的 release 签名证书；更换证书后签名不同，需要先卸载旧版才能安装（项圈开启时卸载会被系统拦截）。

## 资源包

应用不内置音频或壁纸。资源包分两种，入口分开，**建议分成两个 zip，不要混装**：

- **音频包**：设置 → 资源管理 → 导入音频包。zip 里放音频（mp3 / m4a / aac / ogg / flac / wav）；推荐带 `pack.json`，也可以只用目录结构让应用自动识别（顶层文件夹=一天，或全平铺）
- **壁纸包**：设置 → 资源管理 → 导入壁纸包。zip 里放图片（jpg / jpeg / png / webp）；按任意文件夹层级都能扫；可选 `pack.json`（`kind: "uniform"`、`id`、`name`、`version`）
- **完整格式说明（zip 结构示例、`pack.json` 字段、自动识别规则、壁纸 id/去重与保留名、常见错误）见 [docs/PACK_FORMAT.md](docs/PACK_FORMAT.md)**
- 生成脚本在 `tools/make-packs.ps1`，默认把本仓库的 `app/src/plans/*/assets/plans/*.json` 和你在 `app/src/media/` 下准备的素材打成 zip（素材不进仓库）；默认输出到 `dist/`
- 壁纸也可以不打包：在「导入壁纸包」里直接选一张或多张图片（jpg / jpeg / png / webp），弹窗里选加入已有壁纸包或新建一个
- 在 App 内：设置 → 资源管理 → 导入音频包 / 导入壁纸包

导入失败时，诊断报告（设置 → 系统 → 诊断）里的「资源包导入」段会带有最近一次失败原文与 `import-log.txt` 流水。

## 权限与系统功能说明

- **`WRITE_EXTERNAL_STORAGE` 与 `READ_PHONE_STATE`（未申请）**：本应用**目前没有申请、也没有获得**这两项权限。它们曾由 `libadb-android` / `spake2-android` 的清单在合并阶段隐式带入；现已用 `tools:node="remove"` 移除，Debug / Release 最终 APK 权限表均不含这两项。`WRITE_EXTERNAL_STORAGE` 本应用不需要（导入走系统文件选择器、MediaStore 与私有目录）；`READ_PHONE_STATE` 当前完全未使用，以后若要做通话状态等功能会再单独评估并说明，不会默认读取或声称已授权。
- **无障碍服务**：用于识别前台应用并拦截受限应用；在用户主动点击「防卸载」一键自动激活时，读取系统设置页面（开发者选项/无线调试/配对码）并派发点击、滚动手势完成配对与设备所有者激活。项圈佩戴/锁定期或自动激活中，本应用刚发起运行时权限请求的 30 秒窗口内，仅在已知系统权限控制器弹窗出现本应用标识、按钮文本精确命中允许词白名单时辅助点击允许（不会点拒绝；不匹配则不点并保留通知/设置引导）。不读取输入内容、不阻止离开，可在系统设置中随时关闭。能力声明与 `res/xml/accessibility_service_config.xml` 一致。
- **WRITE_SECURE_SETTINGS**：首次激活项圈时由本机无线 ADB 授予；仅在项圈佩戴中或锁定期内用于把本应用重新加入无障碍服务列表（保留其它已启用服务），以自动恢复无障碍服务。
- **设备所有者 / Profile Owner**：仅在你主动开启「项圈」并完成无线 ADB 配对后激活。标准模式（DO）会触发系统对私密空间和应用分身的限制；私密模式（PO）不会。源码默认选择私密模式。
- **卸载拦截**：开启项圈后，系统会阻止从设置或 ADB 卸载本应用（`setUninstallBlocked`）。关闭项圈需要满足应用内规定的条件。请只在明确了解其行为时使用。
- **修改系统设置 / 通知使用权 / 悬浮窗 / 使用情况访问 / 相机 / 定位 / 蓝牙** 等：用于壁纸、铃声、勿扰、拦截页、前台识别、锁打卡、郊狼联动等本地功能，均在应用内说明并由你自行授权。
- **激活批量授权**：激活确认弹窗会列出将通过无线 ADB 尝试授予/启用的权限（通知、相机、定位、蓝牙、音频媒体、勿扰、悬浮窗、修改系统设置、使用情况、精确闹钟、全屏通知意图、电池白名单等）。并非所有系统/版本都会成功，以系统权限页为准；附近设备/本地网络权限仍由系统弹窗单独授权。批量授权发生在基本绑定之后、最终 owner/防卸载核验之前，最终失败时部分权限可能已授出，可在系统「应用信息 → 权限」撤销，特殊权限到对应系统设置页关闭。
- **系统「组织名称」显示**：项圈佩戴时会把 DO / PO 的 organization name 设为当前界面语言的角色名（中文 `Bambi 的饲主` / English `Bambi's Keeper` / 日本語 `Bambi の飼い主` / Deutsch `Bambis Halter` / Português `Dono do Bambi`），部分系统界面可能以它替换「贵组织」字样；其余系统固定文案无法由 App 修改。
- **兼容性**：项圈的自动激活依赖各厂商的系统设置页面结构与文案，主要针对小米 HyperOS 验证；其他 ROM 可能需要改用手动配对或电脑 ADB。

## 数据与隐私

- 课程、进度、设置、诊断以及论坛 / 任务数据保存在本机；没有开发者服务器、账号或遥测上传。
- **锁打卡**：照片先在本机离线模型判断，不上传；仅在本机未通过（或本机模型不可用）且你已在「设置 → API 设置」配置视觉接口时，才会把照片发送给该服务商复核。API Key 保存在本机。请自行确认所选服务商的数据保留与隐私政策。错误提示只显示受控的服务端错误信息/通用格式提示，不回显原始响应体或请求头。
- **任务照片判定与论坛 API 增强**：任务照片判定会把照片与任务要求发送到你配置的对话接口；论坛 API 增强会把方向设定及帖子 / 回复请求内容发送到你配置的接口（可在论坛偏好中关闭，关闭后全部本地生成）。是否启用、接口地址与模型均由用户自行配置。
- **地图联网**：首次需要下载当前地区地图且无本地缓存时，会显示确认框，列出实际查询坐标、半径、可能看到请求 IP 的公开 OpenStreetMap Overpass 数据服务及故障转移服务地址（`overpass-api.de`、`overpass.kumi.systems`、`overpass.openstreetmap.ru`）；只有点「允许联网」才发送，点「暂不联网」不发送坐标且取消后不会因定位抖动重复弹窗，已有缓存继续离线可用。
- **归档照片导出/分享**：导出只生成临时副本，归档原图不修改；可选择「保留原始信息」或「移除敏感信息」（按拍摄方向转正后重新编码，不含设备、地点、拍摄时间等元数据）。
- 诊断报告在设备本地生成，只有用户主动导出 / 分享时才离开设备；分享前请检查其中是否含有不愿公开的信息（例如最近激活失败原文、网络状态、日志尾部）。
- 视觉 API 的 Key 与设备所有者的无线 ADB RSA 私钥/证书使用 Android Keystore AES-256-GCM 加密保存，应用私有 SharedPreferences 中只有 `v1:iv:ciphertext` 密文；旧版明文会在验证密文可解后迁移并删除。密钥或密文损坏时不会静默生成新密钥，会提示重新配对/重新输入。

## 目录结构

```
app/src/main/           主要源码与资源
app/src/debug/          调试构建的清单覆盖（允许本机回环 http，用于静态地图包测试）
app/src/nohook/         项圈页附加钩子的空实现（无隐藏入口）
app/src/plans/          资源包用的日程模板 JSON（不挂载进 APK）
app/src/enSys/          英文系统级资源覆盖（BAMBI_EN=1 时挂载）
app/src/main/assets/    内置的小体积资源（论坛内容包、锁打卡本机模型约 3.3 MB）
libs-repo/              本地 Maven 依赖（libadb / spake2 / BouncyCastle）
tools/                  ADB 修复脚本、资源包生成脚本、离线地图数据包构建脚本、libadb 补丁、owner_shell 源码
gradle/cached-forces.gradle  依赖版本对齐
```

## 贡献者与致谢

- **[Zyyaves](https://github.com/Zyyaves)**：提交了安全与隐私问题（Issue #1、#2）与加固 PR #3，并提供了 Android 14 真机复现/回归记录；指出了 AAR 隐式权限、清单/响应体/备份文件需要上限读取、解压磁盘检查、锁定期随机码、调试触发器与无障碍说明等问题。维护者复核后参考这些问题与方向独立实现：7.3.2 先处理第 2、3、6 项；7.3.3 继续完成第 1、4、5 项（CollarGuard 可信来源合并/防伪造、ApiClient HTTPS 与重定向收紧、锁打卡失败照片清理与文件名清洗）及相关隐私加固。PR #3 因整包实现方案不同未直接合并，感谢这份贡献与详细的复现记录。

## 许可证

本项目以 [MIT + NO CLAUDE License (MITNC-1.0)](LICENSE) 发布：对一般使用者仍是 MIT 式宽松授权，但明确排除 Anthropic, PBC 及其关联方（Claude 等）的任何使用。此前已发布快照仍按其当时的 MIT 许可证提供。第三方依赖及其许可证见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 免责声明

本项目按「现状」提供，不附带任何明示或默示担保。使用者应自行确认所在地区的法律法规、年龄限制与使用场景，并对自己的设备和数据负责。作者不对因使用本软件导致的设备设置变化、数据丢失或第三方内容版权纠纷承担责任。
