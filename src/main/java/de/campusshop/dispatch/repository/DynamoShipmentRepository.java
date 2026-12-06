package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * DynamoDB implementation of {@link ShipmentRepository}. The table and both GSIs are pre-created by
 * the environment; never create them here. Use {@code GetItem} and {@code Query} only — no
 * {@code Scan}.
 *
 * <ul>
 *   <li>partition key {@code shipmentRef};</li>
 *   <li>{@code manifest-index}: partition key {@code manifestNo} (duplicate check);</li>
 *   <li>{@code carrier-dispatch-index}: partition key {@code carrierId}, sort key {@code dispatchDate}.</li>
 * </ul>
 *
 * <p>TODO (student): implement the five methods — see CW2 spec §4.2 and Appendix D.
 */
@Repository
@Profile("!inmemory")
public class DynamoShipmentRepository implements ShipmentRepository {

    static final String MANIFEST_INDEX = "manifest-index";
    static final String CARRIER_DISPATCH_INDEX = "carrier-dispatch-index";

    private final DynamoDbClient dynamo;
    private final String table;

    private AttributeValue s(String value) {
        return AttributeValue.builder().s(value).build();
    }

    private AttributeValue n(String value) {
        return AttributeValue.builder().n(value).build();
    }

    private ShipmentItem toShipmentItem(
            Map<String, AttributeValue> item) {

        return new ShipmentItem(
                item.get("shipmentRef").s(),
                item.get("manifestNo").s(),
                item.get("carrierId").s(),
                LocalDate.parse(item.get("dispatchDate").s()),
                Instant.parse(item.get("registeredAt").s()),
                ShipmentState.valueOf(item.get("state").s()),
                Integer.parseInt(item.get("parcelCount").n()),
                new BigDecimal(item.get("totalCharge").n()),
                item.get("manifestKey").s()
        );
    }

    public DynamoShipmentRepository(DynamoDbClient dynamo, DispatchProperties properties) {
        this.dynamo = dynamo;
        this.table = properties.shipments().table();
    }

    @Override
    public void put(ShipmentItem item) {
        // DONE TODO: implement (PutItem; write totalCharge with toPlainString())

        Map<String, AttributeValue> attributes = Map.of(
        "shipmentRef", s(item.shipmentRef()),
        "manifestNo", s(item.manifestNo()),
        "carrierId", s(item.carrierId()),
        "dispatchDate", s(item.dispatchDate().toString()),
        "registeredAt", s(item.registeredAt().toString()),
        "state", s(item.state().toString()),
        "parcelCount", n(String.valueOf(item.parcelCount())),
        "totalCharge", n(item.totalCharge().toPlainString()),
        "manifestKey", s(item.manifestKey())
        );

        dynamo.putItem(PutItemRequest.builder()
                .tableName(table)
                .item(attributes)
                .build());
    }

    @Override
    public Optional<ShipmentItem> get(String shipmentRef) {
        // DONE TODO: implement (GetItem)
        GetItemRequest req = GetItemRequest.builder()
                .tableName(table)
                .key(Map.of("shipmentRef", s(shipmentRef)))
                .build();

        GetItemResponse resp = dynamo.getItem(req);

        if (resp.item().isEmpty()) {
            return Optional.empty();
        }

        return Optional.of(toShipmentItem(resp.item()));
    }

    @Override
    public boolean manifestExists(String manifestNo) {
        // DONE TODO: implement (Query on manifest-index)

        QueryResponse resp = dynamo.query(QueryRequest.builder()
                .tableName(table)
                .indexName(MANIFEST_INDEX)
                .keyConditionExpression("manifestNo = :number")
                .expressionAttributeValues(
                        Map.of(":number", s(manifestNo))
                )
                .limit(1)
                .build()
        );

        return !resp.items().isEmpty();
    }

    @Override
    public List<ShipmentItem> listByCarrier(String carrierId) {
        // DONE TODO: implement (Query on carrier-dispatch-index, oldest dispatchDate first)
        QueryRequest req = QueryRequest.builder()
                .tableName(table)
                .indexName(CARRIER_DISPATCH_INDEX)
                .keyConditionExpression("carrierId = :carrier")
                .expressionAttributeValues(
                        Map.of(":carrier", s(carrierId))
                )
                .scanIndexForward(true)
                .build();

        return dynamo.queryPaginator(req)
                .items()
                .stream()
                .map(this::toShipmentItem)
                .toList();
    }

    @Override
    public void remove(String shipmentRef) {
        // DONE TODO: implement (DeleteItem)
        DeleteItemRequest request = DeleteItemRequest.builder()
                .tableName(table)
                .key(Map.of("shipmentRef", s(shipmentRef)))
                .build();

        dynamo.deleteItem(request);
    }
}
