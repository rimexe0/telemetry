package cyou.rime.telemetry.collector

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Extra security, off until the owner switches it on (owner 2026-12-30: "it
 * should at least have another step before uninstalling so i can realize what
 * i am doing and stop"). While the app is a device admin, Android opens a
 * page of its own before uninstalling it, with [R.string.uninstall_guard_note]
 * on it. It is a step, never a lock: the button to uninstall is on that page.
 * No admin powers are asked for (res/xml/uninstall_guard.xml).
 */
object UninstallGuard {
    private fun component(context: Context) = ComponentName(context, UninstallGuardReceiver::class.java)

    private fun manager(context: Context) = context.getSystemService(DevicePolicyManager::class.java)

    fun on(context: Context): Boolean = runCatching { manager(context).isAdminActive(component(context)) }.getOrDefault(false)

    /** Android's own page to switch it on. */
    fun ask(context: Context): Intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component(context))
        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, context.getString(R.string.uninstall_guard_explanation))

    fun turnOff(context: Context) {
        runCatching { manager(context).removeActiveAdmin(component(context)) }
    }
}

class UninstallGuardReceiver : DeviceAdminReceiver() {
    /** Shown by Android when it is switched off in Android's own list of device admins. */
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence = context.getString(R.string.uninstall_guard_note)
}
