package com.airtribe.conduit.budget;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// Knows the price of each model and turns token counts into dollars.
// Prices come from data/model_pricing.json, and are quoted per one million tokens.
@Component
public class PriceTable {

    private static final BigDecimal ONE_MILLION = BigDecimal.valueOf(1_000_000);

    // The price of one model: dollars per million input tokens and per million output tokens.
    private record Price(BigDecimal inputPer1M, BigDecimal outputPer1M) {
    }

    private final Map<String, Price> prices;

    public PriceTable(ObjectMapper mapper, @Value("${conduit.pricing-file}") String pricingFile) {
        this.prices = load(mapper, Path.of(pricingFile));
    }

    // Returns the cost in dollars of one request with these token counts.
    // BigDecimal keeps exact decimal values, which matters when costs are tiny and add up over time.
    public BigDecimal cost(String model, int promptTokens, int completionTokens) {
        Price price = prices.get(model);
        if (price == null) {
            throw new IllegalArgumentException("No price configured for model: " + model);
        }
        BigDecimal input = price.inputPer1M().multiply(BigDecimal.valueOf(promptTokens));
        BigDecimal output = price.outputPer1M().multiply(BigDecimal.valueOf(completionTokens));
        return input.add(output).divide(ONE_MILLION);
    }

    // Reads the price file. Entries that are not price objects, such as the "_comment" line, are skipped.
    private static Map<String, Price> load(ObjectMapper mapper, Path path) {
        JsonNode root;
        try {
            root = mapper.readTree(path.toFile());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read pricing file: " + path, e);
        }

        Map<String, Price> map = new HashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            JsonNode value = entry.getValue();
            if (value.isObject()) {
                map.put(entry.getKey(), new Price(
                        value.get("input_per_1m").decimalValue(),
                        value.get("output_per_1m").decimalValue()));
            }
        }
        return Map.copyOf(map);
    }
}
