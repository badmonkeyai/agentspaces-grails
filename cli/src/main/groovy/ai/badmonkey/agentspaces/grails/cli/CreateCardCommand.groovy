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
package ai.badmonkey.agentspaces.grails.cli

import groovy.transform.CompileStatic
import org.apache.grails.core.cli.ApplicationCommand
import org.apache.grails.core.cli.ExecutionContext
import org.springframework.context.ConfigurableApplicationContext

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.stream.Stream

/**
 * Generator command {@code create-card <Name> [--from-domain <Domain>]} (GL-D-02, GL-D-16).
 *
 * <p>With {@code --from-domain <Domain>}, inspects the domain class under {@code grails-app/domain}
 * and generates a read-only AssetCard with one {@code @AssetQuery}, optional {@code @Param} filters
 * for the domain's simple properties, a {@code @Limit}, and zero {@code @AssetOperation} methods.
 */
@CompileStatic
class CreateCardCommand implements ApplicationCommand {

    private static final Set<String> SIMPLE_TYPES = Set.of(
            'String', 'Integer', 'int', 'Long', 'long', 'Boolean', 'boolean',
            'BigDecimal', 'Double', 'double', 'Float', 'float', 'Short', 'short',
            'LocalDate', 'LocalDateTime', 'Instant', 'Date', 'UUID'
    )

    private static final Pattern PROP_PATTERN = Pattern.compile('^\\s+([A-Z][A-Za-z0-9_]*|int|long|boolean|double|float|short)\\s+([a-z][A-Za-z0-9_]*)\\s*(?:=.*)?$')
    private static final Pattern PKG_PATTERN = Pattern.compile('^\\s*package\\s+([a-zA-Z0-9_.]+)\\s*$')

    private ConfigurableApplicationContext applicationContext

    @Override
    String getName() {
        'create-card'
    }

    @Override
    String getDescription() {
        'Generates a Grails card artefact (grails-app/cards/*Card.groovy) and Spock spec; supports --from-domain <Domain>.'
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
        Path appRoot = executionContext?.baseDir != null
                ? executionContext.baseDir.toPath()
                : Path.of(System.getProperty('user.dir'))
        List<String> args = executionContext?.commandLine?.remainingArgs ?: Collections.emptyList()
        if (args.isEmpty()) {
            System.err.println('Usage: create-card <Name> [--from-domain <Domain>]')
            return false
        }
        generateFromArgs(appRoot, args)
        true
    }

