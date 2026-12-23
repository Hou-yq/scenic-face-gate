package com.scenicface.gate.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.scenicface.gate.model.AuditAction;
import com.scenicface.gate.model.AuditLog;
import com.scenicface.gate.model.GateConfig;
import com.scenicface.gate.model.Mode;
import com.scenicface.gate.model.StateData;
import com.scenicface.gate.model.Thresholds;
import com.scenicface.gate.store.StateStore;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Global configuration and config-change audit.
 *
 * <p>PUT accepts a subset: mode and/or a partial thresholds object. The request is merged
 * with the current thresholds and the merged result is validated. Every successful PUT
 * increments version, sets updatedAt/updatedBy=admin and appends exactly one CONFIG_UPDATED
 * audit entry (even when the submitted values equal the current ones). Failed validation
 * leaves config, version and audits untouched.</p>
 */
@Service
public class ConfigService {

    private static final int MAX_LIMIT = 500;
    private static final Set<String> TOP_LEVEL_FIELDS = Set.of("mode", "thresholds");
    private static final Set<String> THRESHOLD_FIELDS = Set.of(
            "oneToOneAccept", "oneToOneReview", "oneToNAccept", "oneToNReview", "oneToNMargin");

    private final StateStore store;

    public ConfigService(StateStore store) {
        this.store = store;
    }

    public GateConfig getConfig() {
        return store.read(() -> store.state().getConfig());
    }

    /** PUT /api/admin/config. body must be a JSON object; null/empty bodies are invalid. */
    public GateConfig updateConfig(JsonNode body) {
        return store.transaction(() -> updateLocked(body));
    }

