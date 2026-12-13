package org.piarsenal.wallpaperd.data

/** Which image shapes to accept when "reject wallpapers that don't fit" is on. */
enum class WallOrientation { ANY, LANDSCAPE, PORTRAIT }

/** How an image is fitted to the screen. FILL = scale + center-crop, FIT = whole image, letterboxed. */
enum class FitMode { FILL, FIT }
