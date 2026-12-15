package satorders

import ai.badmonkey.agentspaces.agent.annotation.SpaceTake
import ai.badmonkey.agentspaces.spring.SpaceAgent
import orders.sat.records.Order
import orders.sat.records.Shipment

@SpaceAgent(name = 'sat-fulfilment', description = 'Turns orders into shipments for satellites')
class FulfilmentAgent {

    @SpaceTake(space = 'orders', lease = '60s', resultSpace = 'shipments', resultLease = '10m')
    Shipment ship(Order order) {
        new Shipment("shp-${order.orderId()}", order.orderId(), 'standard', System.currentTimeMillis())
    }
}
