/**
 * 设备所有者激活用的 shell 助手（在设备上以 shell 身份运行）。
 *
 * 作用：调用隐藏 API IDevicePolicyManager.forceUpdateUserSetupComplete(userId)，
 * 让 DevicePolicyManager 重新读取 Settings.Secure.USER_SETUP_COMPLETE 的当前值。
 *
 * 配合流程（Android 12+ 免清账号绕过）：
 *   settings put secure user_setup_complete 0
 *   CLASSPATH=/data/local/tmp/bambi-owner.jar app_process /system/bin RefreshSetup 0
 *   dpm set-device-owner --user 0 com.local.bambi/com.local.bambi.admin.BambiDeviceAdminReceiver
 *   settings put secure user_setup_complete 1
 *   CLASSPATH=/data/local/tmp/bambi-owner.jar app_process /system/bin RefreshSetup 0
 *
 * 编译：
 *   javac --release 8 RefreshSetup.java
 *   d8 --min-api 31 --output out RefreshSetup.class
 *   （把 out/classes.dex 压成 jar：classes.dex 在根目录，存成 app/src/main/assets/owner_shell.jar）
 *
 * 只用标准 JDK 编译（全部是反射调用，不依赖 android.jar）。
 */
public class RefreshSetup {
    public static void main(String[] args) throws Exception {
        int userId = Integer.parseInt(args[0]);
        Object binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class)
                .invoke(null, "device_policy");
        Object dpm = Class.forName("android.app.admin.IDevicePolicyManager$Stub")
                .getMethod("asInterface", Class.forName("android.os.IBinder"))
                .invoke(null, binder);
        Class.forName("android.app.admin.IDevicePolicyManager")
                .getMethod("forceUpdateUserSetupComplete", int.class)
                .invoke(dpm, userId);
    }
}
