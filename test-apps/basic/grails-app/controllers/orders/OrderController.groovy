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

import grails.converters.JSON
import orders.records.Order

class OrderController {

    def submit(String orderId, String customerId, Long totalCents) {
        Order order = new Order(orderId ?: 'ord-default', customerId ?: 'cust-1', totalCents ?: 1000L, 'PAID')
        space('orders') << order
        render([accepted: order.orderId()] as JSON)
    }
}
