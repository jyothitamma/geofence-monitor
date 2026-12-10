package dev.geofence.alert;

import dev.geofence.common.ApiException;
import dev.geofence.common.Limits;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/alerts")
public class AlertController {

    public record ResolveRequest(String note) {}

    private final AlertQueryService queries;
    private final AlertCommandService commands;

    public AlertController(AlertQueryService queries, AlertCommandService commands) {
        this.queries = queries;
        this.commands = commands;
    }

    @GetMapping
    public AlertQueryService.Page list(@RequestParam(required = false) String status,
                                       @RequestParam(required = false) String assetId,
                                       @RequestParam(required = false) String zoneId,
                                       @RequestParam(required = false) Integer limit,
                                       @RequestParam(required = false) String cursor) {
        return queries.list(status, assetId, zoneId, Limits.check(limit, 100, 500), cursor);
    }

    @GetMapping("/{alertId}")
    public AlertView get(@PathVariable String alertId) {
        return queries.get(id(alertId));
    }

    @GetMapping("/{alertId}/audit")
    public Map<String, List<AlertQueryService.AuditEntry>> audit(@PathVariable String alertId) {
        return Map.of("items", queries.audit(id(alertId)));
    }

    @PostMapping("/{alertId}/claim")
    public AlertView claim(@PathVariable String alertId, @AuthenticationPrincipal Jwt jwt) {
        return commands.claim(id(alertId), jwt.getSubject());
    }

    @PostMapping("/{alertId}/release")
    public AlertView release(@PathVariable String alertId, @AuthenticationPrincipal Jwt jwt) {
        return commands.release(id(alertId), jwt.getSubject(), isSupervisor(jwt));
    }

    @PostMapping("/{alertId}/resolve")
    public AlertView resolve(@PathVariable String alertId, @RequestBody(required = false) ResolveRequest body,
                             @AuthenticationPrincipal Jwt jwt) {
        return commands.resolve(id(alertId), jwt.getSubject(), isSupervisor(jwt), body == null ? null : body.note());
    }

    private static boolean isSupervisor(Jwt jwt) {
        return "SUPERVISOR".equals(jwt.getClaimAsString("role"));
    }

    /** Alert ids are numbers; anything else cannot exist. */
    private static long id(String alertId) {
        try {
            return Long.parseLong(alertId);
        } catch (NumberFormatException e) {
            throw ApiException.notFound("no alert " + alertId);
        }
    }
}
