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

import org.codehaus.groovy.control.CompilerConfiguration
import spock.lang.Specification

/**
 * Verifies command-object parameter validation for card artefacts (GL-D-19).
 */
class CardValidationSpec extends Specification {

    static class StockQuery {
        String warehouse
        Integer minQty
        String skuPrefix

        static constraints = {
            warehouse nullable: false, blank: false, inList: ['east', 'west', 'central']
            minQty nullable: true, min: 0, max: 1000
            skuPrefix nullable: true, matches: '[A-Z]+-[0-9]*'
        }
    }

    static class SampleValidatedCard {
        static validate = [onHand: StockQuery]
    }

    def 'CardValidation accepts valid parameters and rejects constraint violations with clear messages (GL-D-19)'() {
        when: 'valid parameters'
        CardValidation.validateMethod(new SampleValidatedCard(), 'onHand', [warehouse: 'east', minQty: '10', skuPrefix: 'SKU-1'])

        then:
        noExceptionThrown()

        when: 'invalid warehouse and negative minQty'
        CardValidation.validateMethod(new SampleValidatedCard(), 'onHand', [warehouse: 'north', minQty: -5, skuPrefix: 'bad'])

        then:
        CardValidation.CardValidationException ex = thrown()
        ex.violations.size() == 3
        ex.message.contains('warehouse')
        ex.message.contains('minQty')
        ex.message.contains('skuPrefix')
    }

    def 'CardTransactionalTransformation weaves static validate check into @AssetQuery before method body runs (GL-D-19)'() {
        given:
        String src = '''
            package demo
            import ai.badmonkey.agentspaces.connect.annotation.AssetQuery
            import ai.badmonkey.agentspaces.connect.annotation.Param
            import ai.badmonkey.agentspaces.grails.cards.CardValidationSpec

            class GuardedStockCard {
                static transactional = false
                static validate = [onHand: CardValidationSpec.StockQuery]
                boolean bodyExecuted = false

                @AssetQuery(name = 'guarded-stock', description = 'Guarded query')
                List<Map<String, String>> onHand(@Param('warehouse') String warehouse) {
                    bodyExecuted = true
                    [[warehouse: warehouse]]
                }
            }
        '''
        def loader = new GroovyClassLoader(this.class.classLoader, new CompilerConfiguration())
        Class<?> cardClass = loader.parseClass(src, '/tmp/app/grails-app/cards/demo/GuardedStockCard.groovy')
        def card = cardClass.getDeclaredConstructor().newInstance()

        when: 'invalid parameter passed to @AssetQuery method'
        card.onHand('invalid-zone')

        then: 'CardValidationException thrown BEFORE body runs'
        thrown(CardValidation.CardValidationException)
        !card.bodyExecuted

        when: 'valid parameter passed'
        def rows = card.onHand('east')

        then: 'body runs normally'
        card.bodyExecuted
        rows == [[warehouse: 'east']]
    }
}
