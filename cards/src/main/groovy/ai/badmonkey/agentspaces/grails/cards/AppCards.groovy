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
import ai.badmonkey.agentspaces.common.id.GroupId
import ai.badmonkey.agentspaces.discovery.AppCardPublisher
import ai.badmonkey.agentspaces.discovery.DiscoveryService
import ai.badmonkey.agentspaces.identity.PeerIdentity
import groovy.transform.CompileStatic
import org.springframework.core.env.Environment

import java.time.Duration
import java.time.Instant
import java.time.InstantSource

/**
 * Validates, publishes, and withdraws controller-declared {@link AppCard}s under {@code /apps/<app>/}
 * using {@link AppCardPublisher} and the closed core {@link AppCard#KINDS} set (GL-D-05, GL-D-10, GL-D-15).
 */
@CompileStatic
final class AppCards {

    static final Duration DEFAULT_TTL = Duration.ofMinutes(15)

    private AppCards() {}

    static boolean hasAppCard(Class<?> controllerClass) {
        !GrailsCardDeclarationReader.readStaticMap(controllerClass, 'appCard').isEmpty()
    }

    /**
     * Validates a controller's {@code static appCard} declaration without advertising it (§3.12 Step 1, GL-D-05).
     */
    static AppCardSpec validate(Class<?> controllerClass, String advertisedBaseUrl, Environment env) {
        Map<String, Object> meta = GrailsCardDeclarationReader.readStaticMap(controllerClass, 'appCard')
        if (meta.isEmpty()) {
            throw new IllegalArgumentException("Controller ${controllerClass.name} does not declare static appCard")
        }
        String name = meta.get('name') != null ? String.valueOf(meta.get('name')).trim() : ''
        if (name.isBlank()) {
            throw new IllegalArgumentException("Controller ${controllerClass.name} static appCard is missing 'name' (GL-D-05)")
        }
        if (CardSettings.RESERVED_NAMES.contains(name)) {
            throw new IllegalArgumentException("Controller ${controllerClass.name} uses reserved card name '${name}'")
        }
        String kind = meta.get('kind') != null ? String.valueOf(meta.get('kind')).trim() : 'peer'
        if (!AppCard.KINDS.contains(kind)) {
            throw new IllegalArgumentException(
                    "Controller ${controllerClass.name} static appCard kind '${kind}' is outside closed AppCard.KINDS ${AppCard.KINDS} (GL-D-05, GL-D-15)")
        }
        String shape = meta.get('shape') != null ? String.valueOf(meta.get('shape')).trim() : 'web'
        if (!AppCard.SHAPES.contains(shape)) {
            throw new IllegalArgumentException(
                    "Controller ${controllerClass.name} static appCard shape '${shape}' is outside AppCard.SHAPES ${AppCard.SHAPES} (GL-D-15)")
        }
        String version = meta.get('version') != null ? String.valueOf(meta.get('version')).trim() : '1'
        String owner = meta.get('owner') != null ? String.valueOf(meta.get('owner')).trim() : name
        List<String> reads = toStringList(meta.get('reads'))
        List<String> actions = toStringList(meta.get('actions'))
        List<String> views = toStringList(meta.get('views'))
        Duration ttl = meta.get('ttl') != null
                ? GrailsCardDeclarationReader.parseDuration(String.valueOf(meta.get('ttl')), "AppCard ${controllerClass.name} ttl")
                : DEFAULT_TTL

        String baseUrl = resolveBaseUrl(controllerClass, advertisedBaseUrl, env)
        String normalizedBase = baseUrl.endsWith('/') ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl
        String appUrl = "${normalizedBase}/apps/${name}/"

        new AppCardSpec(controllerClass, name, kind, shape, owner, version, appUrl, reads, actions, views, ttl)
    }

