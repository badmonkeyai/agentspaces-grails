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

import ai.badmonkey.agentspaces.agent.AgentBinder
import ai.badmonkey.agentspaces.agent.AgentSpaces
import ai.badmonkey.agentspaces.api.ad.AppCard
import ai.badmonkey.agentspaces.api.ad.AssetCard
import ai.badmonkey.agentspaces.api.ad.ModelCard
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.common.id.GroupId
import ai.badmonkey.agentspaces.connect.AssetProvider
import ai.badmonkey.agentspaces.connect.ConnectorBinder
import ai.badmonkey.agentspaces.connect.ConnectorRuntime
import ai.badmonkey.agentspaces.connect.spi.AssetDeclaration
import ai.badmonkey.agentspaces.discovery.DiscoveryService
import ai.badmonkey.agentspaces.discovery.ModelCardPublisher
import ai.badmonkey.agentspaces.grails.AgentDrain
import ai.badmonkey.agentspaces.grails.DevDefaults
import ai.badmonkey.agentspaces.grails.GrailsAgentSpacesProperties
import ai.badmonkey.agentspaces.grails.LocalCardStatusProvider
import ai.badmonkey.agentspaces.identity.PeerIdentity
import ai.badmonkey.agentspaces.spring.AgentSpacesLifecycle
import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.util.Environment
import groovy.transform.CompileStatic
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.InitializingBean
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationListener
import org.springframework.context.SmartLifecycle

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.time.InstantSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages the full card lifecycle (§3.12, GL-D-06 to GL-D-10, GL-D-13, GL-Q-SEC-06 to GL-Q-SEC-08):
 * <ol>
 *   <li>Prepare &amp; validate every enabled card at startup without advertising (including cycle
 *       detection and production persistent-keystore check).</li>
 *   <li>Publish in dependency order after {@link ApplicationReadyEvent} and group join, waiting up
 *       to {@code start-timeout} (wall clock) for {@code static reads} cards to appear in discovery.</li>
 *   <li>Renew before TTL lapses without reissuing unless the declaration digest changes.</li>
 *   <li>Fail softly into {@code degraded: <reason>} with jittered exponential backoff (1s..60s)
 *       unless {@code required: true}.</li>
 *   <li>Swap revisions cleanly on reload (publish N+1 before retiring N; rollback on error).</li>
 *   <li>Stop before {@link AgentDrain} and {@link AgentSpacesLifecycle}, withdrawing AppCards and
 *       ModelCards and closing providers in reverse dependency order.</li>
 * </ol>
 */
@CompileStatic
class CardRegistry implements InitializingBean, ApplicationListener<ApplicationReadyEvent>, SmartLifecycle, LocalCardStatusProvider {

    private static final Logger LOG = LoggerFactory.getLogger(CardRegistry)
    static final int PHASE = AgentDrain.PHASE + 2
    private static final long MIN_BACKOFF_MS = 1_000L
    private static final long MAX_BACKOFF_MS = 60_000L

    private final ApplicationContext applicationContext
    private final ObjectProvider<GrailsApplication> grailsAppProvider
    private final ObjectProvider<AgentSpaces> spacesProvider
    private final ObjectProvider<PeerIdentity> identityProvider
    private final ObjectProvider<AgentSpacesLifecycle> lifecycleProvider
    private final ObjectProvider<GrailsAgentSpacesProperties> grailsPropsProvider
    private final GrailsCardsProperties cardsProps
    private final InstantSource clock

    private final List<PreparedCard> orderedCards = new ArrayList<>()
    private final Map<String, PreparedCard> preparedByName = new LinkedHashMap<>()
    private final Map<String, ActiveRevision> activeByName = new ConcurrentHashMap<>()
    private final Map<String, CardStatus> statusByName = new ConcurrentHashMap<>()
    private final AtomicBoolean running = new AtomicBoolean(false)
    private final AtomicBoolean published = new AtomicBoolean(false)
    private volatile ScheduledExecutorService scheduler

