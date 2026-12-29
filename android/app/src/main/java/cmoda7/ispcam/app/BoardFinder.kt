// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import cmoda7.ispcam.core.Ftdi

/** Notices when the board comes and goes, and asks for the permission to use it. */
class BoardFinder(private val context: Context, private val listener: Listener) {
    interface Listener {
        fun onBoardChanged()
        fun onBoardAttached(device: UsbDevice)
        fun onBoardDetached(device: UsbDevice)
    }

    val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager

    val board: UsbDevice?
        get() = usb.deviceList.values.firstOrNull {
            it.vendorId == Ftdi.VENDOR_ID && it.productId == Ftdi.PRODUCT_ID
        }

    fun mayUse(device: UsbDevice) = usb.hasPermission(device)

    fun requestPermission(device: UsbDevice) {
        // The system adds its answer to the intent, so it has to be mutable;
        // since Android 14 a mutable intent must name its receiver's package.
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        usb.requestPermission(device, PendingIntent.getBroadcast(
            context, 0, Intent(ACTION_PERMISSION).setPackage(context.packageName), mutable))
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> deviceOf(intent)?.let(listener::onBoardAttached)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> deviceOf(intent)?.let(listener::onBoardDetached)
            }
            listener.onBoardChanged()
        }
    }

    fun start() {
        val filter = IntentFilter().apply {
            addAction(ACTION_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33)
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else
            @Suppress("UnspecifiedRegisterReceiverFlag") context.registerReceiver(receiver, filter)
    }

    fun stop() = context.unregisterReceiver(receiver)

    private companion object {
        const val ACTION_PERMISSION = "cmoda7.ispcam.USB_PERMISSION"

        @Suppress("DEPRECATION")
        fun deviceOf(intent: Intent): UsbDevice? =
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
    }
}
