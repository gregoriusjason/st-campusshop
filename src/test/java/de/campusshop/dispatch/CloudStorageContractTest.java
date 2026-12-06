package de.campusshop.dispatch;

import de.campusshop.dispatch.config.DispatchProperties;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.repository.DynamoShipmentRepository;
import de.campusshop.dispatch.repository.S3ManifestArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.paginators.QueryIterable;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static de.campusshop.dispatch.ManifestExamples.FIXED_TIME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CloudStorageContractTest {
    private static final String BUCKET = "archive-test";
    private static final String TABLE = "shipment-test";
    private static final String CARRIER = "c1";
    private static final String REF = "s1";
    private static final String MANIFEST = "m1";
    private static final String KEY = "manifests/c1/s1.json";
    private static final byte[] RAW = "{ \"note\": \"Édimbourg\" }\n".getBytes(StandardCharsets.UTF_8);
    private static final Map<String, AttributeValue> KEY_ATTRIBUTES = Map.of("shipmentRef", text(REF));

    @Mock private S3Client s3;
    @Mock private DynamoDbClient dynamo;
    private S3ManifestArchive archive;
    private DynamoShipmentRepository repository;

    @BeforeEach
    void configureAdapters() {
        var properties = new DispatchProperties(new DispatchProperties.Archive(BUCKET),
                new DispatchProperties.Shipments(TABLE), null);
        archive = new S3ManifestArchive(s3, properties);
        repository = new DynamoShipmentRepository(dynamo, properties);
    }

    @Test
    void sendsExactJsonBytesAndTheExpectedBucketAndKey() throws Exception {
        archive.archive(KEY, RAW);

        var body = ArgumentCaptor.forClass(RequestBody.class);
        verify(s3).putObject(eq(PutObjectRequest.builder().bucket(BUCKET).key(KEY)
                .contentType("application/json").build()), body.capture());
        try (var bodyStream = body.getValue().contentStreamProvider().newStream()) {
            assertThat(bodyStream.readAllBytes()).isEqualTo(RAW);
        }
        verifyNoMoreInteractions(s3);
    }

    @Test
    void readsOriginalBytesAndSendsTargetedDeletion() {
        var get = GetObjectRequest.builder().bucket(BUCKET).key(KEY).build();
        when(s3.getObjectAsBytes(get)).thenReturn(
                ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), RAW));

        assertThat(archive.fetch(KEY)).hasValueSatisfying(bytes -> assertThat(bytes).isEqualTo(RAW));
        archive.remove(KEY);

        verify(s3).getObjectAsBytes(get);
        verify(s3).deleteObject(DeleteObjectRequest.builder().bucket(BUCKET).key(KEY).build());
        verifyNoMoreInteractions(s3);
    }

    @Test
    void treatsMissingObjectAsEmptyAndPropagatesOtherStorageFailures() {
        var get = GetObjectRequest.builder().bucket(BUCKET).key(KEY).build();
        var denied = S3Exception.builder().statusCode(403).message("access denied").build();
        when(s3.getObjectAsBytes(get))
                .thenThrow(NoSuchKeyException.builder().statusCode(404).build())
                .thenThrow(denied);

        assertThat(archive.fetch(KEY)).isEmpty();
        assertThatThrownBy(() -> archive.fetch(KEY)).isSameAs(denied);
    }

    @Test
    void mapsAllIndexedAttributesAndUsesPlainNumberEncoding() {
        var shipment = new ShipmentItem(REF, MANIFEST, CARRIER, LocalDate.parse("2026-11-20"),
                FIXED_TIME, ShipmentState.REGISTERED, 2, new BigDecimal("1E+3"), KEY);
        repository.put(shipment);

        verify(dynamo).putItem(PutItemRequest.builder().tableName(TABLE)
                .item(attributes(REF, "2026-11-20")).build());
        verifyNoMoreInteractions(dynamo);
    }

    @Test
    void decodesAnItemAndUsesPrimaryKeyForReadAndDelete() {
        var get = GetItemRequest.builder().tableName(TABLE).key(KEY_ATTRIBUTES).build();
        when(dynamo.getItem(get)).thenReturn(GetItemResponse.builder().item(attributes(REF, "2026-11-20")).build())
                .thenReturn(GetItemResponse.builder().build());

        assertThat(repository.get(REF)).contains(new ShipmentItem(REF, MANIFEST, CARRIER,
                LocalDate.parse("2026-11-20"), FIXED_TIME, ShipmentState.REGISTERED,
                2, new BigDecimal("1000"), KEY));
        assertThat(repository.get(REF)).isEmpty();
        repository.remove(REF);

        verify(dynamo, times(2)).getItem(get);
        verify(dynamo).deleteItem(DeleteItemRequest.builder().tableName(TABLE).key(KEY_ATTRIBUTES).build());
        verifyNoMoreInteractions(dynamo);
    }

    @Test
    void checksManifestExistenceThroughBoundedIndexQuery() {
        var query = QueryRequest.builder().tableName(TABLE).indexName("manifest-index")
                .keyConditionExpression("manifestNo = :number")
                .expressionAttributeValues(Map.of(":number", text(MANIFEST))).limit(1).build();
        when(dynamo.query(query)).thenReturn(QueryResponse.builder().items(List.of(KEY_ATTRIBUTES)).build())
                .thenReturn(QueryResponse.builder().build());

        assertThat(repository.manifestExists(MANIFEST)).isTrue();
        assertThat(repository.manifestExists(MANIFEST)).isFalse();

        verify(dynamo, times(2)).query(query);
        verifyNoMoreInteractions(dynamo);
    }

    @Test
    void consumesBothPagesFromTheAscendingCarrierIndex() {
        var firstRequest = QueryRequest.builder().tableName(TABLE).indexName("carrier-dispatch-index")
                .keyConditionExpression("carrierId = :carrier")
                .expressionAttributeValues(Map.of(":carrier", text(CARRIER))).scanIndexForward(true).build();
        when(dynamo.queryPaginator(firstRequest)).thenReturn(new QueryIterable(dynamo, firstRequest));
        when(dynamo.query(any(QueryRequest.class))).thenReturn(
                QueryResponse.builder().items(List.of(attributes(REF, "2026-11-19")))
                        .lastEvaluatedKey(KEY_ATTRIBUTES).build(),
                QueryResponse.builder().items(List.of(attributes("s2", "2026-11-20"))).build());

        assertThat(repository.listByCarrier(CARRIER)).extracting(ShipmentItem::shipmentRef)
                .containsExactly(REF, "s2");

        verify(dynamo).queryPaginator(firstRequest);
        var pages = ArgumentCaptor.forClass(QueryRequest.class);
        verify(dynamo, times(2)).query(pages.capture());
        assertThat(pages.getAllValues().getFirst().exclusiveStartKey()).isEmpty();
        assertThat(pages.getAllValues().getLast().exclusiveStartKey()).isEqualTo(KEY_ATTRIBUTES);
        verifyNoMoreInteractions(dynamo);
    }

    private static Map<String, AttributeValue> attributes(String ref, String date) {
        return Map.of("shipmentRef", text(ref), "manifestNo", text(MANIFEST), "carrierId", text(CARRIER),
                "dispatchDate", text(date), "registeredAt", text(FIXED_TIME.toString()),
                "state", text("REGISTERED"), "parcelCount", AttributeValue.fromN("2"),
                "totalCharge", AttributeValue.fromN("1000"), "manifestKey", text(KEY));
    }

    private static AttributeValue text(String value) {
        return AttributeValue.fromS(value);
    }
}
