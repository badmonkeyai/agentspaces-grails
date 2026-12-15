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

import ai.badmonkey.agentspaces.agent.annotation.SpaceRef
import ai.badmonkey.agentspaces.agent.annotation.SpaceTake
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.spring.SpaceAgent
import orders.records.Order
import orders.records.Shipment

import java.util.concurrent.atomic.AtomicInteger

@SpaceAgent(name = 'fulfilment', description = 'Ships paid orders')
class FulfilmentAgent {

    @SpaceRef('shipments')
    Space shipmentsSpace

    final AtomicInteger shippedCount = new AtomicInteger()

    @SpaceTake(space = 'orders', where = 'status=PAID', lease = '60s', resultSpace = 'shipments', resultLease = '5m')
    Shipment ship(Order order) {
        shippedCount.incrementAndGet()
        new Shipment("shp-${order.orderId()}", order.orderId(), 'standard')
    }
}
