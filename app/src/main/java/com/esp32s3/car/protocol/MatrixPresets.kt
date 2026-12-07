package com.esp32s3.car.protocol

/**
 * 尾灯 4×18 像素灯语预设与网格工具（对应 WS `set_matrix`）
 */
object MatrixPresets {
    const val ROWS = 4
    const val COLS = 18

    val EMPTY: List<String> = List(ROWS) { "0".repeat(COLS) }

    val PRESETS: Map<String, Pair<String, List<String>>> = linkedMapOf(
        "关闭" to ("#000000" to EMPTY),
        "爱心" to (
            "#FF3366" to listOf(
                "000001100001100000",
                "000011110011110000",
                "000001111111100000",
                "000000011110000000"
            )
        ),
        "笑脸" to (
            "#FFD600" to listOf(
                "000011000000110000",
                "000011000000110000",
                "000100000000001000",
                "000011111111110000"
            )
        ),
        "双箭头" to (
            "#00E1FF" to listOf(
                "001100001100001100",
                "000110000110000110",
                "000110000110000110",
                "001100001100001100"
            )
        ),
        "格子旗" to (
            "#FFFFFF" to listOf(
                "110011001100110011",
                "001100110011001100",
                "110011001100110011",
                "001100110011001100"
            )
        )
    )

    fun togglePixel(rows: List<String>, r: Int, c: Int): List<String> {
        if (r !in 0 until ROWS || c !in 0 until COLS) return rows
        return rows.mapIndexed { idx, line ->
            val norm = line.padEnd(COLS, '0').take(COLS)
            if (idx != r) norm
            else buildString(COLS) {
                append(norm)
                setCharAt(c, if (norm[c] == '1') '0' else '1')
            }
        }
    }
}
