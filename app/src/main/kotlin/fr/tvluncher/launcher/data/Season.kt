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

    /**
     * Switches the gallery to Christmas images once at the start of each season,
     * and puts the previous source back once it is over. A source the user picks
     * during the season is left alone.
     */
    fun apply(prefs: Prefs, date: LocalDate = LocalDate.now()) {
        if (isChristmas(date)) {
            val year = christmasYear(date)
            if (prefs.seasonApplied != year) {
                prefs.sourceBeforeSeason = prefs.imageSource
                prefs.imageSource = ImageSource.CHRISTMAS.key
                prefs.seasonApplied = year
            }
        } else {
            val before = prefs.sourceBeforeSeason ?: return
            if (prefs.imageSource == ImageSource.CHRISTMAS.key) prefs.imageSource = before
            prefs.sourceBeforeSeason = null
        }
    }
}
