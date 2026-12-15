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
import ai.badmonkey.agentspaces.api.ad.AgentCard
import ai.badmonkey.agentspaces.console.ConsoleView
import ai.badmonkey.agentspaces.discovery.DiscoveryService
import groovy.xml.XmlUtil
import org.springframework.beans.factory.ObjectProvider

/**
 * Grails GSP tag library ({@code <as:*>}) rendering group members, cards, spaces, and waiting counts
 * from the starter's {@link ConsoleView} and local card status provider
 * (GL-K-05, GL-D-18, GL-Q-SEC-02, GL-Q-SEC-05, GL-Q-SEC-07).
 *
 * <p>Every dynamic value is HTML-escaped so markup in peer ids, card descriptions, or space names
 * renders strictly as text (GL-Q-SEC-05). No entry payload or configuration value is ever rendered.
 */
class AgentSpacesTagLib {

    static final String CONSOLE_DISABLED_MESSAGE =
            'AgentSpaces console view is not enabled; set agentspaces.console.enabled=true to render fleet state.'

    static namespace = 'as'
    static defaultEncodeAs = [taglib: 'raw']

    ConsoleViewAccessor consoleViewAccessor
    ObjectProvider<AgentSpaces> agentSpacesProvider
    ObjectProvider<LocalCardStatusProvider> localCardStatusProvider

    /**
     * Renders group members from {@link ConsoleView}, or one guidance line naming
     * {@code agentspaces.console.enabled} when absent (GL-K-05).
     */
    def members = { attrs ->
        out << renderMembers()
    }

    String renderMembers() {
        ConsoleView view = resolveConsoleView()
        if (view == null) {
            return "<p class=\"as-notice\">${escapeHtml(CONSOLE_DISABLED_MESSAGE)}</p>"
        }
        StringBuilder sb = new StringBuilder('<ul class="as-members">')
        for (ConsoleView.MemberRow m : view.members()) {
            String peer = escapeHtml(String.valueOf(m.peer()))
            String roles = escapeHtml((m.roles() ?: []).join(', '))
            String status = m.suspect() ? 'suspect' : 'live'
            sb.append("<li><span class=\"as-peer\">${peer}</span> <span class=\"as-roles\">${roles}</span> <span class=\"as-state\">${status}</span></li>")
        }
        sb.append('</ul>').toString()
    }

    /**
     * Renders advertised cards. With {@code local="true"}, renders cards published by this process
     * with their kinds, states, and revisions (GL-D-18, GL-Q-SEC-07).
     */
    def cards = { attrs ->
        boolean localOnly = Boolean.parseBoolean(String.valueOf(attrs?.local ?: 'false'))
        out << renderCards(localOnly)
    }

    String renderCards(boolean localOnly) {
        if (localOnly) {
            LocalCardStatusProvider provider = localCardStatusProvider?.getIfAvailable()
            List<LocalCardStatusProvider.LocalCardStatus> statuses = provider != null
                    ? provider.localCardStatuses()
                    : Collections.emptyList()
            StringBuilder sb = new StringBuilder('<ul class="as-local-cards">')
            for (LocalCardStatusProvider.LocalCardStatus st : statuses) {
                sb.append("<li><span class=\"as-card-name\">${escapeHtml(st.name)}</span> ")
                        .append("<span class=\"as-card-kind\">${escapeHtml(st.kind)}</span> ")
                        .append("<span class=\"as-card-state\">${escapeHtml(st.state)}</span> ")
                        .append("<span class=\"as-card-rev\">rev ${st.revision}</span></li>")
            }
            return sb.append('</ul>').toString()
        }

        ConsoleView view = resolveConsoleView()
        AgentSpaces spaces = agentSpacesProvider?.getIfAvailable()
        if (view == null && spaces == null) {
            return "<p class=\"as-notice\">${escapeHtml(CONSOLE_DISABLED_MESSAGE)}</p>"
        }

        List<AgentCard> found = new ArrayList<>()
        if (spaces != null) {
            for (String g : new TreeSet<>(spaces.groupNames())) {
                try {
                    DiscoveryService d = spaces.group(g).discovery()
                    found.addAll(d.find(AgentCard) { true })
                } catch (IllegalStateException ignored) {
                }
            }
        }
        StringBuilder sb = new StringBuilder('<ul class="as-cards">')
        for (AgentCard card : found) {
            String agent = escapeHtml(String.valueOf(card.agent()))
            String desc = escapeHtml(card.description() ?: '')
            sb.append("<li><span class=\"as-card-agent\">${agent}</span>: <span class=\"as-card-desc\">${desc}</span></li>")
        }
        sb.append('</ul>').toString()
    }

    /**
     * Renders space names and present/claimed/waiting counts from {@link ConsoleView} (never entry
     * payloads, GL-K-05, GL-Q-SEC-02).
     */
    def spaces = { attrs ->
        out << renderSpaces()
    }

    String renderSpaces() {
        ConsoleView view = resolveConsoleView()
        if (view == null) {
            return "<p class=\"as-notice\">${escapeHtml(CONSOLE_DISABLED_MESSAGE)}</p>"
        }
        StringBuilder sb = new StringBuilder('<table class="as-spaces"><thead><tr><th>Space</th><th>Waiting</th><th>Claimed</th></tr></thead><tbody>')
        for (ConsoleView.SpaceStats st : view.spaces()) {
            String name = escapeHtml(st.name())
            int waiting = Math.max(0, st.queued())
            int claimed = Math.max(0, st.inProgress())
            sb.append("<tr><td>${name}</td><td>${waiting}</td><td>${claimed}</td></tr>")
        }
        sb.append('</tbody></table>').toString()
    }

    /**
     * Convenience tag rendering members, cards, and spaces together.
     */
    def fleet = { attrs ->
        boolean localOnly = Boolean.parseBoolean(String.valueOf(attrs?.local ?: 'false'))
        out << "<section class=\"as-fleet\">${renderMembers()}${renderCards(localOnly)}${renderSpaces()}</section>"
    }

    private ConsoleView resolveConsoleView() {
        consoleViewAccessor?.getConsoleView()
    }

    static String escapeHtml(String text) {
        if (text == null) {
            return ''
        }
        XmlUtil.escapeXml(text).replace("'", '&#39;')
    }
}
