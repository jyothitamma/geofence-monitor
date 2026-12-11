package dev.geofence.zone;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Extra endpoints for the console (the contract allows additions). */
@RestController
public class ZoneController {

    private final ZoneQueryService service;

    public ZoneController(ZoneQueryService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/zones")
    public JsonNode zones() {
        return service.zones();
    }

    @GetMapping("/api/v1/zones/occupancy")
    public List<ZoneQueryService.Occupancy> occupancy() {
        return service.occupancy();
    }
}
