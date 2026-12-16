package pk.clueless.dsl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTree;

import pk.clueless.dsl.ast.Rule;

/**
 * The front door to the rule language: text in, rules and errors out.
 *
 * Error recovery: a rule with a syntax or meaning problem is skipped and reported,
 * and parsing carries on with the next rule. Nothing here throws on bad rule text.
 */
public final class RuleFileParser {

    private RuleFileParser() {
    }

    /**
     * Parses rule text.
     *
     * @param source the rule file's text; not null (may be empty)
     * @return the good rules and every error found; never null
     */
    public static ParseResult parse(String source) {
        Objects.requireNonNull(source, "source");
        List<RuleError> errors = new ArrayList<>();
        CollectingListener listener = new CollectingListener(errors);

        RulesLexer lexer = new RulesLexer(CharStreams.fromString(source));
        lexer.removeErrorListeners();
        lexer.addErrorListener(listener);

        RulesParser parser = new RulesParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners(); // stop ANTLR printing to the console
        parser.addErrorListener(listener);

        RulesParser.FileContext file = parser.file();

        List<Rule> rules = new ArrayList<>();
        for (RulesParser.Rule_Context ruleCtx : file.rule_()) {
            if (containsSyntaxError(ruleCtx)) {
                continue; // already reported by the listener
            }
            try {
                rules.add(AstBuilder.buildRule(ruleCtx));
            } catch (AstBuilder.MeaningException e) {
                errors.add(new RuleError(e.line(), e.column(), RuleError.Kind.MEANING, e.getMessage()));
            }
        }
        errors.sort((a, b) -> a.line() != b.line() ? Integer.compare(a.line(), b.line())
                : Integer.compare(a.column(), b.column()));
        return new ParseResult(rules, errors);
    }

    /**
     * Reads and parses a rule file as UTF-8.
     *
     * @param file path to a rule file; not null
     * @return the good rules and every error found; never null
     * @throws IOException if the file can't be read
     */
    public static ParseResult parse(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    /** True if ANTLR had to recover anywhere inside this subtree. */
    private static boolean containsSyntaxError(ParseTree tree) {
        if (tree instanceof ErrorNode) {
            return true;
        }
        if (tree instanceof ParserRuleContext ctx && ctx.exception != null) {
            return true;
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            if (containsSyntaxError(tree.getChild(i))) {
                return true;
            }
        }
        return false;
    }

    /** Collects syntax errors instead of printing them. */
    private static final class CollectingListener extends BaseErrorListener {
        private final List<RuleError> errors;

        CollectingListener(List<RuleError> errors) {
            this.errors = errors;
        }

        @Override
        public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line,
                                int charPositionInLine, String msg, RecognitionException e) {
            errors.add(new RuleError(Math.max(line, 1), Math.max(charPositionInLine, 0),
                    RuleError.Kind.SYNTAX, msg));
        }
    }
}