    CardRegistry(ApplicationContext applicationContext,
                 ObjectProvider<GrailsApplication> grailsAppProvider,
                 ObjectProvider<AgentSpaces> spacesProvider,
                 ObjectProvider<PeerIdentity> identityProvider,
                 ObjectProvider<AgentSpacesLifecycle> lifecycleProvider,
                 ObjectProvider<GrailsAgentSpacesProperties> grailsPropsProvider,
                 GrailsCardsProperties cardsProps,
                 InstantSource clock = InstantSource.system()) {
        this.applicationContext = applicationContext
        this.grailsAppProvider = grailsAppProvider
        this.spacesProvider = spacesProvider
        this.identityProvider = identityProvider
        this.lifecycleProvider = lifecycleProvider
        this.grailsPropsProvider = grailsPropsProvider
        this.cardsProps = cardsProps ?: new GrailsCardsProperties()
        this.clock = clock ?: InstantSource.system()
    }

    @Override
    void afterPropertiesSet() {
        prepare()
    }

    /**
     * Step 1 — Prepare: validates all enabled card artefacts and controller AppCards without
     * advertising anything (§3.12, GL-D-06, GL-D-13, GL-Q-SEC-08).
     */
    synchronized void prepare() {
        orderedCards.clear()
        preparedByName.clear()
        statusByName.clear()

        org.springframework.core.env.Environment env = applicationContext.environment
        boolean cardsEnabled = env.getProperty('grails.agentspaces.cards-enabled', Boolean, true)
        if (!cardsEnabled) {
            LOG.info("grails.agentspaces.cards-enabled=false; no cards prepared or published")
            return
        }

        GrailsApplication grailsApp = grailsAppProvider.getIfAvailable()
        if (grailsApp == null) {
            return
        }

        List<PreparedCard> candidates = new ArrayList<>()

        // 1. Card artefacts under grails-app/cards (including those contributed by card plugins)
        GrailsClass[] cardArtefacts = grailsApp.getArtefacts(CardArtefactHandler.TYPE)
        if (cardArtefacts != null) {
            for (GrailsClass gc : cardArtefacts) {
                Class<?> clazz = gc.getClazz()
                if (AgentBinder.hasBindings(clazz)) {
                    throw new IllegalArgumentException(
                            "Card artefact ${clazz.name} declares agent verb annotations; agents belong in grails-app/agents (§3.11)")
                }
                PreparedCard pc = prepareCardArtefact(gc.propertyName, clazz, env)
                if (pc != null) {
                    candidates.add(pc)
                }
            }
        }

        // 2. Controller static appCard declarations (GL-D-05)
        GrailsClass[] controllers = grailsApp.getArtefacts('Controller')
        if (controllers != null) {
            for (GrailsClass gc : controllers) {
                Class<?> clazz = gc.getClazz()
                if (AppCards.hasAppCard(clazz)) {
                    PreparedCard pc = prepareAppCard(gc.propertyName, clazz, env)
                    if (pc != null) {
                        candidates.add(pc)
                    }
                }
            }
        }

        // Zero case: no enabled cards -> no identity requirement, no threads, nothing published (GL-D-13)
        if (candidates.isEmpty()) {
            return
        }

        verifyPersistentIdentity(env)

        for (PreparedCard pc : candidates) {
            if (preparedByName.containsKey(pc.name)) {
                throw new IllegalStateException("Duplicate card name '${pc.name}' declared by ${pc.sourceClass.name}")
            }
            preparedByName.put(pc.name, pc)
            statusByName.put(pc.name, new CardStatus(pc.key('default'), pc.kind, pc.name, 'prepared', 0, pc.digest))
        }

        // Topological ordering & cycle detection on static reads (GL-D-06)
        List<PreparedCard> sorted = topologicalSort(candidates)
        orderedCards.addAll(sorted)
        LOG.info("Prepared {} AgentSpaces card(s) in dependency order: {}", sorted.size(), sorted.collect { it.name })
    }

