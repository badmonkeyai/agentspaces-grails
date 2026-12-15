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
import ai.badmonkey.agentspaces.agent.annotation.Durations
import ai.badmonkey.agentspaces.api.ad.AgentCard
import ai.badmonkey.agentspaces.api.ad.PeerAdvertisement
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.api.space.Template
import ai.badmonkey.agentspaces.console.ConsoleView
import ai.badmonkey.agentspaces.discovery.DiscoveryService
import ai.badmonkey.agentspaces.spring.AgentSpacesLifecycle
import groovy.json.JsonOutput
import groovy.transform.CompileStatic
import org.apache.grails.core.cli.ApplicationCommand
import org.apache.grails.core.cli.ExecutionContext
import org.springframework.context.ConfigurableApplicationContext

import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Grails 9 application command {@code agentspaces-status} (GL-S-01, GL-Q-SEC-02, GL-Q-MNT-03).
 *
 * <p>Reads only the starter's {@link ConsoleView} (when present), {@link DiscoveryService}, and
 * space statistics; keeps no inventory of its own and emits no entry payload or configuration value.
 */
@CompileStatic
class AgentspacesStatusCommand implements ApplicationCommand {

    private static final int COUNT_LIMIT = 10_000

    private ConfigurableApplicationContext applicationContext

    @Override
    String getName() {
        'agentspaces-status'
    }

    @Override
    String getDescription() {
        'Reports starter version, security profile, joined groups, members, agent cards, and space counts (--json, --timeout).'
    }

    @Override
    ConfigurableApplicationContext getApplicationContext() {
        applicationContext
    }

    @Override
    void setApplicationContext(ConfigurableApplicationContext applicationContext) {
        this.applicationContext = applicationContext
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        if (applicationContext == null) {
            System.err.println('agentspaces-status requires an active ApplicationContext')
            return false
        }
        List<String> args = executionContext?.commandLine?.remainingArgs ?: Collections.emptyList()
        execute(applicationContext, args, System.out)
    }

    /**
     * Executes the status report against {@code ctx}, writing formatted text or JSON to {@code out}.
     * Returns {@code true} when joined within {@code --timeout} (exit 0), {@code false} otherwise (exit 1).
     */
    static boolean execute(ConfigurableApplicationContext ctx, List<String> args, PrintStream out) {
        boolean json = false
        Duration timeout = Duration.ofSeconds(30)
        List<String> safeArgs = args ?: Collections.emptyList()
        for (int i = 0; i < safeArgs.size(); i++) {
            String a = safeArgs.get(i)
            if (a == '--json') {
                json = true
            } else if (a == '--timeout' && i + 1 < safeArgs.size()) {
                timeout = Durations.parse(safeArgs.get(++i))
            } else if (a.startsWith('--timeout=')) {
                timeout = Durations.parse(a.substring('--timeout='.length()))
            }
        }

        boolean joined = awaitJoined(ctx, timeout)
        Map<String, Object> report = buildReport(ctx, joined)
        if (json) {
            out.println(JsonOutput.toJson(report))
        } else {
            printText(report, out)
        }
        joined
    }

