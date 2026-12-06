package com.esp32car.rc

import android.hardware.input.InputManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.esp32car.rc.ui.CarAppRoot
import com.esp32car.rc.vm.CarViewModel

class MainActivity : ComponentActivity(), InputManager.InputDeviceListener {
    private val vm: CarViewModel by viewModels()
    private lateinit var inputManager: InputManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        inputManager = getSystemService(INPUT_SERVICE) as InputManager
        setContent {
            CarAppRoot(vm)
        }
    }

    override fun onResume() {
        super.onResume()
        inputManager.registerInputDeviceListener(this, null)
        vm.onAppForegrounded()
    }

    override fun onPause() {
        super.onPause()
        inputManager.unregisterInputDeviceListener(this)
        vm.onAppBackgrounded()
    }

    override fun onInputDeviceAdded(deviceId: Int) {}
    override fun onInputDeviceChanged(deviceId: Int) {}
    override fun onInputDeviceRemoved(deviceId: Int) {
        vm.onGamepadRemoved(deviceId)
    }

    // 物理手柄轴 / 按键事件分发：先交给 GamepadController，未消费的再交给系统默认处理。
    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (vm.gamepad.handleMotionEvent(ev)) return true
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handled = when (event.action) {
            KeyEvent.ACTION_DOWN -> vm.gamepad.handleKeyDown(event.keyCode, event)
            KeyEvent.ACTION_UP -> vm.gamepad.handleKeyUp(event.keyCode, event)
            else -> false
        }
        return if (handled) true else super.dispatchKeyEvent(event)
    }
}
