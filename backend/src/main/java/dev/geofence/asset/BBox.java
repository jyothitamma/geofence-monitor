package dev.geofence.asset;

import dev.geofence.common.ApiException;

/** minLon,minLat,maxLon,maxLat (RFC 7946 section 5). minLon greater than maxLon crosses the 180 degree meridian. */
public record BBox(double minLon, double minLat, double maxLon, double maxLat) {

    public boolean crossesAntimeridian() {
        return minLon > maxLon;
    }

    public static BBox parse(String text) {
        String[] parts = text == null ? new String[0] : text.split(",", -1);
        if (parts.length != 4) throw ApiException.validation("bbox must be minLon,minLat,maxLon,maxLat");
        double[] v = new double[4];
        for (int i = 0; i < 4; i++) {
            try {
                v[i] = Double.parseDouble(parts[i].trim());
            } catch (NumberFormatException e) {
                throw ApiException.validation("bbox must contain four numbers");
            }
            if (!Double.isFinite(v[i])) throw ApiException.validation("bbox must contain four finite numbers");
        }
        if (v[0] < -180 || v[0] > 180 || v[2] < -180 || v[2] > 180) throw ApiException.validation("bbox longitude out of range");
        if (v[1] < -90 || v[1] > 90 || v[3] < -90 || v[3] > 90) throw ApiException.validation("bbox latitude out of range");
        if (v[1] > v[3]) throw ApiException.validation("bbox minLat must not be greater than maxLat");
        return new BBox(v[0], v[1], v[2], v[3]);
    }
}