    static Map<String, Object> buildReport(ConfigurableApplicationContext ctx, boolean joined) {
        String starterVer = AgentSpaces.class.package?.implementationVersion ?: '0.8.0'
        String profile = ctx.environment.getProperty('agentspaces.security.profile', 'mtls')
        AgentSpaces spaces = ctx.getBeanProvider(AgentSpaces).getIfAvailable()
        ConsoleView consoleView = ctx.getBeanProvider(ConsoleView).getIfAvailable()

        Map<String, ConsoleView.SpaceStats> consoleStatsBySpace = new LinkedHashMap<>()
        if (consoleView != null) {
            for (ConsoleView.SpaceStats st : consoleView.spaces()) {
                consoleStatsBySpace.put(st.name(), st)
            }
        }

        List<Map<String, Object>> groupRows = new ArrayList<>()
        if (spaces != null) {
            for (String groupName : new TreeSet<>(spaces.groupNames())) {
                AgentSpaces.GroupContext gctx = spaces.group(groupName)
                DiscoveryService discovery = null
                try {
                    discovery = gctx.discovery()
                } catch (IllegalStateException ignored) {
                    // Local group wired without DiscoveryService
                }

                List<Map<String, Object>> memberRows = new ArrayList<>()
                if (consoleView != null) {
                    for (ConsoleView.MemberRow m : consoleView.members()) {
                        Map<String, Object> row = new LinkedHashMap<>()
                        row.put('peer', m.peer())
                        row.put('roles', new ArrayList<>(m.roles()))
                        row.put('suspect', m.suspect())
                        memberRows.add(row)
                    }
                } else if (discovery != null) {
                    for (PeerAdvertisement pa : discovery.find(PeerAdvertisement) { true }) {
                        Map<String, Object> row = new LinkedHashMap<>()
                        row.put('peer', String.valueOf(pa.issuer()))
                        row.put('roles', pa.roles().collect { it.name() })
                        row.put('suspect', false)
                        memberRows.add(row)
                    }
                }

                List<Map<String, Object>> cardRows = new ArrayList<>()
                if (discovery != null) {
                    for (AgentCard card : discovery.find(AgentCard) { true }) {
                        Map<String, Object> crow = new LinkedHashMap<>()
                        crow.put('agent', String.valueOf(card.agent()))
                        crow.put('issuer', String.valueOf(card.issuer()))
                        crow.put('description', card.description() ?: '')
                        crow.put('goals', new ArrayList<>(card.goals() ?: Collections.emptyList()))
                        crow.put('consumes', new ArrayList<>(card.consumes() ?: Collections.emptyList()))
                        crow.put('produces', new ArrayList<>(card.produces() ?: Collections.emptyList()))
                        cardRows.add(crow)
                    }
                }

                List<Map<String, Object>> spaceRows = new ArrayList<>()
                for (String spaceName : new TreeSet<>(gctx.spaceNames())) {
                    ConsoleView.SpaceStats cs = consoleStatsBySpace.get(spaceName)
                    Space sp = gctx.space(spaceName)
                    int waiting = sp.readAllEntries(Template.of(Object), COUNT_LIMIT).size()
                    int claimed = cs != null ? Math.max(0, cs.inProgress()) : 0
                    int present = waiting + claimed
                    Map<String, Object> srow = new LinkedHashMap<>()
                    srow.put('name', spaceName)
                    srow.put('present', present)
                    srow.put('claimed', claimed)
                    srow.put('waiting', waiting)
                    spaceRows.add(srow)
                }

                Map<String, Object> grow = new LinkedHashMap<>()
                grow.put('name', groupName)
                grow.put('members', memberRows)
                grow.put('cards', cardRows)
                grow.put('spaces', spaceRows)
                groupRows.add(grow)
            }
        }

        List<Map<String, Object>> localCardRows = new ArrayList<>()
        LocalCardStatusProvider localCards = ctx.getBeanProvider(LocalCardStatusProvider).getIfAvailable()
        if (localCards != null) {
            for (LocalCardStatusProvider.LocalCardStatus st : localCards.localCardStatuses()) {
                Map<String, Object> lrow = new LinkedHashMap<>()
                lrow.put('name', st.name)
                lrow.put('kind', st.kind)
                lrow.put('state', st.state)
                lrow.put('revision', st.revision)
                localCardRows.add(lrow)
            }
        }

        Map<String, Object> report = new LinkedHashMap<>()
        report.put('joined', joined)
        report.put('starterVersion', starterVer)
        report.put('profile', profile)
        report.put('groups', groupRows)
        report.put('localCards', localCardRows)
        report
    }

    @SuppressWarnings('unchecked')
    private static void printText(Map<String, Object> report, PrintStream out) {
        out.println("AgentSpaces Status: joined=${report['joined']} starter=${report['starterVersion']} profile=${report['profile']}")
        List<Map<String, Object>> groups = (List<Map<String, Object>>) report['groups']
        for (Map<String, Object> g : groups) {
            out.println("Group: ${g['name']}")
            List<Map<String, Object>> members = (List<Map<String, Object>>) g['members']
            out.println("  Members (${members.size()}):")
            for (Map<String, Object> m : members) {
                out.println("    - ${m['peer']} roles=${m['roles']} suspect=${m['suspect']}")
            }
            List<Map<String, Object>> cards = (List<Map<String, Object>>) g['cards']
            out.println("  Cards (${cards.size()}):")
            for (Map<String, Object> c : cards) {
                out.println("    - ${c['agent']}: ${c['description']}")
            }
            List<Map<String, Object>> spaces = (List<Map<String, Object>>) g['spaces']
            out.println("  Spaces (${spaces.size()}):")
            for (Map<String, Object> s : spaces) {
                out.println("    - ${s['name']}: present=${s['present']} claimed=${s['claimed']} waiting=${s['waiting']}")
            }
        }
        List<Map<String, Object>> localCards = (List<Map<String, Object>>) report['localCards']
        if (localCards != null && !localCards.isEmpty()) {
            out.println("Local Cards (${localCards.size()}):")
            for (Map<String, Object> lc : localCards) {
                out.println("  - ${lc['name']} [${lc['kind']}]: state=${lc['state']} rev=${lc['revision']}")
            }
        }
    }

    private static boolean awaitJoined(ConfigurableApplicationContext ctx, Duration timeout) {
        long deadlineNanos = System.nanoTime() + Math.max(1L, timeout.toNanos())
        while (System.nanoTime() < deadlineNanos) {
            AgentSpacesLifecycle lifecycle = ctx.getBeanProvider(AgentSpacesLifecycle).getIfAvailable()
            AgentSpaces spaces = ctx.getBeanProvider(AgentSpaces).getIfAvailable()
            boolean running = lifecycle == null || lifecycle.isRunning()
            boolean hasGroups = spaces != null && !spaces.groupNames().isEmpty()
            if (running && hasGroups) {
                return true
            }
            try {
                TimeUnit.MILLISECONDS.sleep(50L)
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        false
    }
}
