package com.esp32car.rc.network

/**
 * 兼容旧调用点的类型别名：路由绑定逻辑已重构为 [WifiNetworkBinder]。
 *
 * 方案 A 不再提供 internetSocketFactory / bindProcessToNetwork：外网更新通道必须使用
 * 未绑定网卡的默认 OkHttpClient，由系统在无外网车机热点下自动走 5G 蜂窝。
 */
typealias LinkRouter = WifiNetworkBinder
