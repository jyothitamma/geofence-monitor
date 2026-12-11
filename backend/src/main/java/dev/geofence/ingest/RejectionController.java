package dev.geofence.ingest;

import dev.geofence.common.Limits;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** SUPERVISOR only (see SecurityConfig), because a raw line can hold anything the upstream sent. */
@RestController
public class RejectionController {

    private final RejectionQueryService service;

    public RejectionController(RejectionQueryService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/rejections")
    public RejectionQueryService.Page list(@RequestParam(required = false) String code,
                                           @RequestParam(required = false) Integer limit,
                                           @RequestParam(required = false) String cursor) {
        return service.list(code, Limits.check(limit, 100, 500), cursor);
    }
}
