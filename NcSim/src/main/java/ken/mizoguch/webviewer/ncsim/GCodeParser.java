package ken.mizoguch.webviewer.ncsim;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses G-code blocks, comments, checksums, and Fanuc macro expressions.
 *
 * @author mizoguch-ken
 */
public final class GCodeParser {

    public record Word(char letter, double value, String normalizedCode) {
    }

    public enum ControlKind {
        NONE,
        ASSIGNMENT,
        IF_GOTO,
        WHILE_DO,
        END_DO
    }

    public static final class ParsedBlock {

        public final int lineNumber;
        public final String rawLine;
        public final boolean blockDeleted;
        public final int blockSkipLevel;
        public final int programNumber;
        public final int nNumber;
        public final String comment;
        public final ControlKind controlKind;
        public final int assignVar;
        public final String assignVarExpr;
        public final String exprText;
        public final String condText;
        public final int targetN;
        public final int doLevel;
        public final List<Word> words;
        public final String parseError;

        private ParsedBlock(int lineNumber, String rawLine, boolean blockDeleted, int blockSkipLevel,
                int programNumber, int nNumber, String comment,
                ControlKind controlKind, int assignVar, String assignVarExpr, String exprText, String condText,
                int targetN, int doLevel, List<Word> words, String parseError) {
            this.lineNumber = lineNumber;
            this.rawLine = rawLine;
            this.blockDeleted = blockDeleted;
            this.blockSkipLevel = blockSkipLevel;
            this.programNumber = programNumber;
            this.nNumber = nNumber;
            this.comment = comment;
            this.controlKind = controlKind;
            this.assignVar = assignVar;
            this.assignVarExpr = assignVarExpr;
            this.exprText = exprText;
            this.condText = condText;
            this.targetN = targetN;
            this.doLevel = doLevel;
            this.words = words;
            this.parseError = parseError;
        }
    }

    private static final Pattern ASSIGN_PATTERN = Pattern.compile("^#(\\d+)\\s*=\\s*(.+)$");
    private static final Pattern IF_GOTO_PATTERN = Pattern.compile(
            "^IF\\s*\\[(.*)\\]\\s*GOTO\\s+(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WHILE_DO_PATTERN = Pattern.compile(
            "^WHILE\\s*\\[(.*)\\]\\s*DO\\s*(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern END_DO_PATTERN = Pattern.compile(
            "^END\\s*(\\d+)$", Pattern.CASE_INSENSITIVE);

    private GCodeParser() {
    }

    public static ParsedBlock parse(int lineNumber, String rawLine, GCodeTemplate template, MachineState state) {
        return parse(lineNumber, rawLine, template, state, template.blockDeleteEnabled() ? 1 : 0);
    }

