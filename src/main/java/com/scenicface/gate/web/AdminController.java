package com.scenicface.gate.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.scenicface.gate.model.AuditLog;
import com.scenicface.gate.model.GateConfig;
import com.scenicface.gate.model.ItemsResponse;
import com.scenicface.gate.service.ConfigService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final ConfigService configService;

    public AdminController(ConfigService configService) {
        this.configService = configService;
    }

    @GetMapping("/config")
    public GateConfig getConfig() {
        return configService.getConfig();
    }

    @PutMapping("/config")
    public GateConfig updateConfig(@RequestBody(required = false) JsonNode body) {
        return configService.updateConfig(body);
    }

    @GetMapping("/audit")
    public ItemsResponse<AuditLog> audit(
            @RequestParam(value = "limit", required = false) String limit) {
        List<AuditLog> items = configService.listAudits(RequestLimits.parse(limit));
        return new ItemsResponse<>(items);
    }
}
