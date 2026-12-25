package com.ridepool.matching;

/**
 * Standard base-32 geohash encoder. Nearby points share a prefix; precision 5 is a cell of about
 * 4.9 km x 4.9 km, used to route trips with nearby destinations to the same matching partition.
 */
public final class Geohash {

    private static final char[] BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz".toCharArray();

    private Geohash() {}

    public static String encode(double lat, double lng, int precision) {
        if (precision < 1 || precision > 12) throw new IllegalArgumentException("precision must be 1..12");
        double latMin = -90, latMax = 90, lngMin = -180, lngMax = 180;
        StringBuilder out = new StringBuilder(precision);
        boolean evenBit = true; // even bits encode longitude
        int bit = 0, ch = 0;
        while (out.length() < precision) {
            if (evenBit) {
                double mid = (lngMin + lngMax) / 2;
                if (lng >= mid) { ch = (ch << 1) | 1; lngMin = mid; } else { ch <<= 1; lngMax = mid; }
            } else {
                double mid = (latMin + latMax) / 2;
                if (lat >= mid) { ch = (ch << 1) | 1; latMin = mid; } else { ch <<= 1; latMax = mid; }
            }
            evenBit = !evenBit;
            if (++bit == 5) {
                out.append(BASE32[ch]);
                bit = 0;
                ch = 0;
            }
        }
        return out.toString();
    }
}
