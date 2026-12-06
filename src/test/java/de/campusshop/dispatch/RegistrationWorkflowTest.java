package de.campusshop.dispatch;

import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.CarrierDto;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.dto.ParcelDto;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Rating;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.model.Tariff;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import de.campusshop.dispatch.service.ChargeCalculator;
import de.campusshop.dispatch.service.ShipmentRegistrationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static de.campusshop.dispatch.ManifestExamples.FIXED_TIME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RegistrationWorkflowTest {
    private static final String MANIFEST = "a834cf8d-da90-4e4a-a135-ecd49b1aa344";
    private static final String CARRIER = "0b78dfed-d5c6-4bcf-b79a-04a291a43299";
    private static final LocalDate DATE = LocalDate.parse("2026-11-20");
    private static final byte[] RAW = ManifestExamples.manifest(MANIFEST, CARRIER, DATE.toString(), """
            [{"tariffCode":"HALF","weightKg":0.005},{"tariffCode":"MISS","weightKg":1},
             {"tariffCode":"HALF","weightKg":0.005}]
            """).getBytes(StandardCharsets.UTF_8);

    @Mock private ShipmentRepository shipments;
    @Mock private ManifestArchive archive;
    @Mock private TariffClient tariffs;

    @Test
    void archivesBeforeRatingAndIndexesEachIndividuallyRoundedCharge() {
        when(tariffs.findTariff("HALF")).thenReturn(Optional.of(new Tariff(
                "HALF", "Standard", BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ZERO)));
        when(tariffs.findTariff("MISS")).thenReturn(Optional.empty());
        var input = manifest(parcel("HALF", "0.005"), parcel("MISS", "1"), parcel("HALF", "0.005"));

        var record = service().register(input, RAW);

        assertThat(record.shipmentRef()).isEqualTo(UUID.fromString(record.shipmentRef()).toString());
        assertThat(record.manifestKey()).isEqualTo("manifests/" + CARRIER + "/" + record.shipmentRef() + ".json");
        assertThat(record.totalCharge()).isEqualByComparingTo("2.02");
        assertThat(record.parcels()).extracting(p -> p.parcelNo()).containsExactly(1, 2, 3);
        assertThat(record.parcels()).extracting(p -> p.rating())
                .containsExactly(Rating.RATED, Rating.UNRATED, Rating.RATED);
        assertThat(record.parcels().getFirst().charge()).isEqualByComparingTo("1.01");
        var unrated = record.parcels().get(1);
        assertThat(unrated.tariffCode()).isEqualTo("MISS");
        assertThat(unrated.weightKg()).isEqualByComparingTo("1");
        assertThat(unrated.serviceName()).isNull();
        assertThat(unrated.baseFee()).isNull();
        assertThat(unrated.pricePerKg()).isNull();
        assertThat(unrated.fuelSurchargeRate()).isNull();
        assertThat(unrated.charge()).isNull();

        var callOrder = inOrder(shipments, archive, tariffs);
        var item = ArgumentCaptor.forClass(ShipmentItem.class);
        callOrder.verify(shipments).manifestExists(MANIFEST);
        callOrder.verify(archive).archive(record.manifestKey(), RAW);
        callOrder.verify(tariffs).findTariff("HALF");
        callOrder.verify(tariffs).findTariff("MISS");
        callOrder.verify(tariffs).findTariff("HALF");
        callOrder.verify(shipments).put(item.capture());
        verifyNoMoreInteractions(shipments, archive, tariffs);
        assertThat(item.getValue()).isEqualTo(new ShipmentItem(record.shipmentRef(), MANIFEST, CARRIER,
                DATE, FIXED_TIME, ShipmentState.REGISTERED, 3, new BigDecimal("2.02"), record.manifestKey()));
    }

    @Test
    void duplicateStopsBeforeArchiveAndTariffLookup() {
        when(shipments.manifestExists(MANIFEST)).thenReturn(true);

        assertThatThrownBy(() -> service().register(manifest(parcel("HALF", "1")), RAW))
                .isInstanceOf(DuplicateManifestException.class).hasMessageContaining(MANIFEST);

        verify(shipments).manifestExists(MANIFEST);
        verifyNoMoreInteractions(shipments);
        verifyNoInteractions(archive, tariffs);
    }

    @Test
    void failedIndexWriteRemovesTheExactArchivedObject() {
        var writeError = new IllegalStateException("index unavailable");
        doThrow(writeError).when(shipments).put(any(ShipmentItem.class));

        assertThatThrownBy(() -> service().register(manifest(parcel("MISS", "1")), RAW))
                .isSameAs(writeError);

        var archivedKey = ArgumentCaptor.forClass(String.class);
        var callOrder = inOrder(shipments, archive, tariffs);
        callOrder.verify(shipments).manifestExists(MANIFEST);
        callOrder.verify(archive).archive(archivedKey.capture(), eq(RAW));
        callOrder.verify(tariffs).findTariff("MISS");
        callOrder.verify(shipments).put(any(ShipmentItem.class));
        callOrder.verify(archive).remove(archivedKey.getValue());
        verifyNoMoreInteractions(archive, shipments, tariffs);
    }

    @Test
    void failedCleanupPreservesThePrimaryErrorAndAddsContext() {
        var writeError = new IllegalStateException("index unavailable");
        var cleanupError = new IllegalStateException("archive unavailable during cleanup");
        doThrow(writeError).when(shipments).put(any(ShipmentItem.class));
        doThrow(cleanupError).when(archive).remove(anyString());

        assertThatThrownBy(() -> service().register(manifest(parcel("MISS", "1")), RAW))
                .isSameAs(writeError)
                .satisfies(error -> assertThat(error.getSuppressed()).containsExactly(cleanupError));
    }

    @Test
    void failedArchiveWriteStopsBeforePricingOrIndexing() {
        var archiveError = new IllegalStateException("archive unavailable");
        doThrow(archiveError).when(archive).archive(anyString(), eq(RAW));

        assertThatThrownBy(() -> service().register(manifest(parcel("MISS", "1")), RAW))
                .isSameAs(archiveError);

        verify(shipments).manifestExists(MANIFEST);
        verifyNoMoreInteractions(shipments);
        verifyNoInteractions(tariffs);
    }

    private ShipmentRegistrationService service() {
        return new ShipmentRegistrationService(shipments, archive, tariffs, new ChargeCalculator(),
                new ManifestMapper(), Clock.fixed(FIXED_TIME, ZoneOffset.UTC));
    }

    private static DispatchManifest manifest(ParcelDto... parcels) {
        return new DispatchManifest(MANIFEST, new CarrierDto(CARRIER, null, "dispatch@example.test"),
                DATE, null, List.of(parcels));
    }

    private static ParcelDto parcel(String code, String weight) {
        return new ParcelDto(code, new BigDecimal(weight));
    }
}
