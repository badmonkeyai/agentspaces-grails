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
package ai.badmonkey.agentspaces.grails.cards.ast

import ai.badmonkey.agentspaces.groovy.FleetChecker
import groovy.transform.CompileStatic
import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassCodeVisitorSupport
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.expr.ClassExpression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.control.CompilePhase
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.syntax.SyntaxException
import org.codehaus.groovy.transform.AbstractASTTransformation
import org.codehaus.groovy.transform.GroovyASTTransformation
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Compile-time checks for {@code grails-app/cards/*Card.groovy} artefacts (§3.11, GL-D-11):
 * <ul>
 *   <li>Refuses agent verb annotations ({@code @SpaceTake}, {@code @SpaceNotify}, etc.) on a card
 *       artefact with advice to place agents under {@code grails-app/agents}.</li>
 *   <li>Warns when a card artefact reads {@code System.getenv} or {@code System.getProperty}
 *       directly instead of using {@code CardSettings} (GL-D-11).</li>
 * </ul>
 */
@CompileStatic
@GroovyASTTransformation(phase = CompilePhase.CANONICALIZATION)
class CardCompileChecksTransformation extends AbstractASTTransformation {

    private static final Logger LOG = LoggerFactory.getLogger(CardCompileChecksTransformation)

    @Override
    void visit(ASTNode[] nodes, SourceUnit source) {
        if (source == null || source.AST == null) {
            return
        }
        String srcName = source.name?.replace('\\', '/')
        if (srcName == null || !srcName.contains('grails-app/cards/')) {
            return
        }
        for (ClassNode cn : source.AST.classes) {
            checkCardClass(cn, source)
        }
    }

    private static void checkCardClass(ClassNode cn, SourceUnit source) {
        for (MethodNode m : cn.methods) {
            for (AnnotationNode ann : m.annotations) {
                if (FleetChecker.VERBS.contains(ann.classNode.name)) {
                    int line = ann.lineNumber > 0 ? ann.lineNumber : 1
                    int col = ann.columnNumber > 0 ? ann.columnNumber : 1
                    source.addError(new SyntaxException(
                            "Card artefact ${cn.nameWithoutPackage} declares verb @${ann.classNode.nameWithoutPackage} on ${m.name}; " +
                            "agent artefacts belong under grails-app/agents (agentspaces-grails), not grails-app/cards (§3.11)",
                            line, col))
                }
            }
        }
        def envVisitor = new ClassCodeVisitorSupport() {
            @Override
            protected SourceUnit getSourceUnit() {
                source
            }

            @Override
            void visitMethodCallExpression(MethodCallExpression call) {
                String method = call.methodAsString
                if ((method == 'getenv' || method == 'getProperty') &&
                        call.objectExpression instanceof ClassExpression &&
                        ((ClassExpression) call.objectExpression).type.name == 'java.lang.System') {
                    LOG.warn("Card artefact {} calls System.{}() at line {}; read configuration through CardSettings instead (GL-D-11).",
                            cn.name, method, call.lineNumber)
                }
                super.visitMethodCallExpression(call)
            }
        }
        envVisitor.visitClass(cn)
    }
}
