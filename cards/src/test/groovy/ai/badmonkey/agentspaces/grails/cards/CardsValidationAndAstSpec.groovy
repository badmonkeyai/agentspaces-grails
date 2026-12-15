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

import ai.badmonkey.agentspaces.connect.spi.AssetDeclarationReader
import org.codehaus.groovy.control.CompilationFailedException
import org.codehaus.groovy.control.CompilerConfiguration
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import spock.lang.Specification

/**
 * Verifies ServiceLoader discovery of GrailsCardDeclarationReader, card ASTs, ModelCards/AppCards
 * validation, cycle refusal, and jittered backoff bounds (GL-D-02..08, GL-D-11).
 */
class CardsValidationAndAstSpec extends Specification {

    record GoodReq(String requestId, String text) {}
    record GoodResp(String requestId, String label) {}
    record BadReq(String text) {}

    static class GoodModelCard {
        static card = [kind: 'model', task: 'classify', name: 'intent-clf']
        GoodResp predict(GoodReq r) { new GoodResp(r.requestId(), 'ok') }
    }

    static class BadTaskModelCard {
        static card = [kind: 'model', task: 'not-a-valid-task']
        GoodResp predict(GoodReq r) { new GoodResp(r.requestId(), 'ok') }
    }

    static class MissingRequestIdModelCard {
        static card = [kind: 'model', task: 'classify']
        GoodResp predict(BadReq r) { new GoodResp('1', 'ok') }
    }

    static class TwoPredictsModelCard {
        static card = [kind: 'model', task: 'classify']
        GoodResp predict(GoodReq r) { new GoodResp(r.requestId(), 'ok') }
        GoodResp predict(String other) { new GoodResp(other, 'ok') }
    }

    static class SampleBoardController {
        static appCard = [name: 'stock-board', version: '1', description: 'Live stock board']
    }

    static class BadKindController {
        static appCard = [name: 'bad-board', kind: 'custom-unknown']
    }

    def 'ServiceLoader discovers GrailsCardDeclarationReader (GL-D-03)'() {
        when:
        List<AssetDeclarationReader> readers = ServiceLoader.load(AssetDeclarationReader).collect()

        then:
        readers.any { it instanceof GrailsCardDeclarationReader }
    }

    def 'CardTransactionalTransformation weaves GORM transactions and honors opt-outs (GL-D-02)'() {
        given:
        def gcl = new GroovyClassLoader(Thread.currentThread().contextClassLoader, new CompilerConfiguration())

        when:
        Class<?> card = gcl.parseClass('''
            package test.cards
            import ai.badmonkey.agentspaces.connect.annotation.AssetOperation
            import ai.badmonkey.agentspaces.connect.annotation.AssetQuery
            import ai.badmonkey.agentspaces.connect.annotation.Param
            import grails.gorm.transactions.NotTransactional

            class SampleStockCard {
                @AssetQuery(name = 'stock-on-hand')
                List<Map> onHand(@Param('sku') String sku) { [] }

                @AssetOperation(asset = 'stock-on-hand', name = 'reserve')
                Map reserve(@Param('sku') String sku) { [:] }

                @NotTransactional
                @AssetQuery(name = 'stock-raw')
                List<Map> rawQuery() { [] }
            }
        ''', 'grails-app/cards/test/cards/SampleStockCard.groovy')

        then:
        card.declaredMethods.any { it.name == '$tt__onHand' }
        card.declaredMethods.any { it.name == '$tt__reserve' }
        !card.declaredMethods.any { it.name == '$tt__rawQuery' }
    }

    def 'CardCompileChecksTransformation refuses agent verbs in grails-app/cards (§3.11)'() {
        given:
        def gcl = new GroovyClassLoader(Thread.currentThread().contextClassLoader, new CompilerConfiguration())

        when:
        gcl.parseClass('''
            package test.cards
            import ai.badmonkey.agentspaces.agent.annotation.SpaceTake

            class WrongPlaceCard {
                @SpaceTake(space = 'orders', lease = '60s')
                void work(String s) {}
            }
        ''', 'grails-app/cards/test/cards/WrongPlaceCard.groovy')

        then:
        CompilationFailedException ex = thrown()
        ex.message.contains('grails-app/agents')
    }

    def 'ModelCards validation accepts valid card and refuses invalid task, missing requestId, or duplicate predict (GL-D-04)'() {
        when:
        def spec = ModelCards.validate(GoodModelCard)

        then:
        spec.name == 'intent-clf'
        spec.tasks == ['classify']

        when:
        ModelCards.validate(BadTaskModelCard)
        then:
        IllegalArgumentException e1 = thrown()
        e1.message.contains('BadTaskModelCard')
        e1.message.contains('ModelCard.TASKS')

        when:
        ModelCards.validate(MissingRequestIdModelCard)
        then:
        IllegalArgumentException e2 = thrown()
        e2.message.contains('MissingRequestIdModelCard')
        e2.message.contains('requestId')

        when:
        ModelCards.validate(TwoPredictsModelCard)
        then:
        IllegalArgumentException e3 = thrown()
        e3.message.contains('TwoPredictsModelCard')
    }

    def 'AppCards validation enforces /apps/<name>/, closed KINDS, and advertised-url off loopback (GL-D-05)'() {
        given:
        def devEnv = new StandardEnvironment()
        devEnv.propertySources.addFirst(new MapPropertySource('dev', ['grails.env': 'development', 'server.port': '8080']))

        when:
        def spec = AppCards.validate(SampleBoardController, null, devEnv)

        then:
        spec.name == 'stock-board'
        spec.kind == 'peer'
        spec.url == 'http://127.0.0.1:8080/apps/stock-board/'

        when: 'off-loopback bind without advertised-url'
        def offLoopback = new StandardEnvironment()
        offLoopback.propertySources.addFirst(new MapPropertySource('prod', ['server.address': '0.0.0.0']))
        AppCards.validate(SampleBoardController, null, offLoopback)

        then:
        IllegalStateException e1 = thrown()
        e1.message.contains('advertised-url')

        when: 'unknown AppCard kind'
        AppCards.validate(BadKindController, 'https://orders.example.com', devEnv)

        then:
        IllegalArgumentException e2 = thrown()
        e2.message.contains('AppCard.KINDS')
    }

    def 'CardRegistry topologicalSort orders upstream first, refuses cycles, and backoff stays in 1s..60s (GL-D-06, GL-D-08)'() {
        given:
        def emptySettings = new CardSettings('x', [:])
        def a = new CardRegistry.PreparedCard('a', 'asset', '1', 'aCard', Object, emptySettings, ['b'], 'd1', ['a'], null, null, null)
        def b = new CardRegistry.PreparedCard('b', 'asset', '1', 'bCard', Object, emptySettings, [], 'd2', ['b'], null, null, null)

        when:
        def ordered = CardRegistry.topologicalSort([a, b])

        then:
        ordered*.name == ['b', 'a']

        when: 'cycle a -> b -> a'
        def bCycle = new CardRegistry.PreparedCard('b', 'asset', '1', 'bCard', Object, emptySettings, ['a'], 'd2', ['b'], null, null, null)
        CardRegistry.topologicalSort([a, bCycle])

        then:
        IllegalStateException ex = thrown()
        ex.message.contains('cycle')

        and: 'jittered backoff bounds stay within 1s..60s'
        (0..12).every { int attempt ->
            long ms = CardRegistry.computeJitteredBackoffMs(attempt)
            ms >= 1_000L && ms <= 60_000L
        }
    }
}