    static GeneratedCard generateFromArgs(Path appRoot, List<String> args) {
        String rawName = null
        String fromDomain = null
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i)
            if (a == '--from-domain' && i + 1 < args.size()) {
                fromDomain = args.get(++i)
            } else if (a.startsWith('--from-domain=')) {
                fromDomain = a.substring('--from-domain='.length())
            } else if (!a.startsWith('--') && rawName == null) {
                rawName = a
            }
        }
        if (rawName == null || rawName.isBlank()) {
            throw new IllegalArgumentException('Card name is required (e.g. inventory.Stock or Stock)')
        }
        generate(appRoot, rawName, fromDomain)
    }

    static GeneratedCard generate(Path appRoot, String rawName, String fromDomain = null) {
        String trimmed = rawName.trim()
        int lastDot = trimmed.lastIndexOf('.')
        String pkg = lastDot > 0 ? trimmed.substring(0, lastDot) : 'cards'
        String baseName = lastDot > 0 ? trimmed.substring(lastDot + 1) : trimmed
        String className = baseName.endsWith('Card') ? capitalize(baseName) : "${capitalize(baseName)}Card"
        String stem = className.substring(0, className.length() - 'Card'.length())
        String kebab = toKebabCase(stem)

        DomainInfo domainInfo = fromDomain != null && !fromDomain.isBlank()
                ? inspectDomain(appRoot, fromDomain.trim())
                : null
        if (lastDot <= 0 && domainInfo != null && domainInfo.packageName != null) {
            pkg = domainInfo.packageName
        }

        String pkgPath = pkg.replace('.', '/')
        Path cardPath = appRoot.resolve("grails-app/cards/${pkgPath}/${className}.groovy")
        Path specPath = appRoot.resolve("src/test/groovy/${pkgPath}/${className}Spec.groovy")
        if (Files.exists(cardPath)) {
            throw new IllegalStateException("Refusing to overwrite existing card artefact: ${cardPath}")
        }
        if (Files.exists(specPath)) {
            throw new IllegalStateException("Refusing to overwrite existing card spec: ${specPath}")
        }

        String cardSrc = domainInfo != null
                ? renderFromDomainCard(pkg, className, kebab, domainInfo)
                : renderBlankCard(pkg, className, kebab)

        String specSrc = """package ${pkg}

import spock.lang.Specification

class ${className}Spec extends Specification {

    def '${className} can be instantiated cleanly'() {
        when:
        def card = new ${className}()

        then:
        card != null
    }
}
"""
        Files.createDirectories(cardPath.parent)
        Files.createDirectories(specPath.parent)
        Files.writeString(cardPath, cardSrc, StandardCharsets.UTF_8)
        Files.writeString(specPath, specSrc, StandardCharsets.UTF_8)
        new GeneratedCard(cardPath, specPath)
    }

    private static String renderBlankCard(String pkg, String className, String kebab) {
        """package ${pkg}

import ai.badmonkey.agentspaces.connect.annotation.AssetQuery
import ai.badmonkey.agentspaces.connect.annotation.Limit
import ai.badmonkey.agentspaces.connect.annotation.Param
import ai.badmonkey.agentspaces.grails.cards.CardSettings

/**
 * Read-only AssetCard artefact (configure under grails.agentspaces.cards.${kebab}.*).
 */
class ${className} {

    static description = '${className} asset card'

    CardSettings settings

    @AssetQuery(name = '${kebab}', description = 'Queries ${kebab} records')
    List<Map<String, String>> query(@Param(value = 'filter', required = false) String filter, @Limit int limit) {
        Collections.emptyList()
    }
}
"""
    }

    private static String renderFromDomainCard(String pkg, String className, String kebab, DomainInfo domain) {
        String domainImport = (domain.packageName != null && domain.packageName != pkg)
                ? "import ${domain.packageName}.${domain.simpleName}\n"
                : ''
        List<String> paramDecls = new ArrayList<>()
        List<String> filterClauses = new ArrayList<>()
        List<String> rowEntries = new ArrayList<>()

        for (DomainProperty prop : domain.simpleProperties) {
            paramDecls.add("@Param(value = '${prop.name}', required = false) String ${prop.name}".toString())
            filterClauses.add(("                if (${prop.name} != null && !${prop.name}.isBlank()) {\n" +
                    "                    eq('${prop.name}', ${coerceExpr(prop)})\n" +
                    "                }").toString())
            rowEntries.add("${prop.name}: item.${prop.name} != null ? String.valueOf(item.${prop.name}) : ''".toString())
        }
        paramDecls.add('@Limit int limit')

        String paramsSig = paramDecls.join(',\n            ')
        String criteriaBody = filterClauses.isEmpty() ? '' : filterClauses.join('\n') + '\n'
        String rowMap = rowEntries.isEmpty() ? '[id: String.valueOf(item.id)]' : "[${rowEntries.join(', ')}]"

        """package ${pkg}

import ai.badmonkey.agentspaces.connect.annotation.AssetQuery
import ai.badmonkey.agentspaces.connect.annotation.Limit
import ai.badmonkey.agentspaces.connect.annotation.Param
import ai.badmonkey.agentspaces.grails.cards.CardSettings
${domainImport}
/**
 * Read-only AssetCard generated from GORM domain class {@link ${domain.simpleName}} (GL-D-16).
 */
class ${className} {

    static description = 'Read-only view of ${domain.simpleName} records'

    CardSettings settings

    @AssetQuery(name = '${kebab}', description = 'Read-only query over ${domain.simpleName}')
    List<Map<String, String>> list(
            ${paramsSig}) {
        int cap = limit > 0 ? limit : 50
        List<${domain.simpleName}> rows = ${domain.simpleName}.createCriteria().list(max: cap) {
${criteriaBody}        }
        rows.collect { ${domain.simpleName} item ->
            ${rowMap}
        }
    }
}
"""
    }

    private static String coerceExpr(DomainProperty prop) {
        switch (prop.type) {
            case 'Integer':
            case 'int':
                return "Integer.valueOf(${prop.name})"
            case 'Long':
            case 'long':
                return "Long.valueOf(${prop.name})"
            case 'Boolean':
            case 'boolean':
                return "Boolean.valueOf(${prop.name})"
            case 'BigDecimal':
                return "new BigDecimal(${prop.name})"
            case 'Double':
            case 'double':
                return "Double.valueOf(${prop.name})"
            default:
                return prop.name
        }
    }

    static DomainInfo inspectDomain(Path appRoot, String domainArg) {
        String simpleName = domainArg.contains('.') ? domainArg.substring(domainArg.lastIndexOf('.') + 1) : domainArg
        Path domainRoot = appRoot.resolve('grails-app/domain')
        Path found = null
        if (Files.isDirectory(domainRoot)) {
            Stream<Path> walk = Files.walk(domainRoot)
            try {
                for (Path p : walk.toList()) {
                    if (Files.isRegularFile(p) && p.fileName.toString() == "${simpleName}.groovy") {
                        found = p
                        break
                    }
                }
            } finally {
                walk.close()
            }
        }
        if (found == null) {
            throw new IllegalArgumentException("Domain class '${domainArg}' not found under ${domainRoot}")
        }
        String pkg = null
        List<DomainProperty> props = new ArrayList<>()
        for (String line : Files.readAllLines(found, StandardCharsets.UTF_8)) {
            Matcher pm = PKG_PATTERN.matcher(line)
            if (pm.matches()) {
                pkg = pm.group(1)
                continue
            }
            if (line.contains('static ')) {
                continue
            }
            Matcher fm = PROP_PATTERN.matcher(line)
            if (fm.matches()) {
                String type = fm.group(1)
                String name = fm.group(2)
                if (SIMPLE_TYPES.contains(type)) {
                    props.add(new DomainProperty(name, type))
                }
            }
        }
        new DomainInfo(pkg, simpleName, props)
    }

    private static String capitalize(String s) {
        s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)).toString() + s.substring(1)
    }

    private static String toKebabCase(String s) {
        s.replaceAll(/([a-z0-9])([A-Z])/, '$1-$2').toLowerCase(Locale.ROOT)
    }

    @CompileStatic
    static final class DomainProperty {
        final String name
        final String type

        DomainProperty(String name, String type) {
            this.name = name
            this.type = type
        }
    }

    @CompileStatic
    static final class DomainInfo {
        final String packageName
        final String simpleName
        final List<DomainProperty> simpleProperties

        DomainInfo(String packageName, String simpleName, List<DomainProperty> simpleProperties) {
            this.packageName = packageName
            this.simpleName = simpleName
            this.simpleProperties = List.copyOf(simpleProperties)
        }
    }

    @CompileStatic
    static final class GeneratedCard {
        final Path cardFile
        final Path specFile

        GeneratedCard(Path cardFile, Path specFile) {
            this.cardFile = cardFile
            this.specFile = specFile
        }
    }
}
