/*
 * Copyright 2026 Bad Monkey, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package orders

import ai.badmonkey.agentspaces.agent.annotation.SpaceNotify
import ai.badmonkey.agentspaces.agent.annotation.SpaceTake
import ai.badmonkey.agentspaces.api.space.SpaceEvent
import grails.gorm.transactions.Transactional
import orders.records.Invoice
import orders.records.Shipment

import java.util.concurrent.CopyOnWriteArrayList

@Transactional
class InvoiceService {

    final List<String> notifiedShipments = new CopyOnWriteArrayList<>()

    @SpaceTake(space = 'shipments', lease = '60s', resultSpace = 'invoices', resultLease = '5m')
    Invoice createInvoice(Shipment shipment) {
        String invId = "inv-${shipment.orderId()}"
        OrderRecord rec = OrderRecord.findByOrderId(shipment.orderId()) ?: new OrderRecord(orderId: shipment.orderId())
        rec.shipmentId = shipment.shipmentId()
        rec.invoiceId = invId
        rec.status = 'INVOICED'
        rec.save(failOnError: true, flush: true)
        new Invoice(invId, shipment.orderId(), shipment.shipmentId())
    }

    @SpaceNotify(space = 'shipments', on = SpaceEvent.Kind.WRITTEN)
    void onShipmentWritten(Shipment shipment) {
        notifiedShipments.add(shipment.shipmentId())
    }
}
