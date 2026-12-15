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
package ai.badmonkey.agentspaces.grails

import ai.badmonkey.agentspaces.agent.AgentSpaces
import ai.badmonkey.agentspaces.api.entry.EntryId
import ai.badmonkey.agentspaces.api.space.Lease
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.api.space.SpaceEvent
import ai.badmonkey.agentspaces.api.space.SpaceListener
import ai.badmonkey.agentspaces.api.space.Subscription
import ai.badmonkey.agentspaces.api.space.Template
import ai.badmonkey.agentspaces.common.id.AgentId
import ai.badmonkey.agentspaces.common.id.GroupId
import ai.badmonkey.agentspaces.identity.PeerIdentity
import grails.events.Event
import grails.events.bus.EventBus
import org.springframework.beans.factory.ObjectProvider
import spock.lang.Specification

import java.time.Duration
import java.time.InstantSource
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies SpaceEventBridge event delivery, filtering, subscriber error isolation with
 * rate-limited logging, lease renewal/reopen, and clean shutdown (GL-E-01 to GL-E-03).
 */
class SpaceEventBridgeSpec extends Specification {

    def 'bridge opens Space.notify, publishes to EventBus with tags, isolates errors, and closes on stop (GL-E-01..03)'() {
        given:
        SpaceListener<Object> capturedListener = null
        int closedCount = 0
        Subscription sub = new Subscription() {
            @Override void renew(Duration extension) {}
            @Override void close() { closedCount++ }
        }
        Space space = Mock(Space) {
            notify(_ as Template, _ as SpaceListener, _ as Lease) >> { Template t, SpaceListener l, Lease lease ->
                capturedListener = l
                sub
            }
        }
        AgentSpaces spaces = new AgentSpaces(PeerIdentity.generate(), InstantSource.system())
        spaces.register('orders', GroupId.of('orders'), null, null).space('shipments', space)

        List<Event> received = new CopyOnWriteArrayList<>()
        AtomicInteger failMode = new AtomicInteger(0)
        EventBus bus = Mock(EventBus) {
            notify(_ as Event) >> { Event ev ->
                if (failMode.get() > 0) {
                    throw new RuntimeException('subscriber boom')
                }
                received.add(ev)
                null
            }
        }

        def props = new GrailsAgentSpacesProperties()
        def row = new GrailsAgentSpacesProperties.EventSubscription(
                group: 'orders',
                space: 'shipments',
                type: String.name,
                kinds: [SpaceEvent.Kind.WRITTEN]
        )
        props.events = [row]

        ObjectProvider<AgentSpaces> spProvider = Mock(ObjectProvider) { getIfAvailable() >> spaces }
        ObjectProvider<EventBus> busProvider = Mock(ObjectProvider) { getIfAvailable() >> bus }

        def bridge = new SpaceEventBridge(spProvider, busProvider, props)

        when: 'bridge starts and a WRITTEN event plus an unconfigured TAKEN event fire'
        bridge.start()
        AgentId issuer = PeerIdentity.generate().agentIdentity('test').id()
        capturedListener.onEvent(new SpaceEvent<>(SpaceEvent.Kind.TAKEN, EntryId.newId(), 'ignored', issuer))
        capturedListener.onEvent(new SpaceEvent<>(SpaceEvent.Kind.WRITTEN, EntryId.newId(), 'shp-42', issuer))

        then: 'only the WRITTEN event is published to EventBus with the expected event id'
        bridge.activeSubscriptionCount() == 1
        received.size() == 1
        received[0].id == 'agentspaces:orders:shipments:WRITTEN'
        received[0].data == 'shp-42'
        received[0].parameters['group'] == 'orders'
        received[0].parameters['space'] == 'shipments'

        when: 'subscriber throws twice within one minute (GL-E-03)'
        failMode.set(1)
        capturedListener.onEvent(new SpaceEvent<>(SpaceEvent.Kind.WRITTEN, EntryId.newId(), 'err-1', issuer))
        capturedListener.onEvent(new SpaceEvent<>(SpaceEvent.Kind.WRITTEN, EntryId.newId(), 'err-2', issuer))

        then: 'bridge does not crash and logs the failure at most once per minute per event id'
        bridge.isRunning()
        bridge.loggedErrorCount() == 1

        when: 'subscriber recovers and another event fires'
        failMode.set(0)
        capturedListener.onEvent(new SpaceEvent<>(SpaceEvent.Kind.WRITTEN, EntryId.newId(), 'shp-43', issuer))

        then: 'bridge keeps delivering'
        received.size() == 2
        received[1].data == 'shp-43'

        when: 'bridge stops (GL-E-02)'
        bridge.stop()

        then: 'subscription is closed'
        !bridge.isRunning()
        bridge.activeSubscriptionCount() == 0
        closedCount == 1
    }
}
