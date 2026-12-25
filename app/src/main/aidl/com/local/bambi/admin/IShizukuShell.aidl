package com.local.bambi.admin;

// 结构化白名单接口：不接受任意 shell 命令/拼接字符串。所有参数为枚举整数、固定语义路径或原始字节。
interface IShizukuShell {
    String getIdentity();
    boolean hasPrivateSpace();
    String getSetupComplete();
    String installHelper(in byte[] data);
    boolean setSetupComplete(int value);
    boolean deleteSetupComplete();
    boolean refreshSetup(String helperPath);
    String setOwner(int mode);
    String grantActivationPermissions(String packageName);
    boolean disableWirelessAdb();
    boolean deleteHelper(String helperPath);
}
