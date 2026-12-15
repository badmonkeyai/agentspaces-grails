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

import ai.badmonkey.agentspaces.agent.AgentSpaces
import ai.badmonkey.agentspaces.api.ad.PeerAdvertisement
import ai.badmonkey.agentspaces.console.ConsoleView
import ai.badmonkey.agentspaces.discovery.DiscoveryService
import ai.badmonkey.agentspaces.spring.AgentSpacesLifecycle
import groovy.transform.CompileStatic
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.health.contributor.HealthIndicator

import java.util.function.BooleanSupplier

/**
 * Spring Boot 4.2 {@link HealthIndicator} contributed as {@code agentspaces}
 * (GL-K-04, GL-Q-AVL-02, GL-Q-SEC-07).
 *
 * <p>Reports:
 * <ul>
 *   <li>{@code OUT_OF_SERVICE} while draining or while joining (or not yet joined when
 *       {@code grails.agentspaces.required: true}),</li>
 *   <li>{@code UP} once joined, with group names, view size, bound agent count, and optional
 *       local card statuses (never any setting value or secret).</li>
 * </ul>
 */
@CompileStatic
class AgentSpacesHealthIndicator implements HealthIndicator {

    private final ObjectProvider<AgentSpaces> spacesProvider
    private final BooleanSupplier lifecycleRunningCheck
    private final ObjectProvider<AgentDrain> drainProvider
    private final ObjectProvider<ConsoleView> consoleViewProvider
    private final ObjectProvider<LocalCardStatusProvider> cardStatusProvider
    private final GrailsAgentSpacesProperties properties

    AgentSpacesHealthIndicator(ObjectProvider<AgentSpaces> spacesProvider,
                               ObjectProvider<AgentSpacesLifecycle> lifecycleProvider,
                               ObjectProvider<AgentDrain> drainProvider,
                               ObjectProvider<ConsoleView> consoleViewProvider,
                               ObjectProvider<LocalCardStatusProvider> cardStatusProvider,
                               GrailsAgentSpacesProperties properties) {
        this(spacesProvider, {
            AgentSpacesLifecycle lc = lifecycleProvider?.getIfAvailable()
            lc == null || lc.isRunning()
        } as BooleanSupplier, drainProvider, consoleViewProvider, cardStatusProvider, properties)
    }

    AgentSpacesHealthIndicator(ObjectProvider<AgentSpaces> spacesProvider,
                               BooleanSupplier lifecycleRunningCheck,
                               ObjectProvider<AgentDrain> drainProvider,
                               ObjectProvider<ConsoleView> consoleViewProvider,
                               ObjectProvider<LocalCardStatusProvider> cardStatusProvider,
                               GrailsAgentSpacesProperties properties) {
        this.spacesProvider = spacesProvider
        this.lifecycleRunningCheck = lifecycleRunningCheck ?: ({ true } as BooleanSupplier)
        this.drainProvider = drainProvider
        this.consoleViewProvider = consoleViewProvider
        this.cardStatusProvider = cardStatusProvider
        this.properties = properties ?: new GrailsAgentSpacesProperties()
    }

    @Override
    Health health() {
        AgentDrain drain = drainProvider.getIfAvailable()
        if (drain != null && drain.isDraining()) {
            return Health.outOfService()
                    .withDetail('state', 'draining')
                    .withDetail('boundAgents', drain.boundAgents().size())
                    .build()
        }

        AgentSpaces spaces = spacesProvider.getIfAvailable()
        boolean lifecycleRunning = lifecycleRunningCheck.asBoolean
        List<String> groups = spaces != null ? new ArrayList<>(new TreeSet<>(spaces.groupNames())) : Collections.<String>emptyList()
        boolean joined = lifecycleRunning && !groups.isEmpty()

        int boundAgents = drain != null ? drain.boundAgents().size() : 0
        int viewSize = computeViewSize(spaces, groups)
        List<Map<String, Object>> localCards = collectLocalCardSummaries()

        if (!joined) {
            Health.Builder builder = Health.outOfService()
                    .withDetail('state', 'joining')
                    .withDetail('required', properties.required)
                    .withDetail('groups', groups)
                    .withDetail('viewSize', viewSize)
                    .withDetail('boundAgents', boundAgents)
            if (!localCards.isEmpty()) {
                builder.withDetail('cards', localCards)
            }
            return builder.build()
        }

        Health.Builder builder = Health.up()
                .withDetail('state', 'joined')
                .withDetail('groups', groups)
                .withDetail('viewSize', viewSize)
                .withDetail('boundAgents', boundAgents)
        if (!localCards.isEmpty()) {
            builder.withDetail('cards', localCards)
        }
        builder.build()
    }

    private int computeViewSize(AgentSpaces spaces, List<String> groups) {
        ConsoleView view = consoleViewProvider.getIfAvailable()
        if (view != null) {
            return view.members().size()
        }
        if (spaces == null) {
            return 0
        }
        Set<String> peers = new LinkedHashSet<>()
        for (String groupName : groups) {
            try {
                DiscoveryService discovery = spaces.group(groupName).discovery()
                for (PeerAdvertisement pa : discovery.find(PeerAdvertisement) { true }) {
                    peers.add(String.valueOf(pa.issuer()))
                }
            } catch (IllegalStateException ignored) {
                // Local group without discovery
            }
        }
        peers.size()
    }

    private List<Map<String, Object>> collectLocalCardSummaries() {
        LocalCardStatusProvider provider = cardStatusProvider.getIfAvailable()
        if (provider == null) {
            return Collections.emptyList()
        }
        List<Map<String, Object>> rows = new ArrayList<>()
        for (LocalCardStatusProvider.LocalCardStatus st : provider.localCardStatuses()) {
            Map<String, Object> row = new LinkedHashMap<>()
            row.put('name', st.name)
            row.put('kind', st.kind)
            row.put('state', st.state)
            row.put('revision', st.revision)
            rows.add(row)
        }
        rows
    }
}
