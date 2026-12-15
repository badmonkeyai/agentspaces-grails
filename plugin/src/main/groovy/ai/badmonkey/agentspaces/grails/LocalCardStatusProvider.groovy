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

import groovy.transform.CompileStatic

/**
 * Optional SPI implemented by card registries (such as {@code agentspaces-grails-cards}) so
 * {@link AgentSpacesHealthIndicator}, {@link AgentspacesStatusCommand}, and
 * {@code AgentSpacesTagLib} can report local card states without coupling {@code agentspaces-grails}
 * to the cards plugin (GL-D-01, GL-D-18, GL-Q-SEC-07).
 *
 * <p>Implementations MUST expose only logical card identifiers, kinds, states, and revisions —
 * never configuration values or secrets.
 */
@CompileStatic
interface LocalCardStatusProvider {

    List<LocalCardStatus> localCardStatuses()

    @CompileStatic
    static final class LocalCardStatus {
        final String key
        final String kind
        final String name
        final String state
        final int revision

        LocalCardStatus(String key, String kind, String name, String state, int revision) {
            this.key = key
            this.kind = kind
            this.name = name
            this.state = state
            this.revision = revision
        }
    }
}
