package com.fiedlervickery.analyzer;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.logging.Logger;

/**
 * Sunset for the site, calculated with the standard sunrise equation (good to a few minutes).
 * Without a usable LATITUDE and LONGITUDE there is no sunset.
 */
public class SunsetCalculator {

    private static final double JULIAN_DATE_UNIX_EPOCH = 2440587.5;
    private static final double JULIAN_DATE_J2000      = 2451545.0;
    private static final double SECONDS_PER_DAY        = 86400.0;
    // The sun's center at sunset, allowing for its radius and refraction
    private static final double SUNSET_ELEVATION       = -0.833;
    private static final double EARTH_TILT             = 23.4397;
    private static final double PERIHELION             = 102.9372;

    private final Double latitude;
    private final Double longitude;   // East is positive

    public SunsetCalculator(Double latitude, Double longitude) {
        this.latitude  = latitude;
        this.longitude = longitude;
    }

    /** Reads LATITUDE and LONGITUDE, in decimal degrees with north and east positive. */
    public static SunsetCalculator fromEnvironment() {
        Logger logger    = Logger.getLogger("com.fiedlervickery.SolarServer.analyzer");
        Double latitude  = parse(System.getenv("LATITUDE"), 90.0);
        Double longitude = parse(System.getenv("LONGITUDE"), 180.0);
        if (latitude == null || longitude == null) {
            logger.info("LATITUDE and LONGITUDE not set or not valid - sunset will not be calculated");
            return new SunsetCalculator(null, null);
        }
        return new SunsetCalculator(latitude, longitude);
    }

    private static Double parse(String value, double limit) {
        if (value == null || value.isBlank()) return null;
        try {
            double degrees = Double.parseDouble(value.trim());
            return Math.abs(degrees) <= limit ? degrees : null;
        } catch (NumberFormatException _) {
            return null;
        }
    }

    /** Empty if the location isn't known, or the sun doesn't set that day. */
    public Optional<Instant> sunset(LocalDate date) {
        if (latitude == null || longitude == null) return Optional.empty();

        double day       = date.toEpochDay() - LocalDate.of(2000, 1, 1).toEpochDay();
        double solarNoon = day - longitude / 360.0;
        double anomaly   = Math.toRadians((357.5291 + 0.98560028 * solarNoon) % 360.0);
        double center    = 1.9148 * Math.sin(anomaly) + 0.0200 * Math.sin(2 * anomaly) + 0.0003 * Math.sin(3 * anomaly);
        double ecliptic  = Math.toRadians((Math.toDegrees(anomaly) + center + 180.0 + PERIHELION) % 360.0);
        double transit   = JULIAN_DATE_J2000 + solarNoon + 0.0053 * Math.sin(anomaly) - 0.0069 * Math.sin(2 * ecliptic);

        double sinDeclination = Math.sin(ecliptic) * Math.sin(Math.toRadians(EARTH_TILT));
        double cosDeclination = Math.cos(Math.asin(sinDeclination));
        double phi            = Math.toRadians(latitude);
        double cosHourAngle   = (Math.sin(Math.toRadians(SUNSET_ELEVATION)) - Math.sin(phi) * sinDeclination)
                                    / (Math.cos(phi) * cosDeclination);
        if (Math.abs(cosHourAngle) > 1.0) return Optional.empty();

        double julianSunset = transit + Math.toDegrees(Math.acos(cosHourAngle)) / 360.0;
        return Optional.of(Instant.ofEpochSecond(Math.round((julianSunset - JULIAN_DATE_UNIX_EPOCH) * SECONDS_PER_DAY)));
    }
}
