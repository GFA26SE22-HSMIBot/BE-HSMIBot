package com.hsmibot.media.api;

import com.hsmibot.media.service.MediaService;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import com.hsmibot.common.security.CurrentAccountResolver;

@RestController
@RequestMapping("/api/media")
public class MediaController {
    private final MediaService service;
    private final CurrentAccountResolver accounts;
    public MediaController(MediaService service, CurrentAccountResolver accounts) { this.service = service; this.accounts = accounts; }
    @GetMapping("/alert/{alertId}") public List<MediaResponse> byAlert(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long alertId) { return service.byAlert(accounts.resolve(p,h), alertId); }
    @GetMapping("/event/{eventId}") public List<MediaResponse> byEvent(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long eventId) { return service.byEvent(accounts.resolve(p,h), eventId); }
    @PostMapping public MediaResponse create(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long h, @Valid @RequestBody MediaRequest request) { return service.create(accounts.resolve(p,h), request); }
    @DeleteMapping("/{id}") public void delete(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long id) { service.delete(accounts.resolve(p,h), id); }
}
