package github.kasuminova.ssoptimizer.common.font;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BitmapFontLineScannerTest {

    @Test
    void matchesReferenceAcrossStandardFntRecords() {
        final String infoLine = "info face=\"Orbitron\" size=-10 bold=0 italic=0 charset=\"\" unicode=1 stretchH=100 smooth=1 aa=1 padding=0,0,0,0 spacing=1,1 outline=0";
        assertStringAndIntEquivalence(infoLine, new TokenSpec[] {
                TokenSpec.str(true),
                TokenSpec.num(),
                TokenSpec.num(),
                TokenSpec.num(),
                TokenSpec.str(true),
                TokenSpec.num(),
                TokenSpec.num(),
                TokenSpec.num(),
                TokenSpec.num(),
                TokenSpec.str(false),
                TokenSpec.str(false),
                TokenSpec.num()
        });

        final String commonLine = "common lineHeight=18 base=14 scaleW=512 scaleH=512 pages=1 packed=0 alphaChnl=0 redChnl=4 greenChnl=4 blueChnl=4";
        assertStringAndIntEquivalence(commonLine, new TokenSpec[] {
                TokenSpec.num(), TokenSpec.num(), TokenSpec.num(), TokenSpec.num(),
                TokenSpec.num(), TokenSpec.num(), TokenSpec.num(), TokenSpec.num(),
                TokenSpec.num(), TokenSpec.num()
        });

        final String pageLine = "page id=0 file=\"orbitron12_0.png\"";
        assertStringAndIntEquivalence(pageLine, new TokenSpec[] {
                TokenSpec.num(),
                TokenSpec.str(true)
        });

        final String charsLine = "chars count=95";
        assertStringAndIntEquivalence(charsLine, new TokenSpec[] {TokenSpec.num()});

        final String charLine = "char id=32   x=13    y=0     width=0     height=0     xoffset=-1    yoffset=+2    xadvance=4     page=0  chnl=15   ";
        assertStringAndIntEquivalence(charLine, new TokenSpec[] {
                TokenSpec.num(), TokenSpec.num(), TokenSpec.num(), TokenSpec.num(),
                TokenSpec.num(), TokenSpec.num(), TokenSpec.num(), TokenSpec.num(),
                TokenSpec.num(), TokenSpec.num()
        });

        final String kerningLine = "kerning first=65  second=86  amount=-1";
        assertStringAndIntEquivalence(kerningLine, new TokenSpec[] {
                TokenSpec.num(), TokenSpec.num(), TokenSpec.num()
        });
    }

    @Test
    void matchesReferenceWithTabsMultipleSpacesAndQuotes() {
        final String tabbed = "char id=65\t  x=10\t\ty=20   face=\"A\"\"B\"   raw=\"keep\"   empty=\"\"   ";
        assertStringAndIntEquivalence(tabbed, new TokenSpec[] {
                TokenSpec.num(),
                TokenSpec.num(),
                TokenSpec.num(),
                TokenSpec.str(true),
                TokenSpec.str(false),
                TokenSpec.str(true)
        });

        final String tabBeforeFirstSpace = "char\tid=65 x=10\ty=20";
        assertStringAndIntEquivalence(tabBeforeFirstSpace, new TokenSpec[] {
                TokenSpec.num(),
                TokenSpec.num()
        });

        final String leadingExtraSpace = "char  id=32   x=13  ";
        final ReferenceScanner ref = new ReferenceScanner(leadingExtraSpace);
        BitmapFontLineScanner.tokenizeLine(leadingExtraSpace);

        assertThrows(ArrayIndexOutOfBoundsException.class, ref::nextInt);
        assertThrows(ArrayIndexOutOfBoundsException.class, BitmapFontLineScanner::nextTokenInt);
        assertEquals(ref.nextInt(), BitmapFontLineScanner.nextTokenInt());
        assertEquals(ref.nextInt(), BitmapFontLineScanner.nextTokenInt());
        assertThrows(ArrayIndexOutOfBoundsException.class, ref::nextInt);
        assertThrows(ArrayIndexOutOfBoundsException.class, BitmapFontLineScanner::nextTokenInt);
    }

    @Test
    void matchesReferenceForSpecialEqualsAndIntegerBounds() {
        final String noSpaceLine = "id=2147483647";
        assertStringAndIntEquivalence(noSpaceLine, new TokenSpec[] {TokenSpec.num()});

        final String boundsLine = "bounds min=-2147483648 max=2147483647 plus=+0 minus=-0 multi=a=b=c emptyMid=a==c trailingEq=a=b= =9";
        assertStringAndIntEquivalence(boundsLine, new TokenSpec[] {
                TokenSpec.num(),
                TokenSpec.num(),
                TokenSpec.num(),
                TokenSpec.num(),
                TokenSpec.str(false),
                TokenSpec.str(false),
                TokenSpec.str(false),
                TokenSpec.num()
        });

        final String malformed = "bad noEq trailing= doubleEq== overflow=2147483648 underflow=-2147483649 nonDigit=12a onlySign=-";
        final ReferenceScanner ref = new ReferenceScanner(malformed);
        BitmapFontLineScanner.tokenizeLine(malformed);

        assertThrows(ArrayIndexOutOfBoundsException.class, ref::nextInt);
        assertThrows(ArrayIndexOutOfBoundsException.class, BitmapFontLineScanner::nextTokenInt);

        assertThrows(ArrayIndexOutOfBoundsException.class, () -> ref.nextString(false));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> BitmapFontLineScanner.nextTokenString(false));

        assertThrows(ArrayIndexOutOfBoundsException.class, () -> ref.nextString(false));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> BitmapFontLineScanner.nextTokenString(false));

        assertThrows(NumberFormatException.class, ref::nextInt);
        assertThrows(NumberFormatException.class, BitmapFontLineScanner::nextTokenInt);

        assertThrows(NumberFormatException.class, ref::nextInt);
        assertThrows(NumberFormatException.class, BitmapFontLineScanner::nextTokenInt);

        assertThrows(NumberFormatException.class, ref::nextInt);
        assertThrows(NumberFormatException.class, BitmapFontLineScanner::nextTokenInt);

        assertThrows(NumberFormatException.class, ref::nextInt);
        assertThrows(NumberFormatException.class, BitmapFontLineScanner::nextTokenInt);
    }

    @Test
    void handlesOverInitialCapacityTokensAndWhitespaceOnlyLines() {
        final StringBuilder line = new StringBuilder("many");
        final int count = 48;
        final TokenSpec[] specs = new TokenSpec[count];
        for (int i = 0; i < count; i++) {
            line.append(" k").append(i).append('=').append(i - 20);
            specs[i] = TokenSpec.num();
        }
        assertStringAndIntEquivalence(line.toString(), specs);

        final String onlySpacesAfterPrefix = "char    \t  ";
        final ReferenceScanner refSpaces = new ReferenceScanner(onlySpacesAfterPrefix);
        BitmapFontLineScanner.tokenizeLine(onlySpacesAfterPrefix);
        assertThrows(ArrayIndexOutOfBoundsException.class, refSpaces::nextInt);
        assertThrows(ArrayIndexOutOfBoundsException.class, BitmapFontLineScanner::nextTokenInt);

        final String emptyAfterSpace = "char ";
        final ReferenceScanner refEmpty = new ReferenceScanner(emptyAfterSpace);
        BitmapFontLineScanner.tokenizeLine(emptyAfterSpace);
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> refEmpty.nextString(false));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> BitmapFontLineScanner.nextTokenString(false));
    }

    private static void assertStringAndIntEquivalence(final String line, final TokenSpec[] specs) {
        final ReferenceScanner ref = new ReferenceScanner(line);
        BitmapFontLineScanner.tokenizeLine(line);
        for (final TokenSpec spec : specs) {
            if (spec.isInt) {
                assertEquals(ref.nextInt(), BitmapFontLineScanner.nextTokenInt());
            } else {
                assertEquals(ref.nextString(spec.stripQuotes), BitmapFontLineScanner.nextTokenString(spec.stripQuotes));
            }
        }
        assertThrows(ArrayIndexOutOfBoundsException.class, ref::nextInt);
        assertThrows(ArrayIndexOutOfBoundsException.class, BitmapFontLineScanner::nextTokenInt);
    }

    private record TokenSpec(boolean isInt, boolean stripQuotes) {

        private static TokenSpec num() {
            return new TokenSpec(true, false);
        }

        private static TokenSpec str(final boolean stripQuotes) {
            return new TokenSpec(false, stripQuotes);
        }

    }

    private static final class ReferenceScanner {

        private final String[] tokens;

        private int index;

        private ReferenceScanner(final String rawLine) {
            final String sliced = rawLine.substring(rawLine.indexOf(" ") + 1).replaceAll("\\s+", " ");
            this.tokens = sliced.split(" ");
        }

        private int nextInt() {
            final String token = tokens[index++];
            return Integer.parseInt(token.split("=")[1]);
        }

        private String nextString(final boolean stripQuotes) {
            final String token = tokens[index++];
            String value = token.split("=")[1];
            if (stripQuotes) {
                value = value.replaceAll("\"", "");
            }
            return value;
        }

    }

}
