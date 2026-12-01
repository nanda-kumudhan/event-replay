package io.eventreplay.scenario;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.events.AliasEvent;
import org.yaml.snakeyaml.events.CollectionEndEvent;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.DocumentStartEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.MappingStartEvent;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.nodes.NodeId;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.parser.ParserImpl;
import org.yaml.snakeyaml.reader.StreamReader;
import org.yaml.snakeyaml.resolver.Resolver;

import java.util.ArrayDeque;
import java.util.Deque;

/** Checks YAML-only constructs before Jackson can normalise or discard them. */
final class YamlStructureValidator {
    static final int MAX_DEPTH = 32;
    static final int MAX_SCALAR_LENGTH = 65_536;
    private static final int MAX_PARSE_EVENTS = 50_000;

    private YamlStructureValidator() {
    }

    static void validate(String yaml) {
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(ScenarioLoader.MAX_FILE_BYTES);
        options.setNestingDepthLimit(MAX_DEPTH);
        options.setMaxAliasesForCollections(0);
        ParserImpl parser = new ParserImpl(new StreamReader(yaml), options);
        Resolver resolver = new Resolver();
        Deque<Frame> stack = new ArrayDeque<>();
        int documents = 0;
        int count = 0;
        try {
            Event event;
            while ((event = parser.getEvent()) != null) {
                if (++count > MAX_PARSE_EVENTS) {
                    throw invalid(event, "too many YAML tokens (maximum " + MAX_PARSE_EVENTS + ")");
                }
                if (event instanceof DocumentStartEvent && ++documents > 1) {
                    throw invalid(event, "expected one YAML document");
                }
                if (event instanceof AliasEvent || event instanceof NodeEvent node && node.getAnchor() != null) {
                    throw invalid(event, "anchors and aliases are unsupported; write each value explicitly");
                }
                if (event instanceof ScalarEvent scalar) {
                    if (scalar.getTag() != null) {
                        throw invalid(event, "explicit YAML tags are unsupported");
                    }
                    if (scalar.getValue().length() > MAX_SCALAR_LENGTH) {
                        throw invalid(event, "scalar exceeds " + MAX_SCALAR_LENGTH + " characters");
                    }
                    if (!stack.isEmpty() && stack.peek().mapping) {
                        Frame frame = stack.peek();
                        if (frame.key) {
                            Tag tag = resolver.resolve(NodeId.scalar, scalar.getValue(),
                                    scalar.getImplicit().canOmitTagInPlainScalar());
                            if (!Tag.STR.equals(tag) || scalar.getValue().equals("<<")) {
                                throw invalid(event, "mapping keys must be strings; merge keys are unsupported");
                            }
                        }
                        frame.key = !frame.key;
                    }
                } else if (event instanceof CollectionStartEvent collection) {
                    if (collection.getTag() != null) {
                        throw invalid(event, "explicit YAML tags are unsupported");
                    }
                    if (!stack.isEmpty() && stack.peek().mapping) {
                        if (stack.peek().key) {
                            throw invalid(event, "complex mapping keys are unsupported; use string keys");
                        }
                        stack.peek().key = true;
                    }
                    stack.push(new Frame(event instanceof MappingStartEvent));
                    if (stack.size() > MAX_DEPTH) {
                        throw invalid(event, "nesting exceeds " + MAX_DEPTH + " levels");
                    }
                } else if (event instanceof CollectionEndEvent) {
                    stack.pop();
                }
            }
        } catch (MarkedYAMLException exception) {
            var mark = exception.getProblemMark();
            throw new ScenarioValidationException("Invalid YAML at line " + (mark.getLine() + 1)
                    + ", column " + (mark.getColumn() + 1) + ": "
                    + ScenarioLoader.concise(exception.getProblem()), exception);
        } catch (YAMLException exception) {
            throw new ScenarioValidationException("Invalid YAML: " + ScenarioLoader.concise(exception.getMessage()),
                    exception);
        }
    }

    private static ScenarioValidationException invalid(Event event, String message) {
        return new ScenarioValidationException("line " + (event.getStartMark().getLine() + 1)
                + ", column " + (event.getStartMark().getColumn() + 1) + ": " + message);
    }

    private static final class Frame {
        private final boolean mapping;
        private boolean key = true;

        private Frame(boolean mapping) {
            this.mapping = mapping;
        }
    }
}