    public static ParsedBlock parse(int lineNumber, String rawLine, GCodeTemplate template, MachineState state,
            int blockSkipMask) {
        String safeRaw = (rawLine != null) ? rawLine : "";
        String trimmed = safeRaw.trim();
        if (trimmed.isEmpty()) {
            return emptyBlock(lineNumber, safeRaw, "");
        }
        if (trimmed.startsWith("%")) {
            String header = trimmed.substring(1).trim();
            int hdrProg = -1;
            if (!header.isEmpty() && header.chars().allMatch(Character::isDigit)) {
                try {
                    hdrProg = Integer.parseInt(header);
                } catch (NumberFormatException ignored) {
                    hdrProg = -1;
                }
            }
            return new ParsedBlock(lineNumber, safeRaw, false, 0, hdrProg, -1, header,
                    ControlKind.NONE, -1, null, null, null, -1, -1, List.of(), null);
        }

        // Verify optional Marlin checksum (*nn)
        String body = trimmed;
        int starIdx = body.lastIndexOf('*');
        if ((template.responseProtocol() == GCodeTemplate.ResponseProtocol.MARLIN) && (starIdx >= 0)) {
            int semiBefore = body.indexOf(';');
            if ((semiBefore < 0) || (starIdx < semiBefore)) {
                String csPart = body.substring(starIdx + 1).trim();
                int spaceIdx = csPart.indexOf(' ');
                if (spaceIdx >= 0) {
                    csPart = csPart.substring(0, spaceIdx);
                }
                String payload = body.substring(0, starIdx);
                try {
                    int expected = Integer.parseInt(csPart);
                    int actual = 0;
                    for (int i = 0; i < payload.length(); i++) {
                        actual ^= (payload.charAt(i) & 0xFF);
                    }
                    if (actual != expected) {
                        return errorBlock(lineNumber, safeRaw,
                                "Checksum mismatch: expected *" + expected + ", got *" + actual);
                    }
                    body = payload.trim();
                } catch (NumberFormatException ignored) {
                    // Not a Marlin checksum suffix; continue normal parsing
                }
            }
        }

        // Strip comments: ';' to end-of-line and '( ... )'
        StringBuilder codeBuf = new StringBuilder(body.length());
        StringBuilder commentBuf = new StringBuilder();
        int parenDepth = 0;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if ((parenDepth == 0) && ((c == ';')
                    || ((c == '/') && (i + 1 < body.length()) && (body.charAt(i + 1) == '/')))) {
                if (!commentBuf.isEmpty()) {
                    commentBuf.append(' ');
                }
                int skip = (c == '/') ? 2 : 1;
                commentBuf.append(body.substring(i + skip).trim());
                break;
            }
            if (c == '(') {
                parenDepth++;
                continue;
            }
            if (c == ')') {
                if (parenDepth > 0) {
                    parenDepth--;
                }
                continue;
            }
            if (parenDepth > 0) {
                commentBuf.append(c);
            } else {
                codeBuf.append(c);
            }
        }

        String comment = commentBuf.toString().trim();
        String code = codeBuf.toString().trim();
        if (code.isEmpty()) {
            return emptyBlock(lineNumber, safeRaw, comment);
        }

        boolean blockDeleted = false;
        int blockSkipLevel = 0;
        if (code.startsWith("/")) {
            blockDeleted = true;
            int restStart = 1;
            if ((code.length() >= 2) && (code.charAt(1) >= '1') && (code.charAt(1) <= '9')) {
                blockSkipLevel = code.charAt(1) - '0';
                restStart = 2;
            } else {
                blockSkipLevel = 1;
            }
            boolean skipped = ((blockSkipMask & (1 << (blockSkipLevel - 1))) != 0);
            if (skipped) {
                return new ParsedBlock(lineNumber, safeRaw, true, blockSkipLevel, -1, -1, comment,
                        ControlKind.NONE, -1, null, null, null, -1, -1, List.of(), null);
            }
            code = code.substring(restStart).trim();
            if (code.isEmpty()) {
                return new ParsedBlock(lineNumber, safeRaw, true, blockSkipLevel, -1, -1, comment,
                        ControlKind.NONE, -1, null, null, null, -1, -1, List.of(), null);
            }
        }

        // Optional leading N-number before control statement or words
        int nNumber = -1;
        int programNumber = -1;
        String upper = code.toUpperCase(Locale.ROOT);

        // Extract leading Nxxxx if followed by whitespace or control statement
        int pos = 0;
        if ((upper.charAt(0) == 'N') && (upper.length() > 1) && Character.isDigit(upper.charAt(1))) {
            int j = 1;
            while ((j < upper.length()) && Character.isDigit(upper.charAt(j))) {
                j++;
            }
            try {
                nNumber = Integer.parseInt(upper.substring(1, j));
            } catch (NumberFormatException ignored) {
                nNumber = -1;
            }
            pos = j;
            while ((pos < code.length()) && Character.isWhitespace(code.charAt(pos))) {
                pos++;
            }
        }

        String remainder = code.substring(pos).trim();
        if (remainder.isEmpty()) {
            return new ParsedBlock(lineNumber, safeRaw, blockDeleted, blockSkipLevel, programNumber, nNumber, comment,
                    ControlKind.NONE, -1, null, null, null, -1, -1, List.of(), null);
        }

