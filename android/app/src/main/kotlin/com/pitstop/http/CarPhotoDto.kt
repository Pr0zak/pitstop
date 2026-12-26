package com.pitstop.http

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * GET /vehicles/{id}/photo/layout: where things are in the vehicle's photo.
 * Fractions of its width (x) and height (y); an ellipse is centre x, centre
 * y, radius x, radius y. 404 = this vehicle has no photo.
 */
@Serializable
data class CarPhotoLayoutDto(
    @SerialName("version") val version: String = "",
    /** "left" | "right": the way the car points, which is also the side that shows. */
    @SerialName("faces") val faces: String = "left",
    @SerialName("front") val front: CarPhotoWheelDto,
    @SerialName("rear") val rear: CarPhotoWheelDto,
    /** The visible part of the far front tire; empty = hidden. */
    @SerialName("far_front") val farFront: List<List<Float>> = emptyList(),
    @SerialName("hood") val hood: List<Float>,
) {
    /** Every list has the numbers drawing needs. */
    val valid: Boolean
        get() = listOf(front.tread, front.rim, rear.tread, rear.rim).all { it.size == 4 } &&
            hood.size == 2 && farFront.all { it.size == 2 }
}

@Serializable
data class CarPhotoWheelDto(
    @SerialName("tread") val tread: List<Float>,
    @SerialName("rim") val rim: List<Float>,
)