    /**
     * Enforces GL-Q-SEC-08: in production, publishing any card requires a persistent
     * {@code agentspaces.keystore} unless {@code grails.agentspaces.cards.allow-ephemeral-identity=true}.
     */
    void verifyPersistentIdentity(org.springframework.core.env.Environment env) {
        Environment grailsEnv = DevDefaults.resolveEnvironment((org.springframework.core.env.ConfigurableEnvironment) env)
        String keystore = env.getProperty('agentspaces.keystore', '')
        boolean ephemeral = keystore == null || keystore.isBlank()
        boolean allowEphemeral = cardsProps.allowEphemeralIdentity != null
                ? cardsProps.allowEphemeralIdentity.booleanValue()
                : (grailsEnv == Environment.DEVELOPMENT || grailsEnv == Environment.TEST)
        if (ephemeral && !allowEphemeral) {
            throw new IllegalStateException(
                    "Publishing cards in ${grailsEnv.name} requires a persistent identity: configure 'agentspaces.keystore' " +
                    "(or set 'grails.agentspaces.cards.allow-ephemeral-identity=true' to override) (GL-Q-SEC-08)")
        }
        if (ephemeral && grailsEnv == Environment.DEVELOPMENT) {
            LOG.warn("Publishing cards under an ephemeral peer identity (no agentspaces.keystore); restarts will publish under a new PeerId (GL-Q-SEC-08).")
        }
    }

    private PreparedCard prepareCardArtefact(String beanName, Class<?> clazz, org.springframework.core.env.Environment env) {
        List<String> reads = GrailsCardDeclarationReader.readStaticStringList(clazz, 'reads')
        if (ModelCards.isModelCardClass(clazz)) {
            ModelCards.ModelSpec spec = ModelCards.validate(clazz)
            CardSettings settings = CardSettings.forCard(spec.name, env)
            if (!settings.enabled) {
                return null
            }
            String digest = sha256(spec.digestInput())
            return new PreparedCard(spec.name, 'model', spec.version, beanName, clazz, settings, reads, digest,
                    List.of(spec.name), null, spec, null)
        }
        Optional<AssetDeclaration> declOpt = ConnectorBinder.declarationOf(clazz)
        if (declOpt.isEmpty()) {
            declOpt = new GrailsCardDeclarationReader().read(clazz)
        }
        if (declOpt.isEmpty()) {
            throw new IllegalArgumentException(
                    "Card artefact ${clazz.name} declares neither @AssetQuery/@AssetOperation nor static card = [kind: 'model', ...]")
        }
        AssetDeclaration decl = declOpt.get()
        String cardName = decl.source().name()
        CardSettings settings = CardSettings.forCard(cardName, env)
        if (!settings.enabled) {
            return null
        }
        String version = GrailsCardDeclarationReader.readStaticString(clazz, 'version') ?: '1'
        List<String> advertised = decl.queries().collect { it.name() }
        String digest = sha256("asset:${cardName}:${version}:${decl.source().description()}:${advertised}:${decl.operations().collect { it.asset() + ':' + it.name() + ':' + it.effects() + ':' + it.hitl() }}")
        new PreparedCard(cardName, 'asset', version, beanName, clazz, settings, reads, digest,
                advertised.isEmpty() ? List.of(cardName) : advertised, decl, null, null)
    }

    private PreparedCard prepareAppCard(String beanName, Class<?> clazz, org.springframework.core.env.Environment env) {
        Map<String, Object> meta = GrailsCardDeclarationReader.readStaticMap(clazz, 'appCard')
        String rawName = meta.get('name') != null ? String.valueOf(meta.get('name')).trim() : CardArtefactHandler.defaultSourceName(clazz)
        CardSettings settings = CardSettings.forCard(rawName, env)
        if (!settings.enabled) {
            return null
        }
        AppCards.AppCardSpec spec = AppCards.validate(clazz, cardsProps.advertisedUrl, env)
        String digest = sha256(spec.digestInput())
        List<String> reads = GrailsCardDeclarationReader.readStaticStringList(clazz, 'reads')
        new PreparedCard(spec.name, 'app', spec.version, beanName, clazz, settings, reads, digest,
                List.of(spec.name), null, null, spec)
    }

    /**
     * Detects cycles in {@code static reads} and returns a valid topological publish order (GL-D-06).
     */
    static List<PreparedCard> topologicalSort(List<PreparedCard> cards) {
        Map<String, PreparedCard> byAdvertised = new LinkedHashMap<>()
        for (PreparedCard c : cards) {
            byAdvertised.put(c.name, c)
            for (String logical : c.advertisedLogicalNames) {
                byAdvertised.put(logical, c)
            }
        }
        List<PreparedCard> result = new ArrayList<>()
        Set<String> visited = new HashSet<>()
        Set<String> visiting = new LinkedHashSet<>()

        for (PreparedCard c : cards) {
            dfsVisit(c, byAdvertised, visited, visiting, result)
        }
        result
    }

