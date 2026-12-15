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

import ai.badmonkey.agentspaces.grails.testing.FleetIntegration
import ai.badmonkey.agentspaces.runtime.FleetRuntime
import grails.testing.mixin.integration.Integration
import orders.records.Invoice
import orders.records.Order
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import spock.lang.Specification

import java.time.Duration

/**
 * End-to-end Phase 1 acceptance spec exercising an Agent artefact, an annotated GORM service,
 * SpaceAware Groovy 6 operators, @SpaceRef, @SpaceNotify, Hibernate 7 persistence, and a real
 * second peer over loopback TCP via FleetIntegration (GL-A-01..02, GL-A-08..09, GL-W-01, GL-W-04, GL-T-01).
 */
@Integration
class FulfilmentAgentSpec extends Specification implements FleetIntegration {

    @Autowired
    ApplicationContext applicationContext

    @Autowired
    FulfilmentAgent fulfilmentAgent

    @Autowired
    InvoiceService invoiceService

    def cleanup() {
        closeFleetPeers()
    }

    def 'paid order flows through FulfilmentAgent -> InvoiceService (GORM Hibernate 7) -> second peer over TCP'() {
        given: 'a second in-process peer joined to the orders group over loopback TCP'
        FleetRuntime secondPeer = startSecondPeer(applicationContext)
        def peerInvoices = secondPeer.spaces().group('orders').space('invoices')
        int initialShipped = fulfilmentAgent.shippedCount.get()

        expect: '@SpaceRef is injected on FulfilmentAgent (GL-A-09)'
        fulfilmentAgent.shipmentsSpace != null
        fulfilmentAgent.shipmentsSpace.name() == 'shipments'

        when: 'an UNPAID order and a PAID order are written using SpaceAware + agentspaces-groovy <<'
        invoiceService.space('orders') << new Order('ord-unpaid-1', 'cust-1', 500L, 'UNPAID')
        invoiceService.space('orders') << new Order('ord-paid-101', 'cust-2', 2500L, 'PAID')

        and: 'the second peer awaits the resulting Invoice over TCP'
        Invoice invoice = awaitEntry(peerInvoices, Invoice, Duration.ofSeconds(15)) { Invoice inv ->
            inv.orderId() == 'ord-paid-101'
        }

        then: 'FulfilmentAgent shipped only the PAID order and InvoiceService invoiced it'
        invoice.invoiceId() == 'inv-ord-paid-101'
        invoice.shipmentId() == 'shp-ord-paid-101'
        fulfilmentAgent.shippedCount.get() == initialShipped + 1

        and: 'InvoiceService persisted the OrderRecord through Hibernate 7 GORM'
        OrderRecord.withNewSession {
            OrderRecord rec = OrderRecord.findByOrderId('ord-paid-101')
            rec != null && rec.status == 'INVOICED' && rec.shipmentId == 'shp-ord-paid-101' && rec.invoiceId == 'inv-ord-paid-101'
        }

        and: 'InvoiceService @SpaceNotify observed the Shipment WRITTEN event'
        awaitCondition(Duration.ofSeconds(10), 'notifiedShipments contains shp-ord-paid-101') {
            invoiceService.notifiedShipments.contains('shp-ord-paid-101')
        }
    }
}
