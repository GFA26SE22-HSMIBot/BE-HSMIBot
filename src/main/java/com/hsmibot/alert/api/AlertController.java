package com.hsmibot.alert.api;

import com.hsmibot.alert.service.AlertService;
import org.springframework.data.domain.*;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;
import java.time.LocalDateTime;
import com.hsmibot.common.security.CurrentAccountResolver;

@RestController
@RequestMapping("/api")
public class AlertController {
    private final AlertService service;
    private final CurrentAccountResolver accounts;
    public AlertController(AlertService service, CurrentAccountResolver accounts) { this.service = service; this.accounts = accounts; }
    @GetMapping("/alerts") public Page<AlertResponse> list(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long header,
            @RequestParam(required=false) String type, @RequestParam(required=false) String severity, @RequestParam(required=false) String status,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required=false) Boolean unread, @PageableDefault(sort="createdAt", direction=Sort.Direction.DESC) Pageable page) {
        return service.list(accounts.resolve(p, header), type, severity, status, from, to, unread, page);
    }
    @GetMapping("/alerts/{id}") public AlertResponse get(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long header, @PathVariable Long id) { return service.get(accounts.resolve(p, header), id); }
    @PutMapping("/alerts/{id}/read") public AlertResponse read(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long header, @PathVariable Long id) { return service.markRead(accounts.resolve(p, header), id, true); }
    @DeleteMapping("/alerts/{id}/read") public ResponseEntity<AlertResponse> unread(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long header, @PathVariable Long id) { return ResponseEntity.ok(service.markRead(accounts.resolve(p, header), id, false)); }
    @GetMapping("/notifications") public Page<NotificationResponse> history(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long header,
            @RequestParam(required=false) String status, @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime to, @PageableDefault(sort="sentAt", direction=Sort.Direction.DESC) Pageable page) {
        return service.history(accounts.resolve(p, header), status, from, to, page);
    }
}