    private static void dfsVisit(PreparedCard node,
                                 Map<String, PreparedCard> byAdvertised,
                                 Set<String> visited,
                                 Set<String> visiting,
                                 List<PreparedCard> out) {
        if (visited.contains(node.name)) {
            return
        }
        if (!visiting.add(node.name)) {
            List<String> cycle = new ArrayList<>(visiting)
            cycle.add(node.name)
            throw new IllegalStateException("Card dependency cycle detected in static reads: ${cycle.join(' -> ')} (GL-D-06)")
        }
        for (String depName : node.reads) {
            PreparedCard dep = byAdvertised.get(depName)
            if (dep != null) {
                dfsVisit(dep, byAdvertised, visited, visiting, out)
            }
        }
        visiting.remove(node.name)
        visited.add(node.name)
        out.add(node)
    }

    /**
     * Step 2 — Publish ONLY after {@link ApplicationReadyEvent} and group join (§3.12, GL-D-06).
     */
    @Override
    void onApplicationEvent(ApplicationReadyEvent event) {
        publishAll()
    }

    void publishAll() {
        if (orderedCards.isEmpty()) {
            return
        }
        if (!published.compareAndSet(false, true)) {
            return
        }
        running.set(true)
        scheduler = Executors.newSingleThreadScheduledExecutor { Runnable r ->
            Thread.ofVirtual().name('agentspaces-card-registry').unstarted(r)
        }

        // Wait for starter lifecycle join before publishing
        awaitGroupJoin(Duration.ofSeconds(30))

        for (PreparedCard card : orderedCards) {
            if (card.reads.isEmpty() || card.settings.required) {
                publishCardWithOrder(card, 0)
            } else {
                // Cards waiting on remote upstream peers run asynchronously so HTTP serving never blocks (GL-D-06, GL-Q-REL-09)
                Thread.ofVirtual().name("card-publish-${card.name}").start {
                    publishCardWithOrder(card, 0)
                }
            }
        }
    }

    private void publishCardWithOrder(PreparedCard card, int attempt) {
        if (!running.get()) {
            return
        }
        String groupName = resolveGroupName(card.settings.group)
        AgentSpaces spaces = spacesProvider.getObject()
        AgentSpaces.GroupContext gctx = spaces.group(groupName)
        DiscoveryService discovery = gctx.discovery()

        // Wait for static reads dependencies within wall-clock start-timeout (GL-D-06, GL-Q-REL-09)
        if (!card.reads.isEmpty()) {
            String missing = waitForReads(card, groupName, discovery, card.settings.startTimeout)
            if (missing != null) {
                handleFailure(card, groupName, new IllegalStateException(
                        "Card '${card.name}' timed out after ${card.settings.startTimeout} waiting for '${missing}'"), attempt)
                return
            }
        }

        try {
            ActiveRevision rev = activateCard(card, groupName, gctx, discovery, null, 1)
            activeByName.put(card.name, rev)
            statusByName.put(card.name, new CardStatus(card.key(groupName), card.kind, card.name, 'active', rev.revision, rev.digest))
            scheduleRenewal(card, rev)
            LOG.info("Published {} card '{}' (key={}, revision={})", card.kind, card.name, card.key(groupName), rev.revision)
        } catch (Throwable t) {
            handleFailure(card, groupName, t, attempt)
        }
    }

    private String waitForReads(PreparedCard card, String groupName, DiscoveryService discovery, Duration timeout) {
        long deadlineNanos = System.nanoTime() + Math.max(1L, timeout.toNanos())
        while (running.get() && System.nanoTime() < deadlineNanos) {
            String missing = firstMissingRead(card.reads, discovery)
            if (missing == null) {
                return null
            }
            statusByName.put(card.name, new CardStatus(card.key(groupName), card.kind, card.name, "waiting for ${missing}", 0, card.digest))
            try {
                TimeUnit.MILLISECONDS.sleep(100L)
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt()
                return missing
            }
        }
        firstMissingRead(card.reads, discovery)
    }

