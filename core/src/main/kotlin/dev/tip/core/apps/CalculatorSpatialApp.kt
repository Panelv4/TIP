package dev.tip.core.apps

/** Small built-in example authored entirely as validated declarative components and actions. */
object CalculatorSpatialApp {
    fun spec(): SpatialAppSpec {
        val capabilities = setOf(
            SpatialCapability.LOCAL_UI,
            SpatialCapability.LOCAL_STATE,
            SpatialCapability.LOCAL_TEXT_INPUT,
            SpatialCapability.SPATIAL_INTERACTION,
        )
        val touchAndHand = setOf(SpatialInputSource.TOUCH, SpatialInputSource.HAND)
        val components = mutableListOf(
            SpatialUiComponent(
                id = "title",
                type = SpatialUiComponentType.TEXT,
                bounds = SpatialUiBounds(0.05, 0.035, 0.90, 0.075),
                label = "TIP Calculator",
            ),
            SpatialUiComponent(
                id = "expression",
                type = SpatialUiComponentType.TEXT_FIELD,
                bounds = SpatialUiBounds(0.05, 0.135, 0.90, 0.105),
                label = "Expression · tap keys below",
                stateKey = "expression",
                acceptedInputs = touchAndHand + SpatialInputSource.VIRTUAL_KEYBOARD,
            ),
            SpatialUiComponent(
                id = "result",
                type = SpatialUiComponentType.TEXT,
                bounds = SpatialUiBounds(0.05, 0.255, 0.90, 0.065),
                label = "Result",
                stateKey = "result",
            ),
            SpatialUiComponent(
                id = "error",
                type = SpatialUiComponentType.TEXT,
                bounds = SpatialUiBounds(0.05, 0.32, 0.90, 0.045),
                stateKey = "error",
            ),
        )

        val rows = listOf(
            listOf("7", "8", "9", "÷"),
            listOf("4", "5", "6", "×"),
            listOf("1", "2", "3", "−"),
            listOf("C", "0", ".", "+"),
            listOf("(", ")", "⌫", "="),
        )
        val xPositions = listOf(0.04, 0.275, 0.51, 0.745)
        rows.forEachIndexed { row, labels ->
            labels.forEachIndexed { column, label ->
                val action = when (label) {
                    "C" -> SpatialAppAction.ClearText("expression")
                    "⌫" -> SpatialAppAction.DeleteLastCharacter("expression")
                    "=" -> SpatialAppAction.EvaluateArithmetic("expression", "result", "error")
                    "−" -> SpatialAppAction.AppendText("expression", "-")
                    "÷" -> SpatialAppAction.AppendText("expression", "/")
                    "×" -> SpatialAppAction.AppendText("expression", "*")
                    else -> SpatialAppAction.AppendText("expression", label)
                }
                components += SpatialUiComponent(
                    id = "key_${row}_$column",
                    type = SpatialUiComponentType.BUTTON,
                    bounds = SpatialUiBounds(xPositions[column], 0.385 + row * 0.083, 0.215, 0.073),
                    label = label,
                    action = action,
                    acceptedInputs = touchAndHand,
                )
            }
        }
        return SpatialAppSpec(
            appId = "tip.calculator",
            name = "Calculator",
            surfaceWidthUnits = 0.42,
            surfaceHeightUnits = 0.64,
            requiredCapabilities = capabilities,
            initialState = mapOf("expression" to "", "result" to "0", "error" to ""),
            components = components,
        )
    }
}
