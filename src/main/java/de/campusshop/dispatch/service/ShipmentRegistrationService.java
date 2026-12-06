package de.campusshop.dispatch.service;

import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.dto.ParcelCharge;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.*;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Registers a validated manifest. Dependencies are wired for you through constructor injection.
 *
 * <p>TODO (student): implement {@link #register} in the order of CW2 spec §4.0 — duplicate check,
 * archive in S3, price every parcel, index in DynamoDB, and remove the archived object again if the
 * DynamoDB write fails.
 */
@Service
public class ShipmentRegistrationService {

    private static final Logger log = LoggerFactory.getLogger(ShipmentRegistrationService.class);

    private final ShipmentRepository shipments;
    private final ManifestArchive archive;
    private final TariffClient tariffClient;
    private final ChargeCalculator calculator;
    private final ManifestMapper mapper;
    private final Clock clock;

    public ShipmentRegistrationService(ShipmentRepository shipments, ManifestArchive archive, TariffClient tariffClient,
                                       ChargeCalculator calculator, ManifestMapper mapper, Clock clock) {
        this.shipments = shipments;
        this.archive = archive;
        this.tariffClient = tariffClient;
        this.calculator = calculator;
        this.mapper = mapper;
        this.clock = clock;
    }

    /**
     * @param manifest    the parsed and validated manifest
     * @param rawManifest the request body exactly as received; this is what goes to S3
     */
    public ShipmentRecord register(DispatchManifest manifest, byte[] rawManifest) {
        // DONE TODO: implement

        if (shipments.manifestExists(manifest.manifestNo())) {
            throw new DuplicateManifestException(manifest.manifestNo());
        }

        String shipmentRef = UUID.randomUUID().toString();

        String manifestKey = "manifests/"
                + manifest.carrier().carrierId()
                + "/" + shipmentRef + ".json";

        Instant registeredAt = clock.instant();

        archive.archive(manifestKey, rawManifest);

        List<RatedParcel> ratedParcels = new ArrayList<>();
        BigDecimal totalCharge = BigDecimal.ZERO;

        try {
            int index = 1;

            for (var parcel : manifest.parcels()) {
                Tariff tariff = tariffClient.findTariff(parcel.tariffCode()).
                    orElse(null);
                BigDecimal charge = null;

                if (tariff != null) {
                    charge = calculator.charge(tariff, parcel.weightKg());

                    totalCharge = totalCharge.add(charge);
                } else {
                    log.warn("Parcel {} for shipment {} is unrated (tariff code {})",
                            index, shipmentRef, parcel.tariffCode());
                }

                ratedParcels.add(new RatedParcel(
                        index,
                        parcel.tariffCode(),
                        parcel.weightKg(),
                        tariff,
                        charge
                ));
                index++;
            }

            ShipmentItem item =  new ShipmentItem(
                shipmentRef,
                manifest.manifestNo(),
                manifest.carrier().carrierId(),
                manifest.dispatchDate(),
                registeredAt,
                ShipmentState.REGISTERED,
                ratedParcels.size(),
                totalCharge,
                manifestKey
            );

            ShipmentRecord record = mapper.toRecord(item, ratedParcels);

            shipments.put(item);

            log.info("Registered shipment {} for manifest {} with {} parcels",
                    shipmentRef, manifest.manifestNo(), item.parcelCount());

            return record;

        }catch (RuntimeException e) {
            try {
                archive.remove(manifestKey);
                log.warn("Removed archived manifest {} after failed shipment write for {}",
                        manifestKey, shipmentRef);
            } catch (RuntimeException cleanupError) {
                e.addSuppressed(cleanupError);
                log.error("Could not remove archived manifest {} after failed shipment write for {}",
                        manifestKey, shipmentRef, cleanupError);
            }

            log.error("Registration failed for shipment {}", shipmentRef, e);

            throw e;
        }
    }
}