        // Check Fanuc macro control structures when macros are enabled
        if (template.enableMacros()) {
            if (remainder.startsWith("#[")) {
                int closeIdx = findMatchingBracket(remainder, 1);
                if (closeIdx > 2) {
                    int eqIdx = closeIdx + 1;
                    while ((eqIdx < remainder.length()) && Character.isWhitespace(remainder.charAt(eqIdx))) {
                        eqIdx++;
                    }
                    if ((eqIdx < remainder.length()) && (remainder.charAt(eqIdx) == '=')) {
                        String varExpr = remainder.substring(2, closeIdx).trim();
                        String rhsExpr = remainder.substring(eqIdx + 1).trim();
                        return new ParsedBlock(lineNumber, safeRaw, blockDeleted, blockSkipLevel, programNumber, nNumber, comment,
                                ControlKind.ASSIGNMENT, -1, varExpr, rhsExpr, null, -1, -1, List.of(), null);
                    }
                }
            }
            Matcher assignM = ASSIGN_PATTERN.matcher(remainder);
            if (assignM.matches()) {
                int varNum;
                try {
                    varNum = Integer.parseInt(assignM.group(1));
                } catch (NumberFormatException ex) {
                    return errorBlock(lineNumber, safeRaw, "Invalid variable number '#" + assignM.group(1) + "'");
                }
                return new ParsedBlock(lineNumber, safeRaw, blockDeleted, blockSkipLevel, programNumber, nNumber, comment,
                        ControlKind.ASSIGNMENT, varNum, null, assignM.group(2).trim(), null, -1, -1, List.of(), null);
            }
            Matcher ifM = IF_GOTO_PATTERN.matcher(remainder);
            if (ifM.matches()) {
                int target;
                try {
                    target = Integer.parseInt(ifM.group(2));
                } catch (NumberFormatException ex) {
                    return errorBlock(lineNumber, safeRaw, "Invalid GOTO target 'N" + ifM.group(2) + "'");
                }
                return new ParsedBlock(lineNumber, safeRaw, blockDeleted, blockSkipLevel, programNumber, nNumber, comment,
                        ControlKind.IF_GOTO, -1, null, null, ifM.group(1).trim(), target, -1, List.of(), null);
            }
            Matcher whileM = WHILE_DO_PATTERN.matcher(remainder);
            if (whileM.matches()) {
                int level;
                try {
                    level = Integer.parseInt(whileM.group(2));
                } catch (NumberFormatException ex) {
                    return errorBlock(lineNumber, safeRaw, "Invalid DO level '" + whileM.group(2) + "'");
                }
                return new ParsedBlock(lineNumber, safeRaw, blockDeleted, blockSkipLevel, programNumber, nNumber, comment,
                        ControlKind.WHILE_DO, -1, null, null, whileM.group(1).trim(), -1, level, List.of(), null);
            }
            Matcher endM = END_DO_PATTERN.matcher(remainder);
            if (endM.matches()) {
                int level;
                try {
                    level = Integer.parseInt(endM.group(1));
                } catch (NumberFormatException ex) {
                    return errorBlock(lineNumber, safeRaw, "Invalid END level '" + endM.group(1) + "'");
                }
                return new ParsedBlock(lineNumber, safeRaw, blockDeleted, blockSkipLevel, programNumber, nNumber, comment,
                        ControlKind.END_DO, -1, null, null, null, -1, level, List.of(), null);
            }
        }

