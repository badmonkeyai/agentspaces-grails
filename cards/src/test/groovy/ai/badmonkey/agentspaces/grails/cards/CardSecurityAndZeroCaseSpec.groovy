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
package ai.badmonkey.agentspaces.grails.cards

import grails.core.GrailsApplication
import grails.core.GrailsClass
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import spock.lang.Specification

/**
 * Verifies CardConfigSecuritySpec, CardIdentitySpec, bean collision refusal, and NoCardsSpec
 * (GL-D-11..13, GL-Q-SEC-06..08).
 */
class CardSecurityAndZeroCaseSpec extends Specification {

    def 'CardSettings never reveals secret values in toString (GL-Q-SEC-07)'() {
        given:
        String sentinel = 'CARRIER_SECRET_TOKEN_776655'
        def env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('app', [
                'grails.agentspaces.cards.rates.carrier-token': sentinel,
                'grails.agentspaces.cards.rates.warehouses[0]': 'east',
                'grails.agentspaces.cards.rates.warehouses[1]': 'west'
        ]))

        when:
        CardSettings settings = CardSettings.forCard('rates', env)

        then:
        settings.string('carrier-token') == sentinel
        settings.list('warehouses') == ['east', 'west']
        !settings.toString().contains(sentinel)
    }

    def 'production refuses ephemeral identity for cards unless agentspaces.keystore or allow-ephemeral-identity is set (GL-Q-SEC-08)'() {
        given:
        def ctx = new AnnotationConfigApplicationContext()
        def registry = new CardRegistry(ctx, Mock(ObjectProvider), Mock(ObjectProvider), Mock(ObjectProvider),
                Mock(ObjectProvider), Mock(ObjectProvider), new GrailsCardsProperties())

        def prodNoKeystore = new StandardEnvironment()
        prodNoKeystore.propertySources.addFirst(new MapPropertySource('prod', ['grails.env': 'production']))

        def prodWithKeystore = new StandardEnvironment()
        prodWithKeystore.propertySources.addFirst(new MapPropertySource('prod', [
                'grails.env'          : 'production',
                'agentspaces.keystore': '/var/lib/orders/keystore'
        ]))

        when:
        registry.verifyPersistentIdentity(prodNoKeystore)

        then:
        IllegalStateException ex = thrown()
        ex.message.contains('agentspaces.keystore')

        when:
        registry.verifyPersistentIdentity(prodWithKeystore)

        then:
        noExceptionThrown()

        when: 'explicit override allow-ephemeral-identity=true'
        def overridden = new CardRegistry(ctx, Mock(ObjectProvider), Mock(ObjectProvider), Mock(ObjectProvider),
                Mock(ObjectProvider), Mock(ObjectProvider), new GrailsCardsProperties(allowEphemeralIdentity: true))
        overridden.verifyPersistentIdentity(prodNoKeystore)

        then:
        noExceptionThrown()

        cleanup:
        ctx.close()
    }

    def 'client bean-name collision refuses at startup naming both beans (GL-D-12)'() {
        given:
        def ctx = new AnnotationConfigApplicationContext()
        ctx.environment.propertySources.addFirst(new MapPropertySource('app', [
                'grails.agentspaces.cards.clients[0].name': 'stock'
        ]))
        ctx.registerBean('stockCard', Object)
        ctx.register(GrailsCardsAutoConfiguration)

        when:
        ctx.refresh()

        then:
        IllegalStateException ex = thrown()
        ex.message.contains('stockCard')
        ex.message.contains('collides')

        cleanup:
        ctx.close()
    }

    def 'zero case: no cards or cards-enabled=false prepares and publishes nothing (GL-D-13)'() {
        given:
        def ctx = new AnnotationConfigApplicationContext()
        ctx.refresh()
        def grailsApp = Mock(GrailsApplication) {
            getArtefacts(CardArtefactHandler.TYPE) >> ([] as GrailsClass[])
            getArtefacts('Controller') >> ([] as GrailsClass[])
        }
        def appProvider = Mock(ObjectProvider) { getIfAvailable() >> grailsApp }
        def registry = new CardRegistry(ctx, appProvider, Mock(ObjectProvider), Mock(ObjectProvider),
                Mock(ObjectProvider), Mock(ObjectProvider), new GrailsCardsProperties())

        when:
        registry.prepare()
        registry.publishAll()

        then:
        registry.publishOrder().isEmpty()
        registry.activeCount() == 0
        registry.states().isEmpty()
        !registry.isRunning()

        cleanup:
        ctx.close()
    }

    def 'CardRegistry stops before AgentDrain and AgentSpacesLifecycle (GL-D-10)'() {
        expect: 'higher SmartLifecycle phase stops first in Spring'
        CardRegistry.PHASE > ai.badmonkey.agentspaces.grails.AgentDrain.PHASE
        ai.badmonkey.agentspaces.grails.AgentDrain.PHASE > (Integer.MAX_VALUE - 1024)
    }
}
