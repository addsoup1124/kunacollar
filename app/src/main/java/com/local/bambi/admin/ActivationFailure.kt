package com.local.bambi.admin

/**
 * 激活/切换流程的稳定失败阶段码（诊断、兼容性矩阵用）。
 *
 * 这些是逻辑阶段名，不随 UI 语言变化；具体异常/命令输出仍保留在 detail / lastFailureRaw 里。
 */
object ActivationStage {
    const val UNKNOWN = "UNKNOWN"
    const val APP_CONTEXT_MISSING = "APP_CONTEXT_MISSING"
    const val ANDROID_TOO_OLD = "ANDROID_TOO_OLD"
    const val NO_WIFI = "NO_WIFI"
    const val MODE_MISMATCH = "MODE_MISMATCH"
    const val A11Y_DISCONNECTED = "A11Y_DISCONNECTED"
    const val TIMEOUT = "TIMEOUT"
    const val NAV_TIMEOUT = "NAV_TIMEOUT"
    const val PAIRING_TIMEOUT = "PAIRING_TIMEOUT"

    const val PAIR_BAD_CODE = "PAIR_BAD_CODE"
    const val PAIR_BAD_ADDRESS = "PAIR_BAD_ADDRESS"
    const val PAIR_NO_MDNS = "PAIR_NO_MDNS"
    const val PAIR_ERROR = "PAIR_ERROR"
    const val PAIR_REJECTED = "PAIR_REJECTED"
    const val CONNECT_BAD_ADDRESS = "CONNECT_BAD_ADDRESS"
    const val CONNECT_FAILED = "CONNECT_FAILED"
    const val ACTIVATE_ERROR = "ACTIVATE_ERROR"

    const val SHELL_UID_NOT_2000 = "SHELL_UID_NOT_2000"
    const val DO_PRIVATE_SPACE_BLOCKED = "DO_PRIVATE_SPACE_BLOCKED"
    const val HELPER_PUSH_FAILED = "HELPER_PUSH_FAILED"
    const val SWITCH_NOT_OWNER = "SWITCH_NOT_OWNER"
    const val SWITCH_RELEASE_FAILED = "SWITCH_RELEASE_FAILED"
    const val SWITCH_PREP_FAILED = "SWITCH_PREP_FAILED"
    const val DO_COMMAND_FAILED = "DO_COMMAND_FAILED"
    const val PO_COMMAND_FAILED = "PO_COMMAND_FAILED"
    const val SWITCH_ROLLBACK_OK = "SWITCH_ROLLBACK_OK"
    const val SWITCH_ROLLBACK_FAILED = "SWITCH_ROLLBACK_FAILED"
    const val SWITCH_ROLLBACK_INCOMPLETE = "SWITCH_ROLLBACK_INCOMPLETE"
    const val OWNER_VERIFY_FAILED = "OWNER_VERIFY_FAILED"
    const val UNINSTALL_BLOCK_FAILED = "UNINSTALL_BLOCK_FAILED"

    const val DONE_OWNER_MISMATCH = "DONE_OWNER_MISMATCH"
    const val DONE_UNINSTALL_BLOCK_FAILED = "DONE_UNINSTALL_BLOCK_FAILED"
    const val DONE_NOT_WEARING = "DONE_NOT_WEARING"

    const val DEV_OPTIONS_NAV_FAILED = "DEV_OPTIONS_NAV_FAILED"
    const val WIRELESS_PAGE_NAV_FAILED = "WIRELESS_PAGE_NAV_FAILED"
    const val PAIRING_PAGE_NAV_FAILED = "PAIRING_PAGE_NAV_FAILED"

    const val SHIZUKU_NOT_RUNNING = "SHIZUKU_NOT_RUNNING"
    const val SHIZUKU_NO_PERMISSION = "SHIZUKU_NO_PERMISSION"
    const val SHIZUKU_SHELL_FAILED = "SHIZUKU_SHELL_FAILED"
}

/** 带阶段码的激活失败（会被 AutoPilot.fail 保存成诊断里的 failureStage）。 */
class ActivationFailure(val stage: String, message: String) : Exception(message)
