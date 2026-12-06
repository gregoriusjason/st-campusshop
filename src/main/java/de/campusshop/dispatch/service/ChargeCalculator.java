package de.campusshop.dispatch.service;

import de.campusshop.dispatch.model.Tariff;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Prices one parcel: {@code (baseFee + pricePerKg × weightKg) × (1 + fuelSurchargeRate)}, rounded
 * half-up to two decimals.
 *
 * <p>TODO (student): implement {@link #charge} — see CW2 spec §3.3.
 */
@Component
public class ChargeCalculator {

    public BigDecimal charge(Tariff tariff, BigDecimal weightKg) {
        // DONE TODO: implement

        BigDecimal weightCharge = tariff.pricePerKg().multiply(weightKg);
        BigDecimal total = tariff.baseFee().add(weightCharge);

        BigDecimal chargeMultiplier = tariff.fuelSurchargeRate().add(BigDecimal.ONE);

        BigDecimal finalCharge = total.multiply(chargeMultiplier);

        return finalCharge.setScale(2, RoundingMode.HALF_UP);
    }
}
