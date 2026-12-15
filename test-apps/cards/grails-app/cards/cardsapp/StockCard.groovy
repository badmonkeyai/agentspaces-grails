package cardsapp

import ai.badmonkey.agentspaces.common.id.PeerId
import ai.badmonkey.agentspaces.connect.annotation.AssetOperation
import ai.badmonkey.agentspaces.connect.annotation.AssetQuery
import ai.badmonkey.agentspaces.connect.annotation.Limit
import ai.badmonkey.agentspaces.connect.annotation.Param
import ai.badmonkey.agentspaces.connect.annotation.Requester
import ai.badmonkey.agentspaces.grails.cards.CardSettings

/**
 * AssetCard backed by Hibernate 7 GORM with automatic @ReadOnly query and @Transactional operation (GL-D-02, GL-D-03).
 */
class StockCard {

    static version = '2'
    static description = 'Stock on hand per warehouse and SKU'

    CardSettings settings

    @AssetQuery(name = 'stock-on-hand', description = 'Units on hand per SKU in one warehouse')
    List<Map<String, String>> onHand(@Param(value = 'warehouse', required = false) String warehouse, @Limit int limit) {
        int cap = limit > 0 ? limit : 50
        List<StockItem> rows = (warehouse != null && !warehouse.isBlank())
                ? StockItem.findAllByWarehouse(warehouse, [max: cap])
                : StockItem.list([max: cap])
        rows.collect { StockItem item ->
            [sku: item.sku, warehouse: item.warehouse, qty: String.valueOf(item.qty)]
        }
    }

    @AssetOperation(asset = 'stock-on-hand', name = 'reserve', effects = 'reserves units', hitl = '#warehouse')
    Map<String, String> reserve(@Param('sku') String sku, @Param('qty') int qty, @Requester PeerId requester) {
        StockItem item = StockItem.findBySku(sku)
        if (item == null) {
            throw new IllegalArgumentException("Unknown SKU: ${sku}")
        }
        item.qty = Math.max(0, item.qty - qty)
        item.save(failOnError: true, flush: true)
        [sku: item.sku, remaining: String.valueOf(item.qty), reservedBy: requester != null ? requester.toString() : 'unknown']
    }
}
