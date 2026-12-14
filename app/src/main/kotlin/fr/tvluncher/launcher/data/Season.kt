package fr.tvluncher.launcher.data

import java.time.LocalDate
import java.time.Month

/** The Christmas season: 1 December to Epiphany (6 January) included. */
object Season {

    fun isChristmas(date: LocalDate = LocalDate.now()): Boolean =
        date.month == Month.DECEMBER || (date.month == Month.JANUARY && date.dayOfMonth <= 6)

    /** The year whose December this season started in, so 3 January counts as last year's. */
    fun christmasYear(date: LocalDate = LocalDate.now()): Int =
        if (date.month == Month.JANUARY) date.year - 1 else date.year

    private val SEASONAL = setOf(ImageSource.CHRISTMAS.key, ImageSource.FIREPLACE.key)

    /**
     * Lights the fireplace once at the start of each season, and puts the
     * previous source back once it is over. A source the user picks during the
     * season is left alone.
     */
    fun apply(prefs: Prefs, date: LocalDate = LocalDate.now()) {
        if (isChristmas(date)) {
            val year = christmasYear(date)
            if (prefs.seasonApplied != year) {
                // Keep the source from before any seasonal switch, never a seasonal one.
                if (prefs.sourceBeforeSeason == null && prefs.imageSource !in SEASONAL) {
                    prefs.sourceBeforeSeason = prefs.imageSource
                }
                prefs.imageSource = ImageSource.FIREPLACE.key
                prefs.galleryStyle = true
                prefs.seasonApplied = year
            }
        } else {
            val before = prefs.sourceBeforeSeason ?: return
            if (prefs.imageSource in SEASONAL) prefs.imageSource = before
            prefs.sourceBeforeSeason = null
        }
    }
}
