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

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Verifies Grails 9 baseline enforcement and AgentArtefactHandler rules (GL-B-02, GL-A-01).
 */
class AgentspacesGrailsPluginSpec extends Specification {

    def 'plugin descriptor declares Grails 9.0.0-M1 baseline and registers AgentArtefactHandler'() {
        given:
        def plugin = new AgentspacesGrailsPlugin()

        expect:
        plugin.grailsVersion == '9.0.0-M1 > *'
        plugin.artefacts.size() == 1
        plugin.artefacts.first() instanceof AgentArtefactHandler
    }

    @Unroll
    def 'requireGrails9 refuses Grails #ver naming Spring Boot 4.2 and Groovy 6 (GL-B-02)'() {
        when:
        AgentspacesGrailsPlugin.requireGrails9(ver)

        then:
        IllegalStateException ex = thrown()
        ex.message.contains('Spring Boot 4.2')
        ex.message.contains('Groovy 6')
        ex.message.contains(ver)

        where:
        ver << ['7.0.0', '7.0.3', '8.0.0', '8.1.0-SNAPSHOT']
    }

    @Unroll
    def 'requireGrails9 accepts Grails #ver'() {
        when:
        AgentspacesGrailsPlugin.requireGrails9(ver)

        then:
        noExceptionThrown()

        where:
        ver << ['9.0.0-M1', '9.0.0-RC1', '9.0.0', '10.0.0']
    }

    def 'AgentArtefactHandler recognizes concrete *Agent classes only (GL-A-01)'() {
        given:
        def handler = new AgentArtefactHandler()

        expect:
        handler.type == 'Agent'
        handler.isArtefactClass(SampleOrderAgent)
        !handler.isArtefactClass(AbstractOrderAgent)
        !handler.isArtefactClass(OrderHelper)
        !handler.isArtefactClass(null)
    }

    static class SampleOrderAgent {}
    static abstract class AbstractOrderAgent {}
    static class OrderHelper {}
}
