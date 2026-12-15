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
package ai.badmonkey.agentspaces.grails.cards.examples

import grails.plugins.Plugin

/**
 * Reference Grails 9 card plugin using only the JDK and Groovy (GL-D-14).
 */
class AgentspacesCardsExamplesGrailsPlugin extends Plugin {
    def grailsVersion = '9.0.0-M1 > *'
    def title = 'AgentSpaces Grails Cards Examples Plugin'
    def author = 'Bad Monkey, Inc.'
    def license = 'APACHE'
    def description = 'Reference card plugin demonstrating CSV and table-profile AssetCards using JDK and Groovy only.'
    def loadAfter = ['agentspacesCards']
}
