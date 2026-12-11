package dev.geofence.asset;

import dev.geofence.common.Limits;
import dev.geofence.common.Times;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/assets")
public class AssetController {

    private final AssetQueryService service;

    public AssetController(AssetQueryService service) {
        this.service = service;
    }

    @GetMapping
    public AssetQueryService.Page<AssetView> inBox(@RequestParam String bbox, @RequestParam(required = false) Integer limit) {
        return service.inBox(BBox.parse(bbox), Limits.check(limit, 1000, 5000));
    }

    @GetMapping("/{assetId}")
    public AssetView get(@PathVariable String assetId) {
        return service.get(assetId);
    }

    @GetMapping("/{assetId}/track")
    public AssetQueryService.Page<TrackPoint> track(@PathVariable String assetId,
                                                    @RequestParam(required = false) String from,
                                                    @RequestParam(required = false) String to,
                                                    @RequestParam(required = false) String sourceType,
                                                    @RequestParam(required = false) Integer limit) {
        return service.track(assetId, Times.parseQueryParam("from", from), Times.parseQueryParam("to", to),
                sourceType, Limits.check(limit, 500, 5000));
    }
}
