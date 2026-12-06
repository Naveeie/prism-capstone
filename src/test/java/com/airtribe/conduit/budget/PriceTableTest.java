package com.airtribe.conduit.budget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

// Tests the cost math against the real price file.
class PriceTableTest {

    private final PriceTable prices = new PriceTable(new ObjectMapper(), "data/model_pricing.json");

    @Test
    void calculatesCostFromInputAndOutputTokens() {
        // alpha-small: $0.15 per million input tokens, $0.60 per million output tokens.
        // 1000 input tokens cost $0.00015, and 500 output tokens cost $0.0003.
        BigDecimal cost = prices.cost("alpha-small", 1000, 500);

        assertThat(cost).isEqualByComparingTo("0.00045");
    }

    @Test
    void zeroTokensCostNothing() {
        assertThat(prices.cost("beta-large", 0, 0)).isEqualByComparingTo("0");
    }

    @Test
    void rejectsAModelWithNoPrice() {
        assertThatThrownBy(() -> prices.cost("gpt-99", 10, 10))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No price configured");
    }
}
