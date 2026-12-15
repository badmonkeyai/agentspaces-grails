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

import ai.badmonkey.agentspaces.agent.AgentSpaces
import ai.badmonkey.agentspaces.api.ad.AssetCard
import ai.badmonkey.agentspaces.api.ad.ModelCard
import ai.badmonkey.agentspaces.api.space.Lease
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.api.space.SpaceEvent
import ai.badmonkey.agentspaces.api.space.Subscription
import ai.badmonkey.agentspaces.api.space.Template
import ai.badmonkey.agentspaces.common.id.PeerId
import ai.badmonkey.agentspaces.connect.AssetInvocations
import ai.badmonkey.agentspaces.connect.DataQueryClient
import ai.badmonkey.agentspaces.discovery.DiscoveryService
import ai.badmonkey.agentspaces.discovery.ModelCardPublisher
import ai.badmonkey.agentspaces.grails.GrailsAgentSpacesProperties
import groovy.transform.CompileStatic
import org.springframework.beans.factory.ObjectProvider

import java.lang.reflect.Method
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Client bean registered as {@code <camelName>Card} for each entry in
 * {@code grails.agentspaces.cards.clients} (GL-D-12, GL-Q-REL-08).
 *
 * <p>Resolves the target card by logical name from {@link DiscoveryService} on every call,
 * optionally constrained to a configured {@code issuer} peer id, and accepts answers ONLY from
 * the issuer of the resolved card (ASF-009, GL-D-12).
 */