    private GateConfig updateLocked(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw ApiException.validation("请求体必须是 JSON 对象");
        }
        Iterator<Map.Entry<String, JsonNode>> fields = body.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (!TOP_LEVEL_FIELDS.contains(field.getKey())) {
                throw ApiException.validation("不支持的字段：" + field.getKey());
            }
            if (field.getValue() == null || field.getValue().isNull()) {
                throw ApiException.validation("字段 " + field.getKey() + " 不能为 null");
            }
        }
        boolean hasMode = body.has("mode");
        boolean hasThresholds = body.has("thresholds");
        if (!hasMode && !hasThresholds) {
            throw ApiException.validation("请求体至少需要包含 mode 或 thresholds");
        }

        GateConfig old = store.state().getConfig();
        Mode newMode = old.mode();
        if (hasMode) {
            JsonNode modeNode = body.get("mode");
            if (!modeNode.isTextual()) {
                throw ApiException.validation("mode 必须是 ONE_TO_ONE、ONE_TO_N 或 AUTO");
            }
            try {
                newMode = Mode.valueOf(modeNode.textValue());
            } catch (IllegalArgumentException e) {
                throw ApiException.validation("mode 必须是 ONE_TO_ONE、ONE_TO_N 或 AUTO");
            }
        }

        Thresholds oldThresholds = old.thresholds();
        Thresholds newThresholds = oldThresholds;
        if (hasThresholds) {
            JsonNode thresholdsNode = body.get("thresholds");
            if (!thresholdsNode.isObject()) {
                throw ApiException.validation("thresholds 必须是对象");
            }
            if (thresholdsNode.isEmpty()) {
                throw ApiException.validation("thresholds 不能为空对象");
            }
            double oneToOneAccept = oldThresholds.oneToOneAccept();
            double oneToOneReview = oldThresholds.oneToOneReview();
            double oneToNAccept = oldThresholds.oneToNAccept();
            double oneToNReview = oldThresholds.oneToNReview();
            double oneToNMargin = oldThresholds.oneToNMargin();

            Iterator<Map.Entry<String, JsonNode>> thresholdFields = thresholdsNode.fields();
            while (thresholdFields.hasNext()) {
                Map.Entry<String, JsonNode> field = thresholdFields.next();
                String name = field.getKey();
                if (!THRESHOLD_FIELDS.contains(name)) {
                    throw ApiException.validation("不支持的阈值字段：" + name);
                }
                JsonNode value = field.getValue();
                if (value == null || value.isNull() || !value.isNumber()) {
                    throw ApiException.validation("阈值 " + name + " 必须是 0 到 1 之间的数字");
                }
                double number = value.doubleValue();
                if (!Double.isFinite(number)) {
                    throw ApiException.validation("阈值 " + name + " 必须是 0 到 1 之间的数字");
                }
                switch (name) {
                    case "oneToOneAccept" -> oneToOneAccept = number;
                    case "oneToOneReview" -> oneToOneReview = number;
                    case "oneToNAccept" -> oneToNAccept = number;
                    case "oneToNReview" -> oneToNReview = number;
                    case "oneToNMargin" -> oneToNMargin = number;
                    default -> throw ApiException.validation("不支持的阈值字段：" + name);
                }
            }
            newThresholds = new Thresholds(oneToOneAccept, oneToOneReview, oneToNAccept, oneToNReview, oneToNMargin);
        }

        validateThresholds(newThresholds);

        Instant now = Instant.now();
        String auditMessage = buildAuditMessage(old, newMode, newThresholds);
        GateConfig updated = new GateConfig(newMode, newThresholds, old.version() + 1, now, "admin");
        AuditLog audit = new AuditLog("aud_" + randomId(), now, AuditAction.CONFIG_UPDATED, auditMessage);

        StateData state = store.state();
        state.setConfig(updated);
        state.getAudits().add(audit);
        store.save();
        return updated;
    }

    private static void validateThresholds(Thresholds t) {
        double[] values = {
                t.oneToOneAccept(), t.oneToOneReview(), t.oneToNAccept(), t.oneToNReview(), t.oneToNMargin()
        };
        for (double value : values) {
            if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
                throw invalidThresholds();
            }
        }
        if (t.oneToOneReview() > t.oneToOneAccept()
                || t.oneToNReview() > t.oneToNAccept()
                || t.oneToNMargin() <= 0.0) {
            throw invalidThresholds();
        }
    }

    private static ApiException invalidThresholds() {
        return ApiException.validation("阈值不合法：必须满足 0 ≤ review ≤ accept ≤ 1，且 0 < margin ≤ 1");
    }

    private static String buildAuditMessage(GateConfig old, Mode newMode, Thresholds nt) {
        List<String> parts = new ArrayList<>();
        if (old.mode() != newMode) {
            parts.add("模式由 " + old.mode() + " 切换为 " + newMode);
        }
        Thresholds ot = old.thresholds();
        List<String> changes = new ArrayList<>();
        if (Double.compare(ot.oneToOneAccept(), nt.oneToOneAccept()) != 0) {
            changes.add("oneToOneAccept " + ot.oneToOneAccept() + " → " + nt.oneToOneAccept());
        }
        if (Double.compare(ot.oneToOneReview(), nt.oneToOneReview()) != 0) {
            changes.add("oneToOneReview " + ot.oneToOneReview() + " → " + nt.oneToOneReview());
        }
        if (Double.compare(ot.oneToNAccept(), nt.oneToNAccept()) != 0) {
            changes.add("oneToNAccept " + ot.oneToNAccept() + " → " + nt.oneToNAccept());
        }
        if (Double.compare(ot.oneToNReview(), nt.oneToNReview()) != 0) {
            changes.add("oneToNReview " + ot.oneToNReview() + " → " + nt.oneToNReview());
        }
        if (Double.compare(ot.oneToNMargin(), nt.oneToNMargin()) != 0) {
            changes.add("oneToNMargin " + ot.oneToNMargin() + " → " + nt.oneToNMargin());
        }
        if (!changes.isEmpty()) {
            parts.add("阈值已更新：" + String.join("；", changes));
        }
        if (parts.isEmpty()) {
            parts.add("配置已更新（无实际变化）");
        }
        return String.join("；", parts);
    }

    /** GET /api/admin/audit?limit=50: newest first; limit must be 1..500. */
    public List<AuditLog> listAudits(int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw ApiException.validation("limit 必须是 1..500 的整数");
        }
        return store.read(() -> {
            StateData state = store.state();
            List<AuditLog> sorted = new ArrayList<>(state.getAudits());
            Collections.reverse(sorted);
            sorted.sort(Comparator.comparing(AuditLog::at).reversed());
            int end = Math.min(limit, sorted.size());
            return new ArrayList<>(sorted.subList(0, end));
        });
    }

    private static String randomId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
