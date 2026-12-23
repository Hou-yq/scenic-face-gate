package com.scenicface.gate;

import com.scenicface.gate.model.Decision;
import com.scenicface.gate.model.Mode;
import com.scenicface.gate.model.ReasonCode;
import com.scenicface.gate.model.Thresholds;
import com.scenicface.gate.service.DecisionEngine;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class DecisionEngineTest {

    private final Thresholds t = Thresholds.defaults();

    @Test
    void resolvesEffectiveModeForEveryConfiguredMode() {
        assertThat(DecisionEngine.resolveEffectiveMode(Mode.ONE_TO_ONE, null)).isEqualTo(Mode.ONE_TO_ONE);
        assertThat(DecisionEngine.resolveEffectiveMode(Mode.ONE_TO_ONE, "T-1")).isEqualTo(Mode.ONE_TO_ONE);
        assertThat(DecisionEngine.resolveEffectiveMode(Mode.ONE_TO_N, "T-1")).isEqualTo(Mode.ONE_TO_N);
        assertThat(DecisionEngine.resolveEffectiveMode(Mode.ONE_TO_N, null)).isEqualTo(Mode.ONE_TO_N);
        assertThat(DecisionEngine.resolveEffectiveMode(Mode.AUTO, "T-1")).isEqualTo(Mode.ONE_TO_ONE);
        assertThat(DecisionEngine.resolveEffectiveMode(Mode.AUTO, null)).isEqualTo(Mode.ONE_TO_N);
        assertThat(DecisionEngine.resolveEffectiveMode(Mode.AUTO, "   ")).isEqualTo(Mode.ONE_TO_N);
    }

    @Test
    void cosineFollowsDotOverNormProductFormula() {
        assertThat(DecisionEngine.cosine(new float[]{1f, 0f}, new float[]{1f, 0f})).isEqualTo(1.0);
        assertThat(DecisionEngine.cosine(new float[]{1f, 0f}, new float[]{0f, 1f})).isCloseTo(0.0, within(1e-9));
        assertThat(DecisionEngine.cosine(new float[]{1f, 0f}, new float[]{-1f, 0f})).isEqualTo(-1.0);
        assertThat(DecisionEngine.cosine(new float[]{1f, 0f}, new float[]{0.6f, 0.8f}))
                .isCloseTo(0.6, within(1e-6));
        assertThat(DecisionEngine.cosine(new float[]{2f, 0f}, new float[]{3f, 4f})).isCloseTo(0.6, within(1e-6));
    }

    @Test
    void zeroVectorNeverMatchesAndInvalidEmbeddingsAreRejected() {
        assertThat(DecisionEngine.cosine(new float[]{0f, 0f}, new float[]{1f, 0f})).isEqualTo(0.0);
        assertThat(DecisionEngine.cosine(new float[]{1f, 0f}, new float[]{0f, 0f})).isEqualTo(0.0);
        assertThat(DecisionEngine.cosine(new float[]{0f, 0f}, new float[]{0f, 0f})).isEqualTo(0.0);

        assertThatThrownBy(() -> DecisionEngine.cosine(null, new float[]{1f}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DecisionEngine.cosine(new float[]{1f}, new float[]{1f, 2f}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DecisionEngine.cosine(new float[]{Float.NaN}, new float[]{1f}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DecisionEngine.cosine(new float[]{Float.POSITIVE_INFINITY}, new float[]{1f}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DecisionEngine.cosine(new float[0], new float[0]))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void oneToOneUsesInclusiveAcceptAndReviewBoundaries() {
        assertThat(DecisionEngine.decideOneToOne(t.oneToOneAccept(), t).decision()).isEqualTo(Decision.PASS);
        assertThat(DecisionEngine.decideOneToOne(t.oneToOneAccept(), t).reasonCode()).isEqualTo(ReasonCode.MATCH);
        assertThat(DecisionEngine.decideOneToOne(0.399999, t).decision()).isEqualTo(Decision.MANUAL_REVIEW);
        assertThat(DecisionEngine.decideOneToOne(0.399999, t).reasonCode()).isEqualTo(ReasonCode.REVIEW_BAND);
        assertThat(DecisionEngine.decideOneToOne(t.oneToOneReview(), t).decision()).isEqualTo(Decision.MANUAL_REVIEW);
        assertThat(DecisionEngine.decideOneToOne(0.299999, t).decision()).isEqualTo(Decision.REJECT);
        assertThat(DecisionEngine.decideOneToOne(0.299999, t).reasonCode()).isEqualTo(ReasonCode.NO_MATCH);
        assertThat(DecisionEngine.decideOneToOne(-0.5, t).decision()).isEqualTo(Decision.REJECT);
    }

    @Test
    void oneToNAppliesAcceptReviewAndMarginRules() {
        // best >= accept and only candidate => PASS
        DecisionEngine.DecisionResult onlyOne = DecisionEngine.decideOneToN(0.50, null, t);
        assertThat(onlyOne.decision()).isEqualTo(Decision.PASS);
        assertThat(onlyOne.reasonCode()).isEqualTo(ReasonCode.MATCH);

        // best >= accept with a clear second candidate => PASS
        assertThat(DecisionEngine.decideOneToN(0.70, 0.50, t).decision()).isEqualTo(Decision.PASS);

        // best >= accept but margin below 0.08 => MANUAL_REVIEW / MARGIN_TOO_SMALL
        DecisionEngine.DecisionResult close = DecisionEngine.decideOneToN(0.60, 0.55, t);
        assertThat(close.decision()).isEqualTo(Decision.MANUAL_REVIEW);
        assertThat(close.reasonCode()).isEqualTo(ReasonCode.MARGIN_TOO_SMALL);

        // exact tie => margin 0 < 0.08 => MANUAL_REVIEW / MARGIN_TOO_SMALL
        assertThat(DecisionEngine.decideOneToN(0.80, 0.80, t).reasonCode()).isEqualTo(ReasonCode.MARGIN_TOO_SMALL);

        // best in [review, accept) => MANUAL_REVIEW / REVIEW_BAND
        DecisionEngine.DecisionResult band = DecisionEngine.decideOneToN(0.45, 0.40, t);
        assertThat(band.decision()).isEqualTo(Decision.MANUAL_REVIEW);
        assertThat(band.reasonCode()).isEqualTo(ReasonCode.REVIEW_BAND);
        assertThat(DecisionEngine.decideOneToN(t.oneToNAccept() - 0.000001, null, t).reasonCode())
                .isEqualTo(ReasonCode.REVIEW_BAND);

        // best < review => REJECT / NO_MATCH
        DecisionEngine.DecisionResult below = DecisionEngine.decideOneToN(0.349999, 0.1, t);
        assertThat(below.decision()).isEqualTo(Decision.REJECT);
        assertThat(below.reasonCode()).isEqualTo(ReasonCode.NO_MATCH);
    }

    @Test
    void everyReasonCodeHasANonBlankOperatorMessage() {
        for (ReasonCode code : ReasonCode.values()) {
            assertThat(DecisionEngine.messageFor(code)).isNotBlank();
        }
    }
}
