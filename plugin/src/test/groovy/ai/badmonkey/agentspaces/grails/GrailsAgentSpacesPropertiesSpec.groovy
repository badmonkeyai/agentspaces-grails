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

import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import spock.lang.Specification

/**
 * Verifies unknown-key refusal with nearest-key suggestion under grails.agentspaces.* (GL-C-02).
 */
class GrailsAgentSpacesPropertiesSpec extends Specification {

    def 'valid Appendix B keys pass validation cleanly (GL-C-02)'() {
        given:
        def env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('app', [
                'grails.agentspaces.default-group'      : 'orders',
                'grails.agentspaces.agents.enabled'     : true,
                'grails.agentspaces.drain-timeout'      : '15s',
                'grails.agentspaces.events[0].space'    : 'shipments',
                'grails.agentspaces.events-enabled'     : true,
                'grails.agentspaces.transactional'      : true,
                'grails.agentspaces.reload.enabled'     : true,
                'grails.agentspaces.dev-defaults'       : true,
                'grails.agentspaces.required'           : false,
                'grails.agentspaces.blocking-warning'   : true,
                'grails.agentspaces.scripts.dir'        : 'scripts/agentspaces',
                'grails.agentspaces.scripts.production' : false,
                'grails.agentspaces.cards.advertised-url': 'http://localhost:8080',
                'grails.agentspaces.cards-enabled'      : true
        ]))

        when:
        GrailsAgentSpacesProperties.validateEnvironment(env)

        then:
        noExceptionThrown()
    }

    def 'unknown key under grails.agentspaces.* refuses startup and suggests nearest key (GL-C-02)'() {
        given:
        def env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('app', [
                'grails.agentspaces.drain-timeot': '10s'
        ]))

        when:
        GrailsAgentSpacesProperties.validateEnvironment(env)

        then:
        IllegalStateException ex = thrown()
        ex.message.contains('grails.agentspaces.drain-timeot')
        ex.message.contains('grails.agentspaces.drain-timeout')
    }
}