    static String resolveBaseUrl(Class<?> controllerClass, String configuredUrl, Environment env) {
        if (configuredUrl != null && !configuredUrl.isBlank()) {
            String trimmed = configuredUrl.trim()
            if (trimmed.contains('@') && trimmed.contains('://')) {
                throw new IllegalArgumentException(
                        "grails.agentspaces.cards.advertised-url must not embed credentials (GL-Q-SEC-07)")
            }
            return trimmed
        }
        String bindHost = env != null ? env.getProperty('server.address', '127.0.0.1') : '127.0.0.1'
        boolean loopback = isLoopback(bindHost)
        String grailsEnv = env != null ? env.getProperty('grails.env', '') : ''
        if (!loopback || 'production'.equalsIgnoreCase(grailsEnv)) {
            throw new IllegalStateException(
                    "Controller ${controllerClass.name} declares static appCard, which requires " +
                    "'grails.agentspaces.cards.advertised-url' when bound off loopback (server.address=${bindHost}) or in production (GL-D-05)")
        }
        String port = env != null ? env.getProperty('local.server.port', env.getProperty('server.port', '8080')) : '8080'
        "http://127.0.0.1:${port}"
    }

    static boolean isLoopback(String host) {
        host == null || host.isBlank() || host == '127.0.0.1' || host == 'localhost' || host == '::1'
    }

    static RunningAppCard start(AppCardSpec spec,
                                PeerIdentity identity,
                                GroupId groupId,
                                DiscoveryService discovery,
                                InstantSource clock) {
        AppCardPublisher publisher = new AppCardPublisher(identity, discovery)
        RunningAppCard running = new RunningAppCard(spec, identity, groupId, publisher, clock)
        running.publishNow()
        running
    }

    private static List<String> toStringList(Object raw) {
        if (raw instanceof Collection) {
            return ((Collection<?>) raw).collect { String.valueOf(it) }
        }
        Collections.emptyList()
    }

    @CompileStatic
    static final class AppCardSpec {
        final Class<?> controllerClass
        final String name
        final String kind
        final String shape
        final String owner
        final String version
        final String url
        final List<String> reads
        final List<String> actions
        final List<String> views
        final Duration ttl

        AppCardSpec(Class<?> controllerClass, String name, String kind, String shape, String owner,
                    String version, String url, List<String> reads, List<String> actions,
                    List<String> views, Duration ttl) {
            this.controllerClass = controllerClass
            this.name = name
            this.kind = kind
            this.shape = shape
            this.owner = owner
            this.version = version
            this.url = url
            this.reads = List.copyOf(reads)
            this.actions = List.copyOf(actions)
            this.views = List.copyOf(views)
            this.ttl = ttl
        }

        String digestInput() {
            "app:${name}:${kind}:${shape}:${version}:${url}:${reads}:${actions}:${views}"
        }
    }

    @CompileStatic
    static final class RunningAppCard implements AutoCloseable {
        final AppCardSpec spec
        final PeerIdentity identity
        final GroupId groupId
        final AppCardPublisher publisher
        final InstantSource clock
        final String cardId

        RunningAppCard(AppCardSpec spec, PeerIdentity identity, GroupId groupId,
                       AppCardPublisher publisher, InstantSource clock) {
            this.spec = spec
            this.identity = identity
            this.groupId = groupId
            this.publisher = publisher
            this.clock = clock
            this.cardId = "aspace://${groupId.value()}/app/${spec.name}@${spec.version}/${identity.peerId().value()}"
        }

        void publishNow() {
            Instant now = clock.instant()
            AppCard card = new AppCard(
                    cardId,
                    identity.peerId(),
                    groupId,
                    now,
                    spec.ttl,
                    spec.name,
                    spec.kind,
                    spec.shape,
                    spec.owner,
                    spec.reads,
                    spec.actions,
                    '',
                    spec.url,
                    '',
                    spec.version,
                    spec.views,
                    null,
                    null,
                    null,
                    null,
                    null
            )
            publisher.publish(card)
        }

        @Override
        void close() {
            try {
                publisher.withdraw(cardId)
            } catch (Throwable ignored) {
            }
            try {
                publisher.close()
            } catch (Throwable ignored) {
            }
        }
    }
}
