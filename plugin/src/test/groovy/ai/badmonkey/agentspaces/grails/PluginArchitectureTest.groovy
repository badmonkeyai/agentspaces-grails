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

import ai.badmonkey.agentspaces.api.space.Space
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition
import spock.lang.Shared
import spock.lang.Specification

/**
 * Static architecture rules for the agentspaces-grails plugin (GL-B-05, GL-E-04).
 */
class PluginArchitectureTest extends Specification {

    @Shared
    JavaClasses pluginClasses = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages('ai.badmonkey.agentspaces.grails')

    def 'plugin classes never import peering, transport, or wire packages (GL-B-05)'() {
        expect:
        !pluginClasses.isEmpty()

        when:
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage('ai.badmonkey.agentspaces.grails..')
                .should().dependOnClassesThat().resideInAnyPackage(
                        'ai.badmonkey.agentspaces.peering..',
                        'ai.badmonkey.agentspaces.transport..',
                        'ai.badmonkey.agentspaces.wire..'
                )
                .because('GL-B-05: the plugin layers over the starter facade and never grows a second fabric')
                .check(pluginClasses)

        then:
        noExceptionThrown()
    }

    def 'SpaceEventBridge is strictly one-way and never writes or takes from a space (GL-E-04)'() {
        given:
        def mutatingSpaceCall = new com.tngtech.archunit.base.DescribedPredicate<com.tngtech.archunit.core.domain.JavaCall<?>>('write/take on Space') {
            @Override
            boolean test(com.tngtech.archunit.core.domain.JavaCall<?> call) {
                call.target.owner.isEquivalentTo(Space) &&
                        call.target.name in ['write', 'take', 'takeIfPresent', 'takeAll']
            }
        }

        when:
        ArchRuleDefinition.noClasses()
                .that().haveNameMatching('.*SpaceEventBridge.*')
                .should().callMethodWhere(mutatingSpaceCall)
                .because('GL-E-04: SpaceEventBridge subscribes via Space.notify and publishes to EventBus only')
                .check(pluginClasses)

        then:
        noExceptionThrown()
    }
}
