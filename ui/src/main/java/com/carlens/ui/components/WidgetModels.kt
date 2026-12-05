package com.carlens.ui.components

enum class WidgetSize(
    val label: String,
    val gridCells: String,
    val description: String,
) {
    COMPACT(
        label = "Compact",
        gridCells = "2×2",
        description = "Odometer, next service alert, and 1-tap Add Fuel"
    ),
    MEDIUM(
        label = "Standard",
        gridCells = "4×2",
        description = "Fuel economy (km/L), monthly spend, next due item, plus Add Fuel & Log km"
    ),
    LARGE(
        label = "Dashboard",
        gridCells = "4×3",
        description = "Full overview: monthly RM, km/L, RM/km, service & renewal alerts, and 3 quick actions"
    )
}

enum class WidgetAction {
    ADD_FUEL,
    UPDATE_MILEAGE,
    ADD_EXPENSE,
    OPEN_HOME,
    OPEN_FUEL,
    OPEN_CARE,
    OPEN_COSTS,
    OPEN_GARAGE
}
