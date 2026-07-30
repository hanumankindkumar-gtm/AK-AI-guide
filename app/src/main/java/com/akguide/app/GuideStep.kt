package com.akguide.app

import com.google.gson.annotations.SerializedName

/**
 * Represents a single step returned by the AI guide.
 *
 * @param instruction Human-readable instruction (e.g. "Tap the Wi-Fi icon")
 * @param targetX X coordinate of the highlight center
 * @param targetY Y coordinate of the highlight center
 * @param targetBounds [left, top, right, bottom] of the target element
 * @param done True if the task is complete
 */
data class GuideStep(
    val instruction: String = "",
    @SerializedName("target_x")
    val targetX: Int = 0,
    @SerializedName("target_y")
    val targetY: Int = 0,
    @SerializedName("target_bounds")
    val targetBounds: List<Int> = listOf(0, 0, 0, 0),
    val done: Boolean = false
)

/**
 * Represents a visible clickable node on screen.
 */
data class ScreenNode(
    val text: String = "",
    @SerializedName("content_description")
    val contentDescription: String = "",
    @SerializedName("class_name")
    val className: String = "",
    val clickable: Boolean = false,
    val bounds: List<Int> = listOf(0, 0, 0, 0),
    @SerializedName("package_name")
    val packageName: String = ""
)

/**
 * Full screen context snapshot.
 */
data class ScreenContext(
    @SerializedName("package_name")
    val packageName: String = "",
    val nodes: List<ScreenNode> = emptyList()
)
