package dev.geofence.zone;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Extra endpoints for the console (the contract allows additions). Zones are reference data: 12 rows. */
@RestController
public class ZoneController {

    public record Occupancy(String zoneId, String name, String zoneClass, List<String> assetIds, boolean truncated) {}

    private static final int MAX_ASSETS_PER_ZONE = 500;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public ZoneController(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** The normalised zones as a GeoJSON FeatureCollection (Z-08 already split at 180 degrees). */
    @GetMapping("/api/v1/zones")
    @Transactional(readOnly = true)
    public JsonNode zones() {
        ObjectNode fc = mapper.createObjectNode().put("type", "FeatureCollection");
        ArrayNode features = fc.putArray("features");
        jdbc.query("SELECT zone_id, name, zone_class, ST_AsGeoJSON(geom, 6) FROM zone ORDER BY zone_id LIMIT 1000", rs -> {
            ObjectNode f = features.addObject().put("type", "Feature");
            f.putObject("properties").put("zoneId", rs.getString(1)).put("name", rs.getString(2))
                    .put("class", rs.getString(3));
            try {
                f.set("geometry", mapper.readTree(rs.getString(4)));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        return fc;
    }

    /** Which assets are inside which zone right now: the non-map view required for accessibility. */
    @GetMapping("/api/v1/zones/occupancy")
    @Transactional(readOnly = true)
    public List<Occupancy> occupancy() {
        Map<String, Occupancy> result = new LinkedHashMap<>();
        jdbc.query("SELECT zone_id, name, zone_class FROM zone ORDER BY zone_id LIMIT 1000", rs -> {
            result.put(rs.getString(1), new Occupancy(rs.getString(1), rs.getString(2), rs.getString(3),
                    new ArrayList<>(), false));
        });
        jdbc.query("""
                SELECT z.zone_id, x.asset_id, x.n FROM zone z
                CROSS JOIN LATERAL (
                    SELECT a.asset_id, count(*) OVER () AS n FROM asset a
                    WHERE ST_Covers(z.geom, a.geom) ORDER BY a.asset_id LIMIT ?) x
                ORDER BY z.zone_id, x.asset_id""", rs -> {
            Occupancy o = result.get(rs.getString(1));
            o.assetIds().add(rs.getString(2));
        }, MAX_ASSETS_PER_ZONE + 1);
        List<Occupancy> out = new ArrayList<>();
        for (Occupancy o : result.values()) {
            boolean truncated = o.assetIds().size() > MAX_ASSETS_PER_ZONE;
            List<String> ids = truncated ? o.assetIds().subList(0, MAX_ASSETS_PER_ZONE) : o.assetIds();
            out.add(new Occupancy(o.zoneId(), o.name(), o.zoneClass(), List.copyOf(ids), truncated));
        }
        return out;
    }
}
