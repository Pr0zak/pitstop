package com.pitstop.domain

/** Which top-down drawing Home shows for a vehicle. */
enum class CarArt {
    /** Honda Pilot of the 2016 to 2022 body style. */
    Pilot2016,

    /** Every other vehicle: a plain outline. */
    Generic,
    ;

    companion object {
        /** Null when nothing about the vehicle is known yet, so the caller can fall back to its cached name. */
        fun of(make: String?, model: String?, year: Int?): CarArt? = when {
            make.isNullOrBlank() && model.isNullOrBlank() -> null
            make.orEmpty().trim().equals("honda", ignoreCase = true) &&
                model.orEmpty().contains("pilot", ignoreCase = true) &&
                (year == null || year in 2016..2022) -> Pilot2016
            else -> Generic
        }

        /** From the display name alone, for the moment before the vehicle record has loaded. */
        fun ofName(name: String?): CarArt =
            if (name != null && name.contains("honda pilot", ignoreCase = true)) Pilot2016 else Generic
    }
}
