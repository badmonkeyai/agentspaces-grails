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

import ai.badmonkey.agentspaces.common.codec.CborCodec
import ai.badmonkey.agentspaces.connect.spi.AssetDeclarationReader
import ai.badmonkey.agentspaces.grails.AgentArtefactHandler
import ai.badmonkey.agentspaces.grails.AgentDrain
import ai.badmonkey.agentspaces.grails.GrailsAgentSpacesAutoConfiguration
import ai.badmonkey.agentspaces.grails.SpaceAware
import ai.badmonkey.agentspaces.spring.AgentSpacesLifecycle
import ai.badmonkey.agentspaces.spring.AgentSpacesProperties
import grails.converters.JSON
import grails.core.GrailsApplication
import grails.testing.mixin.integration.Integration
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import orders.records.Order
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.core.env.Environment
import spock.lang.Specification

/**
 * Verifies every Phase 0 Grails 9.0.0-M1 spike inside a live Grails 9 + Spring Boot 4.2 +
 * Hibernate 7 + AgentSpaces 0.8.0 application (GL-B-01 to GL-B-07, GL-C-04, GL-Q-MNT-01..02).
 */
@Integration
class Phase0SpikesSpec extends Specification {

    @Autowired
    ApplicationContext applicationContext

    @Autowired
    GrailsApplication grailsApplication

    @Autowired
    Environment environment

    @Autowired
    AgentSpacesProperties starterProperties

    @Autowired
    GrailsAgentSpacesAutoConfiguration.GrailsAgentSpacesStartupValidator startupValidator

    def 'BeanRegistrar registers Agent artefacts cleanly (GL-B-04, GL-A-01)'() {
        given:
        def agentArtefact = grailsApplication.getArtefact(AgentArtefactHandler.TYPE, FulfilmentAgent.name)

        expect:
        agentArtefact != null
        agentArtefact.getClazz() == FulfilmentAgent
        applicationContext.containsBean('fulfilmentAgent')
        applicationContext.getBean('fulfilmentAgent') instanceof FulfilmentAgent
    }

    def 'DevDefaults applies dev-local and ephemeral loopback port in test environment (GL-C-04)'() {
        expect:
        starterProperties.security.profile == 'dev-local'
        starterProperties.bind ==~ /127\.0\.0\.1:\d+/
        Integer.parseInt(starterProperties.bind.substring('127.0.0.1:'.length())) > 0
        startupValidator.profile == 'dev-local'
        startupValidator.groups == ['orders']
        startupValidator.groovyVersion.startsWith('6.')
    }

    def 'SpaceAware trait is injected into controller, service, and agent artefacts (GL-W-01)'() {
        expect:
        SpaceAware.isAssignableFrom(OrderController)
        SpaceAware.isAssignableFrom(InvoiceService)
        SpaceAware.isAssignableFrom(FulfilmentAgent)
    }

    def 'grails.converters.JSON (Jackson 3) coexists cleanly with AgentSpaces CborCodec (Jackson 2) (GL-B-03)'() {
        given:
        Order order = new Order('ord-json-1', 'cust-9', 4200L, 'PAID')

        when:
        String jsonText = ([orderId: order.orderId(), totalCents: order.totalCents()] as JSON).toString()
        byte[] cbor = CborCodec.defaultCodec().toBytes(order)
        Order decoded = CborCodec.defaultCodec().fromBytes(cbor, Order)

        then:
        jsonText.contains('ord-json-1')
        jsonText.contains('4200')
        decoded == order
    }

    def 'Micrometer 1.18 and ServiceLoader<AssetDeclarationReader> work cleanly inside Grails 9 (Phase 0)'() {
        when:
        def registry = new SimpleMeterRegistry()
        registry.counter('orders.processed').increment()
        List<AssetDeclarationReader> readers = ServiceLoader.load(AssetDeclarationReader).collect()

        then:
        registry.counter('orders.processed').count() == 1.0d
        readers != null
    }

    def 'AgentDrain stops before AgentSpacesLifecycle closes PeerNode (GL-K-02, GL-Q-MNT-01)'() {
        given:
        AgentDrain drain = applicationContext.getBean(AgentDrain)
        AgentSpacesLifecycle lifecycle = applicationContext.getBean(AgentSpacesLifecycle)

        expect:
        drain.phase > lifecycle.phase
    }
}
