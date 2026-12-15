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

import ai.badmonkey.agentspaces.api.ad.AppCard
import ai.badmonkey.agentspaces.api.ad.AssetCard
import ai.badmonkey.agentspaces.api.ad.ModelCard
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition
import spock.lang.Shared
import spock.lang.Specification

/**
 * Architecture and core card-shape checks for agentspaces-grails-cards (GL-B-05, GL-D-01, GL-D-15).
 */
class CardsArchitectureAndShapesTest extends Specification {

    @Shared
    JavaClasses cardClasses = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages('ai.badmonkey.agentspaces.grails.cards')

    def 'cards plugin never imports peering, transport, wire, or closed-platform packages (GL-B-05, GL-D-01)'() {
        expect:
        !cardClasses.isEmpty()

        when:
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage('ai.badmonkey.agentspaces.grails.cards..')
                .should().dependOnClassesThat().resideInAnyPackage(
                        'ai.badmonkey.agentspaces.peering..',
                        'ai.badmonkey.agentspaces.transport..',
                        'ai.badmonkey.agentspaces.wire..',
                        'ai.badmonkey.bma..'
                )
                .because('GL-D-01 / GL-B-05: cards plugin plugs strictly into open core connector and discovery seams')
                .check(cardClasses)

        then:
        noExceptionThrown()
    }

    def 'cards plugin uses only core card record shapes with no custom card fields or kinds (GL-D-15)'() {
        expect:
        AssetCard.isRecord()
        ModelCard.isRecord()
        AppCard.isRecord()
        AppCard.KINDS.contains('peer')
        ModelCard.TASKS.contains('classify')
        !cardClasses.any { it.simpleName.endsWith('CardRecord') || it.simpleName == 'CustomAppCard' }
    }
}
