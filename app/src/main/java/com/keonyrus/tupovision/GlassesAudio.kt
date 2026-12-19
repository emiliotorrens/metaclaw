package com.keonyrus.tupovision

/**
 * Picks the glasses among the Bluetooth headsets the phone offers for call audio. A car hands-free
 * kit or other earbuds can be connected at the same time, and the first one in Android's list is
 * not necessarily the glasses.
 */
object GlassesAudio {
  // Ray-Ban Meta, "RB Meta 0A1B", Oakley Meta and the Meta Ray-Ban Display all carry one of these.
  private val NAME = Regex("(?i)ray[\\s-]?ban|\\bmeta\\b|oakley")

  fun looksLikeGlasses(name: String): Boolean = NAME.containsMatchIn(name)

  /**
   * Index in [names] of the device to use, or -1 for none. A name that looks like the glasses wins;
   * with no such name, a single headset is used as before, and several are left alone so the car
   * never gets the call audio by mistake.
   */
  fun pick(names: List<String>): Int {
    if (names.isEmpty()) return -1
    val glasses = names.indexOfFirst { looksLikeGlasses(it) }
    if (glasses >= 0) return glasses
    return if (names.size == 1) 0 else -1
  }
}
