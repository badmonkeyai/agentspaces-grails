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

import ai.badmonkey.agentspaces.grails.SpaceEventBridge
import ai.badmonkey.agentspaces.grails.testing.FleetIntegration
import grails.testing.mixin.integration.Integration
import orders.records.Shipment
import org.springframework.beans.factory.annotation.Autowired
import spock.lang.Specification

import java.time.Duration

/**
 * Verifies live SpaceEventBridge -> Grails EventBus delivery to @Subscriber methods (GL-E-01, GL-E-02, GL-Q-PRF-01).
 */
@Integration
class SpaceEventBridgeIntegrationSpec extends Specification implements FleetIntegration {

    @Autowired
    SpaceEventBridge spaceEventBridge

    @Autowired
    ShippingBoardService shippingBoardService

    @Autowired
    InvoiceService invoiceService

    def 'SpaceEventBridge opens one subscription per row and delivers Shipment WRITTEN to @Subscriber (GL-E-01, GL-Q-PRF-01)'() {
        expect:
        spaceEventBridge.isRunning()
        spaceEventBridge.activeSubscriptionCount() == 1

        when: 'a Shipment is written to the shipments space'
        Shipment shipment = new Shipment('shp-bridge-99', 'ord-bridge-99', 'express')
        invoiceService.space('shipments') << shipment

        then: 'ShippingBoardService @Subscriber receives the decoded Shipment over Grails EventBus'
        awaitCondition(Duration.ofSeconds(10), 'ShippingBoardService received shp-bridge-99') {
            shippingBoardService.observedShipments.any { it.shipmentId() == 'shp-bridge-99' }
        }
    }
}
