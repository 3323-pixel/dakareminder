package com.dakareminder.app.auth

import com.dakareminder.app.util.ReminderRuntime
import android.accounts.Account
import android.accounts.AccountManager
import android.content.ContentResolver
import android.content.Context
import android.os.Bundle

/**
 * 账号同步辅助类
 * 利用 Android 的账号同步机制来实现保活
 */
object DakaAccountHelper {

    private const val ACCOUNT_TYPE = "com.dakareminder.app.account"
    private const val AUTHORITY = "com.dakareminder.app.provider"

    /**
     * 添加同步账号
     */
    fun addAccount(context: Context) {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(context)) return
        try {
            val accountManager = AccountManager.get(context)
            val account = Account("打卡提醒", ACCOUNT_TYPE)

            // 检查账号是否已存在
            if (accountManager.getAccountsByType(ACCOUNT_TYPE).isNotEmpty()) {
                setPeriodicSync(context, accountManager.getAccountsByType(ACCOUNT_TYPE).first())
                println("[DakaAccountHelper] 账号已存在")
                return
            }

            // 添加账号
            val success = accountManager.addAccountExplicitly(account, null, Bundle())
            if (success) {
                println("[DakaAccountHelper] 账号添加成功")

                // 设置定期同步
                setPeriodicSync(context, account)
            } else {
                println("[DakaAccountHelper] 账号添加失败")
            }
        } catch (e: SecurityException) {
            println("[DakaAccountHelper] 账号同步权限受限，跳过账号保活: ${e.message}")
        } catch (e: Exception) {
            println("[DakaAccountHelper] 添加同步账号异常，跳过账号保活: ${e.message}")
        }
    }

    /**
     * 设置定期同步
     */
    private fun setPeriodicSync(context: Context, account: Account) {
        // 设置同步间隔（单位：秒）
        // 设置为 900 秒 = 15 分钟，这是系统允许的最小值
        val syncInterval = 900L

        ContentResolver.setIsSyncable(account, AUTHORITY, 1)
        ContentResolver.setSyncAutomatically(account, AUTHORITY, true)

        // 设置定期同步
        ContentResolver.addPeriodicSync(
            account,
            AUTHORITY,
            Bundle(),
            syncInterval
        )

        println("[DakaAccountHelper] 定期同步已设置，间隔: ${syncInterval}秒")

        // 立即触发一次同步
        triggerSync(context)
    }

    /**
     * 立即触发同步
     */
    fun triggerSync(context: Context) {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(context)) return
        try {
            val accountManager = AccountManager.get(context)
            val accounts = accountManager.getAccountsByType(ACCOUNT_TYPE)

            if (accounts.isNotEmpty()) {
                ContentResolver.requestSync(accounts[0], AUTHORITY, Bundle())
                println("[DakaAccountHelper] 手动触发同步")
            }
        } catch (e: Exception) {
            println("[DakaAccountHelper] 触发同步异常: ${e.message}")
        }
    }

    fun cancelSync(context: Context) {
        runCatching {
            AccountManager.get(context).getAccountsByType(ACCOUNT_TYPE).forEach { account ->
                ContentResolver.cancelSync(account, AUTHORITY)
                ContentResolver.removePeriodicSync(account, AUTHORITY, Bundle())
                ContentResolver.setSyncAutomatically(account, AUTHORITY, false)
            }
        }
    }

    /**
     * 取消同步
     */
    fun removeAccount(context: Context) {
        val accountManager = AccountManager.get(context)
        val accounts = accountManager.getAccountsByType(ACCOUNT_TYPE)

        accounts.forEach { account ->
            // Android 8.0+ 需要使用 removeAccountExplicitly
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                accountManager.removeAccountExplicitly(account)
            }
        }

        println("[DakaAccountHelper] 账号已移除")
    }

    /**
     * 检查账号是否存在
     */
    fun isAccountExists(context: Context): Boolean {
        return try {
            val accountManager = AccountManager.get(context)
            accountManager.getAccountsByType(ACCOUNT_TYPE).isNotEmpty()
        } catch (e: Exception) {
            println("[DakaAccountHelper] 检查账号异常: ${e.message}")
            false
        }
    }
}