        // Standard word-address tokenization
        List<Word> words = new ArrayList<>();
        int len = remainder.length();
        int i = 0;
        while (i < len) {
            char ch = remainder.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            char letter = Character.toUpperCase(ch);
            if ((letter < 'A') || (letter > 'Z')) {
                return errorBlock(lineNumber, safeRaw, "Unexpected character '" + ch + "'");
            }
            i++;
            while ((i < len) && Character.isWhitespace(remainder.charAt(i))) {
                i++;
            }
            if ((i < len) && (remainder.charAt(i) == '=')) {
                i++;
                while ((i < len) && Character.isWhitespace(remainder.charAt(i))) {
                    i++;
                }
            }
            double value;
            if ((i < len) && ((remainder.charAt(i) == '[') || (remainder.charAt(i) == '#'))) {
                if (!template.enableMacros()) {
                    return errorBlock(lineNumber, safeRaw, "Macro expression used while macros are disabled");
                }
                if (remainder.charAt(i) == '[') {
                    int endBracket = findMatchingBracket(remainder, i);
                    if (endBracket < 0) {
                        return errorBlock(lineNumber, safeRaw, "Unclosed '[' expression");
                    }
                    String expr = remainder.substring(i + 1, endBracket);
                    Double resolved;
                    try {
                        resolved = evaluateExpressionOrNull(expr, state);
                    } catch (IllegalArgumentException ex) {
                        return errorBlock(lineNumber, safeRaw, ex.getMessage());
                    }
                    i = endBracket + 1;
                    if (resolved == null) {
                        continue;
                    }
                    value = resolved;
                } else if ((i + 1 < len) && (remainder.charAt(i + 1) == '[')) {
                    int endBracket = findMatchingBracket(remainder, i + 1);
                    if (endBracket < 0) {
                        return errorBlock(lineNumber, safeRaw, "Unclosed '[' in indirect variable '#['");
                    }
                    String idExpr = remainder.substring(i + 2, endBracket);
                    Double resolved;
                    try {
                        int varId = (int) Math.rint(evaluateExpression(idExpr, state));
                        resolved = readVariableOrNull(varId, state);
                    } catch (IllegalArgumentException ex) {
                        return errorBlock(lineNumber, safeRaw, ex.getMessage());
                    }
                    i = endBracket + 1;
                    if (resolved == null) {
                        continue;
                    }
                    value = resolved;
                } else {
                    int start = i + 1;
                    int j = start;
                    while ((j < len) && Character.isDigit(remainder.charAt(j))) {
                        j++;
                    }
                    if (j == start) {
                        return errorBlock(lineNumber, safeRaw, "Invalid variable reference '#'");
                    }
                    int varId = Integer.parseInt(remainder.substring(start, j));
                    Double resolved = readVariableOrNull(varId, state);
                    i = j;
                    if (resolved == null) {
                        continue;
                    }
                    value = resolved;
                }
            } else {
                int start = i;
                if ((i < len) && ((remainder.charAt(i) == '+') || (remainder.charAt(i) == '-'))) {
                    i++;
                }
                boolean hasDigit = false;
                boolean hasDot = false;
                while (i < len) {
                    char d = remainder.charAt(i);
                    if (Character.isDigit(d)) {
                        hasDigit = true;
                        i++;
                    } else if ((d == '.') && !hasDot) {
                        hasDot = true;
                        i++;
                    } else {
                        break;
                    }
                }
                if (!hasDigit) {
                    return errorBlock(lineNumber, safeRaw, "Missing numeric value after '" + letter + "'");
                }
                try {
                    value = Double.parseDouble(remainder.substring(start, i));
                } catch (NumberFormatException ex) {
                    return errorBlock(lineNumber, safeRaw, "Invalid number after '" + letter + "'");
                }
                if (!hasDot && (state != null) && !state.isCalculatorDpi()) {
                    if ((letter == 'X') || (letter == 'Y') || (letter == 'Z') || (letter == 'A')
                            || (letter == 'I') || (letter == 'J') || (letter == 'K') || (letter == 'R')) {
                        value *= (state.units() == GCodeTemplate.Units.INCH) ? 0.0001d : 0.001d;
                    }
                }
            }

            if (letter == 'O') {
                programNumber = (int) Math.rint(value);
                continue;
            }
            if ((letter == 'N') && (nNumber < 0)) {
                nNumber = (int) Math.rint(value);
                continue;
            }

            if ((letter == 'G') || (letter == 'M')) {
                String rawCode = formatCode(letter, value);
                String mapped = template.codeAliases().getOrDefault(rawCode, rawCode);
                if (!mapped.equals(rawCode) && (mapped.length() >= 2)) {
                    char mappedLetter = mapped.charAt(0);
                    double mappedVal = Double.parseDouble(mapped.substring(1));
                    words.add(new Word(mappedLetter, mappedVal, mapped));
                } else {
                    words.add(new Word(letter, value, rawCode));
                }
            } else {
                words.add(new Word(letter, value, null));
            }
        }