    private static String firstMissingRead(List<String> reads, DiscoveryService discovery) {
        for (String logical : reads) {
            boolean foundAsset = !discovery.find(AssetCard) { AssetCard c -> c.asset() == logical }.isEmpty()
            boolean foundModel = !discovery.find(ModelCard) { ModelCard c -> c.name() == logical && !ModelCardPublisher.isWithdrawn(c) }.isEmpty()
            boolean foundApp = !discovery.find(AppCard) { AppCard c -> c.name() == logical }.isEmpty()
            if (!foundAsset && !foundModel && !foundApp) {
                return logical
            }
        }
        null
    }

    private ActiveRevision activateCard(PreparedCard card,
                                        String groupName,
                                        AgentSpaces.GroupContext gctx,
                                        DiscoveryService discovery,
                                        Object beanOverride,
                                        int revision) {
        PeerIdentity identity = identityProvider.getObject()
        GroupId groupId = GroupId.of(groupName)

        if (card.kind == 'asset') {
            Object bean = beanOverride ?: applicationContext.getBean(card.beanName)
            AssetDeclaration decl = beanOverride != null
                    ? ConnectorBinder.declarationOf(bean.class).orElseGet { new GrailsCardDeclarationReader().read(bean.class).orElseThrow() }
                    : card.assetDeclaration
            AssetProvider provider = ConnectorBinder.bind(bean, decl)
            Space dataSpace = gctx.space('data')
            ConnectorRuntime runtime = new ConnectorRuntime(
                    dataSpace, discovery, identity, card.name, provider, groupId, clock, decl.source().freshness())
            runtime.start()
            return new ActiveRevision(card.name, card.kind, groupName, revision, card.digest, decl.source().ttl(),
                    runtime, { -> /* ConnectorRuntime renews its own leases */ } as Runnable)
        }
        if (card.kind == 'model') {
            Object bean = beanOverride ?: applicationContext.getBean(card.beanName)
            ModelCards.ModelSpec spec = beanOverride != null ? ModelCards.validate(bean.class) : card.modelSpec
            Space reqSpace = gctx.space(spec.spaceName)
            ModelCards.RunningModel runningModel = ModelCards.start(spec, bean, identity, groupId, discovery, reqSpace, clock)
            return new ActiveRevision(card.name, card.kind, groupName, revision, card.digest, spec.ttl,
                    runningModel, { -> runningModel.renew() } as Runnable)
        }
        if (card.kind == 'app') {
            AppCards.RunningAppCard runningApp = AppCards.start(card.appSpec, identity, groupId, discovery, clock)
            return new ActiveRevision(card.name, card.kind, groupName, revision, card.digest, card.appSpec.ttl,
                    runningApp, { -> runningApp.publishNow() } as Runnable)
        }
        throw new IllegalStateException("Unsupported card kind: ${card.kind}")
    }

    /**
     * Step 3 — Renew, do not reissue unless declaration digest changes (GL-D-07).
     */
    private void scheduleRenewal(PreparedCard card, ActiveRevision rev) {
        ScheduledExecutorService exec = scheduler
        if (exec == null || exec.isShutdown() || card.kind == 'asset') {
            return
        }
        long periodMs = Math.max(5_000L, (long) (rev.ttl.toMillis() / 3L))
        exec.scheduleAtFixedRate({
            if (!running.get() || activeByName.get(card.name) != rev) {
                return
            }
            try {
                rev.renewer.run()
            } catch (Throwable t) {
                statusByName.put(card.name, new CardStatus(
                        card.key(rev.groupName), card.kind, card.name, "degraded: ${t.message}", rev.revision, rev.digest))
                LOG.warn("Renewal failed for card '{}' (keeping previous card until lapse): {}", card.name, t.message)
            }
        } as Runnable, periodMs, periodMs, TimeUnit.MILLISECONDS)
    }

