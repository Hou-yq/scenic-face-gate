package com.scenicface.gate.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OFIQ details for a quality report (present only when the OFIQ provider assessed the image).
 * componentScores is the OFIQ scalar list in CSV column order, keyed by measure name without
 * the .scalar suffix (includes UnifiedQualityScore; its scalar is also exposed as
 * unifiedQualityScore). Scalars are 0..100 higher-is-better, -1 means FailureToAssess.
 * unifiedQualityScore is null when the unified scalar is -1/invalid. failed lists the measures
 * whose scalar was not assessable.
 *
 * <p>{@code version} is an alias of libraryVersion (the running OFIQ library version reported
 * by the sample app), kept so API consumers can read either name.</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OfiqDetails(
        String libraryVersion,
        Double unifiedQualityScore,
        Map<String, Double> componentScores,
        long assessmentTimeMs,
        List<String> failed
) {

    public OfiqDetails {
        componentScores = Collections.unmodifiableMap(new LinkedHashMap<>(
                componentScores == null ? Map.of() : componentScores));
        failed = List.copyOf(failed == null ? new ArrayList<>() : failed);
    }

    @JsonProperty("version")
    public String version() {
        return libraryVersion;
    }
}