        return new ParsedBlock(lineNumber, safeRaw, blockDeleted, blockSkipLevel, programNumber, nNumber, comment,
                ControlKind.NONE, -1, null, null, null, -1, -1, words, null);
    }

    public static String formatCode(char letter, double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-6d) {
            return letter + Integer.toString((int) Math.rint(value));
        }
        String formatted = String.format(Locale.ROOT, "%.3f", value)
                .replaceAll("0+$", "")
                .replaceAll("\\.$", "");
        return letter + formatted;
    }

    private static ParsedBlock emptyBlock(int lineNumber, String rawLine, String comment) {
        return new ParsedBlock(lineNumber, rawLine, false, 0, -1, -1, comment,
                ControlKind.NONE, -1, null, null, null, -1, -1, List.of(), null);
    }

    private static ParsedBlock errorBlock(int lineNumber, String rawLine, String error) {
        return new ParsedBlock(lineNumber, rawLine, false, 0, -1, -1, "",
                ControlKind.NONE, -1, null, null, null, -1, -1, List.of(), error);
    }

    private static int findMatchingBracket(String s, int openIdx) {
        int depth = 0;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    public static Double readVariableOrNull(int id, MachineState state) {
        return (state != null) ? state.readVariableOrNull(id) : null;
    }

    public static double readVariable(int id, MachineState state) {
        Double val = readVariableOrNull(id, state);
        return (val != null) ? val : 0.0d;
    }

    public static boolean evaluateCondition(String cond, MachineState state) {
        if (cond == null) {
            return false;
        }
        String s = cond.trim();
        // Support top-level OR / AND outside brackets
        int orIdx = findTopLevelKeyword(s, "OR");
        if (orIdx >= 0) {
            return evaluateCondition(s.substring(0, orIdx), state)
                    || evaluateCondition(s.substring(orIdx + 2), state);
        }
        int andIdx = findTopLevelKeyword(s, "AND");
        if (andIdx >= 0) {
            return evaluateCondition(s.substring(0, andIdx), state)
                    && evaluateCondition(s.substring(andIdx + 3), state);
        }
        String[] ops = {"EQ", "NE", "GE", "GT", "LE", "LT"};
        for (String op : ops) {
            int idx = findTopLevelKeyword(s, op);
            if (idx >= 0) {
                Double left = evaluateExpressionOrNull(s.substring(0, idx), state);
                Double right = evaluateExpressionOrNull(s.substring(idx + op.length()), state);
                return switch (op) {
                    case "EQ" -> {
                        if ((left == null) && (right == null)) yield true;
                        if ((left == null) || (right == null)) yield false;
                        yield Math.abs(left - right) < 1e-9d;
                    }
                    case "NE" -> {
                        if ((left == null) && (right == null)) yield false;
                        if ((left == null) || (right == null)) yield true;
                        yield Math.abs(left - right) >= 1e-9d;
                    }
                    case "GT" -> toNum(left) > toNum(right) + 1e-9d;
                    case "GE" -> toNum(left) >= toNum(right) - 1e-9d;
                    case "LT" -> toNum(left) < toNum(right) - 1e-9d;
                    case "LE" -> toNum(left) <= toNum(right) + 1e-9d;
                    default -> false;
                };
            }
        }
        Double v = evaluateExpressionOrNull(s, state);
        return (v != null) && (Math.abs(v) > 1e-9d);
    }

    private static double toNum(Double v) {
        return (v != null) ? v : 0.0d;
    }

    private static int findTopLevelKeyword(String s, String keyword) {
        int depth = 0;
        String upper = s.toUpperCase(Locale.ROOT);
        int kLen = keyword.length();
        for (int i = 0; i <= upper.length() - kLen; i++) {
            char c = upper.charAt(i);
            if (c == '[') {
                depth++;
                continue;
            }
            if (c == ']') {
                depth--;
                continue;
            }
            if ((depth == 0) && upper.regionMatches(i, keyword, 0, kLen)) {
                boolean leftOk = (i == 0) || !Character.isLetterOrDigit(upper.charAt(i - 1));
                boolean rightOk = (i + kLen == upper.length()) || !Character.isLetterOrDigit(upper.charAt(i + kLen));
                if (leftOk && rightOk) {
                    return i;
                }
            }
        }
        return -1;
    }

    public static Double evaluateExpressionOrNull(String expr, MachineState state) {
        if ((expr == null) || expr.isBlank()) {
            throw new IllegalArgumentException("Empty expression");
        }
        ExprParser parser = new ExprParser(expr, state);
        Double result = parser.parseExpressionNullable();
        parser.skipSpaces();
        if (parser.pos < parser.src.length()) {
            throw new IllegalArgumentException("Unexpected token in expression at: " + parser.src.substring(parser.pos));
        }
        return result;
    }

    public static double evaluateExpression(String expr, MachineState state) {
        return toNum(evaluateExpressionOrNull(expr, state));
    }

    private static final int MAX_EXPR_DEPTH = 64;

    private static final class ExprParser {

        final String src;
        final MachineState state;
        int pos = 0;
        int depth = 0;

        ExprParser(String src, MachineState state) {
            this.src = src;
            this.state = state;
        }

        private void enterDepth() {
            depth++;
            if (depth > MAX_EXPR_DEPTH) {
                throw new IllegalArgumentException("Macro expression nesting exceeds maximum (" + MAX_EXPR_DEPTH + ")");
            }
        }

        void skipSpaces() {
            while ((pos < src.length()) && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        Double parseExpressionNullable() {
            enterDepth();
            try {
                return parseExpressionNullableInner();
            } finally {
                depth--;
            }
        }

        private Double parseExpressionNullableInner() {
            Double left = parseTermNullable();
            boolean combined = false;
            double acc = 0.0d;
            while (true) {
                skipSpaces();
                if (pos >= src.length()) {
                    return combined ? Double.valueOf(acc) : left;
                }
                char op = src.charAt(pos);
                if (op == '+') {
                    if (!combined) {
                        acc = toNum(left);
                        combined = true;
                    }
                    pos++;
                    acc += toNum(parseTermNullable());
                } else if (op == '-') {
                    if (!combined) {
                        acc = toNum(left);
                        combined = true;
                    }
                    pos++;
                    acc -= toNum(parseTermNullable());
                } else {
                    return combined ? Double.valueOf(acc) : left;
                }
            }
        }

        Double parseTermNullable() {
            Double left = parseFactorNullable();
            boolean combined = false;
            double acc = 0.0d;
            while (true) {
                skipSpaces();
                if (pos >= src.length()) {
                    return combined ? Double.valueOf(acc) : left;
                }
                char op = src.charAt(pos);
                if (op == '*') {
                    if (!combined) {
                        acc = toNum(left);
                        combined = true;
                    }
                    pos++;
                    acc *= toNum(parseFactorNullable());
                } else if (op == '/') {
                    if (!combined) {
                        acc = toNum(left);
                        combined = true;
                    }
                    pos++;
                    double right = toNum(parseFactorNullable());
                    if (Math.abs(right) < 1e-12d) {
                        throw new IllegalArgumentException("Division by zero in macro expression");
                    }
                    acc /= right;
                } else {
                    return combined ? Double.valueOf(acc) : left;
                }
            }
        }

        Double parseFactorNullable() {
            enterDepth();
            try {
                return parseFactorNullableInner();
            } finally {
                depth--;
            }
        }

        private Double parseFactorNullableInner() {
            skipSpaces();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("Unexpected end of macro expression");
            }
            char c = src.charAt(pos);
            if (c == '+') {
                pos++;
                return toNum(parseFactorNullable());
            }
            if (c == '-') {
                pos++;
                return -toNum(parseFactorNullable());
            }
            if ((c == '[') || (c == '(')) {
                char close = (c == '[') ? ']' : ')';
                pos++;
                Double val = parseExpressionNullable();
                skipSpaces();
                if ((pos >= src.length()) || (src.charAt(pos) != close)) {
                    throw new IllegalArgumentException("Missing closing '" + close + "'");
                }
                pos++;
                return val;
            }
            if (c == '#') {
                pos++;
                if ((pos < src.length()) && (src.charAt(pos) == '[')) {
                    pos++;
                    double idVal = toNum(parseExpressionNullable());
                    skipSpaces();
                    if ((pos >= src.length()) || (src.charAt(pos) != ']')) {
                        throw new IllegalArgumentException("Missing closing ']' in indirect variable reference");
                    }
                    pos++;
                    return readVariableOrNull((int) Math.rint(idVal), state);
                }
                int start = pos;
                while ((pos < src.length()) && Character.isDigit(src.charAt(pos))) {
                    pos++;
                }
                if (pos == start) {
                    throw new IllegalArgumentException("Invalid variable reference '#'");
                }
                String idStr = src.substring(start, pos);
                int id;
                try {
                    id = Integer.parseInt(idStr);
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("Variable number out of range: #" + idStr, ex);
                }
                return readVariableOrNull(id, state);
            }
            if (Character.isLetter(c)) {
                int start = pos;
                while ((pos < src.length()) && Character.isLetter(src.charAt(pos))) {
                    pos++;
                }
                String fn = src.substring(start, pos).toUpperCase(Locale.ROOT);
                skipSpaces();
                if ((pos >= src.length()) || ((src.charAt(pos) != '[') && (src.charAt(pos) != '('))) {
                    throw new IllegalArgumentException("Function '" + fn + "' requires '[' argument");
                }
                char close = (src.charAt(pos) == '[') ? ']' : ')';
                pos++;
                double arg = toNum(parseExpressionNullable());
                skipSpaces();
                double arg2 = Double.NaN;
                if (("ATAN".equals(fn) || "PRM".equals(fn))
                        && (pos < src.length()) && ((src.charAt(pos) == '/') || (src.charAt(pos) == ','))) {
                    pos++;
                    arg2 = toNum(parseExpressionNullable());
                    skipSpaces();
                }
                if ((pos >= src.length()) || (src.charAt(pos) != close)) {
                    throw new IllegalArgumentException("Missing closing '" + close + "' for function " + fn);
                }
                pos++;
                if ("PRM".equals(fn)) {
                    if ((state == null) || !FanucParameters.supportsPrmFunction(state.systemVariableProfile())) {
                        String prof = (state != null) ? state.systemVariableProfile().name() : "UNKNOWN";
                        throw new IllegalArgumentException("PRM[] parameter function is not supported on " + prof);
                    }
                    int paramNum = (int) Math.rint(arg);
                    int axis = Double.isNaN(arg2) ? 0 : (int) Math.rint(arg2);
                    return state.getParameter(paramNum, axis);
                }
                return evalFunc(fn, arg, arg2);
            }
            int start = pos;
            while ((pos < src.length()) && (Character.isDigit(src.charAt(pos)) || (src.charAt(pos) == '.'))) {
                pos++;
            }
            if (pos == start) {
                throw new IllegalArgumentException("Unexpected character '" + c + "' in expression");
            }
            String numStr = src.substring(start, pos);
            double parsed;
            try {
                parsed = Double.parseDouble(numStr);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid numeric literal: " + numStr, ex);
            }
            if (!Double.isFinite(parsed)) {
                throw new IllegalArgumentException("Non-finite numeric literal: " + numStr);
            }
            return parsed;
        }

        private static double evalFunc(String fn, double a, double b) {
            return switch (fn) {
                case "SIN" -> Math.sin(Math.toRadians(a));
                case "COS" -> Math.cos(Math.toRadians(a));
                case "TAN" -> Math.tan(Math.toRadians(a));
                case "ATAN" -> Double.isNaN(b)
                        ? Math.toDegrees(Math.atan(a))
                        : Math.toDegrees(Math.atan2(a, b));
                case "SQRT" -> {
                    if (a < 0.0d) {
                        throw new IllegalArgumentException("SQRT of negative value");
                    }
                    yield Math.sqrt(a);
                }
                case "ABS" -> Math.abs(a);
                case "ROUND" -> Math.rint(a);
                case "FIX" -> (a >= 0.0d) ? Math.floor(a) : Math.ceil(a);
                case "FUP" -> (a >= 0.0d) ? Math.ceil(a) : Math.floor(a);
                case "LN" -> {
                    if (a <= 0.0d) {
                        throw new IllegalArgumentException("LN of non-positive value");
                    }
                    yield Math.log(a);
                }
                case "EXP" -> Math.exp(a);
                default -> throw new IllegalArgumentException("Unknown macro function: " + fn);
            };
        }
    }
}
