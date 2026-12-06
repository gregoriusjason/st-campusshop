package de.campusshop.dispatch;

import de.campusshop.dispatch.model.Tariff;
import de.campusshop.dispatch.service.ChargeCalculator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class ChargePolicyTest {
    private final ChargeCalculator calculator = new ChargeCalculator();

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "standard worked example, 4.50, 1.20, 0.10, 2.5, 8.25",
            "express worked example, 6.00, 2.00, 0.15, 0.8, 8.74",
            "just below half cent, 1.00, 1, 0, 0.0049, 1.00",
            "exactly half cent, 1.00, 1, 0, 0.0050, 1.01",
            "just above half cent, 1.00, 1, 0, 0.0051, 1.01",
            "cent rounding after surcharge, 1.00, 1, 0.05, 0.005, 1.06",
            "round a cent into the next unit, 9.99, 1, 0, 0.005, 10.00"
    })
    void calculatesAndRoundsExactly(String example, String base, String perKg,
                                    String surcharge, String weight, String expected) {
        var tariff = new Tariff("LOCAL", example, new BigDecimal(base),
                new BigDecimal(perKg), new BigDecimal(surcharge));

        assertThat(calculator.charge(tariff, new BigDecimal(weight)))
                .isEqualByComparingTo(expected)
                .hasScaleOf(2);
    }
}
