# libadb-android 3.1.1-kuna1 本地补丁

`libs-repo/com/github/MuntashirAkon/libadb-android/3.1.1-kuna1/libadb-android-3.1.1-kuna1.aar`
是重打包过的，升级为本地版本后缀 `3.1.1-kuna1`（与上游 3.1.1 区分；Gradle/POM 同步引用）；
`classes.jar` 里的
`io/github/muntashirakon/adb/PairingConnectionCtx.class` 打了下面的补丁。

## 为什么

原版 `PairingConnectionCtx.exportKeyingMaterial()` 反射调用

```
com.android.org.conscrypt.Conscrypt.exportKeyingMaterial(SSLSocket, String, byte[], int)
```

Android 16（该测试机为小米 15 / HyperOS / Android 16）上这个方法已经不存在，无线配对时抛：

```
NoSuchMethodException: com.android.org.conscrypt.Conscrypt.exportKeyingMaterial
```

Android 12（API 31）起有公开 API `android.net.ssl.SSLSockets.exportKeyingMaterial`，
补丁优先用它，失败再退回原来的 Conscrypt 反射路径（API < 31 也仍然可用）。

## 补丁

见 `PairingConnectionCtx.java.patch`（相对 libadb-android 3.1.1 的 sources jar）。

## 第二个补丁：AdbStream 读线程偶发卡死（2026-12-19 追加）

见 `AdbStream.java.patch`。`AdbStream.read()` 的等待循环原来是

```
while ((data = mReadQueue.poll()) == null && !mIsClosed) { mReadQueue.wait(); }
```

对端关闭时如果队列里还有数据，`notifyClose(true)` 只置 `mPendingClose = true` 并 notify 一次；
如果读线程下一次读取在 notify 之后才进入 `wait()`，队列已空、`mIsClosed` 仍为 false，
就会**永远卡在 wait()**。现象：配对成功后 `shell:id` 已执行（adbd 有 `in ShellService: id`），
App 的激活线程却不再继续，界面停在系统无线调试页。

补丁改成 `&& !mPendingClose`，队列读空后立刻退出等待返回 -1。
重打 AAR 时把 `AdbStream.java` 一起编译、`jar uf classes.jar`（本次只重编了 `AdbStream*.class`）。
App 侧 `WirelessAdb.shell()` 另加了 30 秒看门狗：超时主动 `stream.close()`，把卡死变成失败重试。

## 重新打这个 AAR（不需要现在做，记录备查）

1. 解包 `libadb-android-3.1.1.aar` 里的 `classes.jar` 到临时目录。
2. 取 `libadb-android-3.1.1-sources.jar` 里的 `io/github/muntashirakon/adb/PairingConnectionCtx.java`，
   应用本目录的 patch。
3. 编译这**一个** java 文件（其余 class 不动）：
   ```
   javac -encoding UTF-8 -source 8 -target 8 -nowarn ^
     -cp "classes.jar;<android-sdk>\platforms\android-36\android.jar;<androidx.annotation annotation-jvm jar>" ^
     -d out PairingConnectionCtx.java
   ```
4. `jar uf classes.jar -C out .`（或 `jar --update --file classes.jar -C out io/github/muntashirakon/adb`）。
5. 把 `classes.jar` 放回 AAR 包（zip）里，覆盖 `libs-repo/com/github/MuntashirAkon/libadb-android/3.1.1-kuna1/libadb-android-3.1.1-kuna1.aar`；如再改动本地重打包内容，把后缀递增为 `3.1.1-kuna2` 并同步 POM 与 `app/build.gradle`。
6. 确认 AAR 里 `PairingConnectionCtx.class` 含 `android/net/ssl/SSLSockets.exportKeyingMaterial`：
   ```
   javap -p -c -classpath classes.jar io.github.muntashirakon.adb.PairingConnectionCtx | findstr SSLSockets
   ```
7. 重建 App：Gradle 会重新解析这个本地 AAR（必要时 `--refresh-dependencies`，离线仍可用）。

## 其它同类问题（不在 libadb 里，本仓库 App 代码处理）

- Android 自带的精简 BC Provider 与 BouncyCastle 1.81 冲突：`WirelessAdb.loadOrCreateKey()`
  会移除旧 `BC` 再注册完整 `BouncyCastleProvider`，签名算法用 `SHA256withRSA`。
- libadb `AdbStream.read()` 在命令输出读完、对端已关闭时会抛 `IOException("Stream closed.")`
  而不是返回 -1：`WirelessAdb.shell()` 把这个异常当作 EOF。
- HyperOS 设置窗口默认不向普通无障碍服务暴露节点：`accessibility_service_config.xml`
  需要 `android:isAccessibilityTool="true"`（否则 `rootInActiveWindow` 与 `window.root` 都是 null），
  另加 `flagRetrieveInteractiveWindows` 作为 Activity 窗口拿不到时的回退。
- HyperOS 的列表对 `ACTION_SCROLL_FORWARD` 返回 true 但界面不动：`DeviceOwnerAutoPilot.scrollForward()`
  改为优先用 `dispatchGesture` 上滑。