@CompileStatic
class CardClient {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10)

    final String logicalName
    final String configuredGroup
    final String trustedIssuer

    private final ObjectProvider<AgentSpaces> spacesProvider
    private final ObjectProvider<GrailsAgentSpacesProperties> grailsPropsProvider

    CardClient(String logicalName,
               String configuredGroup,
               String trustedIssuer,
               ObjectProvider<AgentSpaces> spacesProvider,
               ObjectProvider<GrailsAgentSpacesProperties> grailsPropsProvider) {
        this.logicalName = Objects.requireNonNull(logicalName, 'logicalName')
        this.configuredGroup = configuredGroup
        this.trustedIssuer = (trustedIssuer == null || trustedIssuer.isBlank()) ? null : trustedIssuer.trim()
        this.spacesProvider = spacesProvider
        this.grailsPropsProvider = grailsPropsProvider
    }

    /**
     * Reads the resolved AssetCard using {@link DataQueryClient}, accepting answers only from the
     * resolved card's issuer (GL-D-12, GL-Q-REL-08).
     */
    DataQueryClient.Fetched read(Map<String, String> params = Collections.emptyMap(),
                                 Duration timeout = DEFAULT_TIMEOUT) {
        AgentSpaces.GroupContext gctx = resolveGroup()
        AssetCard card = resolveAssetCard(gctx.discovery())
        Space dataSpace = gctx.space('data')
        DataQueryClient client = new DataQueryClient(dataSpace, "card-client:${logicalName}", Set.of(card.issuer()))
        Map<String, String> safeParams = params != null ? params : Collections.<String, String>emptyMap()
        Optional<DataQueryClient.Fetched> fetched = client.fetch(card.asset(), safeParams, timeout)
        if (fetched.isEmpty()) {
            throw new IllegalStateException(
                    "Card '${logicalName}' (issuer ${card.issuer()}) did not answer DataQuery within ${timeout}")
        }
        fetched.get()
    }

    /**
     * Runs an operation on the resolved AssetCard via {@link AssetInvocations}, accepting answers
     * only from the resolved card's issuer (GL-D-12).
     */
    AssetInvocations.AssetInvocationResult invoke(String operation,
                                                  Map<String, String> params = Collections.emptyMap(),
                                                  Duration timeout = DEFAULT_TIMEOUT) {
        Objects.requireNonNull(operation, 'operation')
        AgentSpaces.GroupContext gctx = resolveGroup()
        AssetCard card = resolveAssetCard(gctx.discovery())
        Space dataSpace = gctx.space('data')
        Map<String, String> safeParams = params != null ? params : Collections.<String, String>emptyMap()
        try {
            return AssetInvocations.invoke(dataSpace, card, operation, safeParams, timeout)
                    .get(timeout.toMillis() + 500L, TimeUnit.MILLISECONDS)
        } catch (TimeoutException e) {
            throw new IllegalStateException(
                    "Card '${logicalName}' operation '${operation}' timed out after ${timeout}", e)
        } catch (ExecutionException e) {
            throw new IllegalStateException(
                    "Card '${logicalName}' operation '${operation}' failed: ${e.cause?.message ?: e.message}", e.cause ?: e)
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt()
            throw new IllegalStateException("Interrupted waiting for card '${logicalName}' operation '${operation}'", e)
        }
    }

    /**
     * Calls {@code predict} on a resolved {@link ModelCard} over its request space, correlating by
     * {@code requestId} and accepting responses only from the resolved card's issuer (GL-D-04, GL-D-12).
     */
    @SuppressWarnings('unchecked')
    <R> R predict(Object request, Class<R> responseType, Duration timeout = DEFAULT_TIMEOUT) {
        Objects.requireNonNull(request, 'request')
        Objects.requireNonNull(responseType, 'responseType')
        String requestId = extractRequestId(request)
        AgentSpaces.GroupContext gctx = resolveGroup()
        ModelCard card = resolveModelCard(gctx.discovery())
        String reqSpaceName = card.provenance()?.get('requestSpace') ?: 'data'
        Space reqSpace = gctx.space(reqSpaceName)
        PeerId expectedIssuer = card.issuer()

        Template<R> respTemplate = Template.of(responseType)
        CompletableFuture<R> future = new CompletableFuture<>()
        Subscription sub = reqSpace.notify(respTemplate, { SpaceEvent<R> ev ->
            if (ev.kind() == SpaceEvent.Kind.WRITTEN &&
                    ev.issuer() != null &&
                    expectedIssuer.equals(ev.issuer().peer())) {
                R val = ev.entry()
                if (val != null && requestId == extractRequestId(val)) {
                    future.complete(val)
                }
            }
        }, Lease.of(timeout.plus(Duration.ofSeconds(30))))
        try {
            reqSpace.write(request, Lease.of(timeout.plus(Duration.ofSeconds(30))))
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (TimeoutException e) {
            throw new IllegalStateException(
                    "ModelCard '${logicalName}' (issuer ${expectedIssuer}) did not answer requestId '${requestId}' within ${timeout}", e)
        } catch (ExecutionException e) {
            throw new IllegalStateException(
                    "ModelCard '${logicalName}' failed: ${e.cause?.message ?: e.message}", e.cause ?: e)
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt()
            throw new IllegalStateException("Interrupted waiting for ModelCard '${logicalName}'", e)
        } finally {
            sub.close()
        }
    }

    AssetCard resolveAssetCard(DiscoveryService discovery) {
        List<AssetCard> cards = discovery.find(AssetCard) { AssetCard c ->
            c.asset() == logicalName && matchesIssuer(c.issuer())
        }
        if (cards.isEmpty()) {
            throw new IllegalStateException(
                    "No AssetCard named '${logicalName}'" +
                    (trustedIssuer != null ? " from issuer '${trustedIssuer}'" : '') +
                    " is advertised in the group")
        }
        cards.sort { AssetCard a, AssetCard b -> b.issued() <=> a.issued() }
        cards.get(0)
    }

    ModelCard resolveModelCard(DiscoveryService discovery) {
        List<ModelCard> cards = discovery.find(ModelCard) { ModelCard c ->
            c.name() == logicalName && !ModelCardPublisher.isWithdrawn(c) && matchesIssuer(c.issuer())
        }
        if (cards.isEmpty()) {
            throw new IllegalStateException(
                    "No active ModelCard named '${logicalName}'" +
                    (trustedIssuer != null ? " from issuer '${trustedIssuer}'" : '') +
                    " is advertised in the group")
        }
        cards.sort { ModelCard a, ModelCard b -> b.issued() <=> a.issued() }
        cards.get(0)
    }

    private boolean matchesIssuer(PeerId peerId) {
        trustedIssuer == null || (peerId != null && trustedIssuer == peerId.value())
    }

    private AgentSpaces.GroupContext resolveGroup() {
        AgentSpaces spaces = spacesProvider.getObject()
        if (configuredGroup != null && !configuredGroup.isBlank()) {
            return spaces.group(configuredGroup.trim())
        }
        String defaultGroup = grailsPropsProvider.getIfAvailable()?.defaultGroup
        if (defaultGroup != null && !defaultGroup.isBlank()) {
            return spaces.group(defaultGroup.trim())
        }
        Set<String> names = spaces.groupNames()
        if (names.size() == 1) {
            return spaces.group(names.iterator().next())
        }
        throw new IllegalStateException(
                "CardClient '${logicalName}' needs 'group' or 'grails.agentspaces.default-group' (groups: ${names})")
    }

    private static String extractRequestId(Object record) {
        try {
            Method m = record.class.getMethod('requestId')
            Object v = m.invoke(record)
            if (v == null) {
                throw new IllegalArgumentException("Record ${record.class.name} has null requestId")
            }
            return String.valueOf(v)
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException("Record ${record.class.name} must expose requestId()", e)
        }
    }
}
