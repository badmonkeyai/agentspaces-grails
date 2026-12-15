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

import grails.persistence.support.PersistenceContextInterceptor
import grails.util.Environment
import groovy.transform.CompileStatic
import org.apache.grails.core.cli.ApplicationCommand
import org.apache.grails.core.cli.ExecutionContext
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.context.ConfigurableApplicationContext

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * Grails 9 application command {@code agentspaces-run <script.groovy> [args]} (GL-S-02, GL-Q-SEC-04).
 *
 * <p>Security invariants (GL-Q-SEC-04):
 * <ul>
 *   <li>Refuses any script path outside the application root after resolving symlinks ({@link Path#toRealPath}).</li>
 *   <li>Refuses execution in the {@code production} environment unless {@code grails.agentspaces.scripts.production=true}.</li>
 *   <li>Logs the canonical script path and its SHA-256 digest before evaluating it.</li>
 * </ul>
 */
@CompileStatic
class AgentspacesRunCommand implements ApplicationCommand {

    private static final Logger LOG = LoggerFactory.getLogger(AgentspacesRunCommand)

    private ConfigurableApplicationContext applicationContext

    @Override
    String getName() {
        'agentspaces-run'
    }

    @Override
    String getDescription() {
        'Runs a Groovy 6 script inside a GORM session with AgentSpaces spaces, group, ctx, and beans bound.'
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
            System.err.println('agentspaces-run requires an active ApplicationContext')
            return false
        }
        Path appRoot = executionContext?.baseDir != null
                ? executionContext.baseDir.toPath()
                : Path.of(System.getProperty('user.dir'))
        List<String> args = executionContext?.commandLine?.remainingArgs ?: Collections.emptyList()
        execute(applicationContext, appRoot, args, System.out, System.err)
    }

    /**
     * Evaluates a script against {@code ctx} under {@code appRoot}, printing the return value to
     * {@code out} (returns {@code true}) or the error message to {@code err} (returns {@code false}).
     */
    static boolean execute(ConfigurableApplicationContext ctx,
                           Path appRoot,
                           List<String> rawArgs,
                           PrintStream out,
                           PrintStream err) {
        List<String> positional = new ArrayList<>()
        List<String> safeArgs = rawArgs ?: Collections.emptyList()
        for (String a : safeArgs) {
            if (a == '--with-agents') {
                continue
            }
            positional.add(a)
        }
        if (positional.isEmpty()) {
            err.println('Usage: agentspaces-run <script.groovy> [args...] [--with-agents]')
            return false
        }

        GrailsAgentSpacesProperties props = ctx.getBeanProvider(GrailsAgentSpacesProperties).getIfAvailable()
                ?: new GrailsAgentSpacesProperties()

        // Production gate (GL-Q-SEC-04)
        Environment grailsEnv = DevDefaults.resolveEnvironment(ctx.environment)
        if (grailsEnv == Environment.PRODUCTION && !props.scripts.production) {
            throw new SecurityException(
                    "agentspaces-run is disabled in production; set 'grails.agentspaces.scripts.production=true' to permit it (GL-Q-SEC-04)")
        }

        String scriptArg = positional.get(0)
        List<String> scriptArgs = positional.size() > 1 ? positional.subList(1, positional.size()) : Collections.emptyList()
        Path scriptPath = resolveAndVerifyScriptPath(appRoot, props.scripts.dir, scriptArg)

        byte[] bytes = Files.readAllBytes(scriptPath)
        String sha256 = sha256Hex(bytes)
        LOG.info("agentspaces-run executing script path={} sha256={}", scriptPath, sha256)

        ScriptBindings bindingsFactory = ctx.getBeanProvider(ScriptBindings).getIfAvailable()
                ?: new ScriptBindings(ctx.getBeanProvider(ai.badmonkey.agentspaces.agent.AgentSpaces), props)
        Binding binding = bindingsFactory.createBinding(ctx, scriptArgs)

        PersistenceContextInterceptor interceptor = ctx.getBeanProvider(PersistenceContextInterceptor).getIfAvailable()
        if (interceptor != null) {
            interceptor.init()
        }
        try {
            GroovyShell shell = new GroovyShell(ctx.classLoader, binding)
            String source = new String(bytes, StandardCharsets.UTF_8)
            Object result = shell.evaluate(source, scriptPath.fileName.toString())
            if (interceptor != null) {
                interceptor.flush()
            }
            if (result != null) {
                out.println(result)
            }
            return true
        } catch (Throwable t) {
            err.println("agentspaces-run failed (${scriptPath.fileName}): ${t.message ?: t.class.simpleName}")
            LOG.warn("agentspaces-run script failed path={} sha256={}: {}", scriptPath, sha256, t.message, t)
            return false
        } finally {
            if (interceptor != null) {
                try {
                    interceptor.destroy()
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Resolves {@code scriptArg} (bare name under {@code scriptsDir}, or relative/absolute path)
     * and verifies its real canonical path (following symlinks) lies within {@code appRoot} (GL-Q-SEC-04).
     */
    static Path resolveAndVerifyScriptPath(Path appRoot, String scriptsDir, String scriptArg) {
        Path canonicalRoot = appRoot.toAbsolutePath().toRealPath()
        Path candidate
        Path rawPath = Path.of(scriptArg)
        if (rawPath.isAbsolute()) {
            candidate = rawPath
        } else if (!scriptArg.contains('/') && !scriptArg.contains('\\')) {
            String dir = (scriptsDir == null || scriptsDir.isBlank()) ? 'scripts/agentspaces' : scriptsDir
            Path inScriptsDir = canonicalRoot.resolve(dir).resolve(scriptArg)
            if (!Files.exists(inScriptsDir) && !scriptArg.endsWith('.groovy')) {
                Path withExt = canonicalRoot.resolve(dir).resolve(scriptArg + '.groovy')
                if (Files.exists(withExt)) {
                    inScriptsDir = withExt
                }
            }
            candidate = Files.exists(inScriptsDir) ? inScriptsDir : canonicalRoot.resolve(scriptArg)
        } else {
            candidate = canonicalRoot.resolve(scriptArg)
        }
        if (!Files.exists(candidate)) {
            throw new IllegalArgumentException("Script not found: ${scriptArg}")
        }
        Path realScript = candidate.toRealPath()
        if (!realScript.startsWith(canonicalRoot)) {
            throw new SecurityException(
                    "Refusing to run script outside application directory: ${scriptArg} resolves to ${realScript} (root: ${canonicalRoot})")
        }
        if (!Files.isRegularFile(realScript)) {
            throw new IllegalArgumentException("Script path is not a regular file: ${realScript}")
        }
        realScript
    }

    static String sha256Hex(byte[] bytes) {
        MessageDigest md = MessageDigest.getInstance('SHA-256')
        byte[] digest = md.digest(bytes)
        StringBuilder sb = new StringBuilder(digest.length * 2)
        for (byte b : digest) {
            sb.append(String.format('%02x', b & 0xff))
        }
        sb.toString()
    }
}