    /**
     * Step 4 — Fail softly with jittered exponential backoff 1 s .. 60 s unless {@code required: true} (GL-D-08).
     */
    private void handleFailure(PreparedCard card, String groupName, Throwable error, int attempt) {
        String reason = error.message ?: error.class.simpleName
        ActiveRevision previous = activeByName.get(card.name)
        int revNum = previous != null ? previous.revision : 0
        statusByName.put(card.name, new CardStatus(
                card.key(groupName), card.kind, card.name, "degraded: ${reason}", revNum, card.digest))
        if (card.settings.required && attempt == 0) {
            throw new IllegalStateException("Required card '${card.name}' failed to publish: ${reason}", error)
        }
        LOG.warn("Card '{}' degraded (attempt {}): {}; scheduling retry with jittered backoff", card.name, attempt + 1, reason)
        ScheduledExecutorService exec = scheduler
        if (exec != null && !exec.isShutdown() && running.get()) {
            long delayMs = computeJitteredBackoffMs(attempt)
            exec.schedule({
                publishCardWithOrder(card, attempt + 1)
            } as Runnable, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    static long computeJitteredBackoffMs(int attempt) {
        int clamped = Math.min(attempt, 10)
        long base = Math.min(MAX_BACKOFF_MS, MIN_BACKOFF_MS << clamped)
        double jitterFactor = 0.8d + ThreadLocalRandom.current().nextDouble(0.4d)
        Math.max(MIN_BACKOFF_MS, Math.min(MAX_BACKOFF_MS, (long) (base * jitterFactor)))
    }

    /**
     * Step 5 — Development reload: publishes revision N+1 BEFORE retiring revision N; if N+1 fails,
     * revision N remains active and only one revision of the key is ever active at once (GL-D-09).
     */
    synchronized boolean reloadCard(String cardName, Object newBean) {
        PreparedCard card = preparedByName.get(cardName)
        if (card == null) {
            throw new IllegalArgumentException("Unknown card '${cardName}' for reload")
        }
        ActiveRevision oldRev = activeByName.get(cardName)
        int nextRevNum = (oldRev != null ? oldRev.revision : 0) + 1
        String groupName = oldRev != null ? oldRev.groupName : resolveGroupName(card.settings.group)
        AgentSpaces.GroupContext gctx = spacesProvider.getObject().group(groupName)

        ActiveRevision newRev
        try {
            newRev = activateCard(card, groupName, gctx, gctx.discovery(), newBean, nextRevNum)
        } catch (Throwable t) {
            LOG.warn("Reload of card '{}' revision {} failed; keeping revision {} active: {}",
                    cardName, nextRevNum, oldRev?.revision ?: 0, t.message)
            return false
        }

        // Publish succeeded -> swap active pointer, then retire old revision
        activeByName.put(cardName, newRev)
        statusByName.put(cardName, new CardStatus(card.key(groupName), card.kind, card.name, 'active', newRev.revision, newRev.digest))
        if (oldRev != null) {
            try {
                oldRev.handle.close()
            } catch (Throwable t) {
                LOG.debug("Error retiring old revision {} of card '{}': {}", oldRev.revision, cardName, t.message)
            }
        }
        scheduleRenewal(card, newRev)
        LOG.info("Reloaded card '{}': revision {} -> revision {}", cardName, oldRev?.revision ?: 0, newRev.revision)
        true
    }

    /**
     * Step 6 — Stop before {@link AgentDrain} and {@link AgentSpacesLifecycle}: stop renewing,
     * withdraw AppCards and ModelCards, close providers in reverse dependency order (GL-D-10).
     */
    @Override
    void stop() {
        if (!running.compareAndSet(true, false)) {
            return
        }
        ScheduledExecutorService exec = scheduler
        scheduler = null
        if (exec != null) {
            exec.shutdownNow()
        }
        List<PreparedCard> reverse = new ArrayList<>(orderedCards)
        Collections.reverse(reverse)
        for (PreparedCard card : reverse) {
            ActiveRevision rev = activeByName.remove(card.name)
            if (rev != null) {
                statusByName.put(card.name, new CardStatus(
                        card.key(rev.groupName), card.kind, card.name, 'lapsing', rev.revision, rev.digest))
                try {
                    rev.handle.close()
                } catch (Throwable t) {
                    LOG.warn("Error closing card '{}' during stop: {}", card.name, t.message)
                }
            }
        }
    }

    @Override
    void start() {
        // Publishing waits for ApplicationReadyEvent (GL-D-06); mark running true only when cards exist
    }

    @Override
    boolean isRunning() {
        running.get()
    }

    @Override
    int getPhase() {
        PHASE
    }

    /** Step 7 — Report card states without leaking any CardSettings value (GL-Q-SEC-07). */
    Map<String, CardStatus> states() {
        Collections.unmodifiableMap(new LinkedHashMap<>(statusByName))
    }

    @Override
    List<LocalCardStatusProvider.LocalCardStatus> localCardStatuses() {
        List<LocalCardStatusProvider.LocalCardStatus> out = new ArrayList<>()
        for (CardStatus st : statusByName.values()) {
            out.add(new LocalCardStatusProvider.LocalCardStatus(st.key, st.kind, st.name, st.state, st.revision))
        }
        out
    }

    int activeCount() {
        activeByName.size()
    }

    List<String> publishOrder() {
        orderedCards.collect { it.name }
    }

    private void awaitGroupJoin(Duration timeout) {
        long deadlineNanos = System.nanoTime() + timeout.toNanos()
        while (System.nanoTime() < deadlineNanos) {
            AgentSpacesLifecycle lc = lifecycleProvider.getIfAvailable()
            AgentSpaces sp = spacesProvider.getIfAvailable()
            if ((lc == null || lc.isRunning()) && sp != null && !sp.groupNames().isEmpty()) {
                return
            }
            try {
                TimeUnit.MILLISECONDS.sleep(50L)
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    private String resolveGroupName(String explicit) {
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim()
        }
        String defaultGroup = grailsPropsProvider.getIfAvailable()?.defaultGroup
        if (defaultGroup != null && !defaultGroup.isBlank()) {
            return defaultGroup.trim()
        }
        Set<String> names = spacesProvider.getObject().groupNames()
        if (names.size() == 1) {
            return names.iterator().next()
        }
        throw new IllegalStateException("Configure card group or 'grails.agentspaces.default-group' (groups: ${names})")
    }

    private static String sha256(String text) {
        MessageDigest md = MessageDigest.getInstance('SHA-256')
        byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8))
        StringBuilder sb = new StringBuilder(digest.length * 2)
        for (byte b : digest) {
            sb.append(String.format('%02x', b & 0xff))
        }
        sb.toString()
    }

    @CompileStatic
    static final class CardStatus {
        final String key
        final String kind
        final String name
        final String state
        final int revision
        final String digest

        CardStatus(String key, String kind, String name, String state, int revision, String digest) {
            this.key = key
            this.kind = kind
            this.name = name
            this.state = state
            this.revision = revision
            this.digest = digest
        }

        @Override
        String toString() {
            "${name}(${kind}, state=${state}, rev=${revision})"
        }
    }

    @CompileStatic
    static final class PreparedCard {
        final String name
        final String kind
        final String version
        final String beanName
        final Class<?> sourceClass
        final CardSettings settings
        final List<String> reads
        final String digest
        final List<String> advertisedLogicalNames
        final AssetDeclaration assetDeclaration
        final ModelCards.ModelSpec modelSpec
        final AppCards.AppCardSpec appSpec

        PreparedCard(String name, String kind, String version, String beanName, Class<?> sourceClass,
                     CardSettings settings, List<String> reads, String digest, List<String> advertisedLogicalNames,
                     AssetDeclaration assetDeclaration, ModelCards.ModelSpec modelSpec, AppCards.AppCardSpec appSpec) {
            this.name = name
            this.kind = kind
            this.version = version
            this.beanName = beanName
            this.sourceClass = sourceClass
            this.settings = settings
            this.reads = reads != null ? List.copyOf(reads) : Collections.<String>emptyList()
            this.digest = digest
            this.advertisedLogicalNames = advertisedLogicalNames != null ? List.copyOf(advertisedLogicalNames) : Collections.<String>emptyList()
            this.assetDeclaration = assetDeclaration
            this.modelSpec = modelSpec
            this.appSpec = appSpec
        }

        String key(String group) {
            "${group}:${kind}:${name}:${version}"
        }
    }

    @CompileStatic
    static final class ActiveRevision {
        final String name
        final String kind
        final String groupName
        final int revision
        final String digest
        final Duration ttl
        final AutoCloseable handle
        final Runnable renewer

        ActiveRevision(String name, String kind, String groupName, int revision, String digest,
                       Duration ttl, AutoCloseable handle, Runnable renewer) {
            this.name = name
            this.kind = kind
            this.groupName = groupName
            this.revision = revision
            this.digest = digest
            this.ttl = ttl
            this.handle = handle
            this.renewer = renewer
        }
    }
}
