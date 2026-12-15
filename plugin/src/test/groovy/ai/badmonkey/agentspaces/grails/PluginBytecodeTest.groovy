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

import java.nio.charset.StandardCharsets

/**
 * Verifies Groovy 6 invokedynamic bytecode (no groovy-callsite dependency) and Spring 7 BeanRegistrar
 * usage with no deprecated doWithSpring hook (GL-B-04).
 */
class PluginBytecodeTest extends Specification {

    def 'plugin classes compile with Groovy 6 indy and no legacy CallSite bytecode (GL-B-04)'() {
        given:
        List<Class<?>> classes = [
                AgentspacesGrailsPlugin,
                AgentArtefactHandler,
                DevDefaults,
                GrailsAgentSpacesProperties,
                GrailsAgentSpacesAutoConfiguration,
                SpaceAware,
                AgentDrain,
                AgentReloader,
                SpaceEventBridge
        ]

        expect:
        classes.every { Class<?> c ->
            String resource = c.name.replace('.', '/') + '.class'
            byte[] bytes = c.classLoader.getResourceAsStream(resource).withCloseable { it.readAllBytes() }
            String ascii = new String(bytes, StandardCharsets.ISO_8859_1)
            !ascii.contains('org/codehaus/groovy/runtime/callsite/CallSite')
        }
    }

    def 'AgentspacesGrailsPlugin uses Spring 7 BeanRegistrar and does not define doWithSpring (GL-B-04)'() {
        expect:
        AgentspacesGrailsPlugin.declaredMethods.any { it.name == 'beanRegistrar' }
        !AgentspacesGrailsPlugin.declaredMethods.any { it.name == 'doWithSpring' }
        !AgentspacesGrailsPlugin.declaredFields.any { it.name == 'doWithSpring' }
    }
}
