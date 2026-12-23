package com.scenicface.gate.model;

import java.util.List;

/** List envelope used by enrollment, verification and audit list endpoints. */
public record ItemsResponse<T>(List<T> items) {
}
