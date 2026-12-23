package com.scenicface.gate.model;

/** Gate decision. Only PASS may open the gate; MANUAL_REVIEW is handed to a human. */
public enum Decision {
    PASS,
    REJECT,
    MANUAL_REVIEW
}
