package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.RuleException;

import java.util.ArrayList;
import java.util.List;

/**
 * 保持与原版 {@code Misc.tokenize(String)} 相同的分词边界与异常文案，无转义时直接基于字符数组切片构造。
 */
public final class RuleTokenizer {

    private RuleTokenizer() {
    }

    public static List<Misc.Token> tokenize(final String str) {
        final int len = str.length();
        if (len == 0) {
            return new ArrayList<>(0);
        }

        final List<Misc.Token> result = new ArrayList<>(8);
        final char[] chars = str.toCharArray();
        boolean inQuotes = false;
        boolean inOperator = false;
        StringBuilder buf = null;
        boolean usingBuf = false;
        int sliceStart = -1;
        int sliceEnd = -1;

        for (int i = 0; i < len; i++) {
            char c = chars[i];
            char next = (i + 1 < len) ? chars[i + 1] : '\0';
            boolean escaped = false;

            if (c == '\\') {
                i++;
                if (i >= len) {
                    throw new RuleException("Escape character at end of string in: [" + str + "]");
                }
                c = chars[i];
                next = (i + 1 < len) ? chars[i + 1] : '\0';
                escaped = true;
            }

            if (c == '"' && !escaped) {
                inQuotes = !inQuotes;
                if (!inQuotes && !usingBuf && sliceStart < 0) {
                    result.add(new Misc.Token("", Misc.TokenType.LITERAL));
                } else if (usingBuf || sliceStart >= 0) {
                    final String tok = (usingBuf && buf != null)
                            ? buf.toString()
                            : new String(chars, sliceStart, sliceEnd - sliceStart);
                    if (!inQuotes) {
                        result.add(new Misc.Token(tok, Misc.TokenType.LITERAL));
                    } else if (tok.charAt(0) == '$') {
                        result.add(new Misc.Token(tok, Misc.TokenType.VARIABLE));
                    } else if (inOperator) {
                        result.add(new Misc.Token(tok, Misc.TokenType.OPERATOR));
                    } else {
                        result.add(new Misc.Token(tok, Misc.TokenType.LITERAL));
                    }
                }
                inOperator = false;
                usingBuf = false;
                sliceStart = -1;
                continue;
            }

            if (!inQuotes && (c == ' ' || c == '\t')) {
                if (usingBuf || sliceStart >= 0) {
                    final String tok = (usingBuf && buf != null)
                            ? buf.toString()
                            : new String(chars, sliceStart, sliceEnd - sliceStart);
                    final Misc.TokenType type;
                    if (tok.charAt(0) == '$') {
                        type = Misc.TokenType.VARIABLE;
                    } else if (inOperator) {
                        type = Misc.TokenType.OPERATOR;
                    } else {
                        type = Misc.TokenType.LITERAL;
                    }
                    result.add(new Misc.Token(tok, type));
                }
                inOperator = false;
                usingBuf = false;
                sliceStart = -1;
                continue;
            }

            // 与原版一致：此处不判断 !escaped，引号外的转义运算符字符同样会触发运算符切分。
            if (!inQuotes && !inOperator && isOperatorChar(c) && !(c == '-' && isDigit(next))) {
                if (usingBuf || sliceStart >= 0) {
                    final String tok = (usingBuf && buf != null)
                            ? buf.toString()
                            : new String(chars, sliceStart, sliceEnd - sliceStart);
                    result.add(new Misc.Token(tok, tok.charAt(0) == '$'
                            ? Misc.TokenType.VARIABLE
                            : Misc.TokenType.LITERAL));
                    usingBuf = false;
                    sliceStart = -1;
                }
                inOperator = true;
                if (escaped) {
                    if (buf == null) {
                        buf = new StringBuilder(32);
                    } else {
                        buf.setLength(0);
                    }
                    buf.append(c);
                    usingBuf = true;
                } else {
                    sliceStart = i;
                    sliceEnd = i + 1;
                }
                continue;
            }

            if (!inQuotes && inOperator && !isOperatorChar(c)) {
                if (usingBuf || sliceStart >= 0) {
                    final String tok = (usingBuf && buf != null)
                            ? buf.toString()
                            : new String(chars, sliceStart, sliceEnd - sliceStart);
                    result.add(new Misc.Token(tok, Misc.TokenType.OPERATOR));
                    usingBuf = false;
                    sliceStart = -1;
                }
                inOperator = false;
                if (escaped) {
                    if (buf == null) {
                        buf = new StringBuilder(32);
                    } else {
                        buf.setLength(0);
                    }
                    buf.append(c == 'n' ? '\n' : c);
                    usingBuf = true;
                } else {
                    sliceStart = i;
                    sliceEnd = i + 1;
                }
                continue;
            }

            if (escaped) {
                if (!usingBuf || buf == null) {
                    if (buf == null) {
                        buf = new StringBuilder(Math.max(32, len - i + 8));
                    } else {
                        buf.setLength(0);
                    }
                    if (sliceStart >= 0) {
                        buf.append(chars, sliceStart, sliceEnd - sliceStart);
                        sliceStart = -1;
                    }
                    usingBuf = true;
                }
                buf.append(c == 'n' ? '\n' : c);
            } else if (usingBuf && buf != null) {
                buf.append(c);
            } else if (sliceStart < 0) {
                sliceStart = i;
                sliceEnd = i + 1;
            } else {
                sliceEnd = i + 1;
            }
        }

        if (inQuotes) {
            throw new RuleException("Unmatched quotes in string:" + str + "]");
        }

        if (usingBuf || sliceStart >= 0) {
            final String tok = (usingBuf && buf != null)
                    ? buf.toString()
                    : new String(chars, sliceStart, sliceEnd - sliceStart);
            final Misc.TokenType type;
            if (tok.charAt(0) == '$') {
                type = Misc.TokenType.VARIABLE;
            } else if (inOperator) {
                type = Misc.TokenType.OPERATOR;
            } else {
                type = Misc.TokenType.LITERAL;
            }
            result.add(new Misc.Token(tok, type));
        }

        return result;
    }

    private static boolean isOperatorChar(final char c) {
        return c == '=' || c == '<' || c == '>' || c == '!' || c == '+' || c == '-';
    }

    private static boolean isDigit(final char c) {
        return c >= '0' && c <= '9';
    }

}
